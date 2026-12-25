package io.github.zansatsu0.my16adacompanion;

import android.Manifest;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.Network;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.telephony.PhoneStateListener;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Monitors & actively auto-heals head-unit <-> phone Hands-Free (BT HFP/SCO),
 * Android Auto 5 GHz projection, and audio routing health, and arbitrates the
 * comms-over-logs priority gate + adjustable car connection grace period (default 30 s).
 */
public final class CommsHealthManager {
    private static final String TAG = "MY16ADA-Health";

    public interface CallEndListener {
        void onCallEnded(boolean wasAnswered, boolean hadEarpieceDrop);
    }

    public interface CarPresenceListener {
        void onHandsFreeConnected(String deviceLabel);
        void onHandsFreeDisconnected();
    }

    public static final class LogGateDecision {
        public final boolean allowed;
        public final boolean throttled;
        public final String reason;
        public final int graceRemainingSec;

        public LogGateDecision(boolean allowed, boolean throttled, String reason, int graceRemainingSec) {
            this.allowed = allowed;
            this.throttled = throttled;
            this.reason = reason;
            this.graceRemainingSec = graceRemainingSec;
        }

        public JSONObject toJson() {
            JSONObject j = new JSONObject();
            try {
                j.put("allowed", allowed);
                j.put("throttled", throttled);
                j.put("reason", reason);
                j.put("grace_remaining_sec", graceRemainingSec);
            } catch (Throwable ignored) {}
            return j;
        }
    }

    private final Context appCtx;
    private final CompanionConfig config;
    private final AudioManager audioManager;
    private final TelephonyManager telephonyManager;
    private final BluetoothAdapter btAdapter;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService callExec = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService sched = Executors.newSingleThreadScheduledExecutor();
    private final Object historyLock = new Object();
    private final Deque<String> healHistory = new ArrayDeque<String>(36);

    private volatile CallEndListener callEndListener;
    private volatile CarPresenceListener carPresenceListener;
    private volatile Network activeCarWifiNet;
    private volatile boolean onCarAp = false;
    private volatile long carApDetectedElapsedMs = 0L;
    private volatile int wifiRssiDbm = 0;
    private volatile int wifiLinkMbps = 0;

    // Bluetooth & Audio live state
    private volatile BluetoothHeadset hfpProxy;
    private volatile BluetoothA2dp a2dpProxy;
    private volatile boolean btConnectPermGranted = false;
    private volatile boolean readPhonePermGranted = false;
    private volatile boolean hfpConnected = false;
    private volatile boolean a2dpConnected = false;
    private volatile String hfpDeviceName = "";
    private volatile int callState = TelephonyManager.CALL_STATE_IDLE;
    private volatile boolean callSawOffhook = false;
    private volatile boolean callHadEarpieceDrop = false;
    private volatile long callOffhookElapsedMs = 0L;
    private volatile int dropsThisCall = 0;
    private volatile int commDeviceType = -1;
    private volatile String commDeviceName = "NONE";
    private volatile int scoState = AudioManager.SCO_AUDIO_STATE_DISCONNECTED;

    // Head-unit live health (from lightweight GET /latest.json)
    private volatile long lastHeadUnitRttMs = -1L;
    private volatile int consecutiveProbeFailures = 0;
    private volatile int consecutiveAaDropChecks = 0;
    private volatile String headUnitAaState = "UNKNOWN";
    private volatile String headUnitWaaSvcState = "UNKNOWN";
    private volatile String headUnitHfpState = "UNKNOWN";
    private volatile String headUnitA2dpState = "UNKNOWN";
    private volatile int headUnitCurrentSource = -1;
    private volatile boolean headUnitAaHealthy = true;
    private volatile long lastProbeUtcEpoch = 0L;

    // Auto-heal & telemetry counters & cooldowns
    private final AtomicInteger handsFreeHealCount = new AtomicInteger(0);
    private final AtomicInteger handsFreeDropCount = new AtomicInteger(0);
    private final AtomicInteger commsHealCount = new AtomicInteger(0);
    private volatile long lastHealElapsedMs = 0L;
    private volatile long lastAaRecoveryElapsedMs = 0L;
    private volatile String lastHealSummary = "none";
    private volatile String lastDropSummary = "none";

    private ScheduledFuture<?> probeTask;
    private BroadcastReceiver btAudioReceiver;
    private Object telephonyCallbackObj;
    @SuppressWarnings("deprecation")
    private PhoneStateListener legacyPhoneListener;
    private AudioManager.OnCommunicationDeviceChangedListener commDeviceListener;

    public CommsHealthManager(Context context, CompanionConfig config) {
        this.appCtx = context.getApplicationContext();
        this.config = config;
        this.audioManager = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
        this.telephonyManager = (TelephonyManager) appCtx.getSystemService(Context.TELEPHONY_SERVICE);
        BluetoothManager bm = (BluetoothManager) appCtx.getSystemService(Context.BLUETOOTH_SERVICE);
        this.btAdapter = (bm != null) ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
    }

