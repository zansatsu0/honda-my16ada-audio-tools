package io.github.zansatsu0.headunitdiag;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Pure-Java Android 4.2.2 (API 17+) system forensics, log/text query engine, and HTTP /api/*
 * backend for {@link DiagHttpServer}. Replaces missing Android 4.2.2 toolbox applets (grep,
 * head, tail, tr, awk, sed, gunzip, logcat -t, dumpsys bluetooth_manager) with native Java.
 */
public final class DiagInspector {

    public static final class ApiResponse {
        public final String status;
        public final String contentType;
        public final String body;

        public ApiResponse(String status, String contentType, String body) {
            this.status = status;
            this.contentType = contentType;
            this.body = body != null ? body : "";
        }
    }

    private static final Pattern PAT_LS_LINE = Pattern.compile(
            "^([\\-dlcbps][rwxstST\\-]{9})\\s+.*?\\s+(\\d+)\\s+(\\d{4}-\\d{2}-\\d{2})\\s+(\\d{2}:\\d{2}(?::\\d{2})?)\\s+(.+)$");
    private static final Pattern PAT_DROPBOX_NAME = Pattern.compile(
            "^([A-Za-z0-9_.-]+)@(\\d+)\\.txt(\\.gz)?$");
    private static final Pattern PAT_SAFE_DROPBOX_FILE = Pattern.compile("^[A-Za-z0-9_.@-]+$");
    private static final Pattern PAT_SAFE_TOMBSTONE = Pattern.compile("^tombstone_[0-9]+$");
    private static final Pattern PAT_RESET_SIG = Pattern.compile(
            "VCM_NMI|Low Voltage|lowbat|voltage state|Kernel panic|Oops|Watchdog|watchdog|Restarting|Out of memory|Killed process|emerg|alert|BUG:",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_LAST_KMSG_PREVIEW_SIG = Pattern.compile(
            "VCM_NMI|Low Voltage|Restarting|panic|watchdog", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_DMESG_ALERT = Pattern.compile(
            "VCM_NMI|Low Voltage|lowbat|voltage state|nvavp|wl18xx|pcm|underrun|xrun|Watchdog|panic|Oops|error|warn",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_WPA_PASSPHRASE = Pattern.compile(
            "(?im)^(\\s*wpa_passphrase\\s*=).*$");
    private static final Pattern PAT_TOMBSTONE_PID = Pattern.compile(
            "pid:\\s*(\\d+),\\s*tid:\\s*(\\d+)(?:,\\s*name:\\s*([^>\\r\\n]+?))?\\s*>>>\\s*([^<\\r\\n]+?)\\s*<<<");

    private static final Set<String> ALLOWED_DUMPSYS = new HashSet<String>(Arrays.asList(
            "audio",
            "media.audio_flinger",
            "bluetooth",
            "bluetooth_a2dp",
            "bluetooth_headset",
            "bt_all",
            "wifi",
            "connectivity",
            "network_management",
            "activity",
            "meminfo",
            "cpuinfo",
            "window",
            "power",
            "package",
            "alarm"
    ));

    private static final Set<String> ALLOWED_PROC = new HashSet<String>(Arrays.asList(
            "uptime",
            "loadavg",
            "meminfo",
            "mounts",
            "version",
            "cmdline",
            "interrupts",
            "wakelocks",
            "kmsg_stat",
            "net/tcp",
            "net/tcp6",
            "net/udp",
            "net/arp",
            "net/dev",
            "net/route",
            "net/wireless"
    ));

    private static final Set<String> ALLOWED_WAA_FILES = new HashSet<String>(Arrays.asList(
            "list",
            "waa_hostapd.log",
            "waa_dnsmasq.log",
            "waa_dhcp.leases",
            "waa_hostapd.conf",
            "waa_hostapd_5g.conf",
            "waa_hostapd_5g_20mhz.conf",
            "waa_hostapd_5g_plain.conf"
    ));

    private static final String[] FORENSIC_PACKAGES = new String[]{
            "cn.autohack.coolui",
            "io.github.zansatsu0.headunitdiag",
            "io.github.zansatsu0.carplay",
            "com.mitsubishielectric.ada.app.androidauto",
            "com.mitsubishielectric.ada.framework.avapservice",
            "com.mitsubishielectric.ada.appservice.avapservice",
            "com.mitsubishielectric.ada.appservice.bluetooth",
            "de.robv.android.xposed.installer",
            "com.vipercn.viper4android_v2",
            "com.audlabs.viperfx"
    };

    private static final String XPOSED_ERROR_LOG =
            "/data/data/de.robv.android.xposed.installer/log/error.log";

    // Deduplication state for incremental session_logcat.log persistence
    private static final Object SESSION_LOGCAT_LOCK = new Object();
    private static String lastSessionLogcatTs = "";
    private static final Set<String> lastSessionLogcatAtTs = new LinkedHashSet<String>();

    private DiagInspector() {}

    // =========================================================================
    // URL QUERY PARSER & PURE-JAVA TEXT QUERY ENGINE
    // =========================================================================

    public static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (rawQuery == null || rawQuery.length() == 0) {
            return out;
        }
        String[] pairs = rawQuery.split("&");
        for (int i = 0; i < pairs.length; i++) {
            String pair = pairs[i];
            if (pair == null || pair.length() == 0) continue;
            int eq = pair.indexOf('=');
            String k;
            String v;
            if (eq >= 0) {
                k = decodeUrl(pair.substring(0, eq));
                v = decodeUrl(pair.substring(eq + 1));
            } else {
                k = decodeUrl(pair);
                v = "";
            }
            if (k.length() > 0) {
                out.put(k, v);
            }
        }
        return out;
    }

    private static String decodeUrl(String s) {
        if (s == null) return "";
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Throwable ignored) {
            return s;
        }
    }

    public static String applyTextQuery(String raw, Map<String, String> q) {
        return applyTextQuery(raw, q, 0, 0, false, 0, false);
    }

    public static String applyTextQuery(String raw, Map<String, String> q,
                                        int defaultHead, int defaultTail,
                                        boolean defaultIcase, int defaultContext,
                                        boolean defaultLinenos) {
        if (raw == null || raw.length() == 0) return "";
        Map<String, String> params = q != null ? q : Collections.<String, String>emptyMap();

        String grepStr = params.get("grep");
        String excludeStr = params.get("exclude");
        boolean icase = parseBool(params, "icase", defaultIcase);
        int context = Math.max(0, Math.min(50, parseInt(params, "context", defaultContext)));
        boolean hasLinenosParam = params.containsKey("linenos");
        boolean linenos = hasLinenosParam
                ? parseBool(params, "linenos", defaultLinenos)
                : (defaultLinenos || (context > 0 && grepStr != null && grepStr.length() > 0));
        int head = Math.max(0, parseInt(params, "head", defaultHead));
        int tail = Math.max(0, parseInt(params, "tail", defaultTail));

        Pattern grepPat = compilePatternSafe(grepStr, icase);
        Pattern excludePat = compilePatternSafe(excludeStr, icase);

        String[] rawLines = raw.split("\r?\n");
        // Filter out excluded lines while preserving original 1-based line numbers
        List<String> keptLines = new ArrayList<String>(rawLines.length);
        List<Integer> keptLineNos = new ArrayList<Integer>(rawLines.length);
        for (int i = 0; i < rawLines.length; i++) {
            String ln = rawLines[i];
            if (excludePat != null && excludePat.matcher(ln).find()) {
                continue;
            }
            keptLines.add(ln);
            keptLineNos.add(i + 1);
        }

        List<String> output = new ArrayList<String>();
        int total = keptLines.size();
        if (grepPat != null) {
            boolean[] include = new boolean[total];
            for (int i = 0; i < total; i++) {
                if (grepPat.matcher(keptLines.get(i)).find()) {
                    int lo = Math.max(0, i - context);
                    int hi = Math.min(total - 1, i + context);
                    for (int j = lo; j <= hi; j++) {
                        include[j] = true;
                    }
                }
            }
            int prevIncluded = -1;
            for (int i = 0; i < total; i++) {
                if (!include[i]) continue;
                if (context > 0 && prevIncluded >= 0 && i > prevIncluded + 1) {
                    output.add("---");
                }
                String ln = keptLines.get(i);
                if (linenos) {
                    output.add(keptLineNos.get(i) + ": " + ln);
                } else {
                    output.add(ln);
                }
                prevIncluded = i;
            }
        } else {
            for (int i = 0; i < total; i++) {
                String ln = keptLines.get(i);
                if (linenos) {
                    output.add(keptLineNos.get(i) + ": " + ln);
                } else {
                    output.add(ln);
                }
            }
        }

        if (head > 0 && output.size() > head) {
            output = new ArrayList<String>(output.subList(0, head));
        }
        if (tail > 0 && output.size() > tail) {
            output = new ArrayList<String>(output.subList(output.size() - tail, output.size()));
        }

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < output.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(output.get(i));
        }
        return sb.toString();
    }

