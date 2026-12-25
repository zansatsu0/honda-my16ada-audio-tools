package io.github.zansatsu0.my16adacompanion;

import android.content.Context;
import android.net.Network;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Automated/manual 4 MiB FIFO MY16ADA head-unit log ring buffer + laptop/HAOS pusher.
 *
 * Strictly obeys CommsHealthManager's priority gate:
 *   - Opt-out by default (automated collection ON until manually disabled by user).
 *   - Deferred during the adjustable 30 s car connection grace period.
 *   - Audio-safe paced reads (4 KB chunks + inter-chunk yields) with instant mid-pull abort
 *     if a phone call starts or head-unit comms degrade.
 */
public final class LogRelayEngine {
    private static final String TAG = "MY16ADA-LogRelay";
    private static final int MAX_SINGLE_ENDPOINT_BYTES = 1_500_000;
    private static final Pattern KEY_LOG_PATTERN = Pattern.compile(
            "(HFT-CALL|StartupVol|AA-Stereo|WAA|transferCall|isHandsetMode|HandsFree|MobileRingTone|AudioSource|FATAL|Exception|ERROR|ANR)",
            Pattern.CASE_INSENSITIVE);

    public interface WifiProvider {
        Network getActiveWifiNetwork();
        boolean isOnCarAp();
        boolean isOnHomeLan();
        String getWifiIpv4();
        String getCarApDetectionMode();
        String getDiscoveredLaptopHost();
        int getDiscoveredLaptopPort();
    }

    private final Context appCtx;
    private final CompanionConfig config;
    private final CommsHealthManager health;
    private final WifiProvider wifi;

    private final Object lock = new Object();
    private final AtomicBoolean pulling = new AtomicBoolean(false);
    private final AtomicBoolean pushing = new AtomicBoolean(false);

    private final File storageRoot;
    private final File bundlesDir;
    private final File manifestFile;

    private volatile String lastPullUtc = "";
    private volatile String lastPullStatus = "idle (opt-out enabled)";
    private volatile String lastPushUtc = "";
    private volatile String lastPushStatus = "idle";

    public LogRelayEngine(Context context, CompanionConfig config, CommsHealthManager health, WifiProvider wifi) {
        this.appCtx = context.getApplicationContext();
        this.config = config;
        this.health = health;
        this.wifi = wifi;
        this.storageRoot = new File(appCtx.getFilesDir(), "my16ada-logs");
        this.bundlesDir = new File(storageRoot, "bundles");
        this.manifestFile = new File(storageRoot, "manifest.json");
        storageRoot.mkdirs();
        bundlesDir.mkdirs();
    }