    public void setCallEndListener(CallEndListener listener) {
        this.callEndListener = listener;
    }

    public void setCarPresenceListener(CarPresenceListener listener) {
        this.carPresenceListener = listener;
    }

    public void start() {
        refreshPermissions();
        // Clear any stale AudioDeviceBroker Communication route client reservation on startup.
        clearOwnCommDeviceReservation("service_start");
        registerBluetoothProxies();
        registerReceivers();
        registerTelephonyMonitor();
        registerAudioCommListener();
        refreshCurrentCommDevice();
        Log.i(TAG, "CommsHealthManager started (grace=" + config.getCarGracePeriodSec()
                + "s, hfpPerm=" + btConnectPermGranted + ", phonePerm=" + readPhonePermGranted + ")");
    }

    public void onPermissionsUpdated() {
        refreshPermissions();
        if (hfpProxy == null || a2dpProxy == null) {
            registerBluetoothProxies();
        } else {
            refreshBluetoothProfileStates();
        }
        if (telephonyCallbackObj == null && legacyPhoneListener == null) {
            registerTelephonyMonitor();
        }
        refreshCurrentCommDevice();
        Log.i(TAG, "Permissions refreshed (hfpPerm=" + btConnectPermGranted
                + ", phonePerm=" + readPhonePermGranted + ")");
    }

    public void stop() {
        stopCarHealthProbeLoop();
        unregisterAudioCommListener();
        unregisterTelephonyMonitor();
        unregisterReceivers();
        closeBluetoothProxies();
        clearOwnCommDeviceReservation("service_stop");
        sched.shutdownNow();
        callExec.shutdownNow();
    }

    public void onCarApDetected(Network net, int rssiDbm, int linkMbps) {
        boolean newlyDetected = !onCarAp;
        activeCarWifiNet = net;
        wifiRssiDbm = rssiDbm;
        wifiLinkMbps = linkMbps;
        onCarAp = true;
        if (newlyDetected) {
            carApDetectedElapsedMs = SystemClock.elapsedRealtime();
            consecutiveProbeFailures = 0;
            consecutiveAaDropChecks = 0;
            headUnitAaHealthy = true;
            recordEvent("Car 5 GHz AP detected -> starting " + config.getCarGracePeriodSec() + "s grace period");
            startCarHealthProbeLoop();
        }
        refreshBluetoothProfileStates();
    }

    public void updateCarWifiMetrics(int rssiDbm, int linkMbps) {
        if (rssiDbm != 0) wifiRssiDbm = rssiDbm;
        if (linkMbps > 0) wifiLinkMbps = linkMbps;
    }

    public void onCarApLost() {
        if (onCarAp) {
            recordEvent("Car 5 GHz AP disconnected");
        }
        onCarAp = false;
        activeCarWifiNet = null;
        carApDetectedElapsedMs = 0L;
        wifiRssiDbm = 0;
        wifiLinkMbps = 0;
        lastHeadUnitRttMs = -1L;
        consecutiveProbeFailures = 0;
        consecutiveAaDropChecks = 0;
        headUnitAaState = "DISCONNECTED";
        headUnitWaaSvcState = "DISCONNECTED";
        stopCarHealthProbeLoop();
    }

    public int getGraceRemainingSec() {
        if (!onCarAp || carApDetectedElapsedMs <= 0L) return 0;
        int grace = config.getCarGracePeriodSec();
        if (grace <= 0) return 0;
        long elapsedSec = (SystemClock.elapsedRealtime() - carApDetectedElapsedMs) / 1000L;
        long rem = grace - elapsedSec;
        return rem > 0L ? (int) rem : 0;
    }

    public boolean isInGracePeriod() {
        return getGraceRemainingSec() > 0;
    }

    public boolean isCallActive() {
        if (callState != TelephonyManager.CALL_STATE_IDLE) return true;
        if (audioManager != null) {
            int m = audioManager.getMode();
            if (m == AudioManager.MODE_IN_CALL
                    || m == AudioManager.MODE_IN_COMMUNICATION
                    || m == AudioManager.MODE_RINGTONE) {
                return true;
            }
        }
        return false;
    }