    // =========================================================================
    // INCREMENTAL ROLLING SESSION LOGCAT (EXCLUDING TELEMAAPP SPAM)
    // =========================================================================

    public static int captureSessionLogcatIncremental(DiagStorage storage, boolean hasRoot) {
        if (storage == null) return 0;
        ShellRunner.Result r = ShellRunner.runTail(hasRoot, "logcat -d -v time 2>/dev/null", 256 * 1024);
        if (r.output == null || r.output.length() == 0) {
            return 0;
        }
        String[] lines = r.output.split("\r?\n");
        StringBuilder batch = new StringBuilder();
        int added = 0;

        synchronized (SESSION_LOGCAT_LOCK) {
            for (int i = 0; i < lines.length; i++) {
                String ln = lines[i];
                if (ln == null || ln.length() == 0) continue;
                if (ln.startsWith("--------- beginning of ")) continue;
                if (ln.contains("TelemaApp")) continue;

                String ts = extractLogcatTimestamp(ln);
                if (ts != null) {
                    if (lastSessionLogcatTs.length() > 0) {
                        int cmp = compareLogcatTimestamps(ts, lastSessionLogcatTs);
                        if (cmp < 0) {
                            continue;
                        }
                        if (cmp == 0) {
                            if (lastSessionLogcatAtTs.contains(ln)) {
                                continue;
                            }
                            lastSessionLogcatAtTs.add(ln);
                        } else {
                            lastSessionLogcatTs = ts;
                            lastSessionLogcatAtTs.clear();
                            lastSessionLogcatAtTs.add(ln);
                        }
                    } else {
                        lastSessionLogcatTs = ts;
                        lastSessionLogcatAtTs.clear();
                        lastSessionLogcatAtTs.add(ln);
                    }
                } else {
                    if (lastSessionLogcatAtTs.contains(ln)) {
                        continue;
                    }
                    if (lastSessionLogcatAtTs.size() > 512) {
                        lastSessionLogcatAtTs.clear();
                    }
                    lastSessionLogcatAtTs.add(ln);
                }

                batch.append(ln).append('\n');
                added++;
            }
        }

        if (added > 0) {
            storage.appendRollingArtifact(
                    DiagContract.FILE_SESSION_LOGCAT,
                    batch.toString(),
                    DiagContract.SESSION_LOGCAT_MAX_BYTES,
                    DiagContract.SESSION_LOGCAT_KEEP_BYTES,
                    hasRoot);
        }
        return added;
    }

    private static String extractLogcatTimestamp(String line) {
        // Format from `logcat -v time`: "MM-dd HH:mm:ss.SSS ..."
        if (line.length() < 18) return null;
        if (line.charAt(2) == '-' && line.charAt(5) == ' '
                && line.charAt(8) == ':' && line.charAt(11) == ':' && line.charAt(14) == '.') {
            return line.substring(0, 18);
        }
        return null;
    }

    private static int compareLogcatTimestamps(String a, String b) {
        // Handle Dec 31 -> Jan 01 rollover cleanly
        if (b.startsWith("12-") && a.startsWith("01-")) return 1;
        if (a.startsWith("12-") && b.startsWith("01-")) return -1;
        return a.compareTo(b);
    }

    // =========================================================================
    // /api/* HTTP ENDPOINT HANDLERS
    // =========================================================================

    public static ApiResponse handleHelp() {
        try {
            JSONObject root = new JSONObject();
            root.put("service", "HeadUnit Wireless Diag Pure-Java HTTP Inspector");
            root.put("version", DiagContract.VERSION_NAME);
            root.put("port", DiagHttpServer.PORT);

            JSONArray eps = new JSONArray();
            eps.put(makeEndpointDoc("/api/help", "This JSON endpoint reference",
                    "/api/help"));
            eps.put(makeEndpointDoc("/api/forensics",
                    "Single-call JSON crash/reboot analyzer (uptime, loadavg, meminfo, boot_id, packages, last_kmsg, dmesg_alerts, dropbox_recent + gunzipped previews, tombstones, xposed_log_tail)",
                    "/api/forensics"));
            eps.put(makeEndpointDoc("/api/logcat",
                    "Pure-Java bounded tail logcat (no -t flag). Params: buffer=main|system|events|radio|all, bytes=262144, tail=300, head=0, grep, exclude, icase=1, context=0, linenos=0",
                    "/api/logcat?tail=200&exclude=TelemaApp&grep=AA-Stereo|WAA-"));
            eps.put(makeEndpointDoc("/api/session-logcat",
                    "Rolling non-TelemaApp session_logcat.log. Params: refresh=0|1, tail=300, head=0, grep, exclude, icase=1, context=0, linenos=0",
                    "/api/session-logcat?refresh=1&tail=250"));
            eps.put(makeEndpointDoc("/api/kmsg",
                    "Full /proc/last_kmsg (up to 512 KB) or live dmesg (up to 256 KB). Params: source=last_kmsg|dmesg, tail=200, head=0, grep, exclude, icase=1, context=3, linenos=1",
                    "/api/kmsg?source=last_kmsg&grep=VCM_NMI|Low Voltage|panic|Restarting&context=3&linenos=1"));
            eps.put(makeEndpointDoc("/api/dropbox",
                    "Newest-first JSON listing of /data/system/dropbox. Params: limit=60, tag=<filter>",
                    "/api/dropbox?limit=40&tag=SYSTEM_"));
            eps.put(makeEndpointDoc("/api/dropbox/read",
                    "Reads & auto-gunzips a dropbox file. Params: name=<file>, tail=0, head=0, grep, exclude, icase=1, context=3, linenos=1",
                    "/api/dropbox/read?name=SYSTEM_BOOT@0.txt.gz&head=80&linenos=1"));
            eps.put(makeEndpointDoc("/api/tombstones",
                    "JSON summary of /data/tombstones/tombstone_* sorted newest-first with parsed header + backtrace",
                    "/api/tombstones"));
            eps.put(makeEndpointDoc("/api/tombstones/read",
                    "Reads a specific tombstone file. Params: name=tombstone_00, head=120, tail=0, grep, icase=1, context=2, linenos=1",
                    "/api/tombstones/read?name=tombstone_00&head=120&linenos=1"));
            eps.put(makeEndpointDoc("/api/dumpsys",
                    "Whitelisted dumpsys (audio, media.audio_flinger, bluetooth, bluetooth_a2dp, bluetooth_headset, bt_all, wifi, connectivity, network_management, activity, meminfo, cpuinfo, window, power, package, alarm). Params: service, max_bytes=262144, head=0, tail=0, grep, exclude, icase=1, context=2, linenos=0",
                    "/api/dumpsys?service=media.audio_flinger&grep=Track|Output|Standby&context=2"));
            eps.put(makeEndpointDoc("/api/proc",
                    "Whitelisted /proc/<name> reader (uptime, loadavg, meminfo, mounts, version, cmdline, interrupts, wakelocks, kmsg_stat, net/tcp, net/tcp6, net/udp, net/arp, net/dev, net/route, net/wireless). Params: name, grep, icase=1, context=0, head=0, tail=0",
                    "/api/proc?name=meminfo"));
            eps.put(makeEndpointDoc("/api/ps",
                    "Pure-Java /proc/[0-9]* scanner + optional thread/wchan dump. Params: grep, icase=1, threads_of=<pid_or_substr>",
                    "/api/ps?grep=androidauto|coolui|hostapd&threads_of=androidauto"));
            eps.put(makeEndpointDoc("/api/props",
                    "Filtered getprop output. Params: grep, exclude, icase=1",
                    "/api/props?grep=audio|bt|wifi|adb"));
            eps.put(makeEndpointDoc("/api/packages",
                    "Pure-Java PackageManager JSON report. Params: grep, all=0|1",
                    "/api/packages?all=0"));
            eps.put(makeEndpointDoc("/api/xposed-log",
                    "Xposed Installer error.log reader. Params: tail=200, head=0, grep, icase=1, context=2",
                    "/api/xposed-log?tail=120"));
            eps.put(makeEndpointDoc("/api/waa-files",
                    "Whitelisted WAA files in /data/data/cn.autohack.coolui/files (wpa_passphrase redacted). Params: name=list|waa_hostapd.log|waa_dnsmasq.log|waa_dhcp.leases|waa_hostapd.conf, tail=200, grep, icase=1",
                    "/api/waa-files?name=waa_hostapd.log&tail=100"));
            eps.put(makeEndpointDoc("/api/timeline",
                    "Query rolling timeline.jsonl (up to 2 MB). Params: tail=150, head=0, grep, exclude, icase=1, cycle=0",
                    "/api/timeline?tail=150&cycle=0"));
            eps.put(makeEndpointDoc("/api/steering-key",
                    "Pure-Java steering-wheel switch injection (bypasses stripped CLI). Params: dir=next|prev (0=Next, 1=Prev)",
                    "/api/steering-key?dir=next"));
            eps.put(makeEndpointDoc("/api/media-key",
                    "Pure-Java Android Auto GAL media key injection. Params: key=next|prev|play_pause|play|pause or code=85|87|88|126|127",
                    "/api/media-key?key=play_pause"));
            eps.put(makeEndpointDoc("/api/ota/status",
                    "OTA receiver status, installed versionCodes, signing cert SHA-256, and last_ota.log",
                    "/api/ota/status"));
            eps.put(makeEndpointDoc("POST /api/ota/install",
                    "Authenticated + signing-cert-verified APK OTA installer. Headers: X-OTA-Token. Params: pkg, sha256",
                    "/api/ota/install?pkg=cn.autohack.coolui&sha256=<64-hex>"));
            root.put("endpoints", eps);
            return new ApiResponse("200 OK", "application/json; charset=utf-8", root.toString(2));
        } catch (Throwable t) {
            return errorJson("500 Internal Server Error", t.getMessage());
        }
    }

