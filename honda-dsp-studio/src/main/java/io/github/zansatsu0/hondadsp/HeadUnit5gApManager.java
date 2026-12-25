package io.github.zansatsu0.hondadsp;

import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/**
 * Single canonical owner of MY16ADA's dedicated 5 GHz Access Point (ap0 @ 192.168.49.1/24)
 * on the TI WiLink 8 (WL18xxQ) dual-band radio, leaving wlan0 (and Wireless ADB) untouched.
 *
 * Uses the bundled freestanding ARMv7a nl80211/ioctl static helper (assets/waa_ap0_ctl),
 * MY16ADA's native /system/bin/hostapd (with optional Apple OUI 00:A0:40 CarPlay beacon IE
 * and automatic 20 MHz / plain-IE fallback), and /system/bin/dnsmasq (DHCP-only, empty DNS
 * option so Android/iOS keeps 4G/5G cellular data active alongside the 5 GHz car link).
 */
public final class HeadUnit5gApManager {

    private static final String TAG = "WAA-5G-AP";

    public static final String AP_IFACE = "ap0";
    public static final String AP_IP = "192.168.49.1";
    public static final String AP_NETMASK = "255.255.255.0";
    public static final String AP_DHCP_START = "192.168.49.10";
    public static final String AP_DHCP_END = "192.168.49.50";
    public static final int DEFAULT_CHANNEL_5G = 149; // 5745 MHz UNII-3 non-DFS
    private static final String LEGACY_SSID = "HondaAA-5G";
    public static final String DEFAULT_SSID = "HondaAA-5G2";

    public static final int[] NON_DFS_5G_CHANNELS = new int[]{
            149, 153, 157, 161, 165, 36, 40, 44, 48
    };

    private static final String ASSET_HELPER = "waa_ap0_ctl";
    private static final long ROOT_CMD_TIMEOUT_MS = 14000L;

    private final Context appCtx;
    private final SharedPreferences prefs;

    private volatile boolean apActive = false;
    private volatile String statusMessage = "5 GHz AP OFF";
    private volatile String apSsid = DEFAULT_SSID;
    private volatile String apPsk = "";
    private volatile String apBssid = "";
    private volatile int apChannel = DEFAULT_CHANNEL_5G;
    private volatile boolean carPlayIeEnabled = true;
    private volatile boolean vendorIeActive = false;
    private volatile String vendorElementsHex = "";
    private volatile String apModeNote = "";

    private final Object wlanSuppressLock = new Object();
    private final Object wlanCliExecLock = new Object();
    private boolean wlanSuppressCached = false;
    private boolean lastWlanSuppress = false;
    private boolean lastWlanLiveIp = false;

    public HeadUnit5gApManager(Context context) {
        this.appCtx = context.getApplicationContext();
        this.prefs = appCtx.getSharedPreferences(DspContract.PREF_WAA, Context.MODE_PRIVATE);
        ensureCredentialsInitialized();
    }

    public synchronized void ensureCredentialsInitialized() {
        String ssid = prefs.getString(DspContract.PREF_WAA_AP_SSID, "");
        if (ssid == null || ssid.trim().length() == 0 || LEGACY_SSID.equals(ssid.trim())) {
            ssid = DEFAULT_SSID;
            prefs.edit().putString(DspContract.PREF_WAA_AP_SSID, ssid).apply();
        }
        String psk = prefs.getString(DspContract.PREF_WAA_AP_PSK, "");
        if (psk == null || psk.length() < 8) {
            psk = generateRandomPassphrase(16);
            prefs.edit().putString(DspContract.PREF_WAA_AP_PSK, psk).apply();
        }
        int ch = prefs.getInt(DspContract.PREF_WAA_AP_CHANNEL, DEFAULT_CHANNEL_5G);
        if (!isValidNonDfs5gChannel(ch)) {
            ch = DEFAULT_CHANNEL_5G;
            prefs.edit().putInt(DspContract.PREF_WAA_AP_CHANNEL, ch).apply();
        }
        boolean cpIe = prefs.getBoolean(DspContract.PREF_WAA_AP_CARPLAY_IE, true);

        apSsid = ssid.trim();
        apPsk = psk;
        apChannel = ch;
        carPlayIeEnabled = cpIe;
        apBssid = selectPhy0ApMac();
        vendorElementsHex = buildAppleCarPlayVendorIeHex(
                "HondaCarPlay",
                "Honda",
                "MY16ADA",
                apBssid,
                getLocalBtMac());
    }

