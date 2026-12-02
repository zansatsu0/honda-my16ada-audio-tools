package io.github.zansatsu0.headunitdiag;

import android.content.Context;
import android.media.AudioManager;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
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

public final class DiagCollector {

    private DiagCollector() {}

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

    public static String getPrimaryIp() {
        List<String> ips = getLocalIpv4Addresses();
        // Prefer wlan/ap/eth interfaces
        for (String entry : ips) {
            if (entry.startsWith("wlan") || entry.startsWith("ap") || entry.startsWith("swlan")) {
                int idx = entry.indexOf(": ");
                if (idx > 0) return entry.substring(idx + 2);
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
            appendSection(sb, "dumpsys audio (Active Players / Focus / Devices / Streams)",
                    ShellRunner.run(true,
                            "dumpsys audio | grep -E -i 'AudioPlaybackConfiguration|AudioFocus|STREAM_|Max:|Min:|Devices:|communication|sco|a2dp|bus|zone|usage|mMode|active|client' | head -n 180",
                            60_000));
            appendSection(sb, "dumpsys media.audio_flinger (Active Output Threads & Tracks)",
                    ShellRunner.run(true,
                            "dumpsys media.audio_flinger | grep -E -i 'Output thread|Standby|Sample rate|Channel|Track|Active|Session|Usage|Stream|Device|HAL|bus' | head -n 140",
                            60_000));
        } else {
            sb.append("[Root not granted — limited to AudioManager Java API]\n");
        }
        return sb.toString();
    }

    public static String captureFullReport(Context ctx, boolean hasRoot) {
        StringBuilder sb = new StringBuilder();
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        sb.append("============================================================\n");
        sb.append("HEADUNIT AUDIO & BLUETOOTH DIAGNOSTIC REPORT\n");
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
            sb.append("Root was not granted; grant root to capture dumpsys and /vendor/etc audio configs.\n");
            return sb.toString();
        }

        appendSection(sb, "KERNEL & AUDIO/CAR PROPERTIES",
                ShellRunner.run(true,
                        "uname -a; echo '---'; getprop | grep -i -E 'audio|bluetooth|bt\\.|car\\.|auto|fyt|syu|mcu|dsp|ro\\.product|ro\\.board|ro\\.build\\.version' | head -n 150",
                        40_000));

        appendSection(sb, "AUDIO & CAR CONFIG FILES FOUND",
                ShellRunner.run(true,
                        "ls -la /vendor/etc/*audio* /vendor/etc/*mixer* /vendor/etc/car* /system/etc/*audio* /system/etc/*mixer* /etc/*audio* /odm/etc/*audio* 2>/dev/null",
                        20_000));

        appendSection(sb, "CAR AUDIO CONFIGURATION (car_audio_configuration.xml)",
                ShellRunner.run(true,
                        "for f in /vendor/etc/car_audio_configuration.xml /system/etc/car_audio_configuration.xml /odm/etc/car_audio_configuration.xml; do [ -f \"$f\" ] && echo \"=== $f ===\" && cat \"$f\"; done",
                        60_000));

        appendSection(sb, "AUDIO POLICY CONFIGURATION",
                ShellRunner.run(true,
                        "for f in /vendor/etc/audio_policy_configuration.xml /system/etc/audio_policy_configuration.xml /vendor/etc/audio_policy_volumes.xml /vendor/etc/default_volume_tables.xml /system/etc/audio_policy.conf; do [ -f \"$f\" ] && echo \"=== $f ===\" && cat \"$f\"; done",
                        90_000));

        appendSection(sb, "DUMPSYS AUDIO",
                ShellRunner.run(true, "dumpsys audio", 120_000));

        appendSection(sb, "DUMPSYS CAR_SERVICE (AUDIO)",
                ShellRunner.run(true,
                        "dumpsys car_service --services CarAudioService 2>/dev/null || dumpsys car_service 2>/dev/null | grep -i -E 'audio|volume|zone|context|bus' | head -n 120",
                        60_000));

        appendSection(sb, "DUMPSYS BLUETOOTH_MANAGER",
                ShellRunner.run(true,
                        "dumpsys bluetooth_manager | grep -i -E 'Profile|A2dp|Headset|Hfp|Client|Adapter|State|Connected|Audio|Sink|Sco' | head -n 150",
                        50_000));

        appendSection(sb, "RELEVANT PACKAGES (AA / BT / AUDIO / CAR)",
                ShellRunner.run(true,
                        "pm list packages | grep -i -E 'auto|gearhead|zlink|carlink|tlink|headunit|bluetooth|audio|car|fyt|syu|mcu|dsp|honda|toyota|voice|google|assistant' | sort",
                        30_000));

        appendSection(sb, "RECENT AUDIO / BT / AA LOGCAT",
                ShellRunner.run(true,
                        "logcat -d -t 400 | grep -i -E 'AudioFlinger|AudioPolicy|AudioService|CarAudio|Bluetooth|Hfp|A2dp|Sco|Gearhead|ZLink|CarLink|AudioTrack' | tail -n 120",
                        50_000));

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
                        "mkdir -p /sdcard/Download && cp '" + cacheTmp.getAbsolutePath() + "' /sdcard/Download/headunit_audio_diag.txt && chmod 644 /sdcard/Download/headunit_audio_diag.txt",
                        2048);
                if (r.exitCode == 0) {
                    if (saved.length() > 0) saved.append(" + ");
                    saved.append("/sdcard/Download/headunit_audio_diag.txt");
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
        sb.append("\n==================== ").append(title).append(" (exit=").append(r.exitCode).append(") ====================\n");
        if (r.output.isEmpty()) {
            sb.append("(empty)\n");
        } else {
            sb.append(r.output).append("\n");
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