    public static ApiResponse handleSteeringKey(Context ctx, Map<String, String> q) {
        if (ctx == null) {
            return errorJson("500 Internal Server Error", "Context unavailable");
        }
        try {
            String dir = getParam(q, "dir", "next").trim().toLowerCase(Locale.US);
            int swType;
            if ("next".equals(dir) || "0".equals(dir) || "forward".equals(dir)) {
                swType = 0;
            } else if ("prev".equals(dir) || "previous".equals(dir) || "1".equals(dir) || "back".equals(dir)) {
                swType = 1;
            } else {
                return errorJson("400 Bad Request", "Invalid dir '" + dir + "'; expected next|prev|0|1");
            }
            Intent intent = new Intent(DiagContract.ACTION_WAA_STEERING_SW);
            intent.setPackage(DiagContract.TARGET_AA_PACKAGE);
            intent.putExtra(DiagContract.EXTRA_WAA_SW_TYPE, swType);
            ctx.sendBroadcast(intent);

            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("action", DiagContract.ACTION_WAA_STEERING_SW);
            out.put("dir", swType == 0 ? "next" : "prev");
            out.put("sw_type", swType);
            return new ApiResponse("200 OK", "application/json; charset=utf-8", out.toString(2));
        } catch (Throwable t) {
            return errorJson("500 Internal Server Error", t.getMessage());
        }
    }

    public static ApiResponse handleMediaKey(Context ctx, Map<String, String> q) {
        if (ctx == null) {
            return errorJson("500 Internal Server Error", "Context unavailable");
        }
        try {
            int codeParam = parseInt(q, "code", -1);
            String key = getParam(q, "key", "").trim().toLowerCase(Locale.US);
            int resolvedCode = -1;
            if (codeParam == 85 || codeParam == 87 || codeParam == 88 || codeParam == 126 || codeParam == 127) {
                resolvedCode = codeParam;
            } else if ("next".equals(key) || "87".equals(key)) {
                resolvedCode = 87;
            } else if ("prev".equals(key) || "previous".equals(key) || "88".equals(key)) {
                resolvedCode = 88;
            } else if ("play_pause".equals(key) || "toggle".equals(key) || "85".equals(key)) {
                resolvedCode = 85;
            } else if ("play".equals(key) || "126".equals(key)) {
                resolvedCode = 126;
            } else if ("pause".equals(key) || "127".equals(key)) {
                resolvedCode = 127;
            }
            if (resolvedCode < 0) {
                return errorJson("400 Bad Request",
                        "Invalid media key; pass key=next|prev|play_pause|play|pause or code=85|87|88|126|127");
            }
            Intent intent = new Intent(DiagContract.ACTION_WAA_MEDIA_KEY);
            intent.setPackage(DiagContract.TARGET_AA_PACKAGE);
            intent.putExtra(DiagContract.EXTRA_WAA_KEYCODE, resolvedCode);
            ctx.sendBroadcast(intent);

            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("action", DiagContract.ACTION_WAA_MEDIA_KEY);
            out.put("keycode", resolvedCode);
            return new ApiResponse("200 OK", "application/json; charset=utf-8", out.toString(2));
        } catch (Throwable t) {
            return errorJson("500 Internal Server Error", t.getMessage());
        }
    }