    public synchronized int cycleChannel() {
        ensureCredentialsInitialized();
        int idx = 0;
        for (int i = 0; i < NON_DFS_5G_CHANNELS.length; i++) {
            if (NON_DFS_5G_CHANNELS[i] == apChannel) {
                idx = (i + 1) % NON_DFS_5G_CHANNELS.length;
                break;
            }
        }
        apChannel = NON_DFS_5G_CHANNELS[idx];
        prefs.edit().putInt(DspContract.PREF_WAA_AP_CHANNEL, apChannel).apply();
        return apChannel;
    }

    public synchronized String rotatePassphrase() {
        ensureCredentialsInitialized();
        apPsk = generateRandomPassphrase(16);
        prefs.edit().putString(DspContract.PREF_WAA_AP_PSK, apPsk).apply();
        return apPsk;
    }

    /**
     * Rotates both the 5 GHz SSID suffix (HondaAA-5G2 -> HondaAA-5G3 -> ...) and WPA2 key so
     * Android 13 phones shed any stale manual 'Stay connected without internet' saved Wi-Fi entry
     * and connect strictly via Android Auto's Bluetooth RFCOMM WifiNetworkSpecifier.
     */
    public synchronized String resetSsidAndPassphrase() {
        ensureCredentialsInitialized();
        int nextNum = 2;
        if (apSsid != null && apSsid.startsWith("HondaAA-5G")) {
            String tail = apSsid.substring("HondaAA-5G".length()).trim();
            try {
                int cur = Integer.parseInt(tail);
                nextNum = (cur >= 99) ? 2 : (cur + 1);
            } catch (Throwable ignored) {
                nextNum = 2;
            }
        }
        apSsid = "HondaAA-5G" + nextNum;
        apPsk = generateRandomPassphrase(16);
        prefs.edit()
                .putString(DspContract.PREF_WAA_AP_SSID, apSsid)
                .putString(DspContract.PREF_WAA_AP_PSK, apPsk)
                .apply();
        return apSsid;
    }

    public synchronized boolean setCarPlayIeEnabled(boolean enabled) {
        carPlayIeEnabled = enabled;
        prefs.edit().putBoolean(DspContract.PREF_WAA_AP_CARPLAY_IE, enabled).apply();
        return carPlayIeEnabled;
    }

    public boolean isHostapdAlive() {
        return isPidAlive(new File(appCtx.getFilesDir(), "waa_hostapd.pid"));
    }

    public boolean isApActive() {
        return apActive && isAp0UpWithIp() && isHostapdAlive();
    }

    public String getStatusMessage() {
        return statusMessage;
    }

    public String getSsid() {
        return apSsid;
    }

    public String getPassphrase() {
        return apPsk;
    }

    public String getBssidUpper() {
        return apBssid != null ? apBssid.toUpperCase(Locale.US) : "";
    }

    public int getChannel() {
        return apChannel;
    }

    public String getApIface() {
        return AP_IFACE;
    }

    public String getApIp() {
        return AP_IP;
    }

    public boolean isCarPlayIeEnabled() {
        return carPlayIeEnabled;
    }

    public boolean isVendorIeActive() {
        return apActive && vendorIeActive;
    }

    public String getVendorElementsHex() {
        return vendorElementsHex != null ? vendorElementsHex : "";
    }

    /**
     * Restarts ap0 cleanly with the latest channel, key, and CarPlay IE preferences.
     * Must be called off the main thread.
     */
    public synchronized boolean restartAp() {
        stopAp();
        return startAp();
    }

