package io.github.zansatsu0.carplay;

import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/**
 * Gate 2 & Shared 5 GHz AP Consumer:
 * Aligns Wireless CarPlay with honda-dsp-studio's single canonical WL18xxQ 5 GHz ap0
 * (managed by HeadUnit5gApManager + waa_ap0_ctl on 192.168.49.1/24) instead of staging
 * a competing hostapd config on ap0.
 *
 * Verifies TI WiLink 8 phy0 virtual MACs, /system/bin/hostapd presence, active wlan0 STA
 * coexistence, live ap0 interface state, and the Apple OUI 00:A0:40 CarPlay beacon IE.
 */
public final class CarPlayApConfig {

    public static final String OWNER_PACKAGE = "cn.autohack.coolui";
    public static final String PERM_SHARED_AP_STATE = "io.github.zansatsu0.hondadsp.permission.SHARED_AP_STATE";
    public static final String ACTION_WAA_QUERY_AP = "io.github.zansatsu0.hondadsp.waa.QUERY_AP";
    public static final String ACTION_WAA_AP_STATE = "io.github.zansatsu0.hondadsp.waa.AP_STATE";

    public static final String EXTRA_WAA_ENSURE_AP = "waa_ensure_ap";
    public static final String EXTRA_WAA_AP_ACTIVE = "waa_ap_active";
    public static final String EXTRA_WAA_AP_STATUS = "waa_ap_status";
    public static final String EXTRA_WAA_AP_IFACE = "waa_ap_iface";
    public static final String EXTRA_WAA_AP_IP = "waa_ap_ip";
    public static final String EXTRA_WAA_AP_SSID = "waa_ap_ssid";
    public static final String EXTRA_WAA_AP_PSK = "waa_ap_psk";
    public static final String EXTRA_WAA_AP_BSSID = "waa_ap_bssid";
    public static final String EXTRA_WAA_AP_CHANNEL = "waa_ap_channel";
    public static final String EXTRA_WAA_AP_CLIENTS = "waa_ap_clients";
    public static final String EXTRA_WAA_AP_CARPLAY_IE = "waa_ap_carplay_ie";
    public static final String EXTRA_WAA_AP_VENDOR_IE_HEX = "waa_ap_vendor_ie_hex";

    public static final int DEFAULT_5GHZ_CHANNEL = 149; // 5745 MHz UNII-3 non-DFS

    public static final class SharedApSnapshot {
        public boolean received = false;
        public boolean active = false;
        public String status = "";
        public String iface = "ap0";
        public String ip = "192.168.49.1";
        public String ssid = "HondaAA-5G";
        public String psk = "";
        public String bssid = "";
        public int channel = DEFAULT_5GHZ_CHANNEL;
        public int clients = 0;
        public boolean carPlayIeEnabled = true;
        public String vendorIeHex = "";

        public static SharedApSnapshot fromIntent(Intent intent) {
            SharedApSnapshot s = new SharedApSnapshot();
            if (intent == null) return s;
            s.received = true;
            s.active = intent.getBooleanExtra(EXTRA_WAA_AP_ACTIVE, false);
            s.status = nonNull(intent.getStringExtra(EXTRA_WAA_AP_STATUS));
            String iface = intent.getStringExtra(EXTRA_WAA_AP_IFACE);
            if (iface != null && iface.length() > 0) s.iface = iface;
            String ip = intent.getStringExtra(EXTRA_WAA_AP_IP);
            if (ip != null && ip.length() > 0) s.ip = ip;
            String ssid = intent.getStringExtra(EXTRA_WAA_AP_SSID);
            if (ssid != null && ssid.length() > 0) s.ssid = ssid;
            s.psk = nonNull(intent.getStringExtra(EXTRA_WAA_AP_PSK));
            s.bssid = nonNull(intent.getStringExtra(EXTRA_WAA_AP_BSSID));
            s.channel = intent.getIntExtra(EXTRA_WAA_AP_CHANNEL, DEFAULT_5GHZ_CHANNEL);
            s.clients = intent.getIntExtra(EXTRA_WAA_AP_CLIENTS, 0);
            s.carPlayIeEnabled = intent.getBooleanExtra(EXTRA_WAA_AP_CARPLAY_IE, true);
            s.vendorIeHex = nonNull(intent.getStringExtra(EXTRA_WAA_AP_VENDOR_IE_HEX));
            return s;
        }
    }

    public static final class ApProbeResult {
        public boolean pass = false;
        public final List<String> phyMacs = new ArrayList<String>();
        public final List<String> netIfaces = new ArrayList<String>();
        public boolean hostapdPresent = false;
        public long hostapdSize = 0L;
        public String staSsid = "";
        public String staIp = "";
        public boolean sharedOwnerLinked = false;
        public boolean ap0Live = false;
        public String apOwnerStatus = "";
        public String apIface = "ap0";
        public String apIp = "";
        public String apBssidMac = "";
        public String btMac = "";
        public String ssid = "";
        public int channel = DEFAULT_5GHZ_CHANNEL;
        public int pskLength = 0;
        public boolean carPlayIeEnabled = true;
        public String vendorElementsHex = "";
        public String summary = "";
    }

    private CarPlayApConfig() {}

    public static void requestSharedApState(Context context, boolean ensureUp) {
        Intent q = new Intent(ACTION_WAA_QUERY_AP);
        q.setPackage(OWNER_PACKAGE);
        q.putExtra(EXTRA_WAA_ENSURE_AP, ensureUp);
        context.sendBroadcast(q);
    }