    public static ApiResponse handleForensics(Context ctx, boolean hasRoot) {
        try {
            long nowEp = System.currentTimeMillis();
            JSONObject root = new JSONObject();
            root.put("schema_version", DiagContract.VERSION_NAME);
            root.put("now_iso", DiagStorage.formatIsoUtc(nowEp));
            root.put("elapsed_realtime_ms", SystemClock.elapsedRealtime());
            root.put("has_root", hasRoot);
            root.put("model", Build.MANUFACTURER + " " + Build.MODEL);
            root.put("android_release", Build.VERSION.RELEASE);
            root.put("sdk_int", Build.VERSION.SDK_INT);

            // Uptime, loadavg, meminfo, boot_id
            String uptimeRaw = readProcText("uptime", hasRoot).trim();
            JSONObject upObj = new JSONObject();
            upObj.put("raw", uptimeRaw);
            String[] upToks = uptimeRaw.split("\\s+");
            if (upToks.length >= 2) {
                upObj.put("uptime_sec", parseDoubleSafe(upToks[0], -1.0));
                upObj.put("idle_sec", parseDoubleSafe(upToks[1], -1.0));
            }
            root.put("uptime", upObj);
            root.put("loadavg", readProcText("loadavg", hasRoot).trim());
            root.put("meminfo", parseMeminfoMetrics(readProcText("meminfo", hasRoot)));
            root.put("boot_id", readFileTextWithRoot("/proc/sys/kernel/random/boot_id", hasRoot, 256).trim());

            // Key forensic packages
            JSONArray pkgs = new JSONArray();
            PackageManager pm = ctx != null ? ctx.getPackageManager() : null;
            for (int i = 0; i < FORENSIC_PACKAGES.length; i++) {
                String pName = FORENSIC_PACKAGES[i];
                JSONObject po = new JSONObject();
                po.put("packageName", pName);
                if (pm != null) {
                    try {
                        PackageInfo pi = pm.getPackageInfo(pName, 0);
                        po.put("installed", true);
                        po.put("versionName", pi.versionName != null ? pi.versionName : "");
                        po.put("versionCode", pi.versionCode);
                        po.put("lastUpdateTime", pi.lastUpdateTime);
                        po.put("lastUpdateIso", DiagStorage.formatIsoUtc(pi.lastUpdateTime));
                        if (pi.applicationInfo != null) {
                            po.put("uid", pi.applicationInfo.uid);
                            po.put("sourceDir", pi.applicationInfo.sourceDir != null ? pi.applicationInfo.sourceDir : "");
                        }
                    } catch (Throwable notFound) {
                        po.put("installed", false);
                    }
                } else {
                    po.put("installed", false);
                }
                pkgs.put(po);
            }
            root.put("packages", pkgs);

            // /proc/last_kmsg
            byte[] lkBytes = readFileBytesWithRoot("/proc/last_kmsg", hasRoot, 524288);
            JSONObject lkObj = new JSONObject();
            boolean lkPresent = lkBytes.length > 0;
            lkObj.put("present", lkPresent);
            lkObj.put("size_bytes", lkBytes.length);
            if (lkPresent) {
                String lkText = new String(lkBytes, "UTF-8");
                lkObj.put("reset_signatures", toJsonLines(DiagCollector.filterLines(lkText, PAT_RESET_SIG, 80, true)));
                lkObj.put("tail_lines", toJsonLines(DiagCollector.filterLines(lkText, null, 80, true)));
            } else {
                lkObj.put("reset_signatures", new JSONArray());
                lkObj.put("tail_lines", new JSONArray());
            }
            root.put("last_kmsg", lkObj);

            // Live dmesg alerts
            ShellRunner.Result dmRes = ShellRunner.runTail(hasRoot, "dmesg 2>/dev/null", 262144);
            root.put("dmesg_alerts", toJsonLines(DiagCollector.filterLines(dmRes.output, PAT_DMESG_ALERT, 80, true)));

            // Dropbox recent (newest 30 + decoded previews)
            List<DropboxEntry> allDropbox = listDropboxEntries(hasRoot);
            JSONObject dbSection = new JSONObject();
            dbSection.put("total_found", allDropbox.size());
            JSONArray dbRecentArr = new JSONArray();
            int recentLimit = Math.min(30, allDropbox.size());
            for (int i = 0; i < recentLimit; i++) {
                dbRecentArr.put(allDropbox.get(i).toJson());
            }
            dbSection.put("entries", dbRecentArr);

            JSONObject previews = new JSONObject();
            JSONArray lastKmsgPreviews = new JSONArray();
            JSONArray crashPreviews = new JSONArray();
            int lkCount = 0;
            int crashCount = 0;
            for (int i = 0; i < allDropbox.size() && (lkCount < 2 || crashCount < 5); i++) {
                DropboxEntry e = allDropbox.get(i);
                String tagUp = e.tag.toUpperCase(Locale.US);
                if (lkCount < 2 && tagUp.startsWith("SYSTEM_LAST_KMSG")) {
                    String decoded = readAndDecodeDropboxFile(e.name, hasRoot, 524288);
                    JSONObject pObj = e.toJson();
                    pObj.put("signatures", toJsonLines(DiagCollector.filterLines(decoded, PAT_LAST_KMSG_PREVIEW_SIG, 40, true)));
                    pObj.put("tail_lines", toJsonLines(DiagCollector.filterLines(decoded, null, 45, true)));
                    lastKmsgPreviews.put(pObj);
                    lkCount++;
                } else if (crashCount < 5 && isForensicCrashOrBootTag(tagUp)) {
                    String decoded = readAndDecodeDropboxFile(e.name, hasRoot, 524288);
                    JSONObject pObj = e.toJson();
                    pObj.put("head_lines", toJsonLines(DiagCollector.filterLines(decoded, null, 35, false)));
                    crashPreviews.put(pObj);
                    crashCount++;
                }
            }
            previews.put("system_last_kmsg", lastKmsgPreviews);
            previews.put("crash_anr_boot", crashPreviews);
            dbSection.put("decoded_previews", previews);
            root.put("dropbox_recent", dbSection);

            // Tombstones
            root.put("tombstones", buildTombstonesJsonArray(hasRoot));

            // Xposed log tail (last 60 lines)
            String xpText = readFileTextWithRoot(XPOSED_ERROR_LOG, hasRoot, 262144);
            root.put("xposed_log_tail", toJsonLines(DiagCollector.filterLines(xpText, null, 60, true)));

            return new ApiResponse("200 OK", "application/json; charset=utf-8", root.toString(2));
        } catch (Throwable t) {
            return errorJson("500 Internal Server Error", t.getMessage());
        }
    }

    public static ApiResponse handleLogcat(Map<String, String> q, boolean hasRoot) {
        String buf = getParam(q, "buffer", "main").toLowerCase(Locale.US);
        String cmd;
        if ("main".equals(buf)) {
            cmd = "logcat -d -v time -b main 2>/dev/null";
        } else if ("system".equals(buf)) {
            cmd = "logcat -d -v time -b system 2>/dev/null";
        } else if ("events".equals(buf)) {
            cmd = "logcat -d -v time -b events 2>/dev/null";
        } else if ("radio".equals(buf)) {
            cmd = "logcat -d -v time -b radio 2>/dev/null";
        } else if ("all".equals(buf)) {
            cmd = "logcat -d -v time -b main -b system -b events -b radio 2>/dev/null";
        } else {
            return new ApiResponse("400 Bad Request", "text/plain; charset=utf-8",
                    "Invalid buffer: " + buf + " (allowed: main, system, events, radio, all)");
        }
        int bytes = clampInt(parseInt(q, "bytes", 262144), 4096, 1048576);
        ShellRunner.Result r = ShellRunner.runTail(hasRoot, cmd, bytes);
        int defaultTail = hasExplicitBound(q) ? 0 : 300;
        String out = applyTextQuery(r.output, q, 0, defaultTail, true, 0, false);
        return new ApiResponse("200 OK", "text/plain; charset=utf-8", out);
    }

    public static ApiResponse handleSessionLogcat(DiagStorage storage, Map<String, String> q, boolean hasRoot) {
        if (parseBool(q, "refresh", false)) {
            captureSessionLogcatIncremental(storage, hasRoot);
        }
        String raw = storage.readTextArtifact(DiagContract.FILE_SESSION_LOGCAT,
                (int) DiagContract.SESSION_LOGCAT_MAX_BYTES);
        int defaultTail = hasExplicitBound(q) ? 0 : 300;
        String out = applyTextQuery(raw, q, 0, defaultTail, true, 0, false);
        return new ApiResponse("200 OK", "text/plain; charset=utf-8", out);
    }

    public static ApiResponse handleKmsg(Map<String, String> q, boolean hasRoot) {
        String src = getParam(q, "source", "last_kmsg").toLowerCase(Locale.US);
        String raw;
        if ("last_kmsg".equals(src)) {
            byte[] data = readFileBytesWithRoot("/proc/last_kmsg", hasRoot, 524288);
            try {
                raw = new String(data, "UTF-8");
            } catch (Throwable t) {
                raw = "";
            }
        } else if ("dmesg".equals(src)) {
            ShellRunner.Result r = ShellRunner.runTail(hasRoot, "dmesg 2>/dev/null", 262144);
            raw = r.output;
        } else {
            return new ApiResponse("400 Bad Request", "text/plain; charset=utf-8",
                    "Invalid source: " + src + " (allowed: last_kmsg, dmesg)");
        }
        int defaultTail = hasExplicitBound(q) ? 0 : 200;
        int defaultContext = (q.containsKey("grep") && !q.containsKey("context")) ? 3 : 0;
        String out = applyTextQuery(raw, q, 0, defaultTail, true, defaultContext, true);
        return new ApiResponse("200 OK", "text/plain; charset=utf-8", out);
    }

    public static ApiResponse handleDropboxList(Map<String, String> q, boolean hasRoot) {
        try {
            int limit = clampInt(parseInt(q, "limit", 60), 1, 500);
            String tagFilter = getParam(q, "tag", "");
            Pattern tagPat = compilePatternSafe(tagFilter, true);

            List<DropboxEntry> all = listDropboxEntries(hasRoot);
            JSONArray arr = new JSONArray();
            for (int i = 0; i < all.size() && arr.length() < limit; i++) {
                DropboxEntry e = all.get(i);
                if (tagPat != null && !tagPat.matcher(e.tag).find() && !tagPat.matcher(e.name).find()) {
                    continue;
                }
                arr.put(e.toJson());
            }
            JSONObject root = new JSONObject();
            root.put("total_found", all.size());
            root.put("count", arr.length());
            root.put("entries", arr);
            return new ApiResponse("200 OK", "application/json; charset=utf-8", root.toString(2));
        } catch (Throwable t) {
            return errorJson("500 Internal Server Error", t.getMessage());
        }
    }

    public static ApiResponse handleDropboxRead(Map<String, String> q, boolean hasRoot) {
        String name = getParam(q, "name", "");
        if (!isSafeDropboxFilename(name)) {
            return new ApiResponse("400 Bad Request", "text/plain; charset=utf-8",
                    "Invalid dropbox filename (must match [A-Za-z0-9_.@-]+ with no '/' or '..')");
        }
        String decoded = readAndDecodeDropboxFile(name, hasRoot, 524288);
        int defaultContext = (q.containsKey("grep") && !q.containsKey("context")) ? 3 : 0;
        String out = applyTextQuery(decoded, q, 0, 0, true, defaultContext, true);
        return new ApiResponse("200 OK", "text/plain; charset=utf-8", out);
    }