    public JSONObject pullFromHeadUnit(String explicitHost, Integer explicitPort, String trigger, boolean manualOverride) {
        CommsHealthManager.LogGateDecision gate = health.evaluateLogCollectionGate(manualOverride);
        if (!gate.allowed) {
            lastPullStatus = "deferred (" + gate.reason + ")";
            JSONObject out = new JSONObject();
            try {
                out.put("ok", false);
                out.put("deferred", true);
                out.put("reason", gate.reason);
                out.put("grace_remaining_sec", gate.graceRemainingSec);
                out.put("auto_log_enabled", config.isAutoLogCollectionEnabled());
            } catch (Throwable ignored) {}
            return out;
        }

        if (!pulling.compareAndSet(false, true)) {
            return errorJson("pull_already_in_progress");
        }
        try {
            CompanionConfig.Secrets s = config.loadSecrets();
            String targetHost = (explicitHost != null && !explicitHost.trim().isEmpty())
                    ? explicitHost.trim()
                    : (wifi.isOnCarAp() ? s.headunitApHost : s.headunitLanHost);
            if (targetHost == null || targetHost.isEmpty()) {
                lastPullStatus = "headunit_host_not_configured";
                return errorJson(lastPullStatus);
            }
            int targetPort = (explicitPort != null && explicitPort > 0) ? explicitPort : s.headunitPort;
            Network net = wifi.getActiveWifiNetwork();
            boolean paced = gate.throttled;

            String tsUtc = utcIsoNow();
            String stamp = utcStampNow();
            String safeTrig = (trigger != null ? trigger : "pull").replaceAll("[^A-Za-z0-9_-]", "_");
            if (safeTrig.length() > 24) safeTrig = safeTrig.substring(0, 24);
            if (safeTrig.isEmpty()) safeTrig = "pull";

            byte[] probeBytes = httpGetBytesPaced(net, "http://" + targetHost + ":" + targetPort + "/latest.json",
                    2500, 5000, paced);
            if (probeBytes == null) {
                lastPullUtc = tsUtc;
                lastPullStatus = "unreachable (" + targetHost + ":" + targetPort + ")";
                return errorJson(lastPullStatus);
            }

            Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
            entries.put("latest.json", probeBytes);

            String[][] endpoints = new String[][]{
                {"order.json", "/order.json"},
                {"timeline.jsonl", "/timeline.jsonl"},
                {"forensics.json", "/api/forensics"},
                {"session_logcat.txt", "/api/session-logcat?tail=2200"},
                {"logcat_live.txt", "/api/logcat?tail=1000&exclude=TelemaApp"},
                {"xposed_error.log", "/api/xposed-log?tail=400"},
                {"last_kmsg.txt", "/api/kmsg?source=last_kmsg&tail=200"},
                {"waa_files.txt", "/api/waa-files"}
            };

            JSONArray okList = new JSONArray().put("latest.json");
            JSONArray failList = new JSONArray();
            String abortReason = null;

            for (String[] ep : endpoints) {
                if (paced) {
                    abortReason = health.checkMidPullAbortReason();
                    if (abortReason != null) {
                        Log.i(TAG, "Aborting paced log pull mid-stream to protect comms: " + abortReason);
                        break;
                    }
                    try { Thread.sleep(150L); } catch (InterruptedException ie) { abortReason = "interrupted"; break; }
                }
                byte[] data = httpGetBytesPaced(net, "http://" + targetHost + ":" + targetPort + ep[1],
                        2500, 8000, paced);
                if (data != null && data.length > 0) {
                    entries.put(ep[0], data);
                    okList.put(ep[0]);
                } else {
                    failList.put(ep[0]);
                }
            }

            if (abortReason != null && okList.length() <= 1) {
                lastPullUtc = tsUtc;
                lastPullStatus = "aborted_for_comms (" + abortReason + ")";
                JSONObject aborted = new JSONObject();
                aborted.put("ok", false);
                aborted.put("aborted", true);
                aborted.put("reason", abortReason);
                return aborted;
            }

            JSONObject meta = new JSONObject();
            meta.put("captured_at_utc", tsUtc);
            meta.put("trigger", safeTrig);
            meta.put("paced_audio_safe", paced);
            meta.put("aborted_early", abortReason != null ? abortReason : "");
            meta.put("headunit_host", targetHost);
            meta.put("headunit_port", targetPort);
            meta.put("phone_model", Build.MANUFACTURER + " " + Build.MODEL);
            meta.put("phone_wifi_ip", wifi.getWifiIpv4());
            meta.put("on_car_ap", wifi.isOnCarAp());
            meta.put("health_snapshot", health.buildHealthStatusJson());
            meta.put("endpoints_ok", okList);
            meta.put("endpoints_failed", failList);
            entries.put("meta.json", meta.toString(2).getBytes(StandardCharsets.UTF_8));

            byte[] zipBytes = buildZipBytes(entries);
            String sha256 = sha256Hex(zipBytes);
            String fname = "my16ada_" + stamp + "_" + safeTrig + "_" + sha256.substring(0, 8) + ".zip";
            File dest = new File(bundlesDir, fname);
            File tmp = new File(bundlesDir, fname + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(zipBytes);
            }
            tmp.renameTo(dest);

            synchronized (lock) {
                JSONObject manifest = readManifestLocked();
                JSONArray arr = manifest.optJSONArray("bundles");
                if (arr == null) arr = new JSONArray();
                JSONObject item = new JSONObject();
                item.put("filename", fname);
                item.put("sha256", sha256);
                item.put("bytes", zipBytes.length);
                item.put("captured_at_utc", tsUtc);
                item.put("trigger", safeTrig);
                item.put("endpoints_ok", okList.length());
                item.put("synced_to", "");
                item.put("synced_at_utc", "");
                arr.put(item);
                manifest.put("bundles", arr);
                writeManifestLocked(manifest);
            }

            int pruned = enforceStorageCap(s.maxLogStoreBytes);
            lastPullUtc = tsUtc;
            lastPullStatus = "ok (" + (zipBytes.length / 1024) + " KB, " + okList.length() + " files"
                    + (paced ? ", paced" : "") + ")";

            JSONObject res = new JSONObject();
            res.put("ok", true);
            res.put("filename", fname);
            res.put("sha256", sha256);
            res.put("bytes", zipBytes.length);
            res.put("paced_audio_safe", paced);
            res.put("aborted_early", abortReason != null ? abortReason : "");
            res.put("endpoints_ok", okList);
            res.put("pruned_old_bundles", pruned);
            res.put("stored_bytes", totalStoredBytes());
            res.put("max_store_bytes", s.maxLogStoreBytes);
            return res;
        } catch (Throwable t) {
            Log.e(TAG, "pullFromHeadUnit failed", t);
            lastPullStatus = "error: " + t.getMessage();
            return errorJson(t.getMessage());
        } finally {
            pulling.set(false);
        }
    }