    /**
     * Requirement #1, #2, #5 gate: arbitrates whether automated or manual log collection
     * is safe right now without risking audio dropouts or interfering with car comms.
     * NOTE: Redundant Phone OTA is EXEMPT per Requirement #3 and never calls this gate.
     */
    public LogGateDecision evaluateLogCollectionGate(boolean manualOverride) {
        int graceRem = getGraceRemainingSec();
        if (!manualOverride && !config.isAutoLogCollectionEnabled()) {
            return new LogGateDecision(false, false, "opt_out_disabled", graceRem);
        }
        if (!manualOverride && graceRem > 0) {
            return new LogGateDecision(false, false, "grace_period_" + graceRem + "s_remaining", graceRem);
        }
        if (config.isPrioritizeCommsOverLogs()) {
            if (isCallActive()) {
                return new LogGateDecision(false, false, "comms_priority_call_active", graceRem);
            }
            long sinceHeal = (lastHealElapsedMs > 0L) ? (SystemClock.elapsedRealtime() - lastHealElapsedMs) : Long.MAX_VALUE;
            if (!manualOverride && sinceHeal < 45_000L) {
                return new LogGateDecision(false, false, "comms_priority_post_heal_cooldown", graceRem);
            }
            if (onCarAp && consecutiveProbeFailures > 0) {
                return new LogGateDecision(false, false, "comms_priority_car_link_degraded", graceRem);
            }
            if (onCarAp && wifiRssiDbm != 0 && wifiRssiDbm < -74) {
                return new LogGateDecision(false, false, "comms_priority_weak_wifi_rssi_" + wifiRssiDbm, graceRem);
            }
            if (onCarAp && lastHeadUnitRttMs > 75L) {
                return new LogGateDecision(false, false, "comms_priority_high_rtt_" + lastHeadUnitRttMs + "ms", graceRem);
            }
            if (!manualOverride && onCarAp && !headUnitAaHealthy) {
                return new LogGateDecision(false, false, "comms_priority_aa_stabilizing", graceRem);
            }
            boolean music = audioManager != null && audioManager.isMusicActive();
            if (music || onCarAp) {
                return new LogGateDecision(true, true, "allowed_audio_safe_paced", graceRem);
            }
        }
        return new LogGateDecision(true, false, "allowed_clear", graceRem);
    }

    /**
     * Checked mid-transfer during paced log pulls: aborts instantly if a call starts,
     * link RTT spikes, or an auto-heal triggers so audio never drops out.
     */
    public String checkMidPullAbortReason() {
        if (!config.isPrioritizeCommsOverLogs()) return null;
        if (isCallActive()) return "aborted_call_started";
        if (onCarAp && wifiRssiDbm != 0 && wifiRssiDbm < -78) return "aborted_weak_rssi_" + wifiRssiDbm;
        if (onCarAp && lastHeadUnitRttMs > 120L) return "aborted_high_rtt_" + lastHeadUnitRttMs + "ms";
        return null;
    }