    public static ApiResponse handleTombstonesList(boolean hasRoot) {
        try {
            JSONArray arr = buildTombstonesJsonArray(hasRoot);
            JSONObject root = new JSONObject();
            root.put("count", arr.length());
            root.put("tombstones", arr);
            return new ApiResponse("200 OK", "application/json; charset=utf-8", root.toString(2));
        } catch (Throwable t) {
            return errorJson("500 Internal Server Error", t.getMessage());
        }
    }

    public static ApiResponse handleTombstonesRead(Map<String, String> q, boolean hasRoot) {
        String name = getParam(q, "name", "");
        if (!PAT_SAFE_TOMBSTONE.matcher(name).matches()) {
            return new ApiResponse("400 Bad Request", "text/plain; charset=utf-8",
                    "Invalid tombstone name (must match tombstone_[0-9]+)");
        }
        byte[] data = readFileBytesWithRoot("/data/tombstones/" + name, hasRoot, 524288);
        String raw;
        try {
            raw = new String(data, "UTF-8");
        } catch (Throwable t) {
            raw = "";
        }
        int defaultHead = hasExplicitBound(q) ? 0 : 120;
        int defaultContext = (q.containsKey("grep") && !q.containsKey("context")) ? 2 : 0;
        String out = applyTextQuery(raw, q, defaultHead, 0, true, defaultContext, true);
        return new ApiResponse("200 OK", "text/plain; charset=utf-8", out);
    }

    public static ApiResponse handleDumpsys(Map<String, String> q, boolean hasRoot) {
        String svc = getParam(q, "service", "");
        if (!ALLOWED_DUMPSYS.contains(svc)) {
            return new ApiResponse("400 Bad Request", "text/plain; charset=utf-8",
                    "Invalid or disallowed dumpsys service: " + svc);
        }
        int maxBytes = clampInt(parseInt(q, "max_bytes", 262144), 4096, 1048576);
        String cmd;
        if ("bt_all".equals(svc)) {
            cmd = "echo '=== bluetooth ==='; dumpsys bluetooth 2>/dev/null; "
                    + "echo '=== bluetooth_a2dp ==='; dumpsys bluetooth_a2dp 2>/dev/null; "
                    + "echo '=== bluetooth_headset ==='; dumpsys bluetooth_headset 2>/dev/null";
        } else {
            cmd = "dumpsys " + svc + " 2>/dev/null";
        }
        ShellRunner.Result r = ShellRunner.run(hasRoot, cmd, maxBytes);
        int defaultContext = (q.containsKey("grep") && !q.containsKey("context")) ? 2 : 0;
        String out = applyTextQuery(r.output, q, 0, 0, true, defaultContext, false);
        return new ApiResponse("200 OK", "text/plain; charset=utf-8", out);
    }

    public static ApiResponse handleProc(Map<String, String> q, boolean hasRoot) {
        String name = getParam(q, "name", "");
        if (!ALLOWED_PROC.contains(name)) {
            return new ApiResponse("400 Bad Request", "text/plain; charset=utf-8",
                    "Invalid or disallowed /proc name: " + name);
        }
        String raw = readProcText(name, hasRoot);
        String out = applyTextQuery(raw, q, 0, 0, true, 0, false);
        return new ApiResponse("200 OK", "text/plain; charset=utf-8", out);
    }

    public static ApiResponse handlePs(Map<String, String> q, boolean hasRoot) {
        try {
            String grepStr = getParam(q, "grep", "");
            boolean icase = parseBool(q, "icase", true);
            String threadsOf = getParam(q, "threads_of", "");
            Pattern grepPat = compilePatternSafe(grepStr, icase);

            List<ProcEntry> procs = scanProcProcesses();
            Collections.sort(procs, new Comparator<ProcEntry>() {
                @Override
                public int compare(ProcEntry a, ProcEntry b) {
                    return a.pid < b.pid ? -1 : (a.pid > b.pid ? 1 : 0);
                }
            });

            JSONArray procArr = new JSONArray();
            List<ProcEntry> threadTargets = new ArrayList<ProcEntry>();
            String threadsLow = threadsOf.toLowerCase(Locale.US);

            for (int i = 0; i < procs.size(); i++) {
                ProcEntry p = procs.get(i);
                boolean matchedThreads = false;
                if (threadsOf.length() > 0) {
                    if (String.valueOf(p.pid).equals(threadsOf)
                            || p.name.toLowerCase(Locale.US).contains(threadsLow)
                            || p.cmdline.toLowerCase(Locale.US).contains(threadsLow)) {
                        matchedThreads = true;
                        if (threadTargets.size() < 4) {
                            threadTargets.add(p);
                        }
                    }
                }
                if (grepPat != null) {
                    String hay = p.pid + " " + p.name + " " + p.cmdline;
                    if (!grepPat.matcher(hay).find() && !matchedThreads) {
                        continue;
                    }
                }
                procArr.put(p.toJson());
            }

            JSONObject root = new JSONObject();
            root.put("count", procArr.length());
            root.put("processes", procArr);

            if (threadsOf.length() > 0) {
                JSONArray thGroups = new JSONArray();
                for (int i = 0; i < threadTargets.size(); i++) {
                    ProcEntry target = threadTargets.get(i);
                    JSONObject g = new JSONObject();
                    g.put("pid", target.pid);
                    g.put("name", target.name);
                    g.put("cmdline", target.cmdline);
                    g.put("threads", readProcessThreads(target.pid, hasRoot));
                    thGroups.put(g);
                }
                root.put("thread_dumps", thGroups);
            }
            return new ApiResponse("200 OK", "application/json; charset=utf-8", root.toString(2));
        } catch (Throwable t) {
            return errorJson("500 Internal Server Error", t.getMessage());
        }
    }

    public static ApiResponse handleProps(Map<String, String> q, boolean hasRoot) {
        ShellRunner.Result r = ShellRunner.run(hasRoot, "getprop 2>/dev/null", 262144);
        String out = applyTextQuery(r.output, q, 0, 0, true, 0, false);
        return new ApiResponse("200 OK", "text/plain; charset=utf-8", out);
    }

    public static ApiResponse handlePackages(Context ctx, Map<String, String> q) {
        try {
            boolean includeAll = parseBool(q, "all", false);
            String grepStr = getParam(q, "grep", "");
            boolean icase = parseBool(q, "icase", true);
            Pattern grepPat = compilePatternSafe(grepStr, icase);

            PackageManager pm = ctx != null ? ctx.getPackageManager() : null;
            List<PackageInfo> installed = pm != null
                    ? pm.getInstalledPackages(0)
                    : Collections.<PackageInfo>emptyList();
            List<PackageInfo> sorted = new ArrayList<PackageInfo>(installed);
            Collections.sort(sorted, new Comparator<PackageInfo>() {
                @Override
                public int compare(PackageInfo a, PackageInfo b) {
                    String sa = a.packageName != null ? a.packageName : "";
                    String sb = b.packageName != null ? b.packageName : "";
                    return sa.compareTo(sb);
                }
            });

            JSONArray arr = new JSONArray();
            for (int i = 0; i < sorted.size(); i++) {
                PackageInfo pi = sorted.get(i);
                String pn = pi.packageName != null ? pi.packageName : "";
                if (!includeAll && grepPat == null && !isDefaultInterestingPackage(pn)) {
                    continue;
                }
                if (grepPat != null && !grepPat.matcher(pn).find()) {
                    continue;
                }
                JSONObject o = new JSONObject();
                o.put("packageName", pn);
                o.put("versionName", pi.versionName != null ? pi.versionName : "");
                o.put("versionCode", pi.versionCode);
                o.put("firstInstallTime", pi.firstInstallTime);
                o.put("lastUpdateTime", pi.lastUpdateTime);
                o.put("lastUpdateIso", DiagStorage.formatIsoUtc(pi.lastUpdateTime));
                ApplicationInfo ai = pi.applicationInfo;
                if (ai != null) {
                    o.put("uid", ai.uid);
                    o.put("sourceDir", ai.sourceDir != null ? ai.sourceDir : "");
                    o.put("enabled", ai.enabled);
                }
                arr.put(o);
            }
            JSONObject root = new JSONObject();
            root.put("count", arr.length());
            root.put("total_installed", sorted.size());
            root.put("packages", arr);
            return new ApiResponse("200 OK", "application/json; charset=utf-8", root.toString(2));
        } catch (Throwable t) {
            return errorJson("500 Internal Server Error", t.getMessage());
        }
    }

