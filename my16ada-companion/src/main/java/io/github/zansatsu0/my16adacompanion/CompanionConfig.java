package io.github.zansatsu0.my16adacompanion;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Thread-safe persistent user preferences + private relay/OTA token loader.
 *
 * Defaults enforced per specification:
 *   - Automated log collection: OPT-OUT BY DEFAULT (true) with comms-over-logs priority gating.
 *   - Prioritize head-unit <-> phone comms health over logs: ON (true).
 *   - Redundant phone OTA <-> head-unit: ALWAYS EXEMPT from log opt-out, grace period, and log throttling.
 *   - Hands-free active HFP intervention: OFF by default on Android 13 (Telecom owns MODE_IN_CALL;
 *     earpiece drops are always logged as telemetry while head-unit v3.2.13 guards HFP/SCO).
 *   - AA comms health auto-heal: ON (true).
 *   - Car connection grace period: 30 seconds (adjustable 0..120 s).
 */
public final class CompanionConfig {
    private static final String TAG = "MY16ADA-Cfg";
    private static final String PREFS_NAME = "my16ada_companion_prefs";
    private static final String SECRETS_FILE = "relay_secrets.json";

    public static final String KEY_AUTO_LOG_ENABLED = "auto_log_collection_enabled";
    public static final String KEY_PRIORITIZE_COMMS = "prioritize_comms_over_logs";
    public static final String KEY_AUTO_HEAL_HFP = "auto_heal_handsfree_enabled";
    public static final String KEY_AUTO_HEAL_AA = "auto_heal_aa_comms_enabled";
    public static final String KEY_GRACE_PERIOD_SEC = "car_grace_period_sec";

    public static final boolean DEFAULT_AUTO_LOG_ENABLED = true;  // Opt-out by default (ON until user disables)
    public static final boolean DEFAULT_PRIORITIZE_COMMS = true;
    public static final boolean DEFAULT_AUTO_HEAL_HFP = false;    // Android 13 Telecom owns MODE_IN_CALL; telemetry always active
    public static final boolean DEFAULT_AUTO_HEAL_AA = true;
    public static final int DEFAULT_GRACE_PERIOD_SEC = 30;
    public static final int MIN_GRACE_PERIOD_SEC = 0;
    public static final int MAX_GRACE_PERIOD_SEC = 120;

    public static final String DEFAULT_HANDSFREE_MAC = "";
    public static final String DEFAULT_LAPTOP_HOST = "";
    public static final int DEFAULT_LAPTOP_PORT = 8766;
    public static final String DEFAULT_HAOS_HOST = "";
    public static final int DEFAULT_HAOS_PORT = 8765;
    public static final String DEFAULT_HEADUNIT_AP_HOST = "192.168.49.1";
    public static final String DEFAULT_HEADUNIT_LAN_HOST = "";
    public static final int DEFAULT_HEADUNIT_PORT = 8088;
    public static final long DEFAULT_MAX_LOG_STORE_BYTES = 4L * 1024L * 1024L; // 4 MiB
    public static final int DEFAULT_PERIODIC_LOG_SEC = 240;

    public static final class Secrets {
        public final String relayToken;
        public final String otaToken;
        public final String laptopHost;
        public final int laptopPort;
        public final String haosHost;
        public final int haosPort;
        public final String headunitApHost;
        public final String headunitLanHost;
        public final int headunitPort;
        public final String handsFreeMac;
        public final long maxLogStoreBytes;
        public final int periodicLogSec;

        public Secrets(
                String relayToken,
                String otaToken,
                String laptopHost,
                int laptopPort,
                String haosHost,
                int haosPort,
                String headunitApHost,
                String headunitLanHost,
                int headunitPort,
                String handsFreeMac,
                long maxLogStoreBytes,
                int periodicLogSec) {
            this.relayToken = relayToken;
            this.otaToken = otaToken;
            this.laptopHost = laptopHost;
            this.laptopPort = laptopPort;
            this.haosHost = haosHost;
            this.haosPort = haosPort;
            this.headunitApHost = headunitApHost;
            this.headunitLanHost = headunitLanHost;
            this.headunitPort = headunitPort;
            this.handsFreeMac = handsFreeMac;
            this.maxLogStoreBytes = maxLogStoreBytes;
            this.periodicLogSec = periodicLogSec;
        }
    }