    public JSONObject pushUnsyncedBundles(boolean forceAll, String reason) {
        if (!pushing.compareAndSet(false, true)) {
            return errorJson("push_already_in_progress");
        }
        try {
            CompanionConfig.Secrets s = config.loadSecrets();
            if (s.relayToken.isEmpty()) {
                lastPushStatus = "missing_relay_token";
                return errorJson(lastPushStatus);
            }
            List<JSONObject> pending = new ArrayList<JSONObject>();
            synchronized (lock) {
                JSONObject manifest = readManifestLocked();
                JSONArray arr = manifest.optJSONArray("bundles");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject item = arr.optJSONObject(i);
                        if (item == null) continue;
                        File f = new File(bundlesDir, item.optString("filename", ""));
                        if (!f.isFile()) continue;
                        if (forceAll || item.optString("synced_to", "").isEmpty()) {
                            pending.add(new JSONObject(item.toString()));
                        }
                    }
                }
            }
            if (pending.isEmpty()) {
                lastPushUtc = utcIsoNow();
                lastPushStatus = "up_to_date (" + reason + ")";
                JSONObject r = new JSONObject();
                r.put("ok", true);
                r.put("pushed", 0);
                r.put("status", "up_to_date");
                return r;
            }

            String discHost = wifi.getDiscoveredLaptopHost();
            String lapHost = (discHost != null && !discHost.isEmpty()) ? discHost : s.laptopHost;
            int lapPort = (discHost != null && !discHost.isEmpty()) ? wifi.getDiscoveredLaptopPort() : s.laptopPort;

            String[][] targets = new String[][]{
                {"laptop", lapHost, String.valueOf(lapPort)},
                {"haos", s.haosHost, String.valueOf(s.haosPort)}
            };

            int pushedCount = 0;
            int failedCount = 0;
            JSONArray results = new JSONArray();