    public static ApiResponse handleXposedLog(Map<String, String> q, boolean hasRoot) {
        String raw = readFileTextWithRoot(XPOSED_ERROR_LOG, hasRoot, 524288);
        int defaultTail = hasExplicitBound(q) ? 0 : 200;
        int defaultContext = (q.containsKey("grep") && !q.containsKey("context")) ? 2 : 0;
        String out = applyTextQuery(raw, q, 0, defaultTail, true, defaultContext, false);
        return new ApiResponse("200 OK", "text/plain; charset=utf-8", out);
    }

    public static ApiResponse handleWaaFiles(Map<String, String> q, boolean hasRoot) {
        String name = getParam(q, "name", "list");
        if (!ALLOWED_WAA_FILES.contains(name)) {
            return new ApiResponse("400 Bad Request", "text/plain; charset=utf-8",
                    "Invalid or disallowed WAA file name: " + name);
        }
        if ("list".equals(name)) {
            try {
                ShellRunner.Result lsRes = ShellRunner.run(hasRoot,
                        "ls -l '" + DiagContract.WAA_FILES_DIR + "' 2>/dev/null", 64 * 1024);
                List<LsEntry> entries = parseLsOutput(lsRes.output);
                JSONArray arr = new JSONArray();
                for (int i = 0; i < entries.size(); i++) {
                    LsEntry e = entries.get(i);
                    JSONObject o = new JSONObject();
                    o.put("name", e.name);
                    o.put("size_bytes", e.sizeBytes);
                    o.put("mtime", e.mtime);
                    o.put("perms", e.perms);
                    arr.put(o);
                }
                JSONObject root = new JSONObject();
                root.put("dir", DiagContract.WAA_FILES_DIR);
                root.put("count", arr.length());
                root.put("files", arr);
                return new ApiResponse("200 OK", "application/json; charset=utf-8", root.toString(2));
            } catch (Throwable t) {
                return errorJson("500 Internal Server Error", t.getMessage());
            }
        }

        String path = DiagContract.WAA_FILES_DIR + "/" + name;
        String raw = readFileTextWithRoot(path, hasRoot, 262144);
        if ((raw == null || raw.length() == 0) && "waa_hostapd.conf".equals(name)) {
            raw = readFileTextWithRoot(DiagContract.WAA_FILES_DIR + "/waa_hostapd_5g.conf", hasRoot, 262144);
        }
        raw = redactSecrets(raw);
        int defaultTail = hasExplicitBound(q) ? 0 : 200;
        String out = applyTextQuery(raw, q, 0, defaultTail, true, 0, false);
        return new ApiResponse("200 OK", "text/plain; charset=utf-8", out);
    }

