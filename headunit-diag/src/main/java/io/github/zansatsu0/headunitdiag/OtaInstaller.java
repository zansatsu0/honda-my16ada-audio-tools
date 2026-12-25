package io.github.zansatsu0.headunitdiag;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Authenticated, signing-certificate-verified HTTP OTA installer for Honda MY16ADA.
 *
 * Security checks enforced before any {@code pm install -r} executes:
 *   1. Constant-time {@code X-OTA-Token} match against build-injected {@link OtaSecrets#OTA_TOKEN}.
 *   2. Strict package allowlist ({@code io.github.zansatsu0.headunitdiag}, {@code io.github.zansatsu0.carplay},
 *      {@code cn.autohack.coolui}).
 *   3. Streaming SHA-256 verification against required {@code sha256} query parameter.
 *   4. PackageManager archive inspection confirming packageName AND RSA signing certificate
 *      SHA-256 match {@code headunit-diag}'s own installed signing key.
 *   5. Detached background root install so self-updating {@code io.github.zansatsu0.headunitdiag} completes
 *      cleanly after {@code 202 Accepted} is flushed.
 */
public final class OtaInstaller {
    private static final String TAG = DiagContract.LOG_TAG;
    private static final long MAX_APK_BYTES = 16L * 1024L * 1024L;
    private static final long MIN_APK_BYTES = 2048L;
    private static final long INSTALL_LOCK_WINDOW_MS = 90_000L;
    private static final String OTA_LOG_PATH = DiagContract.PUBLIC_DIAG_DIR + "/last_ota.log";
    private static final String OTA_BUSY_PATH = DiagContract.PUBLIC_DIAG_DIR + "/.ota_busy";
    private static final String RUNTIME_TOKEN_FILENAME = "ota.token";
    private static final Object RUNTIME_TOKEN_LOCK = new Object();

    public static final Set<String> ALLOWED_PACKAGES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "io.github.zansatsu0.headunitdiag",
                    "io.github.zansatsu0.carplay",
                    "cn.autohack.coolui"
            )));

    private static final AtomicLong LAST_INSTALL_START_MS = new AtomicLong(0L);

    static {
        // If headunit-diag just restarted after a self-update, clear its own .ota_busy marker
        try {
            String busyPkg = readSmallFile(OTA_BUSY_PATH, 128);
            if ("io.github.zansatsu0.headunitdiag".equals(busyPkg)) {
                deleteQuietly(new File(OTA_BUSY_PATH));
            }
        } catch (Throwable ignored) {}
    }

    private OtaInstaller() {}

    /**
     * Resolves active OTA bearer secret: build-time OtaSecrets.OTA_TOKEN takes precedence
     * if >= 16 chars; otherwise falls back to app-private 0600 files/ota.token generated
     * locally on the head unit. Returns "" (OTA disabled) if neither is configured.
     */
    public static String resolveOtaToken(Context ctx) {
        String buildTok = safeTrim(OtaSecrets.OTA_TOKEN);
        if (buildTok.length() >= 16) {
            return buildTok;
        }
        if (ctx != null) {
            synchronized (RUNTIME_TOKEN_LOCK) {
                File f = new File(ctx.getApplicationContext().getFilesDir(), RUNTIME_TOKEN_FILENAME);
                String localTok = safeTrim(readSmallFile(f.getAbsolutePath(), 256));
                if (localTok.length() >= 16) {
                    return localTok;
                }
            }
        }
        return "";
    }

    public static String getOtaTokenSource(Context ctx) {
        if (safeTrim(OtaSecrets.OTA_TOKEN).length() >= 16) {
            return "build";
        }
        if (ctx != null) {
            synchronized (RUNTIME_TOKEN_LOCK) {
                File f = new File(ctx.getApplicationContext().getFilesDir(), RUNTIME_TOKEN_FILENAME);
                if (safeTrim(readSmallFile(f.getAbsolutePath(), 256)).length() >= 16) {
                    return "local_file";
                }
            }
        }
        return "disabled";
    }

    public static String generateAndSaveRuntimeToken(Context ctx) {
        if (ctx == null) return "";
        synchronized (RUNTIME_TOKEN_LOCK) {
            FileOutputStream fos = null;
            try {
                byte[] rnd = new byte[16];
                new SecureRandom().nextBytes(rnd);
                String token = bytesToHexLower(rnd);

                File dir = ctx.getApplicationContext().getFilesDir();
                if (!dir.exists()) dir.mkdirs();
                File tmp = new File(dir, RUNTIME_TOKEN_FILENAME + ".tmp");
                File dst = new File(dir, RUNTIME_TOKEN_FILENAME);
                fos = new FileOutputStream(tmp, false);
                fos.write((token + "\n").getBytes("UTF-8"));
                fos.flush();
                fos.close();
                fos = null;

                tmp.setReadable(false, false);
                tmp.setReadable(true, true);
                tmp.setWritable(false, false);
                tmp.setWritable(true, true);
                if (!tmp.renameTo(dst)) {
                    if (dst.exists()) dst.delete();
                    if (!tmp.renameTo(dst)) {
                        deleteQuietly(tmp);
                        return "";
                    }
                }
                dst.setReadable(false, false);
                dst.setReadable(true, true);
                dst.setWritable(false, false);
                dst.setWritable(true, true);
                Log.i(TAG, "Generated local private 0600 OTA token");
                return token;
            } catch (Throwable t) {
                Log.e(TAG, "Failed generating local OTA token", t);
                return "";
            } finally {
                if (fos != null) {
                    try { fos.close(); } catch (Throwable ignored) {}
                }
            }
        }
    }

    public static boolean clearRuntimeToken(Context ctx) {
        if (ctx == null) return false;
        synchronized (RUNTIME_TOKEN_LOCK) {
            File f = new File(ctx.getApplicationContext().getFilesDir(), RUNTIME_TOKEN_FILENAME);
            return !f.exists() || f.delete();
        }
    }

    private static boolean isInstallInProgress() {
        File busy = new File(OTA_BUSY_PATH);
        long now = System.currentTimeMillis();
        if (busy.exists()) {
            long age = now - busy.lastModified();
            if (age >= 0L && age < INSTALL_LOCK_WINDOW_MS) {
                return true;
            }
            try { busy.delete(); } catch (Throwable ignored) {}
        }
        long memStart = LAST_INSTALL_START_MS.get();
        return memStart > 0L && (now - memStart) < 4_000L;
    }

    public static DiagInspector.ApiResponse handleStatus(Context ctx, boolean hasRoot) {
        try {
            JSONObject root = new JSONObject();
            root.put("ota_api_version", 2);
            root.put("headunit_diag_version", DiagContract.VERSION_NAME);
            root.put("has_root", hasRoot);
            String tokSource = getOtaTokenSource(ctx);
            root.put("ota_enabled", !"disabled".equals(tokSource));
            root.put("ota_token_source", tokSource);
            root.put("install_in_progress", isInstallInProgress());
            root.put("self_cert_sha256", getInstalledCertSha256(ctx, ctx.getPackageName()));

            JSONArray allowed = new JSONArray();
            allowed.put("io.github.zansatsu0.headunitdiag");
            allowed.put("io.github.zansatsu0.carplay");
            allowed.put("cn.autohack.coolui");
            root.put("allowed_packages", allowed);

            PackageManager pm = ctx.getPackageManager();
            JSONObject installed = new JSONObject();
            for (String pkg : new String[]{"io.github.zansatsu0.headunitdiag", "io.github.zansatsu0.carplay", "cn.autohack.coolui"}) {
                JSONObject info = new JSONObject();
                try {
                    PackageInfo pi = pm.getPackageInfo(pkg, 0);
                    info.put("installed", true);
                    info.put("versionCode", pi.versionCode);
                    info.put("versionName", pi.versionName != null ? pi.versionName : "");
                    info.put("lastUpdateTime", pi.lastUpdateTime);
                    info.put("lastUpdateIso", DiagStorage.formatIsoUtc(pi.lastUpdateTime));
                } catch (PackageManager.NameNotFoundException e) {
                    info.put("installed", false);
                    info.put("versionCode", 0);
                    info.put("versionName", "");
                }
                installed.put(pkg, info);
            }
            root.put("installed", installed);
            root.put("last_ota_log", readSmallFile(OTA_LOG_PATH, 4096));
            return new DiagInspector.ApiResponse("200 OK", "application/json; charset=utf-8", root.toString(2));
        } catch (Throwable t) {
            return errorJson("500 Internal Server Error", "status_error: " + t.getMessage());
        }
    }

    public static DiagInspector.ApiResponse handleInstall(
            Context ctx,
            Map<String, String> query,
            String tokenHeader,
            long contentLength,
            InputStream bodyStream,
            boolean hasRoot) {
        if (!hasRoot) {
            return errorJson("503 Service Unavailable", "root_unavailable");
        }
        String expectedToken = resolveOtaToken(ctx);
        if (expectedToken == null || expectedToken.length() < 16 || !constantTimeEquals(expectedToken, tokenHeader)) {
            Log.w(TAG, "OTA install rejected: invalid or unconfigured X-OTA-Token");
            return errorJson("403 Forbidden", "invalid_ota_token");
        }

        String pkg = query != null ? safeTrim(query.get("pkg")) : "";
        String expectedSha = query != null ? safeTrim(query.get("sha256")).toLowerCase(Locale.US) : "";
        if (!ALLOWED_PACKAGES.contains(pkg)) {
            return errorJson("400 Bad Request", "disallowed_package: " + pkg);
        }
        if (expectedSha.length() != 64 || !expectedSha.matches("[0-9a-f]{64}")) {
            return errorJson("400 Bad Request", "missing_or_invalid_sha256");
        }
        if (contentLength < MIN_APK_BYTES || contentLength > MAX_APK_BYTES) {
            return errorJson("413 Payload Too Large", "invalid_content_length: " + contentLength);
        }

        if (isInstallInProgress()) {
            return errorJson("409 Conflict", "install_already_in_progress");
        }

        File stageFile = null;
        try {
            File cacheDir = ctx.getCacheDir();
            if (!cacheDir.exists()) {
                cacheDir.mkdirs();
            }
            stageFile = new File(cacheDir, "ota_" + pkg + ".apk");

            MessageDigest md = MessageDigest.getInstance("SHA-256");
            FileOutputStream fos = new FileOutputStream(stageFile);
            long remaining = contentLength;
            byte[] buf = new byte[16384];
            try {
                while (remaining > 0L) {
                    int want = (int) Math.min(buf.length, remaining);
                    int n = bodyStream.read(buf, 0, want);
                    if (n == -1) {
                        return errorJson("400 Bad Request", "truncated_body: missing " + remaining + " bytes");
                    }
                    fos.write(buf, 0, n);
                    md.update(buf, 0, n);
                    remaining -= n;
                }
            } finally {
                try { fos.close(); } catch (Throwable ignored) {}
            }

            String actualSha = bytesToHexLower(md.digest());
            if (!expectedSha.equals(actualSha)) {
                deleteQuietly(stageFile);
                return errorJson("400 Bad Request",
                        "sha256_mismatch expected=" + expectedSha + " actual=" + actualSha);
            }

            // Inspect APK manifest + signing certificate before touching pm
            PackageManager pm = ctx.getPackageManager();
            @SuppressWarnings("deprecation")
            PackageInfo archiveInfo = pm.getPackageArchiveInfo(
                    stageFile.getAbsolutePath(), PackageManager.GET_SIGNATURES);
            if (archiveInfo == null || archiveInfo.packageName == null) {
                deleteQuietly(stageFile);
                return errorJson("400 Bad Request", "invalid_apk_archive");
            }
            if (!pkg.equals(archiveInfo.packageName)) {
                deleteQuietly(stageFile);
                return errorJson("400 Bad Request",
                        "package_mismatch expected=" + pkg + " apk=" + archiveInfo.packageName);
            }

            String selfCert = getInstalledCertSha256(ctx, ctx.getPackageName());
            String archiveCert = extractCertSha256(archiveInfo);
            if (selfCert.length() != 64 || !selfCert.equals(archiveCert)) {
                deleteQuietly(stageFile);
                Log.w(TAG, "OTA install rejected: signing cert mismatch for " + pkg);
                return errorJson("403 Forbidden", "signing_certificate_mismatch");
            }

            final String tmpPath = "/data/local/tmp/ota_" + pkg + ".apk";
            String stagePath = stageFile.getAbsolutePath();
            String copyCmd = "cp " + stagePath + " " + tmpPath
                    + " && chmod 644 " + tmpPath
                    + " && rm -f " + stagePath;
            ShellRunner.Result copyRes = ShellRunner.runWithTimeout(true, copyCmd, 4096, 15_000L);
            if (copyRes.exitCode != 0) {
                deleteQuietly(stageFile);
                return errorJson("500 Internal Server Error",
                        "stage_copy_failed rc=" + copyRes.exitCode + " " + copyRes.output);
            }

            LAST_INSTALL_START_MS.set(System.currentTimeMillis());
            writeBusyMarker(pkg);

            final String finalPkg = pkg;
            final int finalVc = archiveInfo.versionCode;
            final String safeVerName = archiveInfo.versionName != null
                    ? archiveInfo.versionName.replaceAll("[^A-Za-z0-9._-]", "")
                    : "";
            final boolean isSelfUpdate = pkg.equals(ctx.getPackageName());

            // Run pm install -r on a dedicated Java background thread AFTER HTTP 202 flushes,
            // avoiding Chainfire daemonsu 12s stdout-pipe hold timeouts on Tegra 3 dexopt.
            Thread installerThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(400L);
                    } catch (InterruptedException ignored) {}
                    String coreCmd = "mkdir -p " + DiagContract.PUBLIC_DIAG_DIR + "; "
                            + "pm install -r " + tmpPath + "; "
                            + "rc=$?; "
                            + "echo OTA_DONE pkg=" + finalPkg
                            + " vc=" + finalVc
                            + " vn=" + safeVerName
                            + " rc=$rc; "
                            + "rm -f " + tmpPath + " " + OTA_BUSY_PATH;
                    String rootCmd;
                    if (isSelfUpdate) {
                        rootCmd = "trap '' HUP; "
                                + "if [ -x /system/xbin/busybox ]; then "
                                + "/system/xbin/busybox setsid sh -c '" + coreCmd + " > " + OTA_LOG_PATH + " 2>&1' </dev/null >/dev/null 2>&1 & "
                                + "else (" + coreCmd + ") > " + OTA_LOG_PATH + " 2>&1 </dev/null & fi";
                    } else {
                        rootCmd = "(" + coreCmd + ") > " + OTA_LOG_PATH + " 2>&1";
                    }
                    ShellRunner.Result pmRes = ShellRunner.runWithTimeout(true, rootCmd, 8192, 95_000L);
                    if (!isSelfUpdate) {
                        LAST_INSTALL_START_MS.set(0L);
                        deleteQuietly(new File(OTA_BUSY_PATH));
                    }
                    Log.i(TAG, "OTA background install finished for " + finalPkg
                            + " (su_rc=" + pmRes.exitCode + ")");
                }
            }, "OtaPmInstaller-" + pkg);
            installerThread.start();

            Log.i(TAG, "OTA install accepted: " + pkg + " v" + safeVerName
                    + " (vc=" + archiveInfo.versionCode + ", bytes=" + contentLength + ")");

            JSONObject resp = new JSONObject();
            resp.put("status", "accepted");
            resp.put("packageName", pkg);
            resp.put("versionCode", archiveInfo.versionCode);
            resp.put("versionName", archiveInfo.versionName != null ? archiveInfo.versionName : "");
            resp.put("sha256", actualSha);
            resp.put("bytes", contentLength);
            return new DiagInspector.ApiResponse("202 Accepted", "application/json; charset=utf-8", resp.toString(2));
        } catch (Throwable t) {
            deleteQuietly(stageFile);
            return errorJson("500 Internal Server Error", "ota_exception: " + t.getMessage());
        }
    }

    @SuppressWarnings("deprecation")
    private static String getInstalledCertSha256(Context ctx, String pkg) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(pkg, PackageManager.GET_SIGNATURES);
            return extractCertSha256(pi);
        } catch (Throwable t) {
            return "";
        }
    }

    @SuppressWarnings("deprecation")
    private static String extractCertSha256(PackageInfo pi) {
        try {
            if (pi == null || pi.signatures == null || pi.signatures.length == 0) {
                return "";
            }
            Signature sig = pi.signatures[0];
            if (sig == null) return "";
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return bytesToHexLower(md.digest(sig.toByteArray()));
        } catch (Throwable t) {
            return "";
        }
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) return false;
        try {
            return MessageDigest.isEqual(expected.getBytes("UTF-8"), actual.getBytes("UTF-8"));
        } catch (Throwable t) {
            return false;
        }
    }

    private static String bytesToHexLower(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (int i = 0; i < bytes.length; i++) {
            sb.append(String.format(Locale.US, "%02x", bytes[i] & 0xFF));
        }
        return sb.toString();
    }

    private static String readSmallFile(String path, int maxBytes) {
        File f = new File(path);
        if (!f.exists() || !f.canRead()) return "";
        java.io.FileInputStream fis = null;
        try {
            fis = new java.io.FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(f.length(), maxBytes)];
            int n = fis.read(buf);
            return n > 0 ? new String(buf, 0, n, "UTF-8").trim() : "";
        } catch (Throwable t) {
            return "";
        } finally {
            if (fis != null) {
                try { fis.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private static void writeBusyMarker(String pkg) {
        FileOutputStream fos = null;
        try {
            File dir = new File(DiagContract.PUBLIC_DIAG_DIR);
            if (!dir.exists()) {
                dir.mkdirs();
            }
            fos = new FileOutputStream(new File(OTA_BUSY_PATH));
            fos.write((pkg + "\n").getBytes("UTF-8"));
        } catch (Throwable ignored) {
        } finally {
            if (fos != null) {
                try { fos.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private static void deleteQuietly(File f) {
        if (f != null && f.exists()) {
            try { f.delete(); } catch (Throwable ignored) {}
        }
    }

    private static String safeTrim(String s) {
        return s != null ? s.trim() : "";
    }

    private static DiagInspector.ApiResponse errorJson(String status, String error) {
        try {
            JSONObject o = new JSONObject();
            o.put("status", "error");
            o.put("error", error != null ? error : "unknown");
            return new DiagInspector.ApiResponse(status, "application/json; charset=utf-8", o.toString(2));
        } catch (Throwable t) {
            return new DiagInspector.ApiResponse(status, "text/plain; charset=utf-8", "ERROR: " + error);
        }
    }
}