    private final Context appCtx;
    private final SharedPreferences prefs;

    public CompanionConfig(Context context) {
        this.appCtx = context.getApplicationContext();
        this.prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public boolean isAutoLogCollectionEnabled() {
        return prefs.getBoolean(KEY_AUTO_LOG_ENABLED, DEFAULT_AUTO_LOG_ENABLED);
    }

    public void setAutoLogCollectionEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_AUTO_LOG_ENABLED, enabled).apply();
    }

    public boolean isPrioritizeCommsOverLogs() {
        return prefs.getBoolean(KEY_PRIORITIZE_COMMS, DEFAULT_PRIORITIZE_COMMS);
    }

    public void setPrioritizeCommsOverLogs(boolean enabled) {
        prefs.edit().putBoolean(KEY_PRIORITIZE_COMMS, enabled).apply();
    }

    public boolean isAutoHealHandsFreeEnabled() {
        return prefs.getBoolean(KEY_AUTO_HEAL_HFP, DEFAULT_AUTO_HEAL_HFP);
    }

    public void setAutoHealHandsFreeEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_AUTO_HEAL_HFP, enabled).apply();
    }

    public boolean isAutoHealAaCommsEnabled() {
        return prefs.getBoolean(KEY_AUTO_HEAL_AA, DEFAULT_AUTO_HEAL_AA);
    }

    public void setAutoHealAaCommsEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_AUTO_HEAL_AA, enabled).apply();
    }

    public int getCarGracePeriodSec() {
        return clampGrace(prefs.getInt(KEY_GRACE_PERIOD_SEC, DEFAULT_GRACE_PERIOD_SEC));
    }

    public void setCarGracePeriodSec(int seconds) {
        prefs.edit().putInt(KEY_GRACE_PERIOD_SEC, clampGrace(seconds)).apply();
    }

    public static int clampGrace(int sec) {
        if (sec < MIN_GRACE_PERIOD_SEC) return MIN_GRACE_PERIOD_SEC;
        if (sec > MAX_GRACE_PERIOD_SEC) return MAX_GRACE_PERIOD_SEC;
        return sec;
    }

    public JSONObject applyConfigPatch(JSONObject patch) {
        if (patch != null) {
            if (patch.has("auto_log_collection_enabled")) {
                setAutoLogCollectionEnabled(patch.optBoolean("auto_log_collection_enabled", DEFAULT_AUTO_LOG_ENABLED));
            }
            if (patch.has("prioritize_comms_over_logs")) {
                setPrioritizeCommsOverLogs(patch.optBoolean("prioritize_comms_over_logs", DEFAULT_PRIORITIZE_COMMS));
            }
            if (patch.has("auto_heal_handsfree_enabled")) {
                setAutoHealHandsFreeEnabled(patch.optBoolean("auto_heal_handsfree_enabled", DEFAULT_AUTO_HEAL_HFP));
            }
            if (patch.has("auto_heal_aa_comms_enabled")) {
                setAutoHealAaCommsEnabled(patch.optBoolean("auto_heal_aa_comms_enabled", DEFAULT_AUTO_HEAL_AA));
            }
            if (patch.has("car_grace_period_sec")) {
                setCarGracePeriodSec(patch.optInt("car_grace_period_sec", DEFAULT_GRACE_PERIOD_SEC));
            }
        }
        return toPublicJson();
    }

    public JSONObject toPublicJson() {
        Secrets s = loadSecrets();
        JSONObject j = new JSONObject();
        try {
            j.put("auto_log_collection_enabled", isAutoLogCollectionEnabled());
            j.put("auto_log_default", DEFAULT_AUTO_LOG_ENABLED);
            j.put("prioritize_comms_over_logs", isPrioritizeCommsOverLogs());
            j.put("ota_exempt_from_log_throttle", true);
            j.put("auto_heal_handsfree_enabled", isAutoHealHandsFreeEnabled());
            j.put("auto_heal_aa_comms_enabled", isAutoHealAaCommsEnabled());
            j.put("car_grace_period_sec", getCarGracePeriodSec());
            j.put("handsfree_mac", s.handsFreeMac);
            j.put("headunit_ap_endpoint", formatEndpoint(s.headunitApHost, s.headunitPort));
            j.put("headunit_lan_endpoint", formatEndpoint(s.headunitLanHost, s.headunitPort));
            j.put("laptop_fallback_endpoint", formatEndpoint(s.laptopHost, s.laptopPort));
            j.put("haos_endpoint", formatEndpoint(s.haosHost, s.haosPort));
            j.put("max_log_store_bytes", s.maxLogStoreBytes);
            j.put("relay_token_configured", s.relayToken.length() >= 16);
            j.put("ota_token_configured", s.otaToken.length() >= 16);
        } catch (Throwable ignored) {}
        return j;
    }

    private static final Object SECRETS_LOCK = new Object();

    public Secrets loadSecrets() {
        synchronized (SECRETS_LOCK) {
            return loadSecretsLocked();
        }
    }

    private Secrets loadSecretsLocked() {
        File f = new File(appCtx.getFilesDir(), SECRETS_FILE);
        if (!f.isFile()) {
            return new Secrets(
                    "", "",
                    DEFAULT_LAPTOP_HOST, DEFAULT_LAPTOP_PORT,
                    DEFAULT_HAOS_HOST, DEFAULT_HAOS_PORT,
                    DEFAULT_HEADUNIT_AP_HOST, DEFAULT_HEADUNIT_LAN_HOST, DEFAULT_HEADUNIT_PORT,
                    DEFAULT_HANDSFREE_MAC, DEFAULT_MAX_LOG_STORE_BYTES, DEFAULT_PERIODIC_LOG_SEC);
        }
        try {
            String raw = readTextFile(f);
            JSONObject obj = new JSONObject(raw);
            String relayTok = obj.optString("token", "").trim();
            String otaTok = obj.optString("ota_token", "").trim();
            String lapHost = nonEmpty(obj.optString("laptop_host", ""), DEFAULT_LAPTOP_HOST);
            int lapPort = clampPort(obj.optInt("laptop_port", DEFAULT_LAPTOP_PORT), DEFAULT_LAPTOP_PORT);
            String haHost = nonEmpty(obj.optString("haos_host", ""), DEFAULT_HAOS_HOST);
            int haPort = clampPort(obj.optInt("haos_port", DEFAULT_HAOS_PORT), DEFAULT_HAOS_PORT);
            String huAp = nonEmpty(obj.optString("headunit_ap_host", ""), DEFAULT_HEADUNIT_AP_HOST);
            String huLan = nonEmpty(obj.optString("headunit_lan_host", ""), DEFAULT_HEADUNIT_LAN_HOST);
            int huPort = clampPort(obj.optInt("headunit_port", DEFAULT_HEADUNIT_PORT), DEFAULT_HEADUNIT_PORT);
            String hfMac = nonEmpty(obj.optString("handsfree_mac", ""), DEFAULT_HANDSFREE_MAC);
            long maxStore = obj.optLong("max_store_bytes", DEFAULT_MAX_LOG_STORE_BYTES);
            if (maxStore < 512L * 1024L || maxStore > 16L * 1024L * 1024L) {
                maxStore = DEFAULT_MAX_LOG_STORE_BYTES;
            }
            int period = obj.optInt("periodic_pull_sec", DEFAULT_PERIODIC_LOG_SEC);
            if (period < 60) period = 60;
            if (period > 1800) period = 1800;
            return new Secrets(relayTok, otaTok, lapHost, lapPort, haHost, haPort,
                    huAp, huLan, huPort, hfMac, maxStore, period);
        } catch (Throwable t) {
            Log.w(TAG, "Failed reading relay_secrets.json: " + t.getMessage());
            return new Secrets(
                    "", "",
                    DEFAULT_LAPTOP_HOST, DEFAULT_LAPTOP_PORT,
                    DEFAULT_HAOS_HOST, DEFAULT_HAOS_PORT,
                    DEFAULT_HEADUNIT_AP_HOST, DEFAULT_HEADUNIT_LAN_HOST, DEFAULT_HEADUNIT_PORT,
                    DEFAULT_HANDSFREE_MAC, DEFAULT_MAX_LOG_STORE_BYTES, DEFAULT_PERIODIC_LOG_SEC);
        }
    }

    /**
     * Atomically persists endpoint and token settings to owner-only files/relay_secrets.json (0600).
     * Pass null for relayToken or otaToken to preserve the existing saved token unchanged.
     */
    public boolean saveSecrets(
            String relayTokenOrNull,
            String otaTokenOrNull,
            String laptopHost,
            int laptopPort,
            String haosHost,
            int haosPort,
            String headunitLanHost,
            String handsFreeMac) {
        synchronized (SECRETS_LOCK) {
            try {
                Secrets cur = loadSecretsLocked();
                String finalRelayTok = (relayTokenOrNull != null) ? relayTokenOrNull.trim() : cur.relayToken;
                String finalOtaTok = (otaTokenOrNull != null) ? otaTokenOrNull.trim() : cur.otaToken;
                String cleanMac = (handsFreeMac != null) ? handsFreeMac.trim().toUpperCase(java.util.Locale.US) : "";

                JSONObject obj = new JSONObject();
                obj.put("token", finalRelayTok);
                obj.put("ota_token", finalOtaTok);
                obj.put("laptop_host", laptopHost != null ? laptopHost.trim() : "");
                obj.put("laptop_port", clampPort(laptopPort, DEFAULT_LAPTOP_PORT));
                obj.put("haos_host", haosHost != null ? haosHost.trim() : "");
                obj.put("haos_port", clampPort(haosPort, DEFAULT_HAOS_PORT));
                obj.put("headunit_ap_host", cur.headunitApHost);
                obj.put("headunit_lan_host", headunitLanHost != null ? headunitLanHost.trim() : "");
                obj.put("headunit_port", cur.headunitPort);
                obj.put("handsfree_mac", cleanMac);
                obj.put("max_store_bytes", cur.maxLogStoreBytes);
                obj.put("periodic_pull_sec", cur.periodicLogSec);

                File dir = appCtx.getFilesDir();
                if (!dir.exists()) dir.mkdirs();
                File tmp = new File(dir, SECRETS_FILE + ".tmp");
                File dst = new File(dir, SECRETS_FILE);
                byte[] bytes = (obj.toString(2) + "\n").getBytes(StandardCharsets.UTF_8);
                FileOutputStream fos = new FileOutputStream(tmp, false);
                try {
                    fos.write(bytes);
                    fos.flush();
                    fos.getFD().sync();
                } finally {
                    fos.close();
                }
                tmp.setReadable(false, false);
                tmp.setReadable(true, true);
                tmp.setWritable(false, false);
                tmp.setWritable(true, true);
                if (!tmp.renameTo(dst)) {
                    if (dst.exists()) dst.delete();
                    if (!tmp.renameTo(dst)) {
                        tmp.delete();
                        return false;
                    }
                }
                dst.setReadable(false, false);
                dst.setReadable(true, true);
                dst.setWritable(false, false);
                dst.setWritable(true, true);
                return true;
            } catch (Throwable t) {
                Log.e(TAG, "Failed saving relay_secrets.json", t);
                return false;
            }
        }
    }

    public boolean clearTokens() {
        Secrets cur = loadSecrets();
        return saveSecrets("", "", cur.laptopHost, cur.laptopPort,
                cur.haosHost, cur.haosPort, cur.headunitLanHost, cur.handsFreeMac);
    }

    private static String formatEndpoint(String host, int port) {
        return (host != null && !host.isEmpty()) ? ("http://" + host + ":" + port) : "";
    }

    private static String nonEmpty(String s, String def) {
        if (s == null) return def;
        String t = s.trim();
        return t.isEmpty() ? def : t;
    }

    private static int clampPort(int p, int def) {
        return (p >= 1 && p <= 65535) ? p : def;
    }

    private static String readTextFile(File f) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }
}
