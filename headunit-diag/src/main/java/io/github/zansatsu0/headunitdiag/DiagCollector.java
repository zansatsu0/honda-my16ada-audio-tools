package io.github.zansatsu0.headunitdiag;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.media.AudioManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

public final class DiagCollector {

    private static final Pattern PAT_SCAN_SUPPRESSED =
            Pattern.compile("setWlan0ScanSuppressed");
    private static final Pattern PAT_BT_SUMMARY =
            Pattern.compile("4de17a00|AndroidAuto|A2dp|Headset|Hfp|Connected", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_BT_FULL =
            Pattern.compile("4de17a00|Profile|A2dp|Headset|Hfp|Client|Adapter|State|Connected|Audio|Sink|Sco",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_AUDIO_SNAP =
            Pattern.compile("AudioPlaybackConfiguration|AudioFocus|STREAM_|Max:|Min:|Devices:|communication|sco|a2dp|bus|zone|usage|mMode|active|client",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_FLINGER_SNAP =
            Pattern.compile("Output thread|Standby|Sample rate|Channel|Track|Active|Session|Usage|Stream|Device|HAL|bus",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_PROPS =
            Pattern.compile("audio|bluetooth|bt\\.|car\\.|auto|fyt|syu|mcu|dsp|ro\\.product|ro\\.board|ro\\.build\\.version",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_AP_PROCS =
            Pattern.compile("hostapd|dnsmasq");
    private static final Pattern PAT_PROJECT_LOGCAT =
            Pattern.compile(DiagContract.PROJECT_LOGCAT_GREP_REGEX);

    private DiagCollector() {}

    public static final class PidStatus {
        public final int pid;
        public final boolean alive;

        public PidStatus(int pid, boolean alive) {
            this.pid = pid;
            this.alive = alive;
        }
    }

    public static final class Wlan0ScanInfo {
        public final String ip;
        public final String wpaState;
        public final String ssid;
        public final int scanIntervalSec;
        public final boolean scanSuppressed;

        public Wlan0ScanInfo(String ip, String wpaState, String ssid, int scanIntervalSec, boolean scanSuppressed) {
            this.ip = ip != null ? ip : "";
            this.wpaState = wpaState != null ? wpaState : "UNKNOWN";
            this.ssid = ssid != null ? ssid : "";
            this.scanIntervalSec = scanIntervalSec;
            this.scanSuppressed = scanSuppressed;
        }
    }

    public static final class BtSummary {
        public final boolean adapterPresent;
        public final boolean adapterEnabled;
        public final int a2dpState;
        public final int headsetState;
        public final boolean wpp4de17a00Detected;
        public final String detail;

        public BtSummary(boolean adapterPresent, boolean adapterEnabled, int a2dpState,
                         int headsetState, boolean wpp4de17a00Detected, String detail) {
            this.adapterPresent = adapterPresent;
            this.adapterEnabled = adapterEnabled;
            this.a2dpState = a2dpState;
            this.headsetState = headsetState;
            this.wpp4de17a00Detected = wpp4de17a00Detected;
            this.detail = detail != null ? detail : "";
        }
    }

    /**
     * Pure-Java line filter and head/tail slicer (zero dependency on Android toolbox applets).
     */
    public static String filterLines(String raw, Pattern regex, int maxLines, boolean fromEnd) {
        if (raw == null || raw.isEmpty()) return "";
        String[] all = raw.split("\r?\n");
        List<String> matched = new ArrayList<String>();
        for (int i = 0; i < all.length; i++) {
            String line = all[i];
            if (regex == null || regex.matcher(line).find()) {
                matched.add(line);
                if (!fromEnd && maxLines > 0 && matched.size() >= maxLines) {
                    break;
                }
            }
        }
        int start = 0;
        if (fromEnd && maxLines > 0 && matched.size() > maxLines) {
            start = matched.size() - maxLines;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < matched.size(); i++) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(matched.get(i));
        }
        return sb.toString();
    }

    public static List<String> getLocalIpv4Addresses() {
        List<String> ips = new ArrayList<String>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) return ips;
            for (NetworkInterface iface : Collections.list(ifaces)) {
                if (!iface.isUp() || iface.isLoopback()) continue;
                Enumeration<InetAddress> addrs = iface.getInetAddresses();
                for (InetAddress addr : Collections.list(addrs)) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        ips.add(iface.getName() + ": " + addr.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return ips;
    }

    public static String getInterfaceIp(String prefix) {
        if (prefix == null || prefix.isEmpty()) return "";
        List<String> ips = getLocalIpv4Addresses();
        for (String entry : ips) {
            if (entry.startsWith(prefix)) {
                int idx = entry.indexOf(": ");
                if (idx > 0) return entry.substring(idx + 2);
            }
        }
        return "";
    }

    public static String getPrimaryIp() {
        List<String> ips = getLocalIpv4Addresses();
        // Prefer wlan* (home LAN / Wireless ADB) first, then eth*, then ap*/swlan*
        String[] order = new String[]{"wlan", "eth", "ap", "swlan"};
        for (String prefix : order) {
            for (String entry : ips) {
                if (entry.startsWith(prefix)) {
                    int idx = entry.indexOf(": ");
                    if (idx > 0) return entry.substring(idx + 2);
                }
            }
        }
        if (!ips.isEmpty()) {
            String first = ips.get(0);
            int idx = first.indexOf(": ");
            if (idx > 0) return first.substring(idx + 2);
        }
        return "127.0.0.1";
    }

    public static String getAdbTcpPort() {
        ShellRunner.Result r = ShellRunner.run(false, "getprop service.adb.tcp.port", 256);
        String val = r.output.trim();
        return val.isEmpty() ? "(unset)" : val;
    }

    public static ShellRunner.Result setWirelessAdb(boolean enable, int port) {
        String cmd = enable
                ? "setprop service.adb.tcp.port " + port + " && stop adbd && start adbd && getprop service.adb.tcp.port"
                : "setprop service.adb.tcp.port -1 && stop adbd && start adbd && getprop service.adb.tcp.port";
        return ShellRunner.run(true, cmd, 4096);
    }

    /**
     * Checks /proc/net/tcp (and tcp6) without requiring root for a local port in a given kernel
     * TCP state hex string ("0A" = LISTEN, "01" = ESTABLISHED).
     */
    public static boolean isTcpPortInState(int port, String stateHex) {
        String portHex = String.format(Locale.US, ":%04X", port & 0xFFFF);
        String[] paths = new String[]{"/proc/net/tcp", "/proc/net/tcp6"};
        for (int p = 0; p < paths.length; p++) {
            File f = new File(paths[p]);
            if (!f.exists()) continue;
            BufferedReader br = null;
            try {
                br = new BufferedReader(new FileReader(f));
                String line = br.readLine(); // header
                while ((line = br.readLine()) != null) {
                    String[] cols = line.trim().split("\\s+");
                    if (cols.length >= 4) {
                        if (cols[1].toUpperCase(Locale.US).endsWith(portHex)
                                && stateHex.equalsIgnoreCase(cols[3])) {
                            return true;
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (br != null) {
                    try { br.close(); } catch (Throwable ignored) {}
                }
            }
        }
        return false;
    }

    public static PidStatus readPidAlive(boolean hasRoot, String pidFilePath, String fallbackProcName) {
        int pid = readPidDirect(pidFilePath);
        if (pid > 0) {
            return new PidStatus(pid, new File("/proc/" + pid).exists());
        }
        if (hasRoot) {
            String cmd = "for p in $(cat '" + pidFilePath + "' 2>/dev/null); do "
                    + "if [ -d \"/proc/$p\" ]; then echo \"ALIVE:$p\"; else echo \"DEAD:$p\"; fi; done";
            ShellRunner.Result r = ShellRunner.run(true, cmd, 256);
            if (r.exitCode == 0 && r.output != null && !r.output.trim().isEmpty()) {
                String[] lines = r.output.trim().split("\r?\n");
                String first = lines[0].trim();
                if (first.startsWith("ALIVE:")) {
                    return new PidStatus(parseIntSafe(first.substring(6), -1), true);
                }
                if (first.startsWith("DEAD:")) {
                    return new PidStatus(parseIntSafe(first.substring(5), -1), false);
                }
            }
            if (fallbackProcName != null && !fallbackProcName.isEmpty()) {
                ShellRunner.Result pr = ShellRunner.run(true, "ps", 32_768);
                if (pr.exitCode == 0 && pr.output != null && !pr.output.isEmpty()) {
                    String[] lines = pr.output.split("\r?\n");
                    for (int i = 0; i < lines.length; i++) {
                        String ln = lines[i].trim();
                        if (ln.contains(fallbackProcName)) {
                            String[] toks = ln.split("\\s+");
                            int p = toks.length >= 2 ? parseIntSafe(toks[1], 0) : 0;
                            if (p > 0) return new PidStatus(p, true);
                        }
                    }
                }
            }
        }
        return new PidStatus(-1, false);
    }

    private static int readPidDirect(String pidFilePath) {
        File f = new File(pidFilePath);
        if (!f.exists() || !f.canRead()) return -1;
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader(f));
            String line = br.readLine();
            if (line == null) return -1;
            return parseIntSafe(line.trim(), -1);
        } catch (Throwable ignored) {
            return -1;
        } finally {
            if (br != null) {
                try { br.close(); } catch (Throwable ignored) {}
            }
        }
    }

    public static List<String> readAp0ClientIps(boolean hasRoot) {
        List<String> ips = new ArrayList<String>();
        // 1) Kernel ARP table (/proc/net/arp is world-readable on Android 4.2.2)
        BufferedReader arp = null;
        try {
            arp = new BufferedReader(new FileReader("/proc/net/arp"));
            String line = arp.readLine();
            while ((line = arp.readLine()) != null) {
                String[] cols = line.trim().split("\\s+");
                if (cols.length >= 6 && "ap0".equals(cols[5])
                        && cols[0].startsWith("192.168.49.")
                        && !"0x0".equals(cols[2])
                        && !ips.contains(cols[0])) {
                    ips.add(cols[0]);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (arp != null) {
                try { arp.close(); } catch (Throwable ignored) {}
            }
        }
        // 2) dnsmasq leases via root
        if (hasRoot) {
            ShellRunner.Result r = ShellRunner.run(true,
                    "cat '" + DiagContract.WAA_FILES_DIR + "/waa_dhcp.leases' 2>/dev/null", 4096);
            if (r.exitCode == 0 && r.output != null && !r.output.isEmpty()) {
                String[] lines = r.output.split("\r?\n");
                for (int i = 0; i < lines.length; i++) {
                    String[] cols = lines[i].trim().split("\\s+");
                    if (cols.length >= 3 && cols[2].startsWith("192.168.49.") && !ips.contains(cols[2])) {
                        ips.add(cols[2]);
                    }
                }
            }
        }
        return ips;
    }

    public static Wlan0ScanInfo queryWlan0ScanInfo(boolean hasRoot) {
        String ip = getInterfaceIp("wlan");
        String wpaState = "UNKNOWN";
        String ssid = "";
        int scanInterval = -1;
        boolean suppressed = false;

        if (hasRoot) {
            ShellRunner.Result st = ShellRunner.run(true,
                    "/system/bin/wpa_cli -i wlan0 status 2>/dev/null", 2048);
            if (st.exitCode == 0 && st.output != null) {
                String[] lines = st.output.split("\r?\n");
                for (int i = 0; i < lines.length; i++) {
                    String ln = lines[i].trim();
                    if (ln.startsWith("wpa_state=")) {
                        wpaState = ln.substring("wpa_state=".length());
                    } else if (ln.startsWith("ssid=")) {
                        ssid = ln.substring("ssid=".length());
                    } else if (ln.startsWith("ip_address=") && ip.isEmpty()) {
                        ip = ln.substring("ip_address=".length());
                    }
                }
            }
            if ("DISCONNECTED".equalsIgnoreCase(wpaState) || "INACTIVE".equalsIgnoreCase(wpaState)) {
                suppressed = true;
                scanInterval = 300;
            }
            ShellRunner.Result lg = ShellRunner.runTail(true, "logcat -d -v time 2>/dev/null", 64 * 1024);
            String lastLine = filterLines(lg.output, PAT_SCAN_SUPPRESSED, 1, true);
            if (!lastLine.isEmpty()) {
                if (lastLine.contains("setWlan0ScanSuppressed(true")) {
                    suppressed = true;
                    scanInterval = 300;
                } else if (lastLine.contains("setWlan0ScanSuppressed(false")) {
                    suppressed = false;
                    scanInterval = 15;
                }
            }
        }
        return new Wlan0ScanInfo(ip, wpaState, ssid, scanInterval, suppressed);
    }

    public static BtSummary queryBtSummary(Context ctx, boolean hasRoot) {
        boolean present = false;
        boolean enabled = false;
        int a2dp = BluetoothProfile.STATE_DISCONNECTED;
        int hfp = BluetoothProfile.STATE_DISCONNECTED;
        boolean wpp4de = false;
        StringBuilder detail = new StringBuilder();

        try {
            BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
            if (ad != null) {
                present = true;
                enabled = ad.isEnabled();
                if (enabled) {
                    try {
                        a2dp = ad.getProfileConnectionState(BluetoothProfile.A2DP);
                    } catch (Throwable ignored) {}
                    try {
                        hfp = ad.getProfileConnectionState(BluetoothProfile.HEADSET);
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable t) {
            detail.append("BT adapter err: ").append(t.getMessage());
        }

        if (hasRoot && enabled) {
            ShellRunner.Result r = ShellRunner.run(true,
                    "dumpsys bluetooth 2>/dev/null; dumpsys bluetooth_a2dp 2>/dev/null; dumpsys bluetooth_headset 2>/dev/null",
                    96_000);
            String filtered = filterLines(r.output, PAT_BT_SUMMARY, 40, false);
            if (!filtered.isEmpty()) {
                String low = filtered.toLowerCase(Locale.US);
                if (low.contains("4de17a00") || low.contains("androidauto")) {
                    wpp4de = true;
                }
                if (detail.length() > 0) detail.append(" | ");
                detail.append(filtered.replace('\n', ';'));
                if (detail.length() > 300) {
                    detail.setLength(300);
                }
            }
        }
        return new BtSummary(present, enabled, a2dp, hfp, wpp4de, detail.toString());
    }

    public static String captureFocusedLogcat(boolean hasRoot, int maxLines) {
        int cap = maxLines > 0 ? maxLines : 350;
        ShellRunner.Result r = ShellRunner.runTail(hasRoot, "logcat -d -v time 2>/dev/null", 256 * 1024);
        String filtered = filterLines(r.output, PAT_PROJECT_LOGCAT, cap, true);
        if (!filtered.isEmpty()) {
            return filtered;
        }
        // Fallback: app-own buffer without root
        ShellRunner.Result fb = ShellRunner.runTail(false, "logcat -d -v time 2>/dev/null", 128 * 1024);
        return filterLines(fb.output, PAT_PROJECT_LOGCAT, cap, true);
    }

    public static JSONObject buildAudioManagerJson(Context ctx) {
        JSONObject obj = new JSONObject();
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                obj.put("available", false);
                return obj;
            }
            obj.put("available", true);
            obj.put("mode", am.getMode());
            obj.put("mode_name", modeName(am.getMode()));
            obj.put("music_active", am.isMusicActive());
            obj.put("bt_a2dp_on", am.isBluetoothA2dpOn());
            obj.put("bt_sco_on", am.isBluetoothScoOn());
            obj.put("speakerphone_on", am.isSpeakerphoneOn());
            obj.put("vol_music", am.getStreamVolume(AudioManager.STREAM_MUSIC));
            obj.put("vol_music_max", am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            obj.put("vol_voice_call", am.getStreamVolume(AudioManager.STREAM_VOICE_CALL));
        } catch (Throwable ignored) {}
        return obj;
    }

    public static JSONArray toJsonArray(List<String> items) {
        JSONArray arr = new JSONArray();
        if (items != null) {
            for (int i = 0; i < items.size(); i++) {
                arr.put(items.get(i));
            }
        }
        return arr;
    }

    public static String captureAudioManagerSummary(Context ctx) {
        StringBuilder sb = new StringBuilder();
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            return "AudioManager unavailable\n";
        }
        sb.append("AudioManager.mode = ").append(modeName(am.getMode())).append(" (").append(am.getMode()).append(")\n");
        sb.append("isMusicActive = ").append(am.isMusicActive()).append("\n");
        sb.append("isBluetoothA2dpOn = ").append(am.isBluetoothA2dpOn()).append("\n");
        sb.append("isBluetoothScoOn = ").append(am.isBluetoothScoOn()).append("\n");
        sb.append("isBluetoothScoAvailableOffCall = ").append(am.isBluetoothScoAvailableOffCall()).append("\n");
        sb.append("isSpeakerphoneOn = ").append(am.isSpeakerphoneOn()).append("\n");
        sb.append("\nStream Volumes (current / max):\n");

        int[] streams = new int[]{
                AudioManager.STREAM_VOICE_CALL,
                AudioManager.STREAM_SYSTEM,
                AudioManager.STREAM_RING,
                AudioManager.STREAM_MUSIC,
                AudioManager.STREAM_ALARM,
                AudioManager.STREAM_NOTIFICATION,
                AudioManager.STREAM_DTMF
        };
        String[] names = new String[]{
                "STREAM_VOICE_CALL (0)",
                "STREAM_SYSTEM (1)",
                "STREAM_RING (2)",
                "STREAM_MUSIC (3)",
                "STREAM_ALARM (4)",
                "STREAM_NOTIFICATION (5)",
                "STREAM_DTMF (8)"
        };
        for (int i = 0; i < streams.length; i++) {
            try {
                int cur = am.getStreamVolume(streams[i]);
                int max = am.getStreamMaxVolume(streams[i]);
                sb.append("  ").append(names[i]).append(": ").append(cur).append(" / ").append(max).append("\n");
            } catch (Exception e) {
                sb.append("  ").append(names[i]).append(": error (").append(e.getMessage()).append(")\n");
            }
        }
        return sb.toString();
    }

    public static String captureLiveSnapshot(Context ctx, boolean hasRoot) {
        StringBuilder sb = new StringBuilder();
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        sb.append("=== LIVE AUDIO SNAPSHOT @ ").append(ts).append(" ===\n\n");
        sb.append(captureAudioManagerSummary(ctx)).append("\n");

        if (hasRoot) {
            ShellRunner.Result audioRes = ShellRunner.run(true, "dumpsys audio 2>/dev/null", 160_000);
            appendTextSection(sb, "dumpsys audio (Active Players / Focus / Devices / Streams)",
                    audioRes.exitCode, filterLines(audioRes.output, PAT_AUDIO_SNAP, 180, false));

            ShellRunner.Result flingerRes = ShellRunner.run(true, "dumpsys media.audio_flinger 2>/dev/null", 160_000);
            appendTextSection(sb, "dumpsys media.audio_flinger (Active Output Threads & Tracks)",
                    flingerRes.exitCode, filterLines(flingerRes.output, PAT_FLINGER_SNAP, 140, false));
        } else {
            sb.append("[Root not granted — limited to AudioManager Java API]\n");
        }
        return sb.toString();
    }

    public static String captureFullReport(Context ctx, boolean hasRoot) {
        StringBuilder sb = new StringBuilder();
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        sb.append("============================================================\n");
        sb.append("HEADUNIT AUDIO & BLUETOOTH DIAGNOSTIC REPORT (v").append(DiagContract.VERSION_NAME).append(")\n");
        sb.append("Timestamp: ").append(ts).append("\n");
        sb.append("Root available: ").append(hasRoot).append("\n");
        sb.append("============================================================\n\n");

        sb.append("--- DEVICE IDENTITY ---\n");
        sb.append("Manufacturer: ").append(Build.MANUFACTURER).append("\n");
        sb.append("Brand: ").append(Build.BRAND).append("\n");
        sb.append("Model: ").append(Build.MODEL).append("\n");
        sb.append("Device: ").append(Build.DEVICE).append("\n");
        sb.append("Board: ").append(Build.BOARD).append("\n");
        sb.append("Hardware: ").append(Build.HARDWARE).append("\n");
        sb.append("Android Release: ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("Display: ").append(Build.DISPLAY).append("\n");
        sb.append("Fingerprint: ").append(Build.FINGERPRINT).append("\n");
        sb.append("Local IPv4s: ").append(getLocalIpv4Addresses()).append("\n");
        sb.append("service.adb.tcp.port: ").append(getAdbTcpPort()).append("\n\n");

        sb.append("--- AUDIOMANAGER SUMMARY ---\n");
        sb.append(captureAudioManagerSummary(ctx)).append("\n");

        if (!hasRoot) {
            sb.append("Root was not granted; grant root to capture dumpsys and system configs.\n");
            return sb.toString();
        }

        ShellRunner.Result unameRes = ShellRunner.run(true, "uname -a", 512);
        ShellRunner.Result propsRes = ShellRunner.run(true, "getprop", 120_000);
        String propsFiltered = unameRes.output + "\n---\n" + filterLines(propsRes.output, PAT_PROPS, 150, false);
        appendTextSection(sb, "KERNEL & AUDIO/CAR PROPERTIES", propsRes.exitCode, propsFiltered);

        appendSection(sb, "DUMPSYS AUDIO",
                ShellRunner.run(true, "dumpsys audio", 120_000));

        ShellRunner.Result btRes = ShellRunner.run(true,
                "dumpsys bluetooth 2>/dev/null; dumpsys bluetooth_a2dp 2>/dev/null; dumpsys bluetooth_headset 2>/dev/null",
                120_000);
        appendTextSection(sb, "DUMPSYS BLUETOOTH (bluetooth + bluetooth_a2dp + bluetooth_headset)",
                btRes.exitCode, filterLines(btRes.output, PAT_BT_FULL, 150, false));

        StringBuilder apSection = new StringBuilder();
        ShellRunner.Result phyRes = ShellRunner.run(true, "cat /sys/class/ieee80211/phy0/addresses 2>/dev/null", 1024);
        apSection.append("=== phy0 MACs ===\n").append(phyRes.output).append("\n");
        ShellRunner.Result ipRes = ShellRunner.run(true,
                "ip addr show ap0 2>/dev/null || ifconfig ap0 2>/dev/null || echo 'ap0 not present'", 2048);
        apSection.append("=== ap0 link/ip ===\n").append(ipRes.output).append("\n");
        ShellRunner.Result psRes = ShellRunner.run(true, "ps", 32_768);
        apSection.append("=== hostapd/dnsmasq ===\n")
                .append(filterLines(psRes.output, PAT_AP_PROCS, 10, false)).append("\n");
        ShellRunner.Result leasesRes = ShellRunner.run(true,
                "cat '" + DiagContract.WAA_FILES_DIR + "/waa_dhcp.leases' 2>/dev/null", 4096);
        apSection.append("=== waa_dhcp.leases ===\n").append(leasesRes.output).append("\n");
        ShellRunner.Result hlogRes = ShellRunner.run(true,
                "cat '" + DiagContract.WAA_FILES_DIR + "/waa_hostapd.log' 2>/dev/null", 64_000);
        apSection.append("=== waa_hostapd.log (last 30 lines) ===\n")
                .append(filterLines(hlogRes.output, null, 30, true)).append("\n");
        ShellRunner.Result dlogRes = ShellRunner.run(true,
                "cat '" + DiagContract.WAA_FILES_DIR + "/waa_dnsmasq.log' 2>/dev/null", 32_000);
        apSection.append("=== waa_dnsmasq.log (last 20 lines) ===\n")
                .append(filterLines(dlogRes.output, null, 20, true));
        appendTextSection(sb, "5 GHZ AP (ap0 / waa_ap0_ctl / hostapd / dnsmasq)", 0, apSection.toString());

        appendTextSection(sb, "FOCUSED PROJECT LOGCAT", 0, captureFocusedLogcat(true, 200));

        return sb.toString();
    }

    public static String saveReport(Context ctx, String report, boolean hasRoot) {
        StringBuilder saved = new StringBuilder();
        try {
            File extDir = ctx.getExternalFilesDir(null);
            if (extDir != null) {
                File out = new File(extDir, "headunit_audio_diag.txt");
                writeFile(out, report);
                saved.append(out.getAbsolutePath());
            }
        } catch (Exception e) {
            saved.append("app-dir failed: ").append(e.getMessage());
        }

        if (hasRoot) {
            try {
                File cacheTmp = new File(ctx.getCacheDir(), "headunit_audio_diag.txt");
                writeFile(cacheTmp, report);
                ShellRunner.Result r = ShellRunner.run(true,
                        "mkdir -p /sdcard/Download '" + DiagContract.PUBLIC_DIAG_DIR + "' && "
                                + "cp '" + cacheTmp.getAbsolutePath() + "' /sdcard/Download/headunit_audio_diag.txt && "
                                + "cp '" + cacheTmp.getAbsolutePath() + "' '" + DiagContract.PUBLIC_DIAG_DIR + "/full_audio_bt_report.txt' && "
                                + "chmod 644 /sdcard/Download/headunit_audio_diag.txt '" + DiagContract.PUBLIC_DIAG_DIR + "/full_audio_bt_report.txt'",
                        2048);
                if (r.exitCode == 0) {
                    if (saved.length() > 0) saved.append(" + ");
                    saved.append(DiagContract.PUBLIC_DIAG_DIR + "/full_audio_bt_report.txt");
                }
            } catch (Exception ignored) {
            }
        }
        return saved.toString();
    }

    private static void writeFile(File f, String content) throws Exception {
        FileOutputStream fos = new FileOutputStream(f);
        try {
            fos.write(content.getBytes("UTF-8"));
            fos.flush();
        } finally {
            fos.close();
        }
    }

    private static void appendSection(StringBuilder sb, String title, ShellRunner.Result r) {
        appendTextSection(sb, title, r.exitCode, r.output);
    }

    private static void appendTextSection(StringBuilder sb, String title, int exitCode, String text) {
        sb.append("\n==================== ").append(title).append(" (exit=").append(exitCode).append(") ====================\n");
        if (text == null || text.isEmpty()) {
            sb.append("(empty)\n");
        } else {
            sb.append(text).append("\n");
        }
    }

    public static String btProfileStateName(int state) {
        switch (state) {
            case BluetoothProfile.STATE_DISCONNECTED: return "DISCONNECTED";
            case BluetoothProfile.STATE_CONNECTING: return "CONNECTING";
            case BluetoothProfile.STATE_CONNECTED: return "CONNECTED";
            case BluetoothProfile.STATE_DISCONNECTING: return "DISCONNECTING";
            default: return "UNKNOWN(" + state + ")";
        }
    }

    public static String avapSourceName(int src) {
        switch (src) {
            case -1: return "IDLE(-1)";
            case 0: return "FM(0)";
            case 1: return "AM(1)";
            case 2: return "USB_AUDIO(2)";
            case 4: return "HFT_CALL(4)";
            case 19: return "BT_AUDIO(19)";
            case 27: return "PANDORA(27)";
            case 42: return "SXM(42)";
            case 44: return "CARPLAY(44)";
            case 45: return "AA_MUSIC(45)";
            case 49: return "AA_NAVI(49)";
            case 50: return "AA_GUIDANCE(50)";
            case 51: return "AA_SYSTEM(51)";
            case 52: return "AA_VR_MIC(52)";
            case 56: return "AA_GUIDANCE_VR(56)";
            default: return "SRC(" + src + ")";
        }
    }

    public static boolean isExternalHardwareSource(int source) {
        switch (source) {
            case 0: case 1: case 2: case 10: case 11: case 14:
            case 15: case 16: case 17: case 18: case 20: case 21:
            case 22: case 23: case 24: case 35: case 36: case 37:
            case 38: case 40: case 42: case 44:
                return true;
            default:
                return false;
        }
    }

    private static int parseIntSafe(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static String modeName(int mode) {
        switch (mode) {
            case AudioManager.MODE_NORMAL: return "MODE_NORMAL";
            case AudioManager.MODE_RINGTONE: return "MODE_RINGTONE";
            case AudioManager.MODE_IN_CALL: return "MODE_IN_CALL";
            case AudioManager.MODE_IN_COMMUNICATION: return "MODE_IN_COMMUNICATION";
            default: return "MODE_UNKNOWN";
        }
    }
}