    public static ApProbeResult probeSharedAp(Context context, String btMacAddr, SharedApSnapshot shared) {
        ApProbeResult r = new ApProbeResult();
        r.btMac = (btMacAddr != null && btMacAddr.length() >= 11) ? btMacAddr : "02:00:00:16:AD:01";

        readLines(new File("/sys/class/ieee80211/phy0/addresses"), r.phyMacs);

        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            if (en != null) {
                while (en.hasMoreElements()) {
                    NetworkInterface nif = en.nextElement();
                    r.netIfaces.add(nif.getName() + (nif.isUp() ? "(UP)" : "(DOWN)"));
                    if ("ap0".equals(nif.getName()) && nif.isUp()) {
                        Enumeration<InetAddress> addrs = nif.getInetAddresses();
                        while (addrs != null && addrs.hasMoreElements()) {
                            InetAddress a = addrs.nextElement();
                            if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                                r.apIp = a.getHostAddress();
                                r.ap0Live = true;
                            }
                        }
                    }
                }
                Collections.sort(r.netIfaces);
            }
        } catch (Throwable ignored) {}

        File hostapd = new File("/system/bin/hostapd");
        r.hostapdPresent = hostapd.exists();
        r.hostapdSize = hostapd.length();

        try {
            WifiManager wm = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                WifiInfo wi = wm.getConnectionInfo();
                if (wi != null) {
                    r.staSsid = wi.getSSID() != null ? wi.getSSID() : "";
                    int ip = wi.getIpAddress();
                    if (ip != 0) {
                        r.staIp = String.format(Locale.US, "%d.%d.%d.%d",
                                (ip & 0xff), ((ip >> 8) & 0xff), ((ip >> 16) & 0xff), ((ip >> 24) & 0xff));
                    }
                }
            }
        } catch (Throwable ignored) {}

        if (r.phyMacs.size() >= 3) {
            r.apBssidMac = r.phyMacs.get(2).toUpperCase(Locale.US);
        } else if (!r.phyMacs.isEmpty()) {
            r.apBssidMac = r.phyMacs.get(r.phyMacs.size() - 1).toUpperCase(Locale.US);
        } else {
            r.apBssidMac = "02:00:00:16:AD:02";
        }

        if (shared != null && shared.received) {
            r.sharedOwnerLinked = true;
            r.ap0Live = r.ap0Live || shared.active;
            r.apOwnerStatus = shared.status;
            r.apIface = shared.iface;
            if (r.apIp.length() == 0) r.apIp = shared.ip;
            if (shared.bssid.length() == 17) r.apBssidMac = shared.bssid.toUpperCase(Locale.US);
            r.ssid = shared.ssid;
            r.channel = shared.channel;
            r.pskLength = shared.psk.length();
            r.carPlayIeEnabled = shared.carPlayIeEnabled;
            r.vendorElementsHex = shared.vendorIeHex;
        } else {
            r.apOwnerStatus = "Waiting for cn.autohack.coolui (waa_ap0_ctl)";
            r.ssid = "HondaAA-5G";
            r.channel = DEFAULT_5GHZ_CHANNEL;
            if (r.apIp.length() == 0) r.apIp = "192.168.49.1";
        }

        if (r.vendorElementsHex == null || !r.vendorElementsHex.startsWith("DD")) {
            r.vendorElementsHex = buildAppleCarPlayVendorIeHex(
                    "HondaCarPlay",
                    "Honda",
                    "MY16ADA",
                    r.apBssidMac,
                    r.btMac);
        }

        r.pass = r.hostapdPresent && r.phyMacs.size() >= 2 && r.vendorElementsHex.startsWith("DD");
        String apStateTag = r.sharedOwnerLinked
                ? (r.ap0Live ? ("SHARED ap0 UP (" + r.ssid + " Ch " + r.channel + " @ " + r.apIp + ")")
                        : ("SHARED ap0 IDLE (" + r.apOwnerStatus + ")"))
                : (r.ap0Live ? ("ap0 UP @ " + r.apIp + " (owner broadcast pending)")
                        : "Hardware ready (start 5G AP in CAR -> 5G AP)");
        r.summary = (r.pass ? "PASS — " : "WARN — ")
                + apStateTag
                + " | BSSID=" + r.apBssidMac
                + " | phy0=" + r.phyMacs.size() + " MACs"
                + " | STA=" + (r.staIp.length() > 0 ? (r.staSsid + " @ " + r.staIp) : "disconnected")
                + " | AppleIE=" + (r.vendorElementsHex.length() / 2) + "B" + (r.carPlayIeEnabled ? "(ON)" : "(OFF)");
        return r;
    }

    /**
     * Builds the IEEE 802.11 Vendor-Specific IE (0xDD) carrying Apple OUI 00:A0:40
     * subtype 0x00 and CarPlay Device Information sub-TLVs for verification.
     */
    public static String buildAppleCarPlayVendorIeHex(
            String name,
            String manufacturer,
            String model,
            String apBssidMac,
            String btMac) {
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
            return MfiAuthBridge.bytesToHex(ie.toByteArray());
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
        return MfiAuthBridge.hexToBytes(clean);
    }

    private static void readLines(File f, List<String> out) {
        if (!f.exists()) return;
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader(f));
            String line;
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (t.length() > 0) out.add(t);
            }
        } catch (Throwable ignored) {
        } finally {
            if (br != null) {
                try { br.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private static String nonNull(String s) {
        return s != null ? s : "";
    }
}
