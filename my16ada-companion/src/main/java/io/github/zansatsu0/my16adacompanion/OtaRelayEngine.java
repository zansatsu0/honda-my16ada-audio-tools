package io.github.zansatsu0.my16adacompanion;

import android.content.Context;
import android.net.Network;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Redundant MY16ADA Phone-Carried OTA Engine (Requirement #3: EXEMPT from log opt-out,
 * car grace period, and log-collection comms throttling).
 *
 *   - Home Wi-Fi: ACKs car-verified installs to HAOS, downloads ONLY pending APKs,
 *     or DELETES all cached APKs once car is up to date.
 *   - Car 5 GHz AP: Queries live GET /api/ota/status; pushes ONLY packages not yet
 *     updated since leaving home; verifies versionCode; records ACK for home cleanup.
 */
public final class OtaRelayEngine {
    private static final String TAG = "MY16ADA-OtaRelay";
    private static final int MAX_APK_BYTES = 16 * 1024 * 1024;

    private final Context appCtx;
    private final CompanionConfig config;
    private final LogRelayEngine.WifiProvider wifi;

    private final Object lock = new Object();
    private final AtomicBoolean syncingHome = new AtomicBoolean(false);
    private final AtomicBoolean pushingCar = new AtomicBoolean(false);

    private final File otaRoot;
    private final File apksDir;
    private final File manifestFile;
    private final File verifiedFile;

    private volatile String lastHomeSyncUtc = "";
    private volatile String lastHomeSyncStatus = "idle";
    private volatile String lastCarPushUtc = "";
    private volatile String lastCarPushStatus = "idle";
    private volatile boolean xposedRebootPending = false;

    public OtaRelayEngine(Context context, CompanionConfig config, LogRelayEngine.WifiProvider wifi) {
        this.appCtx = context.getApplicationContext();
        this.config = config;
        this.wifi = wifi;
        this.otaRoot = new File(appCtx.getFilesDir(), "my16ada-ota");
        this.apksDir = new File(otaRoot, "apks");
        this.manifestFile = new File(otaRoot, "manifest.json");
        this.verifiedFile = new File(otaRoot, "verified_on_car.json");
        otaRoot.mkdirs();
        apksDir.mkdirs();
    }