            for (JSONObject item : pending) {
                String fname = item.optString("filename");
                String sha = item.optString("sha256");
                File f = new File(bundlesDir, fname);
                if (!f.isFile()) continue;
                byte[] body = readBytesFile(f);

                String uploadedTo = "";
                String lastErr = "";
                for (String[] tgt : targets) {
                    if (tgt[1] == null || tgt[1].isEmpty()) continue;
                    String url = "http://" + tgt[1] + ":" + tgt[2] + "/api/v1/my16ada-logs/upload";
                    String err = httpPostBundle(wifi.getActiveWifiNetwork(), url, s.relayToken, fname, sha, body);
                    if (err == null) {
                        uploadedTo = tgt[0];
                        break;
                    }
                    lastErr = tgt[0] + "(" + tgt[1] + ":" + tgt[2] + "): " + err;
                }
                if (!uploadedTo.isEmpty()) {
                    pushedCount++;
                    String nowUtc = utcIsoNow();
                    synchronized (lock) {
                        JSONObject manifest = readManifestLocked();
                        JSONArray arr = manifest.optJSONArray("bundles");
                        if (arr != null) {
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject b = arr.optJSONObject(i);
                                if (b != null && fname.equals(b.optString("filename"))) {
                                    b.put("synced_to", uploadedTo);
                                    b.put("synced_at_utc", nowUtc);
                                    break;
                                }
                            }
                        }
                        writeManifestLocked(manifest);
                    }
                    results.put(new JSONObject().put("filename", fname).put("ok", true).put("target", uploadedTo));
                } else {
                    failedCount++;
                    results.put(new JSONObject().put("filename", fname).put("ok", false).put("error", lastErr));
                }
            }

            lastPushUtc = utcIsoNow();
            lastPushStatus = "pushed=" + pushedCount + " failed=" + failedCount + " (" + reason + ")";
            JSONObject r = new JSONObject();
            r.put("ok", failedCount == 0);
            r.put("pushed", pushedCount);
            r.put("failed", failedCount);
            r.put("reason", reason);
            r.put("results", results);
            return r;
        } catch (Throwable t) {
            lastPushStatus = "error: " + t.getMessage();
            return errorJson(t.getMessage());
        } finally {
            pushing.set(false);
        }
    }

    public JSONObject extractTriageExcerptJson(String bundleName, int maxChars) {
        File target = null;
        synchronized (lock) {
            if (bundleName != null && !bundleName.trim().isEmpty()) {
                target = new File(bundlesDir, new File(bundleName.trim()).getName());
            } else {
                JSONObject manifest = readManifestLocked();
                JSONArray arr = manifest.optJSONArray("bundles");
                if (arr != null) {
                    for (int i = arr.length() - 1; i >= 0; i--) {
                        JSONObject item = arr.optJSONObject(i);
                        if (item == null) continue;
                        File cand = new File(bundlesDir, item.optString("filename", ""));
                        if (cand.isFile()) {
                            target = cand;
                            break;
                        }
                    }
                }
            }
        }
        JSONObject res = new JSONObject();
        try {
            if (target == null || !target.isFile()) {
                res.put("ok", false);
                res.put("error", "no_bundles_stored");
                return res;
            }
            StringBuilder sb = new StringBuilder();
            try (ZipFile zf = new ZipFile(target)) {
                appendZipEntry(zf, "meta.json", 600, false, sb);
                appendZipEntry(zf, "latest.json", 1200, false, sb);
                appendZipEntry(zf, "session_logcat.txt", 2000, true, sb);
                appendZipEntry(zf, "logcat_live.txt", 1200, true, sb);
                appendZipEntry(zf, "forensics.json", 900, false, sb);
            }
            String text = sb.toString();
            if (text.length() > maxChars) text = text.substring(0, maxChars);
            res.put("ok", true);
            res.put("bundle_name", target.getName());
            res.put("excerpt", text);
        } catch (Throwable t) {
            try {
                res.put("ok", false);
                res.put("error", t.getMessage());
            } catch (Throwable ignored) {}
        }
        return res;
    }

    public JSONObject buildStatusJson() {
        CompanionConfig.Secrets s = config.loadSecrets();
        JSONArray bundlesJson = new JSONArray();
        long totalBytes = 0L;
        int unsynced = 0;
        synchronized (lock) {
            JSONObject manifest = readManifestLocked();
            JSONArray arr = manifest.optJSONArray("bundles");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item == null) continue;
                    File f = new File(bundlesDir, item.optString("filename", ""));
                    if (!f.isFile()) continue;
                    totalBytes += f.length();
                    if (item.optString("synced_to", "").isEmpty()) unsynced++;
                    bundlesJson.put(item);
                }
            }
        }
        JSONObject j = new JSONObject();
        try {
            String discHost = wifi.getDiscoveredLaptopHost();
            boolean hasDisc = discHost != null && !discHost.isEmpty();
            j.put("ok", true);
            j.put("auto_log_collection_enabled", config.isAutoLogCollectionEnabled());
            j.put("prioritize_comms_over_logs", config.isPrioritizeCommsOverLogs());
            j.put("log_gate", health.evaluateLogCollectionGate(false).toJson());
            j.put("on_car_ap", wifi.isOnCarAp());
            j.put("car_ap_detection_mode", wifi.getCarApDetectionMode());
            j.put("on_home_lan", wifi.isOnHomeLan());
            j.put("wifi_ipv4", wifi.getWifiIpv4());
            j.put("laptop_nsd_discovered", hasDisc);
            String effLap = hasDisc ? discHost : s.laptopHost;
            int effLapPort = hasDisc ? wifi.getDiscoveredLaptopPort() : s.laptopPort;
            j.put("laptop_target", !effLap.isEmpty() ? ("http://" + effLap + ":" + effLapPort) : "(mDNS auto)");
            j.put("haos_fallback_target", !s.haosHost.isEmpty() ? ("http://" + s.haosHost + ":" + s.haosPort) : "(unconfigured)");
            j.put("stored_bundles", bundlesJson.length());
            j.put("unsynced_bundles", unsynced);
            j.put("stored_bytes", totalBytes);
            j.put("max_store_bytes", s.maxLogStoreBytes);
            j.put("usage_pct", String.format(Locale.US, "%.1f", (totalBytes * 100.0) / Math.max(1L, s.maxLogStoreBytes)));
            j.put("last_pull_utc", lastPullUtc);
            j.put("last_pull_status", lastPullStatus);
            j.put("last_push_utc", lastPushUtc);
            j.put("last_push_status", lastPushStatus);
            j.put("bundles", bundlesJson);
        } catch (Throwable ignored) {}
        return j;
    }

    public int countUnsynced() {
        int c = 0;
        synchronized (lock) {
            JSONObject manifest = readManifestLocked();
            JSONArray arr = manifest.optJSONArray("bundles");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item != null && item.optString("synced_to", "").isEmpty()
                            && new File(bundlesDir, item.optString("filename", "")).isFile()) {
                        c++;
                    }
                }
            }
        }
        return c;
    }

    private int enforceStorageCap(long maxBytes) {
        int pruned = 0;
        synchronized (lock) {
            JSONObject manifest = readManifestLocked();
            JSONArray arr = manifest.optJSONArray("bundles");
            List<JSONObject> kept = new ArrayList<JSONObject>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item == null) continue;
                    File f = new File(bundlesDir, item.optString("filename", ""));
                    if (f.isFile()) {
                        try { item.put("bytes", f.length()); } catch (Throwable ignored) {}
                        kept.add(item);
                    }
                }
            }
            long budget = Math.max(256L * 1024L, maxBytes - 65536L);
            long total = 0L;
            for (JSONObject it : kept) total += it.optLong("bytes", 0L);
            while (total > budget && kept.size() > 1) {
                JSONObject oldest = kept.remove(0);
                File f = new File(bundlesDir, oldest.optString("filename", ""));
                long sz = f.length();
                if (f.delete()) {
                    pruned++;
                    total -= sz;
                }
            }
            JSONArray nextArr = new JSONArray();
            for (JSONObject it : kept) nextArr.put(it);
            try { manifest.put("bundles", nextArr); } catch (Throwable ignored) {}
            writeManifestLocked(manifest);
        }
        return pruned;
    }

    private long totalStoredBytes() {
        long sum = 0L;
        File[] list = bundlesDir.listFiles();
        if (list != null) {
            for (File f : list) {
                if (f.isFile()) sum += f.length();
            }
        }
        return sum;
    }

    private byte[] httpGetBytesPaced(Network net, String urlStr, int connMs, int readMs, boolean paced) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) (net != null ? net.openConnection(url) : url.openConnection());
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(connMs);
            conn.setReadTimeout(readMs);
            conn.setUseCaches(false);
            int code = conn.getResponseCode();
            if (code < 200 || code > 299) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[paced ? 4096 : 16384];
            try (InputStream ins = conn.getInputStream()) {
                int total = 0;
                while (total < MAX_SINGLE_ENDPOINT_BYTES) {
                    if (paced && health.checkMidPullAbortReason() != null) {
                        return null;
                    }
                    int n = ins.read(buf, 0, Math.min(buf.length, MAX_SINGLE_ENDPOINT_BYTES - total));
                    if (n <= 0) break;
                    bos.write(buf, 0, n);
                    total += n;
                    if (paced) {
                        try { Thread.sleep(10L); } catch (InterruptedException ie) { return null; }
                    }
                }
            }
            return bos.toByteArray();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String httpPostBundle(Network net, String urlStr, String token, String fname, String sha, byte[] body) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) (net != null ? net.openConnection(url) : url.openConnection());
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(15000);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(body.length);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Content-Type", "application/zip");
            conn.setRequestProperty("X-Bundle-Name", fname);
            conn.setRequestProperty("X-Bundle-Sha256", sha);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body);
                out.flush();
            }
            int code = conn.getResponseCode();
            return (code >= 200 && code <= 299) ? null : ("HTTP " + code);
        } catch (Throwable t) {
            return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static void appendZipEntry(ZipFile zf, String name, int limit, boolean filterKeyLines, StringBuilder sb) {
        try {
            ZipEntry e = zf.getEntry(name);
            if (e == null) return;
            StringBuilder raw = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(zf.getInputStream(e), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (!filterKeyLines || KEY_LOG_PATTERN.matcher(line).find()) {
                        raw.append(line).append('\n');
                    }
                }
            }
            String txt = raw.toString().trim();
            if (!txt.isEmpty()) {
                if (txt.length() > limit) txt = txt.substring(txt.length() - limit);
                sb.append("=== ").append(name).append(" ===\n").append(txt).append("\n\n");
            }
        } catch (Throwable ignored) {}
    }

    private static byte[] buildZipBytes(Map<String, byte[]> entries) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(32768);
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            zos.setLevel(Deflater.BEST_COMPRESSION);
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        return bos.toByteArray();
    }

    private JSONObject readManifestLocked() {
        if (!manifestFile.isFile()) return new JSONObject();
        try {
            return new JSONObject(new String(readBytesFile(manifestFile), StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    private void writeManifestLocked(JSONObject doc) {
        try {
            File tmp = new File(storageRoot, "manifest.json.tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(doc.toString(2).getBytes(StandardCharsets.UTF_8));
            }
            tmp.renameTo(manifestFile);
        } catch (Throwable ignored) {}
    }

    private static byte[] readBytesFile(File f) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.min(f.length(), 4 * 1024 * 1024));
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

    private static String utcStampNow() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);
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
