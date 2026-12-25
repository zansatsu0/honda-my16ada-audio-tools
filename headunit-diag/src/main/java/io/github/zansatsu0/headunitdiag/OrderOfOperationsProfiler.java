package io.github.zansatsu0.headunitdiag;

import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Passive & active Order-of-Operations Profiler for Honda MY16ADA Wireless AA.
 *
 * - Passively records exact monotonic readiness timestamps for every subsystem across boot & LP0 cycles.
 * - Actively runs non-disruptive readiness probes (WAA hook, AvAp amp/sources/mic, V4A, WAA service/AP,
 *   ap0/hostapd/dnsmasq/wlan0/TCP :5288, BT HFP vs A2DP, and strictly idle-gated ceiling mic 18->17 check).
 * - Evaluates out-of-order hazards and writes consolidated JSON reports to {@code /sdcard/waa-diag/}.
 * - Never writes or logs WPA2 PSKs or other secrets.
 */
public final class OrderOfOperationsProfiler {

    public static final String[] RECOMMENDED_SEQUENCE = new String[]{
            "ap0_netdev_up",
            "hostapd_alive",
            "dnsmasq_alive",
            "tcp_5288_listening",
            "wpp_rfcomm_bound",
            "aa_hook_alive",
            "avap_amp_ready",
            "aa_tcp_bridging",
            "aa_authenticated",
            "a2dp_severed",
            "aa_music_45_armed",
            "wlan0_scan_suppressed"
    };

    private final Context appCtx;
    private final DiagStorage storage;
    private final Object stateLock = new Object();

    private volatile boolean hasRoot = false;
    private int cycleId = 0;
    private String cycleType = "INIT";
    private long cycleOriginUptimeMs = SystemClock.elapsedRealtime();
    private long cycleOriginEpochMs = System.currentTimeMillis();
    private boolean lp0Suspended = false;

    // First-seen monotonic uptime_ms for each milestone in the current cycle
    private final Map<String, Long> milestoneUptimeMs = new LinkedHashMap<String, Long>();

    // Live broadcast-observed state (updated passively as broadcasts arrive)
    private boolean waaServiceSeen = false;
    private String waaSvcState = "UNKNOWN";
    private String waaSvcDetail = "";
    private String waaPeer = "";
    private boolean waaListening = false;
    private long waaRxBytes = 0L;
    private long waaTxBytes = 0L;
    private boolean waaApActive = false;
    private String waaApStatus = "";
    private String waaApSsid = "";
    private String waaApBssid = "";
    private int waaApChannel = -1;
    private int waaApClients = 0;
    private boolean waaApCarplayIe = false;
    private String waaBtState = "";

    private boolean hookSeen = false;
    private boolean hookAlive = false;
    private String hookAaState = "UNKNOWN";
    private boolean hookWirelessActive = false;
    private String hookMsg = "";
    private long lastHookReplyUptimeMs = 0L;

    private boolean ampSeen = false;
    private int ampVolume = -1;
    private boolean ampMute = false;
    private int ampBass = 0;
    private int ampMid = 0;
    private int ampTreble = 0;
    private int ampWoofer = 0;
    private int avapLastSource = -1;
    private int avapCurrentSource = -1;
    private int avapAa45Status = -1;
    private int avapMicMode = DiagContract.MIC_MODE_CLOSE;
    private boolean avapWirelessAa = false;
    private long lastAmpReplyUptimeMs = 0L;

    private boolean v4aSeen = false;
    private boolean v4aEnabled = false;
    private boolean v4aEqEnabled = false;
    private String v4aEqPreset = "";
    private String v4aOutVol = "";
    private long lastV4aReplyUptimeMs = 0L;

    private int lastBroadcastA2dpState = -1;
    private String lastProbeReason = "none";
    private long lastProbeEpochMs = 0L;
    private String lastIdleMicRoundtrip = "NOT_RUN";
    private String lastLoggedWaaServiceKey = "";

    // Kernel/system snapshot from last probe
    private String ap0Ip = "";
    private DiagCollector.PidStatus hostapdPid = new DiagCollector.PidStatus(-1, false);
    private DiagCollector.PidStatus dnsmasqPid = new DiagCollector.PidStatus(-1, false);
    private List<String> ap0Clients = new ArrayList<String>();
    private DiagCollector.Wlan0ScanInfo wlan0Info = new DiagCollector.Wlan0ScanInfo("", "UNKNOWN", "", -1, false);
    private boolean tcp5288Listening = false;
    private boolean tcp5288Established = false;
    private DiagCollector.BtSummary btSummary = new DiagCollector.BtSummary(false, false, 0, 0, false, "");

    private volatile String cachedStatusJson = "{}";
    private volatile String cachedOrderJson = "{}";

    public OrderOfOperationsProfiler(Context context, DiagStorage storage) {
        this.appCtx = context.getApplicationContext();
        this.storage = storage;
    }

    public void setHasRoot(boolean root) {
        this.hasRoot = root;
    }

    public boolean hasRoot() {
        return hasRoot;
    }

    public int getCycleId() {
        synchronized (stateLock) {
            return cycleId;
        }
    }

    public String getCachedStatusJson() {
        return cachedStatusJson;
    }

    public String getCachedOrderJson() {
        return cachedOrderJson;
    }