    // =========================================================================
    // HANDS-FREE CALL AUDIO TELEMETRY & STALE-RESERVATION HYGIENE (v1.0.1)
    // =========================================================================
    // Android 13 Telecom (PID 1487) owns MODE_IN_CALL. Calling AudioManager.setCommunicationDevice()
    // from a 3rd-party background service returns true without overriding Telecom's route, while
    // leaking a sticky Communication route client slot in AudioDeviceBroker. Therefore we:
    //   1) Always observe & record dated [HFP-DROP] telemetry + trigger post-call HU log capture.
    //   2) Never call setCommunicationDevice()/startBluetoothSco() during active calls.
    //   3) Unconditionally clear our own PID's communication device reservation when idle.
    private void scheduleHandsFreeRouteAudit(final String trigger, long delayMs) {
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                auditAndHealHandsFreeRoute(trigger);
            }
        }, delayMs);
    }

    private void auditAndHealHandsFreeRoute(String trigger) {
        if (callState != TelephonyManager.CALL_STATE_OFFHOOK) return;
        refreshBluetoothProfileStates();
        refreshCurrentCommDevice();
        if (!onCarAp && !hfpConnected) return;

        // Only alert/log when audio actually dropped to phone earpiece while connected to car
        boolean onEarpiece = (commDeviceType == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE);
        if (!onEarpiece) {
            return;
        }
        callHadEarpieceDrop = true;
        if (dropsThisCall >= 3) {
            return;
        }
        long elapsedSinceAnswer = SystemClock.elapsedRealtime() - callOffhookElapsedMs;
        if (elapsedSinceAnswer > 25_000L && !"sco_disconnected".equals(trigger)) {
            return;
        }

        AudioDeviceInfo btSco = findHandsFreeScoDevice();
        int audioMode = audioManager != null ? audioManager.getMode() : -1;
        dropsThisCall++;
        handsFreeDropCount.incrementAndGet();

        if (btSco == null && !hfpConnected && config.isAutoHealHandsFreeEnabled()) {
            lastDropSummary = "EARPIECE drop (" + trigger + ", +" + elapsedSinceAnswer
                    + "ms, hfp=false, no BT_SCO) -> attempting HFP profile reconnect";
            recordEvent("[HFP-DROP] " + lastDropSummary);
            attemptHfpProfileReconnect("call_earpiece_no_sco");
            return;
        }

        lastDropSummary = "EARPIECE drop (" + trigger + ", +" + elapsedSinceAnswer
                + "ms, mode=" + audioMode + ", hfp=" + hfpConnected
                + ", btScoAvail=" + (btSco != null) + ") — observe-only (Telecom owns MODE_IN_CALL)";
        lastHealSummary = "Observed " + lastDropSummary;
        recordEvent("[HFP-DROP] " + lastDropSummary);
    }

    public boolean clearOwnCommDeviceReservation(String reason) {
        if (audioManager == null) return false;
        boolean cleared = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                audioManager.clearCommunicationDevice();
                cleared = true;
                Log.i(TAG, "AudioManager.clearCommunicationDevice() (" + reason + ")");
            } catch (Throwable t) {
                Log.w(TAG, "clearCommunicationDevice warning (" + reason + "): " + t.getMessage());
            }
        }
        refreshCurrentCommDevice();
        return cleared;
    }

    public JSONObject triggerManualScoHealTest() {
        JSONObject res = new JSONObject();
        try {
            boolean cleared = false;
            if (callState == TelephonyManager.CALL_STATE_IDLE) {
                cleared = clearOwnCommDeviceReservation("manual_audit");
            }
            refreshBluetoothProfileStates();
            refreshCurrentCommDevice();
            AudioDeviceInfo btSco = findHandsFreeScoDevice();
            res.put("ok", true);
            res.put("cleared_own_comm_device", cleared);
            res.put("telecom_owns_call_routing", true);
            res.put("hfp_connected", hfpConnected);
            res.put("hfp_device", hfpDeviceName);
            res.put("current_comm_device", commDeviceName);
            res.put("audio_mode", audioManager != null ? audioManager.getMode() : -1);
            res.put("bt_sco_candidate", btSco != null ? safeDevLabel(btSco) : "none");
            res.put("action", cleared
                    ? "cleared_own_comm_device_and_audited_hfp"
                    : "audited_hfp_in_call_no_override");
        } catch (Throwable t) {
            try {
                res.put("ok", false);
                res.put("error", t.getMessage());
            } catch (Throwable ignored) {}
        }
        return res;
    }

    private AudioDeviceInfo findHandsFreeScoDevice() {
        if (audioManager == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null;
        try {
            List<AudioDeviceInfo> devs = audioManager.getAvailableCommunicationDevices();
            AudioDeviceInfo fallbackSco = null;
            String wantMac = config.loadSecrets().handsFreeMac.toUpperCase(Locale.US);
            for (AudioDeviceInfo d : devs) {
                if (d == null) continue;
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || t == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                    String addr = d.getAddress() != null ? d.getAddress().toUpperCase(Locale.US) : "";
                    String name = d.getProductName() != null ? d.getProductName().toString() : "";
                    if ((!wantMac.isEmpty() && wantMac.equals(addr))
                            || name.toLowerCase(Locale.US).contains("handsfree")) {
                        return d;
                    }
                    if (fallbackSco == null) fallbackSco = d;
                }
            }
            return fallbackSco;
        } catch (Throwable t) {
            Log.w(TAG, "findHandsFreeScoDevice error: " + t.getMessage());
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private void healStuckPostCallSco() {
        if (audioManager == null) return;
        if (callState != TelephonyManager.CALL_STATE_IDLE) return;
        refreshCurrentCommDevice();
        boolean wasCommSco = (commDeviceType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO);

        // Always unconditionally release our own PID's communication device reservation on API 31+
        // so AudioDeviceBroker never retains a stale Communication route client entry.
        clearOwnCommDeviceReservation("post_call_idle");

        if (!config.isAutoHealAaCommsEnabled()) return;
        try {
            boolean wasLegacySco = audioManager.isBluetoothScoOn();
            if (wasLegacySco) {
                audioManager.setBluetoothScoOn(false);
                audioManager.stopBluetoothSco();
            }
            if (wasCommSco || wasLegacySco) {
                commsHealCount.incrementAndGet();
                lastHealElapsedMs = SystemClock.elapsedRealtime();
                lastHealSummary = "Cleared stuck post-call BT_SCO so stereo media resumes";
                recordEvent("[AUTO-HEAL AUDIO] " + lastHealSummary);
                refreshCurrentCommDevice();
            }
        } catch (Throwable t) {
            Log.w(TAG, "healStuckPostCallSco warning: " + t.getMessage());
        }
    }

    // =========================================================================
    // HEAD-UNIT <-> PHONE AA & BT COMMS HEALTH PROBE LOOP (Requirement #4)
    // =========================================================================
    private void startCarHealthProbeLoop() {
        stopCarHealthProbeLoop();
        probeTask = sched.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                if (!onCarAp) return;
                // Respect the car connection grace period before probing head-unit HTTP
                if (isInGracePeriod()) return;
                runHeadUnitHealthProbe(false);
            }
        }, 5L, 12L, TimeUnit.SECONDS);
    }

    private void stopCarHealthProbeLoop() {
        if (probeTask != null) {
            probeTask.cancel(false);
            probeTask = null;
        }
    }

    public JSONObject runHeadUnitHealthProbe(boolean force) {
        CompanionConfig.Secrets s = config.loadSecrets();
        String host = onCarAp ? s.headunitApHost : s.headunitLanHost;
        int port = s.headunitPort;
        if (host == null || host.isEmpty()) {
            return buildHealthStatusJson();
        }
        Network net = activeCarWifiNet;

        if (!force && isCallActive()) {
            return buildHealthStatusJson();
        }

        long t0 = SystemClock.elapsedRealtime();
        String body = httpGetString(net, "http://" + host + ":" + port + "/latest.json", 1500, 2500);
        long rtt = SystemClock.elapsedRealtime() - t0;

        if (body == null) {
            consecutiveProbeFailures++;
            lastHeadUnitRttMs = -1L;
            if (onCarAp && consecutiveProbeFailures >= 2) {
                headUnitAaHealthy = false;
            }
            return buildHealthStatusJson();
        }

        consecutiveProbeFailures = 0;
        lastHeadUnitRttMs = rtt;
        lastProbeUtcEpoch = System.currentTimeMillis();

        try {
            JSONObject root = new JSONObject(body);
            JSONObject hook = root.optJSONObject("aa_hook");
            JSONObject waa = root.optJSONObject("waa_service");
            JSONObject bt = root.optJSONObject("bluetooth");
            JSONObject avap = root.optJSONObject("avap_amp");

            headUnitAaState = hook != null ? hook.optString("aa_state", "UNKNOWN") : "UNKNOWN";
            boolean wirelessActive = hook != null && hook.optBoolean("wireless_active", false);
            headUnitWaaSvcState = waa != null ? waa.optString("svc_state", "UNKNOWN") : "UNKNOWN";
            headUnitHfpState = bt != null ? bt.optString("hfp_headset_state", "UNKNOWN") : "UNKNOWN";
            headUnitA2dpState = bt != null ? bt.optString("a2dp_state", "UNKNOWN") : "UNKNOWN";
            headUnitCurrentSource = avap != null ? avap.optInt("current_source", -1) : -1;

            boolean aaOk = wirelessActive || "AUTHENTICATED".equalsIgnoreCase(headUnitAaState)
                    || "BRIDGING".equalsIgnoreCase(headUnitWaaSvcState);
            headUnitAaHealthy = aaOk;

            if (onCarAp && config.isAutoHealAaCommsEnabled() && !isInGracePeriod() && !isCallActive()) {
                // Heal check A: HandsFreeLink HFP disconnected while in car
                refreshBluetoothProfileStates();
                if (!hfpConnected && !"CONNECTED".equalsIgnoreCase(headUnitHfpState)) {
                    attemptHfpProfileReconnect("car_ap_hfp_missing");
                }
                // Heal check B: Rogue A2DP stealing audio while Wireless AA is active
                if (aaOk && (a2dpConnected || "CONNECTED".equalsIgnoreCase(headUnitA2dpState))) {
                    attemptA2dpDisconnect("rogue_a2dp_during_waa");
                }
                // Heal check C: Wireless AA dropped while 5 GHz car AP is still up
                if (!aaOk) {
                    consecutiveAaDropChecks++;
                    long sinceRec = SystemClock.elapsedRealtime() - lastAaRecoveryElapsedMs;
                    if (consecutiveAaDropChecks >= 2 && sinceRec > 60_000L) {
                        lastAaRecoveryElapsedMs = SystemClock.elapsedRealtime();
                        lastHealElapsedMs = lastAaRecoveryElapsedMs;
                        String probeOut = httpGetString(net, "http://" + host + ":" + port + "/run-probe", 2000, 4000);
                        commsHealCount.incrementAndGet();
                        lastHealSummary = "AA drop (" + headUnitAaState + "/" + headUnitWaaSvcState
                                + ") -> triggered head-unit /run-probe recovery (" + (probeOut != null ? "ok" : "err") + ")";
                        recordEvent("[AUTO-HEAL AA] " + lastHealSummary);
                    }
                } else {
                    consecutiveAaDropChecks = 0;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed parsing MY16ADA /latest.json: " + t.getMessage());
        }
        return buildHealthStatusJson();
    }

    // =========================================================================
    // BLUETOOTH / TELEPHONY / AUDIO MONITORS
    // =========================================================================
    private void refreshPermissions() {
        readPhonePermGranted = appCtx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                == PackageManager.PERMISSION_GRANTED;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            btConnectPermGranted = appCtx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    == PackageManager.PERMISSION_GRANTED;
        } else {
            btConnectPermGranted = true;
        }
    }

    private void registerBluetoothProxies() {
        if (btAdapter == null || !btConnectPermGranted) return;
        try {
            btAdapter.getProfileProxy(appCtx, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    if (profile == BluetoothProfile.HEADSET && proxy instanceof BluetoothHeadset) {
                        hfpProxy = (BluetoothHeadset) proxy;
                        refreshBluetoothProfileStates();
                    }
                }

                @Override
                public void onServiceDisconnected(int profile) {
                    if (profile == BluetoothProfile.HEADSET) hfpProxy = null;
                }
            }, BluetoothProfile.HEADSET);

            btAdapter.getProfileProxy(appCtx, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    if (profile == BluetoothProfile.A2DP && proxy instanceof BluetoothA2dp) {
                        a2dpProxy = (BluetoothA2dp) proxy;
                        refreshBluetoothProfileStates();
                    }
                }

                @Override
                public void onServiceDisconnected(int profile) {
                    if (profile == BluetoothProfile.A2DP) a2dpProxy = null;
                }
            }, BluetoothProfile.A2DP);
        } catch (Throwable t) {
            Log.w(TAG, "BT profile proxy init warning: " + t.getMessage());
        }
    }

    private void closeBluetoothProxies() {
        if (btAdapter == null) return;
        try { if (hfpProxy != null) btAdapter.closeProfileProxy(BluetoothProfile.HEADSET, hfpProxy); } catch (Throwable ignored) {}
        try { if (a2dpProxy != null) btAdapter.closeProfileProxy(BluetoothProfile.A2DP, a2dpProxy); } catch (Throwable ignored) {}
        hfpProxy = null;
        a2dpProxy = null;
    }

    private void refreshBluetoothProfileStates() {
        refreshPermissions();
        if (!btConnectPermGranted) return;
        String wantMac = config.loadSecrets().handsFreeMac.toUpperCase(Locale.US);
        boolean prevHfp = hfpConnected;
        try {
            BluetoothHeadset hp = hfpProxy;
            if (hp != null) {
                boolean found = false;
                String name = "";
                for (BluetoothDevice d : hp.getConnectedDevices()) {
                    if (d == null) continue;
                    String addr = d.getAddress() != null ? d.getAddress().toUpperCase(Locale.US) : "";
                    String dn = safeBtName(d);
                    if ((!wantMac.isEmpty() && wantMac.equals(addr)) || dn.toLowerCase(Locale.US).contains("handsfree")) {
                        found = true;
                        name = dn + " (" + addr + ")";
                        break;
                    }
                }
                hfpConnected = found;
                hfpDeviceName = name;
                if (found != prevHfp) {
                    CarPresenceListener cpl = carPresenceListener;
                    if (found) {
                        recordEvent("HandsFreeLink HFP connected (" + name + ")");
                        if (cpl != null) cpl.onHandsFreeConnected(name);
                    } else {
                        recordEvent("HandsFreeLink HFP disconnected");
                        if (callState == TelephonyManager.CALL_STATE_IDLE) {
                            clearOwnCommDeviceReservation("hfp_disconnected");
                        }
                        if (cpl != null) cpl.onHandsFreeDisconnected();
                    }
                }
            }
        } catch (Throwable ignored) {}

        try {
            BluetoothA2dp ap = a2dpProxy;
            if (ap != null) {
                boolean found = false;
                for (BluetoothDevice d : ap.getConnectedDevices()) {
                    if (d == null) continue;
                    String addr = d.getAddress() != null ? d.getAddress().toUpperCase(Locale.US) : "";
                    String dn = safeBtName(d);
                    if ((!wantMac.isEmpty() && wantMac.equals(addr)) || dn.toLowerCase(Locale.US).contains("handsfree")) {
                        found = true;
                        break;
                    }
                }
                a2dpConnected = found;
            }
        } catch (Throwable ignored) {}
    }

    private BluetoothDevice findBondedHandsFreeDevice() {
        if (btAdapter == null || !btConnectPermGranted) return null;
        String wantMac = config.loadSecrets().handsFreeMac.toUpperCase(Locale.US);
        try {
            for (BluetoothDevice d : btAdapter.getBondedDevices()) {
                if (d == null) continue;
                String addr = d.getAddress() != null ? d.getAddress().toUpperCase(Locale.US) : "";
                if ((!wantMac.isEmpty() && wantMac.equals(addr)) || safeBtName(d).toLowerCase(Locale.US).contains("handsfree")) {
                    return d;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private void attemptHfpProfileReconnect(String reason) {
        BluetoothHeadset hp = hfpProxy;
        BluetoothDevice dev = findBondedHandsFreeDevice();
        if (hp == null || dev == null) return;
        try {
            Method m = hp.getClass().getMethod("connect", BluetoothDevice.class);
            Object r = m.invoke(hp, dev);
            commsHealCount.incrementAndGet();
            lastHealElapsedMs = SystemClock.elapsedRealtime();
            lastHealSummary = "Requested HFP reconnect (" + reason + ") -> " + r;
            recordEvent("[AUTO-HEAL HFP] " + lastHealSummary);
        } catch (Throwable t) {
            Log.d(TAG, "HFP connect reflection restricted on this Android build (" + reason + "): " + t.getMessage());
        }
    }

    private void attemptA2dpDisconnect(String reason) {
        BluetoothA2dp ap = a2dpProxy;
        BluetoothDevice dev = findBondedHandsFreeDevice();
        if (ap == null || dev == null) return;
        try {
            Method m = ap.getClass().getMethod("disconnect", BluetoothDevice.class);
            Object r = m.invoke(ap, dev);
            commsHealCount.incrementAndGet();
            lastHealElapsedMs = SystemClock.elapsedRealtime();
            lastHealSummary = "Requested rogue A2DP disconnect (" + reason + ") -> " + r;
            recordEvent("[AUTO-HEAL AUDIO] " + lastHealSummary);
        } catch (Throwable t) {
            Log.d(TAG, "A2DP disconnect reflection restricted (" + reason + "): " + t.getMessage());
        }
    }

    private void registerReceivers() {
        btAudioReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || intent.getAction() == null) return;
                String act = intent.getAction();
                if (BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED.equals(act)
                        || BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(act)) {
                    refreshBluetoothProfileStates();
                } else if (BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED.equals(act)) {
                    int st = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                    if (st == BluetoothHeadset.STATE_AUDIO_DISCONNECTED
                            && callState == TelephonyManager.CALL_STATE_OFFHOOK) {
                        scheduleHandsFreeRouteAudit("sco_disconnected", 650L);
                    }
                } else if (AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED.equals(act)) {
                    scoState = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE,
                            AudioManager.SCO_AUDIO_STATE_DISCONNECTED);
                    refreshCurrentCommDevice();
                    if (scoState == AudioManager.SCO_AUDIO_STATE_DISCONNECTED
                            && callState == TelephonyManager.CALL_STATE_OFFHOOK) {
                        scheduleHandsFreeRouteAudit("sco_disconnected", 650L);
                    }
                }
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
        f.addAction(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED);
        f.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        f.addAction(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED);
        appCtx.registerReceiver(btAudioReceiver, f);
    }

    private void unregisterReceivers() {
        if (btAudioReceiver != null) {
            try { appCtx.unregisterReceiver(btAudioReceiver); } catch (Throwable ignored) {}
            btAudioReceiver = null;
        }
    }

    private void registerAudioCommListener() {
        if (audioManager == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return;
        try {
            commDeviceListener = new AudioManager.OnCommunicationDeviceChangedListener() {
                @Override
                public void onCommunicationDeviceChanged(AudioDeviceInfo device) {
                    updateCommDeviceFields(device);
                    if (callState == TelephonyManager.CALL_STATE_OFFHOOK
                            && commDeviceType == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                        scheduleHandsFreeRouteAudit("comm_device_dropped_to_earpiece", 650L);
                    }
                }
            };
            audioManager.addOnCommunicationDeviceChangedListener(callExec, commDeviceListener);
        } catch (Throwable t) {
            Log.w(TAG, "addOnCommunicationDeviceChangedListener warning: " + t.getMessage());
        }
    }

    private void unregisterAudioCommListener() {
        if (audioManager != null && commDeviceListener != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try { audioManager.removeOnCommunicationDeviceChangedListener(commDeviceListener); } catch (Throwable ignored) {}
            commDeviceListener = null;
        }
    }

    private void refreshCurrentCommDevice() {
        if (audioManager == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return;
        try {
            updateCommDeviceFields(audioManager.getCommunicationDevice());
        } catch (Throwable ignored) {}
    }

    private void updateCommDeviceFields(AudioDeviceInfo dev) {
        if (dev == null) {
            commDeviceType = -1;
            commDeviceName = "NONE";
            return;
        }
        commDeviceType = dev.getType();
        commDeviceName = safeDevLabel(dev);
    }

    private void registerTelephonyMonitor() {
        if (telephonyManager == null || !readPhonePermGranted) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                TelephonyCallback cb = new CallStateCb();
                telephonyManager.registerTelephonyCallback(callExec, cb);
                telephonyCallbackObj = cb;
            } else {
                @SuppressWarnings("deprecation")
                PhoneStateListener pl = new PhoneStateListener() {
                    @Deprecated
                    @Override
                    public void onCallStateChanged(int state, String phoneNumber) {
                        handleCallStateChanged(state);
                    }
                };
                @SuppressWarnings("deprecation")
                int events = PhoneStateListener.LISTEN_CALL_STATE;
                telephonyManager.listen(pl, events);
                legacyPhoneListener = pl;
            }
        } catch (Throwable t) {
            Log.w(TAG, "registerTelephonyMonitor error: " + t.getMessage());
        }
    }

    private final class CallStateCb extends TelephonyCallback implements TelephonyCallback.CallStateListener {
        @Override
        public void onCallStateChanged(int state) {
            handleCallStateChanged(state);
        }
    }

    private void unregisterTelephonyMonitor() {
        if (telephonyManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && telephonyCallbackObj instanceof TelephonyCallback) {
                telephonyManager.unregisterTelephonyCallback((TelephonyCallback) telephonyCallbackObj);
                telephonyCallbackObj = null;
            } else if (legacyPhoneListener != null) {
                @SuppressWarnings("deprecation")
                int none = PhoneStateListener.LISTEN_NONE;
                telephonyManager.listen(legacyPhoneListener, none);
                legacyPhoneListener = null;
            }
        } catch (Throwable ignored) {}
    }

    private void handleCallStateChanged(int newState) {
        int prev = callState;
        callState = newState;
        if (newState == TelephonyManager.CALL_STATE_OFFHOOK) {
            callSawOffhook = true;
            callHadEarpieceDrop = false;
            callOffhookElapsedMs = SystemClock.elapsedRealtime();
            dropsThisCall = 0;
            // Audit +1250 ms after answer (catches the exact +965 ms incoming-call SCO drop window!)
            scheduleHandsFreeRouteAudit("call_answered_1250ms_audit", 1250L);
            scheduleHandsFreeRouteAudit("call_answered_2600ms_audit", 2600L);
        } else if (newState == TelephonyManager.CALL_STATE_IDLE && prev != TelephonyManager.CALL_STATE_IDLE) {
            final boolean wasAnswered = callSawOffhook;
            final boolean hadDrop = callHadEarpieceDrop;
            callSawOffhook = false;
            callHadEarpieceDrop = false;
            dropsThisCall = 0;
            // Immediately clear any own PID comm-device reservation + verify post-call SCO release.
            clearOwnCommDeviceReservation("call_ended_immediate");
            mainHandler.postDelayed(new Runnable() {
                @Override public void run() { healStuckPostCallSco(); }
            }, 2500L);
            CallEndListener l = callEndListener;
            if (l != null) {
                l.onCallEnded(wasAnswered, hadDrop);
            }
        }
    }

    public JSONObject buildHealthStatusJson() {
        refreshBluetoothProfileStates();
        refreshCurrentCommDevice();
        LogGateDecision gate = evaluateLogCollectionGate(false);
        JSONObject j = new JSONObject();
        try {
            j.put("ok", true);
            j.put("on_car_ap", onCarAp);
            j.put("grace_period_sec", config.getCarGracePeriodSec());
            j.put("grace_remaining_sec", getGraceRemainingSec());
            j.put("in_grace_period", isInGracePeriod());
            j.put("wifi_rssi_dbm", wifiRssiDbm);
            j.put("wifi_link_mbps", wifiLinkMbps);
            j.put("headunit_rtt_ms", lastHeadUnitRttMs);
            j.put("headunit_aa_state", headUnitAaState);
            j.put("headunit_waa_svc_state", headUnitWaaSvcState);
            j.put("headunit_hfp_state", headUnitHfpState);
            j.put("headunit_a2dp_state", headUnitA2dpState);
            j.put("headunit_current_source", headUnitCurrentSource);
            j.put("headunit_aa_healthy", headUnitAaHealthy);
            j.put("phone_hfp_connected", hfpConnected);
            j.put("phone_hfp_device", hfpDeviceName);
            j.put("phone_a2dp_connected", a2dpConnected);
            j.put("call_state", callStateName(callState));
            j.put("audio_mode", audioManager != null ? audioManager.getMode() : -1);
            j.put("music_active", audioManager != null && audioManager.isMusicActive());
            j.put("comm_device", commDeviceName);
            j.put("comm_device_type", commDeviceType);
            j.put("bt_connect_perm", btConnectPermGranted);
            j.put("read_phone_perm", readPhonePermGranted);
            j.put("handsfree_heals", handsFreeHealCount.get());
            j.put("handsfree_drops", handsFreeDropCount.get());
            j.put("handsfree_heal_mode", "observe_only_android13_telecom_owned");
            j.put("comms_heals", commsHealCount.get());
            j.put("last_heal_summary", lastHealSummary);
            j.put("last_drop_summary", lastDropSummary);
            j.put("log_collection_gate", gate.toJson());
            JSONArray hist = new JSONArray();
            synchronized (historyLock) {
                for (String ev : healHistory) hist.put(ev);
            }
            j.put("recent_events", hist);
        } catch (Throwable ignored) {}
        return j;
    }

    private void recordEvent(String msg) {
        String entry = utcTimeShort() + " " + msg;
        Log.i(TAG, msg);
        synchronized (historyLock) {
            while (healHistory.size() >= 32) healHistory.removeFirst();
            healHistory.addLast(entry);
        }
    }

    private static String safeBtName(BluetoothDevice d) {
        try {
            String n = d.getName();
            return n != null ? n : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String safeDevLabel(AudioDeviceInfo d) {
        String typeName;
        switch (d.getType()) {
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: typeName = "BT_SCO"; break;
            case AudioDeviceInfo.TYPE_BLE_HEADSET: typeName = "BLE_HEADSET"; break;
            case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE: typeName = "EARPIECE"; break;
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER: typeName = "SPEAKER"; break;
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: typeName = "BT_A2DP"; break;
            default: typeName = "TYPE_" + d.getType(); break;
        }
        CharSequence pn = d.getProductName();
        return (pn != null && pn.length() > 0) ? (typeName + ":" + pn) : typeName;
    }

    private static String callStateName(int st) {
        if (st == TelephonyManager.CALL_STATE_RINGING) return "RINGING";
        if (st == TelephonyManager.CALL_STATE_OFFHOOK) return "OFFHOOK";
        return "IDLE";
    }

    private static String utcTimeShort() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date());
    }

    private static String httpGetString(Network net, String urlStr, int connMs, int readMs) {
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
            ByteArrayOutputStream bos = new ByteArrayOutputStream(4096);
            byte[] buf = new byte[4096];
            try (InputStream ins = conn.getInputStream()) {
                int n;
                int total = 0;
                while ((n = ins.read(buf)) > 0 && total < 128 * 1024) {
                    bos.write(buf, 0, n);
                    total += n;
                }
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