    /**
     * Brings up ap0 on 5 GHz via waa_ap0_ctl + hostapd + dnsmasq without disturbing wlan0.
     * Must be called off the main thread.
     */
    public synchronized boolean startAp() {
        ensureCredentialsInitialized();
        resetWlan0SuppressCache();
        if (apActive && isAp0UpWithIp() && isPidAlive(new File(appCtx.getFilesDir(), "waa_hostapd.pid"))) {
            statusMessage = "5 GHz AP UP (" + apSsid + " Ch " + apChannel + apModeNote + ")";
            return true;
        }

        try {
            File filesDir = appCtx.getFilesDir();
            if (!filesDir.exists()) filesDir.mkdirs();

            File helper = stageHelperBinary(filesDir);
            if (helper == null) {
                statusMessage = "5 GHz AP err: failed to extract waa_ap0_ctl";
                apActive = false;
                vendorIeActive = false;
                return false;
            }

            boolean wantIe = carPlayIeEnabled && vendorElementsHex.length() > 0;

            // Tier 1: primary 20 MHz HT20 (avoids WL18xxQ concurrent phy0 secondary-channel stalls + CarPlay IE if enabled)
            File confPrimary = new File(filesDir, "waa_hostapd_5g.conf");
            writeTextFile(confPrimary, buildHostapdConf(filesDir, false, wantIe));
            confPrimary.setReadable(true, false);

            // Tier 2: 20 MHz fallback (+ Apple CarPlay vendor_elements if enabled)
            File conf20 = new File(filesDir, "waa_hostapd_5g_20mhz.conf");
            writeTextFile(conf20, buildHostapdConf(filesDir, false, wantIe));
            conf20.setReadable(true, false);

            // Tier 3: plain 20 MHz fallback (no vendor_elements, in case AOSP 4.2.2 hostapd rejects it)
            File confPlain = new File(filesDir, "waa_hostapd_5g_plain.conf");
            writeTextFile(confPlain, buildHostapdConf(filesDir, false, false));
            confPlain.setReadable(true, false);

            File upScript = new File(filesDir, "waa_ap_up.sh");
            writeTextFile(upScript, buildUpScript(filesDir, helper, wantIe));
            upScript.setReadable(true, false);
            upScript.setExecutable(true, false);

            statusMessage = "Starting 5 GHz AP (" + apSsid + " Ch " + apChannel + ")...";
            Log.i(TAG, "Starting WL18xxQ 5 GHz AP: ssid=" + apSsid + " ch=" + apChannel
                    + " bssid=" + apBssid + " carPlayIe=" + wantIe);

            ExecResult res = runBounded(new String[]{"su", "-c", "sh " + upScript.getAbsolutePath()}, ROOT_CMD_TIMEOUT_MS);
            if (res.timedOut) {
                apActive = false;
                vendorIeActive = false;
                statusMessage = "5 GHz AP waiting for SuperSU grant (tap Grant on HU)";
                Log.w(TAG, statusMessage);
                return false;
            }

            String out = res.output != null ? res.output.trim() : "";
            Log.i(TAG, "waa_ap_up.sh exit=" + res.exitCode + " out=" + out);

            if (res.exitCode == 0 && out.contains("AP_OK")) {
                apActive = true;
                boolean fellBackNoIe = out.contains("NO_VENDOR_IE_FALLBACK");
                vendorIeActive = wantIe && !fellBackNoIe;
                String bw = " 20MHz";
                String ie = vendorIeActive ? "+CarPlayIE" : (wantIe ? " (no-IE)" : "");
                apModeNote = bw + ie;
                statusMessage = "5 GHz AP UP (" + apSsid + " Ch " + apChannel + apModeNote + ")";
                Log.i(TAG, statusMessage);
                return true;
            }

            apActive = false;
            vendorIeActive = false;
            String snippet = out.length() > 140 ? out.substring(0, 140) : out;
            statusMessage = "5 GHz AP failed (rc=" + res.exitCode + "): " + snippet;
            Log.e(TAG, statusMessage);
            return false;
        } catch (Throwable t) {
            apActive = false;
            vendorIeActive = false;
            statusMessage = "5 GHz AP error: " + t.getMessage();
            Log.e(TAG, "startAp exception", t);
            return false;
        }
    }