    public JSONObject syncWithHomeNetwork(String reason) {
        if (!syncingHome.compareAndSet(false, true)) {
            return errorJson("home_sync_in_progress");
        }
        try {
            CompanionConfig.Secrets s = config.loadSecrets();
            if (s.relayToken.isEmpty()) {
                lastHomeSyncStatus = "missing_relay_token";
                return errorJson(lastHomeSyncStatus);
            }
            if (s.haosHost == null || s.haosHost.isEmpty()) {
                lastHomeSyncStatus = "haos_host_not_configured";
                return errorJson(lastHomeSyncStatus);
            }
            String haBase = "http://" + s.haosHost + ":" + s.haosPort;
            Network net = wifi.getActiveWifiNetwork();

            int ackedCount = flushVerifiedAcksToHome(net, haBase, s.relayToken);

            HttpRes pendRes = httpGet(net, haBase + "/api/v1/my16ada-ota/pending", s.relayToken, 3500, 10000);
            if (pendRes.code != 200 || pendRes.body == null) {
                lastHomeSyncUtc = utcIsoNow();
                lastHomeSyncStatus = "haos_http_" + pendRes.code;
                return errorJson(lastHomeSyncStatus);
            }

            JSONObject pendingObj = new JSONObject(new String(pendRes.body, StandardCharsets.UTF_8));
            boolean allUpToDate = pendingObj.optBoolean("all_up_to_date", true);
            JSONArray pendingArr = pendingObj.optJSONArray("pending_packages");
            String tsUtc = utcIsoNow();

            if (allUpToDate || pendingArr == null || pendingArr.length() == 0) {
                int deleted = deleteAllCachedOtaFiles();
                lastHomeSyncUtc = tsUtc;
                lastHomeSyncStatus = deleted > 0 ? ("up_to_date -> deleted " + deleted + " APK(s)") : "up_to_date (clean)";
                xposedRebootPending = false;
                Log.i(TAG, "Home OTA sync (" + reason + "): " + lastHomeSyncStatus);
                JSONObject out = new JSONObject();
                out.put("ok", true);
                out.put("action", "cleaned_up_to_date");
                out.put("acked_to_haos", ackedCount);
                out.put("deleted_apks", deleted);
                out.put("cached_count", 0);
                return out;
            }

            apksDir.mkdirs();
            Set<String> wanted = new HashSet<String>();
            JSONArray downloaded = new JSONArray();
            JSONArray kept = new JSONArray();
            JSONArray failed = new JSONArray();

            for (int i = 0; i < pendingArr.length(); i++) {
                JSONObject entry = pendingArr.optJSONObject(i);
                if (entry == null) continue;
                String fname = new File(entry.optString("filename", "")).getName();
                String expectedSha = entry.optString("sha256", "").toLowerCase(Locale.US);
                String pkg = entry.optString("packageName", "");
                if (fname.isEmpty() || expectedSha.length() != 64 || !fname.endsWith(".apk")) continue;
                wanted.add(fname);

                File dest = new File(apksDir, fname);
                if (dest.isFile() && expectedSha.equals(sha256Hex(readBytesFile(dest)))) {
                    kept.put(pkg + "@" + entry.optString("versionName"));
                    continue;
                }

                HttpRes dl = httpGet(net, haBase + "/api/v1/my16ada-ota/apk/" + URLEncoder.encode(fname, "UTF-8"),
                        s.relayToken, 4000, 25000);
                if (dl.code != 200 || dl.body == null || dl.body.length < 2048) {
                    failed.put(pkg + ":http_" + dl.code);
                    continue;
                }
                if (!expectedSha.equals(sha256Hex(dl.body))) {
                    failed.put(pkg + ":sha256_mismatch");
                    continue;
                }
                File tmp = new File(apksDir, fname + ".tmp");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(dl.body);
                }
                tmp.renameTo(dest);
                downloaded.put(pkg + "@" + entry.optString("versionName"));
                Log.i(TAG, "Cached redundant OTA APK " + fname + " (" + dl.body.length + " B)");
            }

            int pruned = 0;
            synchronized (lock) {
                File[] files = apksDir.listFiles();
                if (files != null) {
                    for (File f : files) {
                        if (f.isFile() && !wanted.contains(f.getName()) && f.delete()) pruned++;
                    }
                }
                JSONObject manifestDoc = new JSONObject();
                manifestDoc.put("syncedAtUtc", tsUtc);
                manifestDoc.put("manifestGeneratedAtUtc", pendingObj.optString("manifestGeneratedAtUtc", ""));
                manifestDoc.put("packages", pendingArr);
                writeJsonAtomic(manifestFile, manifestDoc);
            }

            lastHomeSyncUtc = tsUtc;
            lastHomeSyncStatus = "staged=" + wanted.size() + " (dl=" + downloaded.length()
                    + ", kept=" + kept.length() + ", pruned=" + pruned + ")";
            JSONObject out = new JSONObject();
            out.put("ok", failed.length() == 0);
            out.put("action", "staged_pending");
            out.put("acked_to_haos", ackedCount);
            out.put("downloaded", downloaded);
            out.put("kept", kept);
            out.put("pruned_stale", pruned);
            out.put("failed", failed);
            out.put("cached_count", wanted.size());
            return out;
        } catch (Throwable t) {
            lastHomeSyncStatus = "error: " + t.getMessage();
            return errorJson(t.getMessage());
        } finally {
            syncingHome.set(false);
        }
    }

    /**
     * Requirement #3: Exempt from log opt-out, grace period, and log comms throttling.
     * Pushes cached pending APKs to MY16ADA if and only if the car has not already updated.
     */
    public JSONObject checkAndPushToCar(String explicitHost, Integer explicitPort, String reason) {
        if (!pushingCar.compareAndSet(false, true)) {
            return errorJson("car_push_in_progress");
        }
        try {
            JSONObject manifest = readJsonFile(manifestFile);
            JSONArray pkgsArr = manifest != null ? manifest.optJSONArray("packages") : null;
            if (pkgsArr == null || pkgsArr.length() == 0) {
                JSONObject noop = new JSONObject();
                noop.put("ok", true);
                noop.put("action", "no_pending_otas");
                return noop;
            }
            CompanionConfig.Secrets s = config.loadSecrets();
            if (s.otaToken.length() < 16) {
                lastCarPushUtc = utcIsoNow();
                lastCarPushStatus = "missing_ota_token";
                return errorJson(lastCarPushStatus);
            }
            String host = (explicitHost != null && !explicitHost.trim().isEmpty()) ? explicitHost.trim() : s.headunitApHost;
            int port = (explicitPort != null && explicitPort > 0) ? explicitPort : s.headunitPort;
            String baseUrl = "http://" + host + ":" + port;
            Network net = wifi.getActiveWifiNetwork();

            List<JSONObject> ordered = new ArrayList<JSONObject>();
            for (int i = 0; i < pkgsArr.length(); i++) {
                JSONObject e = pkgsArr.optJSONObject(i);
                if (e != null) ordered.add(e);
            }
            Collections.sort(ordered, new Comparator<JSONObject>() {
                @Override public int compare(JSONObject a, JSONObject b) {
                    return Integer.compare(a.optInt("order", 99), b.optInt("order", 99));
                }
            });

            JSONObject statusObj = fetchCarOtaStatus(net, baseUrl);
            if (statusObj == null) {
                lastCarPushUtc = utcIsoNow();
                lastCarPushStatus = "car_unreachable (" + host + ":" + port + ")";
                return errorJson(lastCarPushStatus);
            }
            int waitBusy = 0;
            while (statusObj != null && statusObj.optBoolean("install_in_progress", false) && waitBusy < 24000) {
                Thread.sleep(3000L);
                waitBusy += 3000;
                statusObj = fetchCarOtaStatus(net, baseUrl);
            }
            if (statusObj == null || statusObj.optInt("ota_api_version", 0) < 2 || !statusObj.optBoolean("has_root", false)) {
                lastCarPushUtc = utcIsoNow();
                lastCarPushStatus = "car_ota_not_ready";
                return errorJson(lastCarPushStatus);
            }

            JSONArray installed = new JSONArray();
            JSONArray alreadyUpdated = new JSONArray();
            JSONArray errors = new JSONArray();
            boolean xposedReboot = false;

            for (JSONObject entry : ordered) {
                String pkg = entry.optString("packageName", "");
                String fname = new File(entry.optString("filename", "")).getName();
                int stagedVc = entry.optInt("versionCode", 0);
                String stagedVn = entry.optString("versionName", "");
                String stagedSha = entry.optString("sha256", "").toLowerCase(Locale.US);
                int prevVerVc = entry.optInt("prevVerifiedVc", 0);
                String prevVerSha = entry.optString("prevVerifiedSha256", "").toLowerCase(Locale.US);
                boolean needsReboot = entry.optBoolean("xposedRebootNeeded", false);

                File apkFile = new File(apksDir, fname);
                if (!apkFile.isFile()) {
                    errors.put(pkg + ":missing_cached_apk");
                    continue;
                }

                JSONObject curStatus = fetchCarOtaStatus(net, baseUrl);
                if (curStatus == null) {
                    errors.put(pkg + ":car_status_unreachable");
                    break;
                }
                JSONObject instMap = curStatus.optJSONObject("installed");
                JSONObject curPkg = instMap != null ? instMap.optJSONObject(pkg) : null;
                int curVc = curPkg != null ? curPkg.optInt("versionCode", 0) : 0;
                long curLut = curPkg != null ? curPkg.optLong("lastUpdateTime", 0L) : 0L;

                boolean needInstall = (curVc == 0)
                        || (stagedVc > curVc)
                        || (stagedVc == curVc && prevVerVc == stagedVc
                                && !prevVerSha.isEmpty() && !prevVerSha.equals(stagedSha));

                if (!needInstall) {
                    String curVn = curPkg != null ? curPkg.optString("versionName", stagedVn) : stagedVn;
                    recordVerifiedOnCar(pkg, curVc, curVn, stagedSha, "already_on_car");
                    alreadyUpdated.put(pkg + "@" + curVn + "(vc=" + curVc + ")");
                    continue;
                }

                byte[] apkBytes = readBytesFile(apkFile);
                if (!stagedSha.equals(sha256Hex(apkBytes))) {
                    errors.put(pkg + ":local_sha_mismatch");
                    continue;
                }

                String upUrl = baseUrl + "/api/ota/install?pkg=" + URLEncoder.encode(pkg, "UTF-8")
                        + "&sha256=" + stagedSha;
                HttpRes post = httpPostRaw(net, upUrl, "X-OTA-Token", s.otaToken,
                        "application/octet-stream", apkBytes, 5000, 30000);
                if (post.code != 200 && post.code != 202) {
                    errors.put(pkg + ":post_http_" + post.code);
                    break;
                }

                String verifyErr = pollUntilInstalled(net, baseUrl, pkg, stagedVc, curLut);
                if (verifyErr == null) {
                    recordVerifiedOnCar(pkg, stagedVc, stagedVn, stagedSha, "phone_car_ap");
                    installed.put(new JSONObject()
                            .put("packageName", pkg)
                            .put("versionCode", stagedVc)
                            .put("versionName", stagedVn)
                            .put("transport", "phone_car_ap"));
                    if (needsReboot) xposedReboot = true;
                } else {
                    errors.put(pkg + ":" + verifyErr);
                    break;
                }
            }

            lastCarPushUtc = utcIsoNow();
            lastCarPushStatus = "pushed=" + installed.length() + " already=" + alreadyUpdated.length()
                    + " err=" + errors.length() + " (" + reason + ")";
            if (xposedReboot) xposedRebootPending = true;

            JSONObject res = new JSONObject();
            res.put("ok", errors.length() == 0);
            res.put("exempt_from_log_throttle", true);
            res.put("reason", reason);
            res.put("installed", installed);
            res.put("already_updated", alreadyUpdated);
            res.put("errors", errors);
            res.put("xposed_reboot_needed", xposedReboot);
            return res;
        } catch (Throwable t) {
            lastCarPushStatus = "error: " + t.getMessage();
            return errorJson(t.getMessage());
        } finally {
            pushingCar.set(false);
        }
    }

    public JSONObject buildStatusJson() {
        CompanionConfig.Secrets s = config.loadSecrets();
        JSONArray cached = new JSONArray();
        long cachedBytes = 0L;
        synchronized (lock) {
            JSONObject manifest = readJsonFile(manifestFile);
            JSONArray arr = manifest != null ? manifest.optJSONArray("packages") : null;
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item == null) continue;
                    String fname = new File(item.optString("filename", "")).getName();
                    File f = new File(apksDir, fname);
                    if (f.isFile()) {
                        cachedBytes += f.length();
                        try {
                            cached.put(new JSONObject()
                                    .put("packageName", item.optString("packageName"))
                                    .put("filename", fname)
                                    .put("versionCode", item.optInt("versionCode"))
                                    .put("versionName", item.optString("versionName"))
                                    .put("sizeBytes", f.length())
                                    .put("xposedRebootNeeded", item.optBoolean("xposedRebootNeeded", false)));
                        } catch (Throwable ignored) {}
                    }
                }
            }
        }
        JSONObject j = new JSONObject();
        try {
            j.put("ok", true);
            j.put("exempt_from_log_throttle", true);
            j.put("ota_token_configured", s.otaToken.length() >= 16);
            j.put("cached_count", cached.length());
            j.put("cached_bytes", cachedBytes);
            j.put("cached_packages", cached);
            j.put("last_home_sync_utc", lastHomeSyncUtc);
            j.put("last_home_sync_status", lastHomeSyncStatus);
            j.put("last_car_push_utc", lastCarPushUtc);
            j.put("last_car_push_status", lastCarPushStatus);
            j.put("xposed_reboot_pending", xposedRebootPending);
        } catch (Throwable ignored) {}
        return j;
    }

    private int deleteAllCachedOtaFiles() {
        int del = 0;
        synchronized (lock) {
            File[] files = apksDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.isFile() && f.delete()) del++;
                }
            }
            if (manifestFile.exists()) manifestFile.delete();
        }
        return del;
    }

    private int flushVerifiedAcksToHome(Network net, String haBase, String bearerToken) throws Exception {
        JSONObject ver = readJsonFile(verifiedFile);
        JSONObject pkgs = ver != null ? ver.optJSONObject("packages") : null;
        if (pkgs == null || pkgs.length() == 0) return 0;
        JSONArray arr = new JSONArray();
        Iterator<String> it = pkgs.keys();
        while (it.hasNext()) {
            JSONObject item = pkgs.optJSONObject(it.next());
            if (item != null) arr.put(item);
        }
        if (arr.length() == 0) return 0;
        byte[] payload = new JSONObject().put("packages", arr).toString().getBytes(StandardCharsets.UTF_8);
        HttpRes r = httpPostRaw(net, haBase + "/api/v1/my16ada-ota/ack",
                "Authorization", "Bearer " + bearerToken, "application/json", payload, 3500, 10000);
        if (r.code >= 200 && r.code <= 299) {
            synchronized (lock) {
                if (verifiedFile.exists()) verifiedFile.delete();
            }
            return arr.length();
        }
        return 0;
    }

    private void recordVerifiedOnCar(String pkg, int vc, String vn, String sha, String via) {
        synchronized (lock) {
            try {
                JSONObject doc = readJsonFile(verifiedFile);
                if (doc == null) doc = new JSONObject();
                JSONObject pkgs = doc.optJSONObject("packages");
                if (pkgs == null) {
                    pkgs = new JSONObject();
                    doc.put("packages", pkgs);
                }
                pkgs.put(pkg, new JSONObject()
                        .put("packageName", pkg)
                        .put("versionCode", vc)
                        .put("versionName", vn)
                        .put("sha256", sha)
                        .put("verifiedAtUtc", utcIsoNow())
                        .put("installedVia", via));
                writeJsonAtomic(verifiedFile, doc);
            } catch (Throwable ignored) {}
        }
    }

    private JSONObject fetchCarOtaStatus(Network net, String baseUrl) {
        HttpRes r = httpGet(net, baseUrl + "/api/ota/status", null, 3000, 6000);
        if (r.code != 200 || r.body == null) return null;
        try {
            return new JSONObject(new String(r.body, StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String pollUntilInstalled(Network net, String baseUrl, String pkg, int expectedVc, long prevLut) {
        try { Thread.sleep(3000L); } catch (InterruptedException ignored) {}
        long deadline = System.currentTimeMillis() + 75_000L;
        while (System.currentTimeMillis() < deadline) {
            JSONObject st = fetchCarOtaStatus(net, baseUrl);
            if (st != null) {
                String lastLog = st.optString("last_ota_log", "");
                boolean busy = st.optBoolean("install_in_progress", false);
                JSONObject instMap = st.optJSONObject("installed");
                JSONObject inst = instMap != null ? instMap.optJSONObject(pkg) : null;
                int curVc = inst != null ? inst.optInt("versionCode", 0) : 0;
                long curLut = inst != null ? inst.optLong("lastUpdateTime", 0L) : 0L;
                if (!busy) {
                    if (lastLog.contains("OTA_DONE") && lastLog.contains("pkg=" + pkg) && !lastLog.contains("rc=0")) {
                        return "pm_install_nonzero";
                    }
                    if (curVc == expectedVc && (prevLut == 0L || curLut >= prevLut)) {
                        return null;
                    }
                }
            }
            try { Thread.sleep(3000L); } catch (InterruptedException ie) { return "interrupted"; }
        }
        return "verify_timeout";
    }

    private static final class HttpRes {
        final int code;
        final byte[] body;
        HttpRes(int code, byte[] body) { this.code = code; this.body = body; }
    }

    private static HttpRes httpGet(Network net, String urlStr, String bearer, int connMs, int readMs) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) (net != null ? net.openConnection(url) : url.openConnection());
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(connMs);
            conn.setReadTimeout(readMs);
            conn.setUseCaches(false);
            if (bearer != null && !bearer.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + bearer);
            }
            int code = conn.getResponseCode();
            InputStream ins = (code >= 200 && code <= 299) ? conn.getInputStream() : conn.getErrorStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream(8192);
            if (ins != null) {
                try (InputStream s = ins) {
                    byte[] buf = new byte[16384];
                    int n;
                    int total = 0;
                    while ((n = s.read(buf)) > 0 && total < MAX_APK_BYTES) {
                        bos.write(buf, 0, n);
                        total += n;
                    }
                }
            }
            return new HttpRes(code, bos.toByteArray());
        } catch (Throwable ignored) {
            return new HttpRes(0, null);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static HttpRes httpPostRaw(Network net, String urlStr, String authHeader, String authVal,
                                       String contentType, byte[] body, int connMs, int readMs) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) (net != null ? net.openConnection(url) : url.openConnection());
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(connMs);
            conn.setReadTimeout(readMs);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(body.length);
            conn.setRequestProperty(authHeader, authVal);
            conn.setRequestProperty("Content-Type", contentType);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body);
                out.flush();
            }
            int code = conn.getResponseCode();
            return new HttpRes(code, null);
        } catch (Throwable ignored) {
            return new HttpRes(0, null);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private JSONObject readJsonFile(File f) {
        if (!f.isFile()) return null;
        try {
            return new JSONObject(new String(readBytesFile(f), StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void writeJsonAtomic(File dest, JSONObject doc) throws Exception {
        File tmp = new File(dest.getParentFile(), dest.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(doc.toString(2).getBytes(StandardCharsets.UTF_8));
        }
        tmp.renameTo(dest);
    }

    private static byte[] readBytesFile(File f) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.min(f.length(), MAX_APK_BYTES));
        byte[] buf = new byte[16384];
        try (FileInputStream fis = new FileInputStream(f)) {
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] dig = md.digest(bytes);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : dig) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        return sb.toString();
    }

    private static String utcIsoNow() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date());
    }

    private static JSONObject errorJson(String msg) {
        JSONObject j = new JSONObject();
        try {
            j.put("ok", false);
            j.put("error", msg != null ? msg : "error");
        } catch (Throwable ignored) {}
        return j;
    }
}