    public static ApiResponse handleTimeline(DiagStorage storage, Map<String, String> q) {
        String raw = storage.readTextArtifact(DiagContract.FILE_TIMELINE,
                (int) DiagContract.TIMELINE_MAX_BYTES);
        int cycle = parseInt(q, "cycle", 0);
        if (cycle > 0 && raw.length() > 0) {
            String needleComma = "\"cycle_id\":" + cycle + ",";
            String needleBrace = "\"cycle_id\":" + cycle + "}";
            String[] lines = raw.split("\r?\n");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < lines.length; i++) {
                String ln = lines[i];
                if (ln.contains(needleComma) || ln.contains(needleBrace)) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(ln);
                }
            }
            raw = sb.toString();
        }
        int defaultTail = hasExplicitBound(q) ? 0 : 150;
        String out = applyTextQuery(raw, q, 0, defaultTail, true, 0, false);
        return new ApiResponse("200 OK", "text/plain; charset=utf-8", out);
    }

    // =========================================================================
    // INTERNAL HELPERS (DROPBOX, GZIP, TOMBSTONES, /PROC, REDACTION)
    // =========================================================================

    public static String redactSecrets(String raw) {
        if (raw == null || raw.length() == 0) return "";
        return PAT_WPA_PASSPHRASE.matcher(raw).replaceAll("$1<REDACTED>");
    }

    private static boolean isSafeDropboxFilename(String name) {
        if (name == null || name.length() == 0 || name.length() > 200) return false;
        if (name.contains("/") || name.contains("\\") || name.contains("..")) return false;
        return PAT_SAFE_DROPBOX_FILE.matcher(name).matches();
    }

    private static boolean isForensicCrashOrBootTag(String tagUp) {
        return "SYSTEM_BOOT".equals(tagUp)
                || "SYSTEM_RESTART".equals(tagUp)
                || tagUp.startsWith("SYSTEM_SERVER_")
                || tagUp.startsWith("SYSTEM_TOMBSTONE")
                || tagUp.contains("_CRASH")
                || tagUp.contains("_ANR")
                || tagUp.contains("WATCHDOG");
    }

    private static boolean isDefaultInterestingPackage(String pkg) {
        String low = pkg.toLowerCase(Locale.US);
        return low.contains("honda")
                || low.contains("mitsubishielectric")
                || low.contains("androidauto")
                || low.contains("projection")
                || low.contains("xposed")
                || low.contains("viper")
                || low.contains("autohack")
                || low.contains("coolui")
                || low.startsWith("io.github.zansatsu0.");
    }

    private static final class LsEntry {
        final String perms;
        final long sizeBytes;
        final String mtime;
        final String name;

        LsEntry(String perms, long sizeBytes, String mtime, String name) {
            this.perms = perms;
            this.sizeBytes = sizeBytes;
            this.mtime = mtime;
            this.name = name;
        }
    }

    private static List<LsEntry> parseLsOutput(String text) {
        List<LsEntry> out = new ArrayList<LsEntry>();
        if (text == null || text.length() == 0) return out;
        String[] lines = text.split("\r?\n");
        for (int i = 0; i < lines.length; i++) {
            String ln = lines[i].trim();
            if (ln.length() == 0 || ln.startsWith("total ")) continue;
            Matcher m = PAT_LS_LINE.matcher(ln);
            if (m.matches()) {
                String perms = m.group(1);
                if (!perms.startsWith("-")) continue;
                long sz = parseLongSafe(m.group(2), -1L);
                String mt = m.group(3) + " " + m.group(4);
                String name = m.group(5).trim();
                int arrow = name.indexOf(" -> ");
                if (arrow > 0) {
                    name = name.substring(0, arrow).trim();
                }
                out.add(new LsEntry(perms, sz, mt, name));
            }
        }
        return out;
    }

    private static final class DropboxEntry {
        final String name;
        final String tag;
        final long epochMs;
        final long sizeBytes;
        final boolean compressed;
        final String mtime;

        DropboxEntry(String name, String tag, long epochMs, long sizeBytes, boolean compressed, String mtime) {
            this.name = name;
            this.tag = tag;
            this.epochMs = epochMs;
            this.sizeBytes = sizeBytes;
            this.compressed = compressed;
            this.mtime = mtime;
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("name", name);
            o.put("tag", tag);
            o.put("epoch_ms", epochMs);
            o.put("ts_iso", epochMs > 0L ? DiagStorage.formatIsoUtc(epochMs) : mtime);
            o.put("size_bytes", sizeBytes);
            o.put("compressed", compressed);
            return o;
        }
    }

    private static List<DropboxEntry> listDropboxEntries(boolean hasRoot) {
        List<DropboxEntry> out = new ArrayList<DropboxEntry>();
        ShellRunner.Result lsRes = ShellRunner.run(hasRoot, "ls -l /data/system/dropbox 2>/dev/null", 256 * 1024);
        List<LsEntry> lsEntries = parseLsOutput(lsRes.output);
        for (int i = 0; i < lsEntries.size(); i++) {
            LsEntry e = lsEntries.get(i);
            String tag = e.name;
            long epoch = 0L;
            boolean gz = e.name.endsWith(".gz");
            Matcher m = PAT_DROPBOX_NAME.matcher(e.name);
            if (m.matches()) {
                tag = m.group(1);
                epoch = parseLongSafe(m.group(2), 0L);
                gz = m.group(3) != null;
            }
            out.add(new DropboxEntry(e.name, tag, epoch, e.sizeBytes, gz, e.mtime));
        }
        Collections.sort(out, new Comparator<DropboxEntry>() {
            @Override
            public int compare(DropboxEntry a, DropboxEntry b) {
                if (a.epochMs != b.epochMs) {
                    return a.epochMs > b.epochMs ? -1 : 1;
                }
                int mc = b.mtime.compareTo(a.mtime);
                if (mc != 0) return mc;
                return b.name.compareTo(a.name);
            }
        });
        return out;
    }

    private static String readAndDecodeDropboxFile(String name, boolean hasRoot, int maxRawBytes) {
        if (!isSafeDropboxFilename(name)) return "";
        ShellRunner.ByteResult br = ShellRunner.runBytes(
                hasRoot, "cat '/data/system/dropbox/" + name + "' 2>/dev/null", maxRawBytes);
        byte[] data = br.data;
        if (data == null || data.length == 0) return "";
        boolean isGzip = name.endsWith(".gz")
                || (data.length >= 2 && (data[0] & 0xFF) == 0x1F && (data[1] & 0xFF) == 0x8B);
        if (isGzip) {
            byte[] inflated = gunzipBounded(data, 2 * 1024 * 1024);
            if (inflated != null) {
                data = inflated;
            }
        }
        try {
            return new String(data, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    private static byte[] gunzipBounded(byte[] gzData, int maxOutBytes) {
        GZIPInputStream gis = null;
        try {
            gis = new GZIPInputStream(new ByteArrayInputStream(gzData));
            ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.min(maxOutBytes, 65536));
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = gis.read(buf)) != -1) {
                int take = Math.min(n, maxOutBytes - total);
                if (take > 0) {
                    baos.write(buf, 0, take);
                    total += take;
                }
                if (total >= maxOutBytes) break;
            }
            return baos.toByteArray();
        } catch (Throwable t) {
            Log.w(DiagContract.LOG_TAG, "gunzipBounded warning: " + t.getMessage());
            return null;
        } finally {
            closeQuietly(gis);
        }
    }

    private static JSONArray buildTombstonesJsonArray(boolean hasRoot) throws Exception {
        ShellRunner.Result lsRes = ShellRunner.run(hasRoot, "ls -l /data/tombstones 2>/dev/null", 64 * 1024);
        List<LsEntry> lsEntries = parseLsOutput(lsRes.output);
        List<LsEntry> tombs = new ArrayList<LsEntry>();
        for (int i = 0; i < lsEntries.size(); i++) {
            LsEntry e = lsEntries.get(i);
            if (PAT_SAFE_TOMBSTONE.matcher(e.name).matches()) {
                tombs.add(e);
            }
        }
        Collections.sort(tombs, new Comparator<LsEntry>() {
            @Override
            public int compare(LsEntry a, LsEntry b) {
                int mc = b.mtime.compareTo(a.mtime);
                if (mc != 0) return mc;
                return b.name.compareTo(a.name);
            }
        });

        JSONArray arr = new JSONArray();
        int cap = Math.min(20, tombs.size());
        for (int i = 0; i < cap; i++) {
            LsEntry e = tombs.get(i);
            ShellRunner.Result content = ShellRunner.run(
                    hasRoot, "cat '/data/tombstones/" + e.name + "' 2>/dev/null", 24 * 1024);
            arr.put(parseTombstoneSummary(e, content.output));
        }
        return arr;
    }

    private static JSONObject parseTombstoneSummary(LsEntry e, String text) throws Exception {
        JSONObject o = new JSONObject();
        o.put("file", e.name);
        o.put("mtime_iso", e.mtime);
        o.put("size_bytes", e.sizeBytes);

        int pid = -1;
        int tid = -1;
        String threadName = "";
        String procName = "";
        String signal = "";
        String faultAddr = "";
        JSONArray backtrace = new JSONArray();

        if (text != null && text.length() > 0) {
            String[] lines = text.split("\r?\n");
            boolean inBacktrace = false;
            for (int i = 0; i < lines.length; i++) {
                String ln = lines[i];
                String tr = ln.trim();
                if (pid < 0 && tr.startsWith("pid:")) {
                    Matcher m = PAT_TOMBSTONE_PID.matcher(tr);
                    if (m.find()) {
                        pid = (int) parseLongSafe(m.group(1), -1L);
                        tid = (int) parseLongSafe(m.group(2), -1L);
                        threadName = m.group(3) != null ? m.group(3).trim() : "";
                        procName = m.group(4) != null ? m.group(4).trim() : "";
                    }
                } else if (signal.length() == 0 && tr.startsWith("signal ")) {
                    signal = tr;
                    int fa = tr.indexOf("fault addr ");
                    if (fa >= 0) {
                        faultAddr = tr.substring(fa + "fault addr ".length()).trim();
                    }
                } else if ("backtrace:".equals(tr)) {
                    inBacktrace = true;
                } else if (inBacktrace) {
                    if (tr.startsWith("#") && backtrace.length() < 20) {
                        backtrace.put(tr);
                    } else if (tr.length() == 0 || !tr.startsWith("#")) {
                        inBacktrace = false;
                    }
                }
            }
        }
        o.put("pid", pid);
        o.put("tid", tid);
        o.put("name", threadName);
        o.put("process", procName);
        o.put("signal", signal);
        o.put("fault_addr", faultAddr);
        o.put("backtrace", backtrace);
        return o;
    }

    private static final class ProcEntry {
        final int pid;
        final String name;
        final String state;
        final int ppid;
        final String uid;
        final String vmRss;
        final int threads;
        final String cmdline;

        ProcEntry(int pid, String name, String state, int ppid, String uid,
                  String vmRss, int threads, String cmdline) {
            this.pid = pid;
            this.name = name;
            this.state = state;
            this.ppid = ppid;
            this.uid = uid;
            this.vmRss = vmRss;
            this.threads = threads;
            this.cmdline = cmdline;
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("pid", pid);
            o.put("ppid", ppid);
            o.put("name", name);
            o.put("state", state);
            o.put("uid", uid);
            o.put("vm_rss", vmRss);
            o.put("threads", threads);
            o.put("cmdline", cmdline);
            return o;
        }
    }

    private static List<ProcEntry> scanProcProcesses() {
        List<ProcEntry> out = new ArrayList<ProcEntry>();
        File procDir = new File("/proc");
        File[] children = procDir.listFiles();
        if (children == null) return out;
        for (int i = 0; i < children.length; i++) {
            File f = children[i];
            if (f == null || !f.isDirectory()) continue;
            String fname = f.getName();
            if (!isAllDigits(fname)) continue;
            int pid = (int) parseLongSafe(fname, -1L);
            if (pid <= 0) continue;

            String cmdline = readProcCmdline(new File(f, "cmdline"));
            String status = readFileDirectText(new File(f, "status"), 8192);
            String name = "";
            String state = "";
            int ppid = 0;
            String uid = "";
            String vmRss = "";
            int threads = 0;

            if (status.length() > 0) {
                String[] lines = status.split("\r?\n");
                for (int j = 0; j < lines.length; j++) {
                    String ln = lines[j];
                    if (ln.startsWith("Name:")) {
                        name = ln.substring(5).trim();
                    } else if (ln.startsWith("State:")) {
                        state = ln.substring(6).trim();
                    } else if (ln.startsWith("PPid:")) {
                        ppid = (int) parseLongSafe(ln.substring(5).trim(), 0L);
                    } else if (ln.startsWith("Uid:")) {
                        String[] u = ln.substring(4).trim().split("\\s+");
                        uid = u.length > 0 ? u[0] : "";
                    } else if (ln.startsWith("VmRSS:")) {
                        vmRss = ln.substring(6).trim();
                    } else if (ln.startsWith("Threads:")) {
                        threads = (int) parseLongSafe(ln.substring(8).trim(), 0L);
                    }
                }
            }
            if (name.length() == 0 && cmdline.length() == 0) continue;
            out.add(new ProcEntry(pid, name, state, ppid, uid, vmRss, threads, cmdline));
        }
        return out;
    }

    private static JSONArray readProcessThreads(int pid, boolean hasRoot) throws Exception {
        JSONArray arr = new JSONArray();
        File taskDir = new File("/proc/" + pid + "/task");
        File[] tids = taskDir.listFiles();
        if (tids != null && tids.length > 0) {
            for (int i = 0; i < tids.length && arr.length() < 128; i++) {
                File tf = tids[i];
                if (tf == null || !tf.isDirectory() || !isAllDigits(tf.getName())) continue;
                JSONObject o = new JSONObject();
                o.put("tid", (int) parseLongSafe(tf.getName(), -1L));
                o.put("comm", readFileDirectText(new File(tf, "comm"), 256).trim());
                o.put("wchan", readFileDirectText(new File(tf, "wchan"), 256).trim());
                o.put("stat", readFileDirectText(new File(tf, "stat"), 512).trim());
                arr.put(o);
            }
            return arr;
        }
        if (hasRoot) {
            String cmd = "for t in /proc/" + pid + "/task/*; do [ -d \"$t\" ] || continue; "
                    + "echo \"TID:${t##*/}|COMM:$(cat \"$t/comm\" 2>/dev/null)|"
                    + "WCHAN:$(cat \"$t/wchan\" 2>/dev/null)|STAT:$(cat \"$t/stat\" 2>/dev/null)\"; done";
            ShellRunner.Result r = ShellRunner.run(true, cmd, 64 * 1024);
            if (r.output != null && r.output.length() > 0) {
                String[] lines = r.output.split("\r?\n");
                for (int i = 0; i < lines.length && arr.length() < 128; i++) {
                    String ln = lines[i];
                    if (!ln.startsWith("TID:")) continue;
                    String[] parts = ln.split("\\|", 4);
                    JSONObject o = new JSONObject();
                    o.put("tid", parts.length > 0 ? (int) parseLongSafe(parts[0].substring(4), -1L) : -1);
                    o.put("comm", parts.length > 1 && parts[1].startsWith("COMM:") ? parts[1].substring(5).trim() : "");
                    o.put("wchan", parts.length > 2 && parts[2].startsWith("WCHAN:") ? parts[2].substring(6).trim() : "");
                    o.put("stat", parts.length > 3 && parts[3].startsWith("STAT:") ? parts[3].substring(5).trim() : "");
                    arr.put(o);
                }
            }
        }
        return arr;
    }

    private static String readProcCmdline(File f) {
        byte[] raw = readFileDirectBytes(f, 4096);
        if (raw.length == 0) return "";
        StringBuilder sb = new StringBuilder(raw.length);
        for (int i = 0; i < raw.length; i++) {
            byte b = raw[i];
            if (b == 0) {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ') {
                    sb.append(' ');
                }
            } else {
                sb.append((char) (b & 0xFF));
            }
        }
        return sb.toString().trim();
    }

    private static JSONObject parseMeminfoMetrics(String raw) throws Exception {
        JSONObject out = new JSONObject();
        if (raw == null || raw.length() == 0) return out;
        String[] keys = new String[]{
                "MemTotal", "MemFree", "Buffers", "Cached", "SwapTotal", "SwapFree", "Active", "Inactive"
        };
        Set<String> want = new HashSet<String>(Arrays.asList(keys));
        String[] lines = raw.split("\r?\n");
        for (int i = 0; i < lines.length; i++) {
            String ln = lines[i];
            int colon = ln.indexOf(':');
            if (colon <= 0) continue;
            String k = ln.substring(0, colon).trim();
            if (want.contains(k)) {
                out.put(k, ln.substring(colon + 1).trim());
            }
        }
        return out;
    }

    private static String readProcText(String relName, boolean hasRoot) {
        String fullPath = "/proc/" + relName;
        String direct = readFileDirectText(new File(fullPath), 262144);
        if (direct.length() > 0) {
            return direct;
        }
        if (hasRoot) {
            ShellRunner.Result r = ShellRunner.run(true, "cat '" + fullPath + "' 2>/dev/null", 262144);
            return r.output;
        }
        return "";
    }

    private static byte[] readFileBytesWithRoot(String path, boolean hasRoot, int maxBytes) {
        byte[] direct = readFileDirectBytes(new File(path), maxBytes);
        if (direct.length > 0) {
            return direct;
        }
        if (hasRoot) {
            ShellRunner.ByteResult br = ShellRunner.runBytes(true, "cat '" + path + "' 2>/dev/null", maxBytes);
            return br.data;
        }
        return new byte[0];
    }

    private static String readFileTextWithRoot(String path, boolean hasRoot, int maxBytes) {
        byte[] data = readFileBytesWithRoot(path, hasRoot, maxBytes);
        if (data.length == 0) return "";
        try {
            return new String(data, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    private static String readFileDirectText(File f, int maxBytes) {
        byte[] data = readFileDirectBytes(f, maxBytes);
        if (data.length == 0) return "";
        try {
            return new String(data, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    private static byte[] readFileDirectBytes(File f, int maxBytes) {
        if (f == null || !f.exists() || !f.canRead()) return new byte[0];
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(f);
            ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.min(maxBytes, 8192));
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = fis.read(buf)) > 0) {
                int take = Math.min(n, maxBytes - total);
                if (take > 0) {
                    baos.write(buf, 0, take);
                    total += take;
                }
                if (total >= maxBytes) break;
            }
            return baos.toByteArray();
        } catch (Throwable ignored) {
            return new byte[0];
        } finally {
            closeQuietly(fis);
        }
    }

    private static JSONObject makeEndpointDoc(String path, String desc, String example) throws Exception {
        JSONObject o = new JSONObject();
        o.put("path", path);
        o.put("description", desc);
        o.put("example", example);
        return o;
    }

    private static ApiResponse errorJson(String status, String msg) {
        try {
            JSONObject o = new JSONObject();
            o.put("error", msg != null ? msg : "unknown error");
            return new ApiResponse(status, "application/json; charset=utf-8", o.toString(2));
        } catch (Throwable t) {
            return new ApiResponse(status, "application/json; charset=utf-8", "{\"error\":\"internal\"}");
        }
    }

    private static JSONArray toJsonLines(String text) {
        JSONArray arr = new JSONArray();
        if (text == null || text.length() == 0) return arr;
        String[] lines = text.split("\r?\n");
        for (int i = 0; i < lines.length; i++) {
            arr.put(lines[i]);
        }
        return arr;
    }

    private static Pattern compilePatternSafe(String regex, boolean icase) {
        if (regex == null || regex.length() == 0) return null;
        int flags = icase ? Pattern.CASE_INSENSITIVE : 0;
        try {
            return Pattern.compile(regex, flags);
        } catch (Throwable badRegex) {
            return Pattern.compile(Pattern.quote(regex), flags);
        }
    }

    private static boolean hasExplicitBound(Map<String, String> q) {
        return q != null && (q.containsKey("head") || q.containsKey("tail") || q.containsKey("grep"));
    }

    private static String getParam(Map<String, String> q, String key, String defVal) {
        if (q == null) return defVal;
        String v = q.get(key);
        return (v != null && v.length() > 0) ? v : defVal;
    }

    private static int parseInt(Map<String, String> q, String key, int defVal) {
        if (q == null) return defVal;
        String v = q.get(key);
        if (v == null || v.length() == 0) return defVal;
        try {
            return Integer.parseInt(v.trim());
        } catch (Throwable ignored) {
            return defVal;
        }
    }

    private static boolean parseBool(Map<String, String> q, String key, boolean defVal) {
        if (q == null || !q.containsKey(key)) return defVal;
        String v = q.get(key);
        if (v == null) return defVal;
        String low = v.trim().toLowerCase(Locale.US);
        if ("1".equals(low) || "true".equals(low) || "yes".equals(low)) return true;
        if ("0".equals(low) || "false".equals(low) || "no".equals(low)) return false;
        return defVal;
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static long parseLongSafe(String s, long defVal) {
        if (s == null) return defVal;
        try {
            return Long.parseLong(s.trim());
        } catch (Throwable ignored) {
            return defVal;
        }
    }

    private static double parseDoubleSafe(String s, double defVal) {
        if (s == null) return defVal;
        try {
            return Double.parseDouble(s.trim());
        } catch (Throwable ignored) {
            return defVal;
        }
    }

    private static boolean isAllDigits(String s) {
        if (s == null || s.length() == 0) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static void closeQuietly(InputStream is) {
        if (is != null) {
            try { is.close(); } catch (Throwable ignored) {}
        }
    }
}