    public void startNewCycle(String type, String triggerAction) {
        long nowUp = SystemClock.elapsedRealtime();
        long nowEp = System.currentTimeMillis();
        int cid;
        synchronized (stateLock) {
            cycleId++;
            cid = cycleId;
            cycleType = type != null ? type : "CYCLE";
            cycleOriginUptimeMs = nowUp;
            cycleOriginEpochMs = nowEp;
            lp0Suspended = false;
            lastLoggedWaaServiceKey = "";
            milestoneUptimeMs.clear();
            milestoneUptimeMs.put("cycle_started", nowUp);
        }
        JSONObject ev = new JSONObject();
        try {
            ev.put("cycle_type", type);
            ev.put("trigger", triggerAction != null ? triggerAction : "");
        } catch (Throwable ignored) {}
        storage.appendTimelineEvent(cid, "CYCLE_START", "lifecycle", ev, hasRoot);
    }

    public void onLp0PreStop(String action) {
        int cid;
        synchronized (stateLock) {
            lp0Suspended = true;
            cid = cycleId;
        }
        JSONObject ev = new JSONObject();
        try {
            ev.put("action", action != null ? action : "");
            ev.put("was_wireless_active", hookWirelessActive);
            ev.put("was_bridging", "BRIDGING".equals(waaSvcState));
            ev.put("mic_mode", avapMicMode);
        } catch (Throwable ignored) {}
        storage.appendTimelineEvent(cid, "LP0_PRE_STOP", "power", ev, hasRoot);
        persistSnapshotOnly();
    }