    /**
     * Cleanly shuts down hostapd, dnsmasq, and removes ap0 without touching wlan0.
     */
    public synchronized void stopAp() {
        apActive = false;
        vendorIeActive = false;
        try {
            File filesDir = appCtx.getFilesDir();
            File helper = new File(filesDir, ASSET_HELPER);
            File downScript = new File(filesDir, "waa_ap_down.sh");
            String f = filesDir.getAbsolutePath();
            StringBuilder sb = new StringBuilder();
            sb.append("#!/system/bin/sh\n");
            sb.append("F=\"").append(f).append("\"\n");
            sb.append("if [ -f \"$F/waa_dnsmasq.pid\" ]; then kill $(cat \"$F/waa_dnsmasq.pid\") 2>/dev/null; rm -f \"$F/waa_dnsmasq.pid\"; fi\n");
            sb.append("if [ -f \"$F/waa_hostapd.pid\" ]; then kill $(cat \"$F/waa_hostapd.pid\") 2>/dev/null; rm -f \"$F/waa_hostapd.pid\"; fi\n");
            sb.append("rm -rf \"$F/hostapd_ctrl\" \"$F/waa_dnsmasq.fifo\"\n");
            if (helper.exists()) {
                sb.append("\"").append(helper.getAbsolutePath()).append("\" del ").append(AP_IFACE).append(" 2>/dev/null\n");
            }
            sb.append("echo AP_STOPPED\n");
            writeTextFile(downScript, sb.toString());
            downScript.setReadable(true, false);
            downScript.setExecutable(true, false);

            ExecResult res = runBounded(new String[]{"su", "-c", "sh " + downScript.getAbsolutePath()}, 6000L);
            Log.i(TAG, "stopAp exit=" + res.exitCode + " out=" + (res.output != null ? res.output.trim() : ""));
        } catch (Throwable t) {
            Log.w(TAG, "stopAp error: " + t.getMessage());
        } finally {
            resetWlan0SuppressCache();
            setWlan0ScanSuppressed(false, true);
        }
        statusMessage = "5 GHz AP OFF";
    }