    public void onBroadcastEvent(Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String act = intent.getAction();
        long nowUp = SystemClock.elapsedRealtime();
        int cid;
        boolean shouldLogTimeline = true;
        JSONObject ev = new JSONObject();

        synchronized (stateLock) {
            cid = cycleId;
            try {
                if (DiagContract.ACTION_WAA_SERVICE_STATE.equals(act)
                        || DiagContract.ACTION_WAA_AP_STATE.equals(act)) {
                    waaServiceSeen = true;
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_SVC_STATE)) {
                        waaSvcState = safeStr(intent.getStringExtra(DiagContract.EXTRA_WAA_SVC_STATE), waaSvcState);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_SVC_DETAIL)) {
                        waaSvcDetail = safeStr(intent.getStringExtra(DiagContract.EXTRA_WAA_SVC_DETAIL), waaSvcDetail);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_PEER)) {
                        waaPeer = safeStr(intent.getStringExtra(DiagContract.EXTRA_WAA_PEER), waaPeer);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_LISTENING)) {
                        waaListening = intent.getBooleanExtra(DiagContract.EXTRA_WAA_LISTENING, waaListening);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_RX_BYTES)) {
                        waaRxBytes = intent.getLongExtra(DiagContract.EXTRA_WAA_RX_BYTES, waaRxBytes);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_TX_BYTES)) {
                        waaTxBytes = intent.getLongExtra(DiagContract.EXTRA_WAA_TX_BYTES, waaTxBytes);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_AP_ACTIVE)) {
                        waaApActive = intent.getBooleanExtra(DiagContract.EXTRA_WAA_AP_ACTIVE, waaApActive);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_AP_STATUS)) {
                        waaApStatus = safeStr(intent.getStringExtra(DiagContract.EXTRA_WAA_AP_STATUS), waaApStatus);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_AP_SSID)) {
                        waaApSsid = safeStr(intent.getStringExtra(DiagContract.EXTRA_WAA_AP_SSID), waaApSsid);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_AP_BSSID)) {
                        waaApBssid = safeStr(intent.getStringExtra(DiagContract.EXTRA_WAA_AP_BSSID), waaApBssid);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_AP_CHANNEL)) {
                        waaApChannel = intent.getIntExtra(DiagContract.EXTRA_WAA_AP_CHANNEL, waaApChannel);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_AP_CLIENTS)) {
                        waaApClients = intent.getIntExtra(DiagContract.EXTRA_WAA_AP_CLIENTS, waaApClients);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_AP_CARPLAY_IE)) {
                        waaApCarplayIe = intent.getBooleanExtra(DiagContract.EXTRA_WAA_AP_CARPLAY_IE, waaApCarplayIe);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_BT_STATE)) {
                        waaBtState = safeStr(intent.getStringExtra(DiagContract.EXTRA_WAA_BT_STATE), waaBtState);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_HOOK_ALIVE)) {
                        hookAlive = intent.getBooleanExtra(DiagContract.EXTRA_WAA_HOOK_ALIVE, hookAlive);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_AA_STATE)) {
                        hookAaState = safeStr(intent.getStringExtra(DiagContract.EXTRA_WAA_AA_STATE), hookAaState);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_WAA_WIRELESS_ACTIVE)) {
                        hookWirelessActive = intent.getBooleanExtra(DiagContract.EXTRA_WAA_WIRELESS_ACTIVE, hookWirelessActive);
                    }
                    // Record milestone timestamps passively (note: PSK extra is intentionally NEVER read or stored)
                    if (waaApActive) recordMilestoneLocked("ap0_netdev_up", nowUp);
                    if (waaListening) recordMilestoneLocked("tcp_5288_listening", nowUp);
                    if (waaBtState.contains("4de17a00") || waaBtState.contains("BT Handshake")
                            || waaBtState.contains("BT sent") || waaBtState.contains("WPP channel active")) {
                        recordMilestoneLocked("wpp_rfcomm_bound", nowUp);
                    }
                    if ("BRIDGING".equals(waaSvcState)) {
                        recordMilestoneLocked("aa_tcp_bridging", nowUp);
                    }
                    if ("AUTHENTICATED".equals(hookAaState)) {
                        recordMilestoneLocked("aa_authenticated", nowUp);
                    }
                    ev.put("svc_state", waaSvcState);
                    ev.put("ap_active", waaApActive);
                    ev.put("ap_ssid", waaApSsid);
                    ev.put("ap_channel", waaApChannel);
                    ev.put("bt_state", waaBtState);
                    ev.put("listening", waaListening);

                    String serviceKey = waaSvcState + "|" + waaApActive + "|" + waaBtState
                            + "|" + waaApChannel + "|" + waaListening;
                    if (serviceKey.equals(lastLoggedWaaServiceKey)) {
                        shouldLogTimeline = false;
                    } else {
                        lastLoggedWaaServiceKey = serviceKey;
                    }
                } else if (DiagContract.ACTION_WAA_HOOK_STATE.equals(act)) {
                    hookSeen = true;
                    lastHookReplyUptimeMs = nowUp;
                    hookAlive = intent.getBooleanExtra(DiagContract.EXTRA_WAA_HOOK_ALIVE, hookAlive);
                    hookAaState = safeStr(intent.getStringExtra(DiagContract.EXTRA_WAA_AA_STATE), hookAaState);
                    hookWirelessActive = intent.getBooleanExtra(DiagContract.EXTRA_WAA_WIRELESS_ACTIVE, hookWirelessActive);
                    hookMsg = safeStr(intent.getStringExtra(DiagContract.EXTRA_WAA_HOOK_MSG), hookMsg);
                    if (hookAlive) recordMilestoneLocked("aa_hook_alive", nowUp);
                    if (hookWirelessActive) recordMilestoneLocked("aa_tcp_bridging", nowUp);
                    if ("AUTHENTICATED".equals(hookAaState)) recordMilestoneLocked("aa_authenticated", nowUp);
                    ev.put("hook_alive", hookAlive);
                    ev.put("aa_state", hookAaState);
                    ev.put("wireless_active", hookWirelessActive);
                    ev.put("msg", hookMsg);
                } else if (DiagContract.ACTION_AMP_STATE.equals(act)) {
                    ampSeen = true;
                    lastAmpReplyUptimeMs = nowUp;
                    ampVolume = intent.getIntExtra(DiagContract.EXTRA_VOLUME, ampVolume);
                    ampMute = intent.getBooleanExtra(DiagContract.EXTRA_MUTE, ampMute);
                    ampBass = intent.getIntExtra(DiagContract.EXTRA_BASS, ampBass);
                    ampMid = intent.getIntExtra(DiagContract.EXTRA_MID, ampMid);
                    ampTreble = intent.getIntExtra(DiagContract.EXTRA_TREBLE, ampTreble);
                    ampWoofer = intent.getIntExtra(DiagContract.EXTRA_WOOFER, ampWoofer);
                    if (intent.hasExtra(DiagContract.EXTRA_AVAP_LAST_SOURCE)) {
                        avapLastSource = intent.getIntExtra(DiagContract.EXTRA_AVAP_LAST_SOURCE, avapLastSource);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_AVAP_CURRENT_SOURCE)) {
                        avapCurrentSource = intent.getIntExtra(DiagContract.EXTRA_AVAP_CURRENT_SOURCE, avapCurrentSource);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_AVAP_AA45_STATUS)) {
                        avapAa45Status = intent.getIntExtra(DiagContract.EXTRA_AVAP_AA45_STATUS, avapAa45Status);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_AVAP_MIC_MODE)) {
                        avapMicMode = intent.getIntExtra(DiagContract.EXTRA_AVAP_MIC_MODE, avapMicMode);
                    }
                    if (intent.hasExtra(DiagContract.EXTRA_AVAP_WIRELESS_AA)) {
                        avapWirelessAa = intent.getBooleanExtra(DiagContract.EXTRA_AVAP_WIRELESS_AA, avapWirelessAa);
                    }
                    recordMilestoneLocked("avap_amp_ready", nowUp);
                    if (avapLastSource == DiagContract.SOURCE_AA_MUSIC
                            && (avapAa45Status == DiagContract.PLAY_STATUS_PLAYING || avapAa45Status == -1)) {
                        recordMilestoneLocked("aa_music_45_armed", nowUp);
                    }
                    ev.put("volume", ampVolume);
                    ev.put("mute", ampMute);
                    ev.put("last_source", avapLastSource);
                    ev.put("current_source", avapCurrentSource);
                    ev.put("aa45_status", avapAa45Status);
                    ev.put("mic_mode", avapMicMode);
                } else if (DiagContract.ACTION_SET_AA_MIC.equals(act)) {
                    boolean open = intent.getBooleanExtra(DiagContract.EXTRA_AA_MIC_OPEN, false);
                    avapMicMode = open ? DiagContract.MIC_MODE_OPEN : DiagContract.MIC_MODE_CLOSE;
                    ev.put("mic_open", open);
                    ev.put("mic_mode", avapMicMode);
                } else if (DiagContract.ACTION_V4A_STATE.equals(act)) {
                    v4aSeen = true;
                    lastV4aReplyUptimeMs = nowUp;
                    v4aEnabled = intent.getBooleanExtra(DiagContract.V4A_ENABLE, v4aEnabled);
                    v4aEqEnabled = intent.getBooleanExtra(DiagContract.V4A_EQ_ENABLE, v4aEqEnabled);
                    v4aEqPreset = safeStr(intent.getStringExtra(DiagContract.V4A_EQ_PRESET), v4aEqPreset);
                    v4aOutVol = safeStr(intent.getStringExtra(DiagContract.V4A_OUTVOL), v4aOutVol);
                    recordMilestoneLocked("v4a_ready", nowUp);
                    ev.put("v4a_enabled", v4aEnabled);
                    ev.put("v4a_eq", v4aEqEnabled);
                } else if ("android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED".equals(act)) {
                    int st = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                    lastBroadcastA2dpState = st;
                    if (st == BluetoothProfile.STATE_DISCONNECTED && hookWirelessActive) {
                        recordMilestoneLocked("a2dp_severed", nowUp);
                    }
                    ev.put("a2dp_state", DiagCollector.btProfileStateName(st));
                } else {
                    ev.put("action", act);
                }
            } catch (Throwable ignored) {}
        }

        if (shouldLogTimeline) {
            storage.appendTimelineEvent(cid, act, "broadcast", ev, hasRoot);
        }
    }

    public boolean isStreamingOrBridgingActive() {
        boolean active;
        synchronized (stateLock) {
            active = hookWirelessActive || "BRIDGING".equals(waaSvcState) || tcp5288Established;
        }
        if (active) return true;
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null && am.isMusicActive()) {
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * Executes a full non-disruptive active readiness probe + focused logcat capture and writes
     * latest_status.json, order_of_operations.json, focused_logcat.log, and timeline.jsonl.
     * When {@code triggerReason} is {@code "heartbeat_60s"} while AA/audio streaming is active,
     * switches to a zero-shell passive snapshot to avoid any su/logcat/wpa_cli jitter during playback.
     * Must be called off the main thread.
     */
    public String runActiveProbe(String triggerReason, boolean allowIdleMicTest) {
        long startUp = SystemClock.elapsedRealtime();

        if ("heartbeat_60s".equals(triggerReason)) {
            boolean tcpListenFast = DiagCollector.isTcpPortInState(DiagContract.WAA_TCP_PORT, "0A");
            boolean tcpEstabFast = DiagCollector.isTcpPortInState(DiagContract.WAA_TCP_PORT, "01");
            if (tcpEstabFast || isStreamingOrBridgingActive()) {
                long nowUp = SystemClock.elapsedRealtime();
                long nowEp = System.currentTimeMillis();
                int cid;
                String svcStateSnap;
                boolean hookWirelessSnap;
                synchronized (stateLock) {
                    cid = cycleId;
                    tcp5288Listening = tcpListenFast;
                    tcp5288Established = tcpEstabFast;
                    lastProbeReason = triggerReason;
                    lastProbeEpochMs = nowEp;
                    svcStateSnap = waaSvcState;
                    hookWirelessSnap = hookWirelessActive;
                    if (tcp5288Listening || waaListening) recordMilestoneLocked("tcp_5288_listening", nowUp);
                    if (tcp5288Established || "BRIDGING".equals(waaSvcState) || hookWirelessActive) {
                        recordMilestoneLocked("aa_tcp_bridging", nowUp);
                    }
                }
                String statusJson = buildLatestStatusJson();
                String orderJson = buildOrderReportJson();
                cachedStatusJson = statusJson;
                cachedOrderJson = orderJson;
                storage.writeTextArtifact(DiagContract.FILE_LATEST_STATUS, statusJson, false);
                storage.writeTextArtifact(DiagContract.FILE_ORDER_REPORT, orderJson, false);

                JSONObject probeEv = new JSONObject();
                try {
                    probeEv.put("reason", triggerReason);
                    probeEv.put("mode", "passive_streaming_guard");
                    probeEv.put("duration_ms", SystemClock.elapsedRealtime() - startUp);
                    probeEv.put("tcp_5288_listen", tcpListenFast);
                    probeEv.put("tcp_5288_estab", tcpEstabFast);
                    probeEv.put("waa_svc_state", svcStateSnap);
                    probeEv.put("hook_wireless_active", hookWirelessSnap);
                } catch (Throwable ignored) {}
                storage.appendTimelineEvent(cid, "PROBE_COMPLETE", "profiler", probeEv, false);
                notifyUiUpdated();
                return orderJson;
            }
        }

        boolean rootNow = ShellRunner.checkRoot();
        hasRoot = rootNow;
        storage.syncFallbackToPublicIfReady(rootNow);

        // 1. Fire safe, non-disruptive broadcast queries to all cooperating components
        sendSafeBroadcastQueries(rootNow);

        // 2. Give receivers ~550ms to reply while we gather kernel/proc/net telemetry
        String ap0 = DiagCollector.getInterfaceIp("ap0");
        DiagCollector.PidStatus hostapd = DiagCollector.readPidAlive(
                rootNow, DiagContract.WAA_FILES_DIR + "/waa_hostapd.pid", "hostapd");
        DiagCollector.PidStatus dnsmasq = DiagCollector.readPidAlive(
                rootNow, DiagContract.WAA_FILES_DIR + "/waa_dnsmasq.pid", "dnsmasq");
        List<String> clients = DiagCollector.readAp0ClientIps(rootNow);
        DiagCollector.Wlan0ScanInfo wlan0 = DiagCollector.queryWlan0ScanInfo(rootNow);
        boolean tcpListen = DiagCollector.isTcpPortInState(DiagContract.WAA_TCP_PORT, "0A");
        boolean tcpEstab = DiagCollector.isTcpPortInState(DiagContract.WAA_TCP_PORT, "01");
        DiagCollector.BtSummary bt = DiagCollector.queryBtSummary(appCtx, rootNow);

        long elapsed = SystemClock.elapsedRealtime() - startUp;
        if (elapsed < 550L) {
            try { Thread.sleep(550L - elapsed); } catch (InterruptedException ignored) {}
        }

        // 3. Optional strictly-gated idle ceiling-mic 18->17 round-trip verification
        String micTestResult = maybeRunSafeIdleMicRoundtrip(allowIdleMicTest);

        // 4. Update state snapshot & milestone timestamps
        long nowUp = SystemClock.elapsedRealtime();
        long nowEp = System.currentTimeMillis();
        int cid;
        synchronized (stateLock) {
            cid = cycleId;
            ap0Ip = ap0;
            hostapdPid = hostapd;
            dnsmasqPid = dnsmasq;
            ap0Clients = clients;
            wlan0Info = wlan0;
            tcp5288Listening = tcpListen;
            tcp5288Established = tcpEstab;
            btSummary = bt;
            lastProbeReason = triggerReason != null ? triggerReason : "probe";
            lastProbeEpochMs = nowEp;
            lastIdleMicRoundtrip = micTestResult;

            if (!ap0Ip.isEmpty()) recordMilestoneLocked("ap0_netdev_up", nowUp);
            if (hostapdPid.alive) recordMilestoneLocked("hostapd_alive", nowUp);
            if (dnsmasqPid.alive) recordMilestoneLocked("dnsmasq_alive", nowUp);
            if (tcp5288Listening || waaListening) recordMilestoneLocked("tcp_5288_listening", nowUp);
            if (btSummary.wpp4de17a00Detected
                    || waaBtState.contains("4de17a00")
                    || waaBtState.contains("WPP channel active")) {
                recordMilestoneLocked("wpp_rfcomm_bound", nowUp);
            }
            if (tcp5288Established || "BRIDGING".equals(waaSvcState) || hookWirelessActive) {
                recordMilestoneLocked("aa_tcp_bridging", nowUp);
            }
            if ("AUTHENTICATED".equals(hookAaState)) {
                recordMilestoneLocked("aa_authenticated", nowUp);
            }
            if (hookWirelessActive && btSummary.a2dpState == BluetoothProfile.STATE_DISCONNECTED) {
                recordMilestoneLocked("a2dp_severed", nowUp);
            }
            if (avapLastSource == DiagContract.SOURCE_AA_MUSIC
                    && (avapAa45Status == DiagContract.PLAY_STATUS_PLAYING || avapAa45Status == -1)) {
                recordMilestoneLocked("aa_music_45_armed", nowUp);
            }
            if (wlan0Info.scanSuppressed) {
                recordMilestoneLocked("wlan0_scan_suppressed", nowUp);
            }
        }

        // 5. Capture focused project logcat + incremental rolling non-TelemaApp session logcat
        String focusedLog = DiagCollector.captureFocusedLogcat(rootNow, 350);
        storage.writeTextArtifact(DiagContract.FILE_FOCUSED_LOGCAT, focusedLog, rootNow);
        DiagInspector.captureSessionLogcatIncremental(storage, rootNow);

        // 6. Build and atomically persist latest_status.json + order_of_operations.json + timeline event
        String statusJson = buildLatestStatusJson();
        String orderJson = buildOrderReportJson();
        cachedStatusJson = statusJson;
        cachedOrderJson = orderJson;

        storage.writeTextArtifact(DiagContract.FILE_LATEST_STATUS, statusJson, rootNow);
        storage.writeTextArtifact(DiagContract.FILE_ORDER_REPORT, orderJson, rootNow);

        JSONObject probeEv = new JSONObject();
        try {
            probeEv.put("reason", lastProbeReason);
            probeEv.put("duration_ms", SystemClock.elapsedRealtime() - startUp);
            probeEv.put("ap0_ip", ap0Ip);
            probeEv.put("hostapd_alive", hostapdPid.alive);
            probeEv.put("dnsmasq_alive", dnsmasqPid.alive);
            probeEv.put("tcp_5288_listen", tcp5288Listening);
            probeEv.put("tcp_5288_estab", tcp5288Established);
            probeEv.put("hook_alive", hookAlive);
            probeEv.put("aa_state", hookAaState);
            probeEv.put("avap_last_source", avapLastSource);
            probeEv.put("mic_mode", avapMicMode);
            probeEv.put("idle_mic_roundtrip", lastIdleMicRoundtrip);
        } catch (Throwable ignored) {}
        storage.appendTimelineEvent(cid, "PROBE_COMPLETE", "profiler", probeEv, rootNow);

        notifyUiUpdated();
        return orderJson;
    }

    public void persistSnapshotOnly() {
        String statusJson = buildLatestStatusJson();
        String orderJson = buildOrderReportJson();
        cachedStatusJson = statusJson;
        cachedOrderJson = orderJson;
        storage.writeTextArtifact(DiagContract.FILE_LATEST_STATUS, statusJson, hasRoot);
        storage.writeTextArtifact(DiagContract.FILE_ORDER_REPORT, orderJson, hasRoot);
        notifyUiUpdated();
    }

    private void sendSafeBroadcastQueries(boolean rootNow) {
        try {
            Intent qHook = new Intent(DiagContract.ACTION_WAA_QUERY_HOOK);
            qHook.setPackage(DiagContract.TARGET_AA_PACKAGE);
            appCtx.sendBroadcast(qHook);
        } catch (Throwable t) {
            Log.w(DiagContract.LOG_TAG, "QUERY_HOOK send error: " + t.getMessage());
        }
        try {
            appCtx.sendBroadcast(new Intent(DiagContract.ACTION_GET_AMP));
        } catch (Throwable t) {
            Log.w(DiagContract.LOG_TAG, "GET_AMP send error: " + t.getMessage());
        }
        try {
            appCtx.sendBroadcast(new Intent(DiagContract.ACTION_GET_V4A));
        } catch (Throwable t) {
            Log.w(DiagContract.LOG_TAG, "GET_V4A send error: " + t.getMessage());
        }
        try {
            Intent qAp = new Intent(DiagContract.ACTION_WAA_QUERY_AP);
            qAp.setPackage(DiagContract.WAA_PACKAGE);
            qAp.putExtra(DiagContract.EXTRA_WAA_ENSURE_AP, false);
            appCtx.sendBroadcast(qAp);
        } catch (Throwable t) {
            Log.w(DiagContract.LOG_TAG, "QUERY_AP send error: " + t.getMessage());
        }
        if (rootNow) {
            // Non-disruptive fallback query to WirelessAaService if signature permission isn't granted
            ShellRunner.run(true,
                    "am startservice -n " + DiagContract.WAA_PACKAGE + "/" + DiagContract.WAA_SERVICE_CLASS
                            + " -a " + DiagContract.ACTION_WAA_SVC_QUERY_STATE + " >/dev/null 2>&1",
                    256);
        }
    }

    private String maybeRunSafeIdleMicRoundtrip(boolean allowIdleMicTest) {
        if (!allowIdleMicTest) return "SKIPPED_DISABLED";
        boolean activeSession;
        boolean ampOk;
        int lastSrc;
        synchronized (stateLock) {
            activeSession = hookWirelessActive || tcp5288Established || "BRIDGING".equals(waaSvcState) || lp0Suspended;
            ampOk = ampSeen;
            lastSrc = avapLastSource;
        }
        if (activeSession) return "SKIPPED_AA_ACTIVE";
        if (!ampOk) return "SKIPPED_NO_AMP_BRIDGE";
        if (DiagCollector.isExternalHardwareSource(lastSrc)) return "SKIPPED_HW_TUNER";

        AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            if (am.getMode() != AudioManager.MODE_NORMAL || am.isMusicActive()) {
                return "SKIPPED_AUDIO_BUSY";
            }
        }
        try {
            Intent open = new Intent(DiagContract.ACTION_SET_AA_MIC);
            open.putExtra(DiagContract.EXTRA_AA_MIC_OPEN, true);
            appCtx.sendBroadcast(open);
            Thread.sleep(80L);

            Intent close = new Intent(DiagContract.ACTION_SET_AA_MIC);
            close.putExtra(DiagContract.EXTRA_AA_MIC_OPEN, false);
            appCtx.sendBroadcast(close);
            Thread.sleep(80L);

            appCtx.sendBroadcast(new Intent(DiagContract.ACTION_GET_AMP));
            Thread.sleep(160L);

            synchronized (stateLock) {
                return (avapMicMode == DiagContract.MIC_MODE_CLOSE) ? "PASS_18_TO_17" : ("WARN_MIC_" + avapMicMode);
            }
        } catch (Throwable t) {
            // Always send safety CLOSE(17) on error
            try {
                Intent close = new Intent(DiagContract.ACTION_SET_AA_MIC);
                close.putExtra(DiagContract.EXTRA_AA_MIC_OPEN, false);
                appCtx.sendBroadcast(close);
            } catch (Throwable ignored) {}
            return "ERROR:" + t.getMessage();
        }
    }

    private void recordMilestoneLocked(String name, long uptimeMs) {
        if (!milestoneUptimeMs.containsKey(name)) {
            milestoneUptimeMs.put(name, uptimeMs);
        }
    }

    private String buildLatestStatusJson() {
        JSONObject root = new JSONObject();
        synchronized (stateLock) {
            try {
                long nowEp = System.currentTimeMillis();
                root.put("schema_version", DiagContract.VERSION_NAME);
                root.put("timestamp_iso", DiagStorage.formatIsoUtc(nowEp));
                root.put("epoch_ms", nowEp);
                root.put("uptime_ms", SystemClock.elapsedRealtime());
                root.put("cycle_id", cycleId);
                root.put("cycle_type", cycleType);
                root.put("lp0_suspended", lp0Suspended);
                root.put("has_root", hasRoot);
                root.put("storage_dir", storage.getActiveDirPath());
                root.put("sdcard_public_synced", storage.isUsingPublicDir());
                root.put("last_probe_reason", lastProbeReason);
                root.put("last_probe_epoch_ms", lastProbeEpochMs);
                root.put("idle_mic_roundtrip", lastIdleMicRoundtrip);

                JSONObject dev = new JSONObject();
                dev.put("manufacturer", Build.MANUFACTURER);
                dev.put("model", Build.MODEL);
                dev.put("android_release", Build.VERSION.RELEASE);
                dev.put("sdk_int", Build.VERSION.SDK_INT);
                dev.put("primary_ip", DiagCollector.getPrimaryIp());
                dev.put("adb_tcp_port", DiagCollector.getAdbTcpPort());
                dev.put("ipv4_interfaces", DiagCollector.toJsonArray(DiagCollector.getLocalIpv4Addresses()));
                root.put("device", dev);

                JSONObject ap = new JSONObject();
                ap.put("ap0_ip", ap0Ip);
                ap.put("ap0_up", !ap0Ip.isEmpty());
                ap.put("hostapd_pid", hostapdPid.pid);
                ap.put("hostapd_alive", hostapdPid.alive);
                ap.put("dnsmasq_pid", dnsmasqPid.pid);
                ap.put("dnsmasq_alive", dnsmasqPid.alive);
                ap.put("ssid", waaApSsid);
                ap.put("bssid", waaApBssid);
                ap.put("channel", waaApChannel);
                ap.put("carplay_ie", waaApCarplayIe);
                ap.put("service_ap_active", waaApActive);
                ap.put("service_ap_status", waaApStatus);
                ap.put("leased_clients_count", Math.max(waaApClients, ap0Clients.size()));
                ap.put("leased_clients", DiagCollector.toJsonArray(ap0Clients));
                root.put("ap0_5ghz", ap);

                JSONObject wlan = new JSONObject();
                wlan.put("ip", wlan0Info.ip);
                wlan.put("wpa_state", wlan0Info.wpaState);
                wlan.put("ssid", wlan0Info.ssid);
                wlan.put("scan_interval_sec", wlan0Info.scanIntervalSec);
                wlan.put("scan_suppressed", wlan0Info.scanSuppressed);
                root.put("wlan0", wlan);

                JSONObject bt = new JSONObject();
                bt.put("adapter_present", btSummary.adapterPresent);
                bt.put("adapter_enabled", btSummary.adapterEnabled);
                bt.put("a2dp_state", DiagCollector.btProfileStateName(btSummary.a2dpState));
                bt.put("hfp_headset_state", DiagCollector.btProfileStateName(btSummary.headsetState));
                bt.put("last_broadcast_a2dp_state", lastBroadcastA2dpState >= 0
                        ? DiagCollector.btProfileStateName(lastBroadcastA2dpState) : "NONE");
                bt.put("wpp_4de17a00_detected", btSummary.wpp4de17a00Detected
                        || waaBtState.contains("4de17a00") || waaBtState.contains("WPP"));
                bt.put("waa_bt_status", waaBtState);
                root.put("bluetooth", bt);

                JSONObject waa = new JSONObject();
                waa.put("service_seen", waaServiceSeen);
                waa.put("svc_state", waaSvcState);
                waa.put("svc_detail", waaSvcDetail);
                waa.put("active_peer", waaPeer);
                waa.put("tcp_5288_listening", tcp5288Listening || waaListening);
                waa.put("tcp_5288_established", tcp5288Established);
                waa.put("rx_bytes", waaRxBytes);
                waa.put("tx_bytes", waaTxBytes);
                root.put("waa_service", waa);

                JSONObject hook = new JSONObject();
                hook.put("hook_seen", hookSeen);
                hook.put("hook_alive", hookAlive);
                hook.put("aa_state", hookAaState);
                hook.put("wireless_active", hookWirelessActive);
                hook.put("hook_msg", hookMsg);
                hook.put("last_reply_uptime_ms", lastHookReplyUptimeMs);
                root.put("aa_hook", hook);

                JSONObject avap = new JSONObject();
                avap.put("amp_seen", ampSeen);
                avap.put("volume", ampVolume);
                avap.put("mute", ampMute);
                avap.put("bass", ampBass);
                avap.put("mid", ampMid);
                avap.put("treble", ampTreble);
                avap.put("woofer", ampWoofer);
                avap.put("last_source", avapLastSource);
                avap.put("last_source_name", DiagCollector.avapSourceName(avapLastSource));
                avap.put("current_source", avapCurrentSource);
                avap.put("current_source_name", DiagCollector.avapSourceName(avapCurrentSource));
                avap.put("aa45_play_status", avapAa45Status);
                avap.put("ceiling_mic_mode", avapMicMode);
                avap.put("ceiling_mic_state", avapMicMode == DiagContract.MIC_MODE_OPEN ? "OPEN(18)" : "CLOSE(17)");
                avap.put("wireless_aa_flag", avapWirelessAa);
                avap.put("last_reply_uptime_ms", lastAmpReplyUptimeMs);
                root.put("avap_amp", avap);

                JSONObject v4a = new JSONObject();
                v4a.put("seen", v4aSeen);
                v4a.put("enabled", v4aEnabled);
                v4a.put("eq_enabled", v4aEqEnabled);
                v4a.put("eq_preset", v4aEqPreset);
                v4a.put("out_vol", v4aOutVol);
                v4a.put("last_reply_uptime_ms", lastV4aReplyUptimeMs);
                root.put("viper4android", v4a);

                root.put("audio_manager", DiagCollector.buildAudioManagerJson(appCtx));
                return root.toString(2);
            } catch (Throwable t) {
                return "{\"error\":\"" + t.getMessage() + "\"}";
            }
        }
    }

    private String buildOrderReportJson() {
        JSONObject root = new JSONObject();
        synchronized (stateLock) {
            try {
                root.put("schema_version", DiagContract.VERSION_NAME);
                root.put("timestamp_iso", DiagStorage.formatIsoUtc(System.currentTimeMillis()));
                root.put("cycle_id", cycleId);
                root.put("cycle_type", cycleType);
                root.put("cycle_origin_iso", DiagStorage.formatIsoUtc(cycleOriginEpochMs));
                root.put("cycle_origin_uptime_ms", cycleOriginUptimeMs);
                root.put("last_probe_reason", lastProbeReason);
                root.put("idle_mic_roundtrip", lastIdleMicRoundtrip);

                // Observed readiness milestones sorted by monotonic uptime_ms
                List<Map.Entry<String, Long>> sorted =
                        new ArrayList<Map.Entry<String, Long>>(milestoneUptimeMs.entrySet());
                Collections.sort(sorted, new Comparator<Map.Entry<String, Long>>() {
                    @Override
                    public int compare(Map.Entry<String, Long> a, Map.Entry<String, Long> b) {
                        long av = a.getValue().longValue();
                        long bv = b.getValue().longValue();
                        return av < bv ? -1 : (av > bv ? 1 : 0);
                    }
                });

                JSONArray observedOrder = new JSONArray();
                JSONObject milestonesObj = new JSONObject();
                long prevUp = cycleOriginUptimeMs;
                for (int i = 0; i < sorted.size(); i++) {
                    Map.Entry<String, Long> e = sorted.get(i);
                    long up = e.getValue().longValue();
                    observedOrder.put(e.getKey());
                    JSONObject m = new JSONObject();
                    m.put("uptime_ms", up);
                    m.put("delta_from_origin_ms", up - cycleOriginUptimeMs);
                    m.put("delta_from_prev_ms", Math.max(0L, up - prevUp));
                    milestonesObj.put(e.getKey(), m);
                    prevUp = up;
                }
                root.put("observed_order", observedOrder);
                root.put("milestones", milestonesObj);

                // Evaluate out-of-order hazards & live defects
                JSONArray hazards = new JSONArray();
                if (!ap0Ip.isEmpty() && !hostapdPid.alive) {
                    hazards.put(makeHazard("CRITICAL", "HOSTAPD_DEAD_WITH_STALE_AP0_IP",
                            "ap0 holds IPv4 " + ap0Ip + " while waa_hostapd.pid is dead (post-LP0 wedge risk)"));
                }
                if (isBeforeLocked("wpp_rfcomm_bound", "ap0_netdev_up")
                        || isBeforeLocked("wpp_rfcomm_bound", "hostapd_alive")) {
                    hazards.put(makeHazard("HIGH", "WPP_BOUND_BEFORE_AP0_READY",
                            "WPP RFCOMM 4de17a00 advertised before ap0 + hostapd were live"));
                }
                if ((btSummary.wpp4de17a00Detected || waaBtState.contains("4de17a00"))
                        && !(tcp5288Listening || waaListening)) {
                    hazards.put(makeHazard("HIGH", "TCP_5288_NOT_LISTENING_WITH_WPP_UP",
                            "WPP RFCOMM ready while TCP :5288 listener is down"));
                }
                if (hookWirelessActive && btSummary.a2dpState == BluetoothProfile.STATE_CONNECTED) {
                    hazards.put(makeHazard("HIGH", "A2DP_STILL_CONNECTED_DURING_AA",
                            "Bluetooth A2DP connected during active Wireless AA (risks Android 13 AVRCP PAUSE)"));
                }
                if (hookWirelessActive && btSummary.adapterEnabled
                        && btSummary.headsetState == BluetoothProfile.STATE_DISCONNECTED) {
                    hazards.put(makeHazard("MEDIUM", "HFP_LOST_DURING_AA",
                            "Bluetooth HFP/Headset disconnected during active Wireless AA"));
                }
                if (isBeforeLocked("aa_music_45_armed", "a2dp_severed")) {
                    hazards.put(makeHazard("HIGH", "ARM_45_BEFORE_A2DP_SEVERED",
                            "SOURCE_AA_MUSIC(45) armed prior to A2DP sever (risks AvApService BTAudio transition race)"));
                }
                if (hookWirelessActive && "LIMITED_CONNECTION".equals(hookAaState)) {
                    hazards.put(makeHazard("CRITICAL", "AA_LIMITED_CONNECTION",
                            "Honda StateManager dropped to LIMITED_CONNECTION during wireless AA"));
                }
                if ((tcp5288Established || "BRIDGING".equals(waaSvcState))
                        && wlan0Info.ip.isEmpty() && !wlan0Info.scanSuppressed) {
                    hazards.put(makeHazard("HIGH", "WLAN0_SCAN_UNSUPPRESSED_DURING_BRIDGE",
                            "Active ap0 bridge with unassociated wlan0 scanning unsuppressed (risks 60s reason=3 deauth)"));
                }
                if (avapMicMode == DiagContract.MIC_MODE_OPEN && !hookWirelessActive) {
                    hazards.put(makeHazard("HIGH", "CEILING_MIC_STUCK_OPEN",
                            "RS-485 ceiling mic mux remained OPEN(18) while AA session is inactive"));
                }
                if (!hookSeen && !"INIT".equals(cycleType)) {
                    hazards.put(makeHazard("MEDIUM", "AA_HOOK_UNRESPONSIVE",
                            "No ACTION_WAA_HOOK_STATE response received from Honda AndroidAutoService"));
                }
                if (!ampSeen && !"INIT".equals(cycleType)) {
                    hazards.put(makeHazard("MEDIUM", "AVAP_BRIDGE_UNRESPONSIVE",
                            "No ACTION_AMP_STATE response received from Honda AvApService"));
                }

                root.put("hazard_count", hazards.length());
                root.put("hazards", hazards);
                root.put("status", hazards.length() == 0 ? "HEALTHY" : "HAZARDS_DETECTED");

                JSONArray rec = new JSONArray();
                for (int i = 0; i < RECOMMENDED_SEQUENCE.length; i++) {
                    rec.put(RECOMMENDED_SEQUENCE[i]);
                }
                root.put("recommended_optimal_sequence", rec);
                return root.toString(2);
            } catch (Throwable t) {
                return "{\"error\":\"" + t.getMessage() + "\"}";
            }
        }
    }

    private boolean isBeforeLocked(String first, String second) {
        Long a = milestoneUptimeMs.get(first);
        Long b = milestoneUptimeMs.get(second);
        return a != null && b != null && a.longValue() < b.longValue();
    }

    private static JSONObject makeHazard(String severity, String code, String detail) throws Exception {
        JSONObject h = new JSONObject();
        h.put("severity", severity);
        h.put("code", code);
        h.put("detail", detail);
        return h;
    }

    private void notifyUiUpdated() {
        try {
            Intent upd = new Intent(DiagContract.ACTION_DIAG_UPDATED);
            upd.setPackage(appCtx.getPackageName());
            appCtx.sendBroadcast(upd);
        } catch (Throwable ignored) {}
    }

    private static String safeStr(String val, String fallback) {
        return val != null ? val : (fallback != null ? fallback : "");
    }
}