    /**
     * Returns IPv4 addresses of clients currently leased on ap0 (192.168.49.x).
     */
    public List<String> getConnectedClientIps() {
        List<String> ips = new ArrayList<String>();
        File leases = new File(appCtx.getFilesDir(), "waa_dhcp.leases");
        if (leases.exists()) {
            BufferedReader br = null;
            try {
                br = new BufferedReader(new FileReader(leases));
                String line;
                while ((line = br.readLine()) != null) {
                    String[] p = line.trim().split("\\s+");
                    // dnsmasq lease format: <expiry> <mac> <ip> <hostname> <client-id>
                    if (p.length >= 3 && p[2].startsWith("192.168.49.") && !ips.contains(p[2])) {
                        ips.add(p[2]);
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (br != null) {
                    try { br.close(); } catch (Throwable ignored) {}
                }
            }
        }
        // Also check kernel ARP table for ap0 peers
        BufferedReader arp = null;
        try {
            arp = new BufferedReader(new FileReader("/proc/net/arp"));
            String line = arp.readLine(); // header
            while ((line = arp.readLine()) != null) {
                String[] p = line.trim().split("\\s+");
                if (p.length >= 6 && AP_IFACE.equals(p[5])
                        && p[0].startsWith("192.168.49.")
                        && !"0x0".equals(p[2])
                        && !ips.contains(p[0])) {
                    ips.add(p[0]);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (arp != null) {
                try { arp.close(); } catch (Throwable ignored) {}
            }
        }
        return ips;
    }

    public void resetWlan0SuppressCache() {
        synchronized (wlanSuppressLock) {
            wlanSuppressCached = false;
        }
    }

    /**
     * Suppresses off-channel wpa_supplicant background scans on wlan0 while an active ap0
     * projection session is running on the shared single-radio TI WL18xxQ phy0.
     * If wlan0 has no live IPv4 lease (car drove away from home Wi-Fi), disables all networks
     * and disconnects unassociated wlan0 scanning so Android 4.2.2 WifiStateMachine cannot
     * trigger 10-20s multi-band scans on phy0; restores normal scanning, re-enables networks,
     * and reconnects automatically when the session ends.
     */
    public void setWlan0ScanSuppressed(final boolean suppress, final boolean wlan0HasLiveIp) {
        final boolean effectiveLiveIp = suppress && wlan0HasLiveIp;
        synchronized (wlanSuppressLock) {
            if (wlanSuppressCached && lastWlanSuppress == suppress && lastWlanLiveIp == effectiveLiveIp) {
                return;
            }
            wlanSuppressCached = true;
            lastWlanSuppress = suppress;
            lastWlanLiveIp = effectiveLiveIp;
        }
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                synchronized (wlanCliExecLock) {
                    try {
                        String cmd;
                        if (suppress) {
                            if (wlan0HasLiveIp) {
                                cmd = "/system/bin/wpa_cli -i wlan0 scan_interval 300 2>/dev/null; "
                                        + "/system/bin/wpa_cli -i wlan0 set ps 0 2>/dev/null; "
                                        + "/system/bin/wpa_cli -i wlan0 driver powermode 1 2>/dev/null || true";
                            } else {
                                cmd = "/system/bin/wpa_cli -i wlan0 scan_interval 300 2>/dev/null; "
                                        + "/system/bin/wpa_cli -i wlan0 disable_network all 2>/dev/null; "
                                        + "/system/bin/wpa_cli -i wlan0 disconnect 2>/dev/null || true";
                            }
                        } else {
                            cmd = "/system/bin/wpa_cli -i wlan0 set ps 1 2>/dev/null; "
                                    + "/system/bin/wpa_cli -i wlan0 driver powermode 0 2>/dev/null; "
                                    + "/system/bin/wpa_cli -i wlan0 scan_interval 15 2>/dev/null; "
                                    + "/system/bin/wpa_cli -i wlan0 enable_network all 2>/dev/null; "
                                    + "/system/bin/wpa_cli -i wlan0 reconnect 2>/dev/null || true";
                        }
                        ExecResult r = runBounded(new String[]{"su", "-c", cmd}, 3000L);
                        Log.i(TAG, "setWlan0ScanSuppressed(" + suppress + ", liveIp=" + wlan0HasLiveIp
                                + ") rc=" + r.exitCode);
                    } catch (Throwable t) {
                        Log.w(TAG, "setWlan0ScanSuppressed error: " + t.getMessage());
                    }
                }
            }
        }, "waa-wlan0-scan");
        worker.setDaemon(true);
        worker.start();
    }

    public boolean isAp0UpWithIp() {
        try {
            NetworkInterface nif = NetworkInterface.getByName(AP_IFACE);
            if (nif == null || !nif.isUp()) return false;
            Enumeration<InetAddress> addrs = nif.getInetAddresses();
            while (addrs != null && addrs.hasMoreElements()) {
                InetAddress a = addrs.nextElement();
                if (a instanceof Inet4Address && AP_IP.equals(a.getHostAddress())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private String buildHostapdConf(File filesDir, boolean enableHt40, boolean includeCarPlayIe) {
        StringBuilder sb = new StringBuilder();
        sb.append("interface=").append(AP_IFACE).append("\n");
        if (apBssid != null && apBssid.length() == 17) {
            sb.append("bssid=").append(apBssid.toLowerCase(Locale.US)).append("\n");
        }
        sb.append("driver=nl80211\n");
        sb.append("ctrl_interface=").append(filesDir.getAbsolutePath()).append("/hostapd_ctrl\n");
        sb.append("ssid=").append(apSsid).append("\n");
        sb.append("country_code=US\n");
        sb.append("hw_mode=a\n");
        sb.append("channel=").append(apChannel).append("\n");
        sb.append("ieee80211n=1\n");
        sb.append("wmm_enabled=1\n");
        if (enableHt40) {
            String cap = ht40CapabForChannel(apChannel);
            if (cap != null) {
                sb.append("ht_capab=").append(cap).append("\n");
            }
        }
        sb.append("auth_algs=1\n");
        sb.append("disassoc_low_ack=0\n");
        sb.append("ap_max_inactivity=300\n");
        sb.append("wpa=2\n");
        sb.append("wpa_key_mgmt=WPA-PSK\n");
        sb.append("rsn_pairwise=CCMP\n");
        sb.append("wpa_passphrase=").append(apPsk).append("\n");
        if (includeCarPlayIe && vendorElementsHex != null && vendorElementsHex.length() > 0) {
            sb.append("vendor_elements=").append(vendorElementsHex).append("\n");
        }
        return sb.toString();
    }

    private String buildUpScript(File filesDir, File helper, boolean wantIe) {
        String f = filesDir.getAbsolutePath();
        String macArg = (apBssid != null && apBssid.length() == 17) ? apBssid.toLowerCase(Locale.US) : "none";
        StringBuilder sb = new StringBuilder();
        sb.append("#!/system/bin/sh\n");
        sb.append("F=\"").append(f).append("\"\n");
        // Clean up previous instances started by us ONLY
        sb.append("if [ -f \"$F/waa_dnsmasq.pid\" ]; then kill $(cat \"$F/waa_dnsmasq.pid\") 2>/dev/null; rm -f \"$F/waa_dnsmasq.pid\"; fi\n");
        sb.append("if [ -f \"$F/waa_hostapd.pid\" ]; then kill $(cat \"$F/waa_hostapd.pid\") 2>/dev/null; rm -f \"$F/waa_hostapd.pid\"; fi\n");
        sb.append("rm -rf \"$F/hostapd_ctrl\"\n");
        sb.append("mkdir -p \"$F/hostapd_ctrl\"\n");
        sb.append("chmod 777 \"$F/hostapd_ctrl\"\n");
        // Create ap0 virtual AP interface on WL18xxQ phy0
        sb.append("\"").append(helper.getAbsolutePath()).append("\" add ").append(AP_IFACE).append(" ").append(macArg).append("\n");
        sb.append("RC=$?\n");
        sb.append("if [ \"$RC\" -ne 0 ] && [ -x /system/bin/iw ]; then\n");
        sb.append("  /system/bin/iw dev ").append(AP_IFACE).append(" del 2>/dev/null\n");
        sb.append("  /system/bin/iw phy phy0 interface add ").append(AP_IFACE).append(" type __ap\n");
        sb.append("  RC=$?\n");
        sb.append("fi\n");
        sb.append("if [ \"$RC\" -ne 0 ]; then echo \"AP_ERR_ADD=$RC\"; exit 1; fi\n");
        // Assign static IPv4 & bring ap0 UP
        sb.append("\"").append(helper.getAbsolutePath()).append("\" addr ").append(AP_IFACE)
                .append(" ").append(AP_IP).append(" ").append(AP_NETMASK).append("\n");
        // Tier 1: primary hostapd config (avoid -f/-P flags which may not be compiled into AOSP 4.2.2)
        sb.append("rm -f \"$F/waa_hostapd.log\"\n");
        sb.append("/system/bin/hostapd -d \"$F/waa_hostapd_5g.conf\" </dev/null >\"$F/waa_hostapd.log\" 2>&1 &\n");
        sb.append("HPID=$!\n");
        sb.append("echo \"$HPID\" > \"$F/waa_hostapd.pid\"\n");
        sb.append("chmod 644 \"$F/waa_hostapd.pid\" \"$F/waa_hostapd.log\" 2>/dev/null\n");
        sb.append("sleep 1\n");
        // Tier 2: 20 MHz fallback
        sb.append("if [ ! -d \"/proc/$HPID\" ]; then\n");
        sb.append("  echo \"HT40_RETRY_20MHZ\"\n");
        sb.append("  /system/bin/hostapd -d \"$F/waa_hostapd_5g_20mhz.conf\" </dev/null >\"$F/waa_hostapd.log\" 2>&1 &\n");
        sb.append("  HPID=$!\n");
        sb.append("  echo \"$HPID\" > \"$F/waa_hostapd.pid\"\n");
        sb.append("  chmod 644 \"$F/waa_hostapd.pid\" \"$F/waa_hostapd.log\" 2>/dev/null\n");
        sb.append("  sleep 1\n");
        sb.append("fi\n");
        // Tier 3: plain 20 MHz without vendor_elements (in case AOSP 4.2.2 hostapd lacks vendor_elements)
        if (wantIe) {
            sb.append("if [ ! -d \"/proc/$HPID\" ]; then\n");
            sb.append("  echo \"NO_VENDOR_IE_FALLBACK\"\n");
            sb.append("  /system/bin/hostapd -d \"$F/waa_hostapd_5g_plain.conf\" </dev/null >\"$F/waa_hostapd.log\" 2>&1 &\n");
            sb.append("  HPID=$!\n");
            sb.append("  echo \"$HPID\" > \"$F/waa_hostapd.pid\"\n");
            sb.append("  chmod 644 \"$F/waa_hostapd.pid\" \"$F/waa_hostapd.log\" 2>/dev/null\n");
            sb.append("  sleep 1\n");
            sb.append("fi\n");
        }
        sb.append("if [ ! -d \"/proc/$HPID\" ]; then\n");
        sb.append("  echo \"AP_ERR_HOSTAPD\"\n");
        sb.append("  if [ -f \"$F/waa_hostapd.log\" ]; then cat \"$F/waa_hostapd.log\"; fi\n");
        sb.append("  exit 2\n");
        sb.append("fi\n");
        // Re-apply static IPv4 + UP after hostapd nl80211 init
        sb.append("\"").append(helper.getAbsolutePath()).append("\" addr ").append(AP_IFACE)
                .append(" ").append(AP_IP).append(" ").append(AP_NETMASK).append("\n");
        // Prepare DHCP lease file & idle FIFO so AOSP 4.2.2 dnsmasq's netd stdin listener blocks at 0% CPU
        sb.append(": > \"$F/waa_dhcp.leases\"\n");
        sb.append("chmod 666 \"$F/waa_dhcp.leases\"\n");
        sb.append("\"").append(helper.getAbsolutePath()).append("\" fifo \"$F/waa_dnsmasq.fifo\"\n");
        sb.append("DPID=0\n");
        sb.append("if [ -x /system/bin/dnsmasq ]; then\n");
        sb.append("  /system/bin/dnsmasq --no-daemon --interface=").append(AP_IFACE)
                .append(" --bind-interfaces --except-interface=lo --port=0")
                .append(" --dhcp-range=").append(AP_DHCP_START).append(",").append(AP_DHCP_END)
                .append(",").append(AP_NETMASK).append(",12h")
                .append(" --dhcp-option=3")
                .append(" --dhcp-option=6")
                .append(" --dhcp-leasefile=\"$F/waa_dhcp.leases\"")
                .append(" 0<>\"$F/waa_dnsmasq.fifo\" >\"$F/waa_dnsmasq.log\" 2>&1 &\n");
        sb.append("  DPID=$!\n");
        sb.append("  echo \"$DPID\" > \"$F/waa_dnsmasq.pid\"\n");
        sb.append("fi\n");
        sb.append("chmod 644 \"$F/waa_hostapd.pid\" \"$F/waa_dnsmasq.pid\" \"$F/waa_hostapd.log\" \"$F/waa_dnsmasq.log\" 2>/dev/null\n");
        sb.append("echo \"AP_OK hostapd=$HPID dnsmasq=$DPID\"\n");
        sb.append("exit 0\n");
        return sb.toString();
    }

    /**
     * Builds the IEEE 802.11 Vendor-Specific IE (0xDD) carrying Apple OUI 00:A0:40
     * subtype 0x00 and Wireless CarPlay Device Info sub-TLVs so iPhones can discover
     * Wireless CarPlay on the exact same 5 GHz ap0 without disturbing Android Auto.
     */
    public static String buildAppleCarPlayVendorIeHex(
            String name, String manufacturer, String model, String apBssidMac, String btMac) {
        try {
            ByteArrayOutputStream inner = new ByteArrayOutputStream();
            inner.write(new byte[]{0x00, (byte) 0xA0, 0x40, 0x00});
            writeTlv(inner, 0x00, new byte[]{0x00, 0x22});
            writeTlv(inner, 0x01, name.getBytes("UTF-8"));
            writeTlv(inner, 0x02, manufacturer.getBytes("UTF-8"));
            writeTlv(inner, 0x03, model.getBytes("UTF-8"));
            writeTlv(inner, 0x04, new byte[]{0x00, 0x01, (byte) 0xA9});
            writeTlv(inner, 0x06, macToBytes(apBssidMac));
            writeTlv(inner, 0x07, macToBytes(btMac));
            writeTlv(inner, 0xDD, new byte[]{0x00, (byte) 0xA0, 0x40, 0x00});

            byte[] body = inner.toByteArray();
            ByteArrayOutputStream ie = new ByteArrayOutputStream(body.length + 2);
            ie.write(0xDD);
            ie.write(body.length & 0xFF);
            ie.write(body);
            return bytesToHex(ie.toByteArray());
        } catch (Throwable t) {
            return "";
        }
    }

    private static void writeTlv(ByteArrayOutputStream out, int type, byte[] val) {
        out.write(type & 0xFF);
        out.write(val.length & 0xFF);
        out.write(val, 0, val.length);
    }

    private static byte[] macToBytes(String mac) {
        String clean = mac != null ? mac.replace(":", "").replace("-", "").trim() : "";
        if (clean.length() != 12) {
            return new byte[]{0, 0, 0, 0, 0, 0};
        }
        byte[] out = new byte[6];
        for (int i = 0; i < 6; i++) {
            int hi = Character.digit(clean.charAt(i * 2), 16);
            int lo = Character.digit(clean.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return new byte[]{0, 0, 0, 0, 0, 0};
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static String bytesToHex(byte[] data) {
        final char[] hex = "0123456789ABCDEF".toCharArray();
        char[] out = new char[data.length * 2];
        for (int i = 0; i < data.length; i++) {
            int v = data[i] & 0xFF;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0F];
        }
        return new String(out);
    }

    private static String getLocalBtMac() {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null) {
                String addr = adapter.getAddress();
                if (addr != null && addr.length() == 17 && !"02:00:00:00:00:00".equals(addr)) {
                    return addr.toUpperCase(Locale.US);
                }
            }
        } catch (Throwable ignored) {}
        return "02:00:00:16:AD:01";
    }

    private static String ht40CapabForChannel(int ch) {
        if (ch == 36 || ch == 44 || ch == 149 || ch == 157) {
            return "[HT40+][SHORT-GI-20][SHORT-GI-40]";
        }
        if (ch == 40 || ch == 48 || ch == 153 || ch == 161) {
            return "[HT40-][SHORT-GI-20][SHORT-GI-40]";
        }
        return null; // Ch 165 is 20 MHz only
    }

    private File stageHelperBinary(File filesDir) {
        File out = new File(filesDir, ASSET_HELPER);
        InputStream in = null;
        FileOutputStream fos = null;
        try {
            in = appCtx.getAssets().open(ASSET_HELPER);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                baos.write(buf, 0, n);
            }
            byte[] data = baos.toByteArray();
            if (out.exists()) out.delete();
            fos = new FileOutputStream(out);
            fos.write(data);
            fos.flush();
            out.setReadable(true, false);
            out.setExecutable(true, false);
            return out;
        } catch (Throwable t) {
            Log.e(TAG, "stageHelperBinary failed", t);
            return null;
        } finally {
            if (in != null) { try { in.close(); } catch (Throwable ignored) {} }
            if (fos != null) { try { fos.close(); } catch (Throwable ignored) {} }
        }
    }

    private static String selectPhy0ApMac() {
        List<String> macs = new ArrayList<String>();
        File f = new File("/sys/class/ieee80211/phy0/addresses");
        if (f.exists()) {
            BufferedReader br = null;
            try {
                br = new BufferedReader(new FileReader(f));
                String line;
                while ((line = br.readLine()) != null) {
                    String t = line.trim();
                    if (t.length() == 17) macs.add(t.toUpperCase(Locale.US));
                }
            } catch (Throwable ignored) {
            } finally {
                if (br != null) { try { br.close(); } catch (Throwable ignored) {} }
            }
        }
        if (macs.size() >= 3) {
            return macs.get(2); // Spare 3rd virtual MAC (leaves wlan0 & p2p0 untouched)
        }
        if (!macs.isEmpty()) {
            return macs.get(macs.size() - 1);
        }
        return "02:00:00:16:AD:02";
    }

    public static boolean isValidNonDfs5gChannel(int ch) {
        for (int c : NON_DFS_5G_CHANNELS) {
            if (c == ch) return true;
        }
        return false;
    }

    private static String generateRandomPassphrase(int len) {
        final String chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
        SecureRandom rng = new SecureRandom();
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append(chars.charAt(rng.nextInt(chars.length())));
        }
        return sb.toString();
    }

    private static boolean isPidAlive(File pidFile) {
        if (pidFile == null || !pidFile.exists()) return false;
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader(pidFile));
            String line = br.readLine();
            if (line == null) return false;
            String pid = line.trim();
            return pid.length() > 0 && new File("/proc/" + pid).exists();
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (br != null) { try { br.close(); } catch (Throwable ignored) {} }
        }
    }

    private static void writeTextFile(File f, String content) throws Exception {
        FileOutputStream fos = new FileOutputStream(f);
        try {
            fos.write(content.getBytes("UTF-8"));
            fos.flush();
        } finally {
            fos.close();
        }
    }

    private static final class ExecResult {
        int exitCode = -1;
        boolean timedOut = false;
        String output = "";
    }

    private static ExecResult runBounded(String[] cmd, long timeoutMs) throws Exception {
        final ExecResult res = new ExecResult();
        final Process proc = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        final ByteArrayOutputStream baos = new ByteArrayOutputStream();

        Thread reader = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    InputStream is = proc.getInputStream();
                    byte[] buf = new byte[1024];
                    int n;
                    while ((n = is.read(buf)) > 0) {
                        baos.write(buf, 0, n);
                    }
                } catch (Throwable ignored) {}
            }
        }, "waa-exec-read");
        reader.setDaemon(true);
        reader.start();

        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            try {
                res.exitCode = proc.exitValue();
                break;
            } catch (IllegalThreadStateException notYet) {
                if (System.currentTimeMillis() >= deadline) {
                    res.timedOut = true;
                    try { proc.destroy(); } catch (Throwable ignored) {}
                    break;
                }
                try { Thread.sleep(100L); } catch (InterruptedException ie) { break; }
            }
        }
        try { reader.join(500L); } catch (InterruptedException ignored) {}
        res.output = new String(baos.toByteArray(), "UTF-8");
        return res;
    }
}
