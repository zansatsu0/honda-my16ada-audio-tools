package io.github.zansatsu0.hondadsp;

import android.app.Notification;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.net.Credentials;
import android.net.DhcpInfo;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.net.NetworkInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Native 5 GHz Wireless Android Auto Bridge (WL18xxQ ap0 via waa_ap0_ctl, Zero Shizuku).
 *
 * Hosts MY16ADA's dedicated 5 GHz AP (ap0 @ 192.168.49.1/24, leaving wlan0 / ADB untouched),
 * pushes credentials automatically to paired phones over native AA Wireless BT RFCOMM
 * (4de17a00-52cb-11e6-bdf4-0800200c9a66), accepts inbound AAP TCP connections on :5288,
 * and bridges raw AAP bytes into Honda's AndroidAutoService via an ephemeral LocalSocket.
 * Also acts as the single canonical ap0 provider for sibling apps (e.g. io.github.zansatsu0.carplay).
 */
public class WirelessAaService extends Service {

    private static final String TAG = "WAA-Bridge";

    public static final String ACTION_CONNECT_NOW = "io.github.zansatsu0.hondadsp.waa.SVC_CONNECT_NOW";
    public static final String ACTION_DISCONNECT_NOW = "io.github.zansatsu0.hondadsp.waa.SVC_DISCONNECT_NOW";
    public static final String ACTION_SYNC_CONFIG = "io.github.zansatsu0.hondadsp.waa.SVC_SYNC_CONFIG";
    public static final String ACTION_QUERY_STATE = "io.github.zansatsu0.hondadsp.waa.SVC_QUERY_STATE";
    public static final String ACTION_KICK_BT = "io.github.zansatsu0.hondadsp.waa.SVC_KICK_BT";
    public static final String ACTION_RESTART_AP = "io.github.zansatsu0.hondadsp.waa.SVC_RESTART_AP";
    public static final String ACTION_CYCLE_CHANNEL = "io.github.zansatsu0.hondadsp.waa.SVC_CYCLE_CHANNEL";
    public static final String ACTION_ROTATE_KEY = "io.github.zansatsu0.hondadsp.waa.SVC_ROTATE_KEY";
    public static final String ACTION_RESET_SSID = "io.github.zansatsu0.hondadsp.waa.SVC_RESET_SSID";
    public static final String ACTION_TOGGLE_CARPLAY_IE = "io.github.zansatsu0.hondadsp.waa.SVC_TOGGLE_CARPLAY_IE";
    public static final String ACTION_SHARED_AP_QUERY = "io.github.zansatsu0.hondadsp.waa.SVC_SHARED_AP_QUERY";
    public static final String ACTION_STOP_SERVICE = "io.github.zansatsu0.hondadsp.waa.SVC_STOP";

    public static final String STATE_IDLE = "IDLE";
    public static final String STATE_LISTENING = "LISTENING";
    public static final String STATE_CONNECTING = "CONNECTING";
    public static final String STATE_HANDOFF = "AA_HANDOFF";
    public static final String STATE_BRIDGING = "BRIDGING";

    private static final int BRIDGE_BUF_SIZE = 32768;
    private static final int HANDOFF_TIMEOUT_MS = 6000;
    private static final int HEALTH_POLL_MS = 3000;
    private static final long STATS_TICK_INTERVAL_MS = 10000L;
    private static final long REHANDOFF_SETTLE_MS = 1200L;
    private static final long BT_AUTO_ENABLE_COOLDOWN_MS = 12000L;

    // Honda MY16ADA LP0 Sleep/Wake PowerManager broadcasts (observed MY16ADA runtime broadcasts)
    private static final String ACTION_ADA_STARTED =
            "com.honda.displayaudio.system.action.ADA_STARTED";
    private static final String ACTION_HMI_SERVICE_PRE_STOP =
            "com.mitsubishielectric.ada.appservice.powermanager.ACTION_HMI_SERVICE_PRE_STOP";
    private static final String ACTION_HMI_SERVICE_STOP =
            "com.mitsubishielectric.ada.appservice.powermanager.ACTION_HMI_SERVICE_STOP";
    private static final String ACTION_HMI_SERVICE_STOP_I =
            "com.mitsubishielectric.ada.appservice.powermanager.ACTION_HMI_SERVICE_STOP_I";
    private static final String ACTION_HMI_SERVICE_START =
            "com.mitsubishielectric.ada.appservice.powermanager.ACTION_HMI_SERVICE_START";
    private static final String ACTION_HMI_SERVICE_RESTART =
            "com.mitsubishielectric.ada.appservice.powermanager.ACTION_HMI_SERVICE_RESTART";

    private static volatile boolean running = false;

    private int apHealthTick = 0;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final SecureRandom rng = new SecureRandom();

    private SharedPreferences prefs;
    private HeadUnit5gApManager apManager;
    private AaWirelessBtBootstrap btBootstrap;
    private WifiManager.WifiLock wifiLock;
    private PowerManager.WakeLock wakeLock;
    private final Object apLock = new Object();
    private volatile boolean huApMode = true;
    private volatile boolean apStarting = false;
    private volatile String btStatus = "BT Bootstrap OFF";

    private volatile String svcState = STATE_IDLE;
    private volatile String svcDetail = "Ready";
    private volatile String activePeer = "";
    private volatile boolean serverMode = false;
    private volatile boolean hookAlive = false;
    private volatile String hookAaState = "UNKNOWN";
    private volatile boolean hookWirelessActive = false;

    private final AtomicBoolean sessionActive = new AtomicBoolean(false);
    private final AtomicBoolean destroyed = new AtomicBoolean(false);
    private final AtomicBoolean lp0Suspended = new AtomicBoolean(false);
    private final AtomicBoolean btEnablingInFlight = new AtomicBoolean(false);
    private volatile long lastBtEnableAttemptMs = 0L;
    private final AtomicLong rxBytes = new AtomicLong(0L);
    private final AtomicLong txBytes = new AtomicLong(0L);

    private final Object sessionLock = new Object();
    private volatile Socket activeTcpSocket;
    private volatile LocalSocket activeLocalSocket;
    private volatile LocalServerSocket activeHandoffServer;
    private volatile String activeHandoffSockName;
    private volatile String activeSessionSockName = "";

    private final Runnable pendingRehandoffTask = new Runnable() {
        @Override
        public void run() {
            if (!sessionActive.get() && !lp0Suspended.get() && !destroyed.get()
                    && huApMode && apManager != null && apManager.isApActive() && btBootstrap != null) {
                btBootstrap.requestWifiRehandoff();
            }
        }
    };

    private final Object serverLock = new Object();
    private volatile ServerSocket listenSocket;
    private volatile Thread listenThread;

    private volatile Thread healthThread;
    private volatile boolean healthThreadRunning = false;

    private final Runnable statsTicker = new Runnable() {
        @Override
        public void run() {
            if (destroyed.get()) return;
            if (sessionActive.get()) {
                broadcastState();
                mainHandler.postDelayed(this, STATS_TICK_INTERVAL_MS);
            }
        }
    };

    private final BroadcastReceiver hookReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !DspContract.ACTION_WAA_HOOK_STATE.equals(intent.getAction())) return;
            hookAlive = intent.getBooleanExtra(DspContract.EXTRA_WAA_HOOK_ALIVE, hookAlive);
            String st = intent.getStringExtra(DspContract.EXTRA_WAA_AA_STATE);
            if (st != null) hookAaState = st;
            boolean wActive = intent.getBooleanExtra(DspContract.EXTRA_WAA_WIRELESS_ACTIVE, false);
            String msg = intent.getStringExtra(DspContract.EXTRA_WAA_HOOK_MSG);
            if (msg != null && msg.length() > 0 && !sessionActive.get()) {
                svcDetail = msg;
            }
            if (hookWirelessActive && !wActive && sessionActive.get()) {
                String hookSock = intent.getStringExtra(DspContract.EXTRA_WAA_SOCKET);
                String curSock = activeSessionSockName;
                if (hookSock == null || hookSock.length() == 0
                        || curSock == null || curSock.length() == 0
                        || hookSock.equals(curSock)) {
                    Log.i(TAG, "Honda AA hook reported wireless session ended -> tearing down bridge");
                    closeActiveSession("Honda AA ended session");
                } else {
                    Log.i(TAG, "Ignoring stale HOOK_STATE(false) from ended session " + hookSock
                            + " (active=" + curSock + ")");
                }
            }
            hookWirelessActive = wActive;
            broadcastState();
        }
    };

    private final BroadcastReceiver powerBtReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null || destroyed.get()) return;
            final String act = intent.getAction();
            if (ACTION_HMI_SERVICE_PRE_STOP.equals(act)
                    || ACTION_HMI_SERVICE_STOP.equals(act)
                    || ACTION_HMI_SERVICE_STOP_I.equals(act)) {
                lp0Suspended.set(true);
                mainHandler.removeCallbacks(pendingRehandoffTask);
                mainHandler.removeCallbacks(statsTicker);
                // B1/B2: Release WakeLock/WifiLock synchronously and stop background loops
                // immediately so Tegra 3 LP0 suspend is never blocked after ACC-OFF.
                releasePerfLocks();
                stopHealthLoop();
                stopServerLoop();
                Log.i(TAG, "LP0 suspend (" + act + ") -> released wake/wifi locks, stopped loops, tearing down AP & WPP");
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        synchronized (apLock) {
                            if (!lp0Suspended.get()) {
                                Log.i(TAG, "LP0 suspend aborted: wake event already received");
                                return;
                            }
                            closeActiveSession("LP0 suspend (ACC OFF)");
                            sendHookDisconnect();
                            if (btBootstrap != null) btBootstrap.stop();
                            if (apManager != null) {
                                apManager.stopAp();
                                apManager.resetWlan0SuppressCache();
                            }
                            releasePerfLocks();
                        }
                    }
                }, "WAA-Lp0Suspend");
                t.setDaemon(true);
                t.start();
            } else if (Intent.ACTION_SCREEN_OFF.equals(act)) {
                // B1: Never keep PARTIAL_WAKE_LOCK held across screen-off.
                releasePerfLocks();
            } else if (ACTION_HMI_SERVICE_START.equals(act)
                    || ACTION_HMI_SERVICE_RESTART.equals(act)
                    || ACTION_ADA_STARTED.equals(act)) {
                boolean wasSuspended = lp0Suspended.compareAndSet(true, false);
                if (!huApMode) return;
                boolean needRecover = wasSuspended
                        || (apManager != null && !apManager.isApActive())
                        || (btBootstrap != null && !btBootstrap.isRunning());
                if (needRecover) {
                    Log.i(TAG, "LP0 wake (" + act + ", wasSuspended=" + wasSuspended + ") -> immediate ap0 + WPP recovery");
                    apHealthTick = 0;
                    if (wasSuspended && btBootstrap != null) {
                        btBootstrap.stop();
                    }
                    acquirePerfLocks();
                    ensureHeadUnitBluetoothEnabled("LP0_WAKE:" + act);
                    startServerLoop(DspContract.DEFAULT_WAA_SERVER_PORT);
                    startHealthLoop();
                    startHuApAsync(wasSuspended);
                }
            } else if (Intent.ACTION_SCREEN_ON.equals(act)) {
                // B2: Never allow a transient SCREEN_ON (e.g. door/welcome chime) to override lp0Suspended.
                if (lp0Suspended.get() || !huApMode) return;
                boolean needHeal = (apManager != null && !apManager.isApActive())
                        || (btBootstrap != null && !btBootstrap.isRunning());
                if (needHeal) {
                    Log.i(TAG, "SCREEN_ON while awake -> healing ap0/WPP");
                    startServerLoop(DspContract.DEFAULT_WAA_SERVER_PORT);
                    startHealthLoop();
                    startHuApAsync(false);
                }
            } else if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(act)) {
                int btState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
                if (btState == BluetoothAdapter.STATE_OFF || btState == BluetoothAdapter.STATE_TURNING_OFF) {
                    Log.i(TAG, "BT adapter state=" + btState + " -> stopping WPP RFCOMM listener (no shutdown BT fight)");
                    Thread t = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            synchronized (apLock) {
                                BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
                                if (ad != null && ad.isEnabled()) return;
                                if (btBootstrap != null) btBootstrap.stop();
                            }
                        }
                    }, "WAA-BtOff");
                    t.setDaemon(true);
                    t.start();
                } else if (btState == BluetoothAdapter.STATE_ON && huApMode && !lp0Suspended.get()) {
                    Log.i(TAG, "BT adapter STATE_ON -> rebinding WPP RFCOMM listener");
                    Thread t = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            synchronized (apLock) {
                                if (destroyed.get() || lp0Suspended.get() || !huApMode) return;
                                if (apManager != null && apManager.isApActive() && btBootstrap != null) {
                                    if (!btBootstrap.isRunning()) btBootstrap.start();
                                    if (!sessionActive.get()) btBootstrap.kickBondedPhones(true);
                                }
                            }
                        }
                    }, "WAA-BtOn");
                    t.setDaemon(true);
                    t.start();
                }
            } else if (WifiManager.NETWORK_STATE_CHANGED_ACTION.equals(act)) {
                if (huApMode && sessionActive.get() && !lp0Suspended.get() && apManager != null) {
                    NetworkInfo netInfo = intent.getParcelableExtra(WifiManager.EXTRA_NETWORK_INFO);
                    boolean disconnected = (netInfo != null && !netInfo.isConnected());
                    if (!disconnected) {
                        String wlanIp = getWlan0Ip();
                        disconnected = (wlanIp == null || wlanIp.length() == 0);
                    }
                    if (disconnected) {
                        Log.i(TAG, "wlan0 lost connectivity while bridging (driveway departure) -> suppressing wlan0 scans");
                        apManager.setWlan0ScanSuppressed(true, false);
                    }
                }
            }
        }
    };

    public static boolean isRunning() {
        return running;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        destroyed.set(false);
        prefs = getSharedPreferences(DspContract.PREF_WAA, MODE_PRIVATE);
        startForeground(78, new Notification());

        apManager = new HeadUnit5gApManager(this);
        btBootstrap = new AaWirelessBtBootstrap(this, new AaWirelessBtBootstrap.CredentialProvider() {
            @Override public boolean isApReady() { return apManager != null && apManager.isApActive(); }
            @Override public boolean isTcpSessionActive() { return sessionActive.get(); }
            @Override public String getApIp() { return apManager != null ? apManager.getApIp() : HeadUnit5gApManager.AP_IP; }
            @Override public int getTcpPort() { return DspContract.DEFAULT_WAA_SERVER_PORT; }
            @Override public String getSsid() { return apManager != null ? apManager.getSsid() : HeadUnit5gApManager.DEFAULT_SSID; }
            @Override public String getPassphrase() { return apManager != null ? apManager.getPassphrase() : ""; }
            @Override public String getBssidUpper() { return apManager != null ? apManager.getBssidUpper() : ""; }
            @Override public void onBtStateChanged(String st) {
                btStatus = st != null ? st : "";
                broadcastState();
            }
        });

        IntentFilter f = new IntentFilter();
        f.addAction(DspContract.ACTION_WAA_HOOK_STATE);
        registerReceiver(hookReceiver, f);

        IntentFilter pf = new IntentFilter();
        pf.addAction(ACTION_HMI_SERVICE_PRE_STOP);
        pf.addAction(ACTION_HMI_SERVICE_STOP);
        pf.addAction(ACTION_HMI_SERVICE_STOP_I);
        pf.addAction(ACTION_HMI_SERVICE_START);
        pf.addAction(ACTION_HMI_SERVICE_RESTART);
        pf.addAction(ACTION_ADA_STARTED);
        pf.addAction(Intent.ACTION_SCREEN_ON);
        pf.addAction(Intent.ACTION_SCREEN_OFF);
        pf.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        pf.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        registerReceiver(powerBtReceiver, pf);

        queryHookState();
        applyConfigFromPrefs();
        broadcastState();
        Log.i(TAG, "WirelessAaService started (5 GHz ap0 + waa_ap0_ctl)");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP_SERVICE.equals(action)) {
            stopServerLoop();
            stopHealthLoop();
            stopHuApAsync();
            closeActiveSession("Stopped by user");
            releasePerfLocks();
            stopSelf();
            return START_NOT_STICKY;
        } else if (ACTION_CONNECT_NOW.equals(action)) {
            queryHookState();
            startManualConnect();
        } else if (ACTION_DISCONNECT_NOW.equals(action)) {
            closeActiveSession("Disconnected by user");
            sendHookDisconnect();
        } else if (ACTION_KICK_BT.equals(action)) {
            queryHookState();
            ensureHeadUnitBluetoothEnabled("ACTION_KICK_BT");
            if (huApMode && apManager != null && !apManager.isApActive()) {
                startHuApAsync(false);
            } else if (btBootstrap != null) {
                if (!btBootstrap.isRunning()) btBootstrap.start();
                btBootstrap.kickBondedPhones(true);
                svcDetail = "Sent native AA Wireless BT RFCOMM handshake...";
                broadcastState();
            }
        } else if (ACTION_RESTART_AP.equals(action)) {
            prefs.edit().putBoolean(DspContract.PREF_WAA_HU_AP_MODE, true).apply();
            huApMode = true;
            acquirePerfLocks();
            startServerLoop(DspContract.DEFAULT_WAA_SERVER_PORT);
            startHealthLoop();
            startHuApAsync(true);
        } else if (ACTION_CYCLE_CHANNEL.equals(action)) {
            if (apManager != null) {
                int newCh = apManager.cycleChannel();
                svcDetail = "Switched 5 GHz AP to Ch " + newCh + " — restarting ap0...";
                broadcastState();
                if (huApMode) {
                    startHuApAsync(true);
                }
            }
        } else if (ACTION_ROTATE_KEY.equals(action)) {
            if (apManager != null) {
                apManager.rotatePassphrase();
                svcDetail = "Rotated 5 GHz WPA2 key — restarting ap0 (BT RFCOMM auto-updates phone)";
                broadcastState();
                if (huApMode) {
                    startHuApAsync(true);
                }
            }
        } else if (ACTION_RESET_SSID.equals(action)) {
            if (apManager != null) {
                String newSsid = apManager.resetSsidAndPassphrase();
                svcDetail = "Reset 5 GHz SSID -> " + newSsid + " — restarting ap0 (BT RFCOMM auto-updates phone)";
                broadcastState();
                if (huApMode) {
                    startHuApAsync(true);
                }
            }
        } else if (ACTION_TOGGLE_CARPLAY_IE.equals(action)) {
            if (apManager != null) {
                boolean nv = !apManager.isCarPlayIeEnabled();
                apManager.setCarPlayIeEnabled(nv);
                svcDetail = "CarPlay Apple IE " + (nv ? "ON" : "OFF") + " — restarting ap0...";
                broadcastState();
                if (huApMode) {
                    startHuApAsync(true);
                }
            }
        } else if (ACTION_SHARED_AP_QUERY.equals(action)) {
            boolean ensureUp = intent != null && intent.getBooleanExtra(DspContract.EXTRA_WAA_ENSURE_AP, false);
            if (ensureUp && apManager != null && !apManager.isApActive()) {
                prefs.edit().putBoolean(DspContract.PREF_WAA_HU_AP_MODE, true).apply();
                huApMode = true;
                acquirePerfLocks();
                startServerLoop(DspContract.DEFAULT_WAA_SERVER_PORT);
                startHealthLoop();
                startHuApAsync(false);
            }
            broadcastState();
        } else if (ACTION_SYNC_CONFIG.equals(action)) {
            applyConfigFromPrefs();
        } else if (ACTION_QUERY_STATE.equals(action)) {
            queryHookState();
            broadcastState();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        destroyed.set(true);
        mainHandler.removeCallbacksAndMessages(null);
        stopHealthLoop();
        stopServerLoop();
        if (btBootstrap != null) {
            btBootstrap.stop();
        }
        if (apManager != null) apManager.stopAp();
        closeActiveSession("Service destroyed");
        releasePerfLocks();
        try { unregisterReceiver(hookReceiver); } catch (Throwable ignored) {}
        try { unregisterReceiver(powerBtReceiver); } catch (Throwable ignored) {}
        super.onDestroy();
        Log.i(TAG, "WirelessAaService destroyed");
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private boolean isAutoEnableBt() {
        return prefs == null || prefs.getBoolean(DspContract.PREF_WAA_AUTO_ENABLE_BT, true);
    }

    /**
     * Ensures MY16ADA Bluetooth is enabled by default whenever 5 GHz Wireless AA is active/listening:
     *  1) Requests AndroidAutoService hook (ACTION_WAA_ENSURE_BT_ON) + direct IHftApService.setBluetoothPower(2)
     *     so Honda's HandsFreeLink state machine turns ON (2) and starts HftAutoConnect;
     *  2) Calls BluetoothAdapter.getDefaultAdapter().enable() (BLUETOOTH_ADMIN on API 17) so BlueZ
     *     comes up immediately even on cold boot without touching Honda Settings.
     */
    private boolean isScreenInteractive() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isScreenOn();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private void ensureHeadUnitBluetoothEnabled(final String reason) {
        if (!huApMode || !isAutoEnableBt() || lp0Suspended.get() || destroyed.get() || !isScreenInteractive()) return;
        final BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || adapter.isEnabled() || adapter.getState() == BluetoothAdapter.STATE_TURNING_ON) {
            return;
        }
        long now = System.currentTimeMillis();
        if ((now - lastBtEnableAttemptMs) < BT_AUTO_ENABLE_COOLDOWN_MS) {
            return;
        }
        if (!btEnablingInFlight.compareAndSet(false, true)) {
            return;
        }
        lastBtEnableAttemptMs = now;
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (lp0Suspended.get() || destroyed.get() || adapter.isEnabled()) return;
                    Log.i(TAG, "Bluetooth is OFF (" + reason + ") -> auto-enabling HandsFreeLink + BluetoothAdapter");
                    btStatus = "Enabling Head-Unit Bluetooth...";
                    broadcastState();

                    // 1. Ask AndroidAutoService hook to call OEM changeBluetoothPowerOn() (IHftApService.setBluetoothPower(2))
                    try {
                        Intent req = new Intent(DspContract.ACTION_WAA_ENSURE_BT_ON);
                        req.setPackage(DspContract.TARGET_AA_PACKAGE);
                        sendBroadcast(req);
                    } catch (Throwable ignored) {}

                    // 2. Also try direct bind to IHftApService.setBluetoothPower(2) from WirelessAaService
                    boolean hftRequested = tryEnableViaHftApService();

                    if (hftRequested) {
                        try { Thread.sleep(900L); } catch (InterruptedException ignored) { return; }
                    }
                    if (!lp0Suspended.get() && !destroyed.get()
                            && !adapter.isEnabled()
                            && adapter.getState() != BluetoothAdapter.STATE_TURNING_ON) {
                        boolean en = adapter.enable();
                        Log.i(TAG, "BluetoothAdapter.enable() -> " + en + " (reason=" + reason + ")");
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "ensureHeadUnitBluetoothEnabled error: " + t.getMessage());
                } finally {
                    btEnablingInFlight.set(false);
                }
            }
        }, "WAA-AutoEnableBt");
        worker.setDaemon(true);
        worker.start();
    }

    private boolean tryEnableViaHftApService() {
        ServiceConnection conn = null;
        try {
            final IBinder[] holder = new IBinder[1];
            final CountDownLatch latch = new CountDownLatch(1);
            conn = new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder service) {
                    holder[0] = service;
                    latch.countDown();
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {}
            };
            Intent bindIntent = new Intent("com.mitsubishielectric.ada.appservice.hft.IHftApService");
            boolean bound = bindService(bindIntent, conn, Context.BIND_AUTO_CREATE);
            if (!bound) {
                conn = null;
                return false;
            }
            if (!latch.await(1200L, TimeUnit.MILLISECONDS) || holder[0] == null) {
                return false;
            }
            Class<?> stubCls = Class.forName("com.mitsubishielectric.ada.appservice.hft.IHftApService$Stub");
            Object hftSvc = stubCls.getMethod("asInterface", IBinder.class).invoke(null, holder[0]);
            if (hftSvc == null) return false;
            int curPwr = ((Integer) hftSvc.getClass().getMethod("getBluetoothPower").invoke(hftSvc)).intValue();
            if (curPwr == 2) {
                return true;
            }
            int ret = ((Integer) hftSvc.getClass().getMethod("setBluetoothPower", int.class).invoke(hftSvc, 2)).intValue();
            Log.i(TAG, "IHftApService.setBluetoothPower(2) -> status=" + ret + " (was=" + curPwr + ")");
            return ret == 0;
        } catch (Throwable t) {
            Log.d(TAG, "tryEnableViaHftApService skipped: " + t.getMessage());
            return false;
        } finally {
            if (conn != null) {
                try { unbindService(conn); } catch (Throwable ignored) {}
            }
        }
    }

    private void queryHookState() {
        Intent q = new Intent(DspContract.ACTION_WAA_QUERY_HOOK);
        q.setPackage(DspContract.TARGET_AA_PACKAGE);
        sendBroadcast(q);
    }

    private void sendHookDisconnect() {
        sendHookDisconnect(activeSessionSockName);
    }

    private void sendHookDisconnect(String sockName) {
        Intent d = new Intent(DspContract.ACTION_WAA_DISCONNECT);
        d.setPackage(DspContract.TARGET_AA_PACKAGE);
        if (sockName != null && sockName.length() > 0) {
            d.putExtra(DspContract.EXTRA_WAA_SOCKET, sockName);
        }
        sendBroadcast(d);
    }

    private void applyConfigFromPrefs() {
        boolean wantHuAp = prefs.getBoolean(DspContract.PREF_WAA_HU_AP_MODE, true);
        huApMode = wantHuAp;
        if (wantHuAp) {
            acquirePerfLocks();
            ensureHeadUnitBluetoothEnabled("applyConfigFromPrefs");
            startServerLoop(DspContract.DEFAULT_WAA_SERVER_PORT);
            startHuApAsync(false);
            startHealthLoop();
        } else {
            stopHealthLoop();
            stopServerLoop();
            stopHuApAsync();
            if (!sessionActive.get()) releasePerfLocks();
        }

        if (!sessionActive.get()) {
            updateIdleState(wantHuAp ? "5 GHz HU AP + Native AA Wireless ready" : "5 GHz AP OFF");
        }
        broadcastState();
    }

    private void startHuApAsync(final boolean forceRestart) {
        if (apStarting || destroyed.get()) return;
        apStarting = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    synchronized (apLock) {
                        if (!huApMode || destroyed.get() || lp0Suspended.get() || apManager == null) return;
                        if (forceRestart && btBootstrap != null) {
                            btBootstrap.stop();
                        }
                        boolean ok = forceRestart ? apManager.restartAp() : apManager.startAp();
                        if (!sessionActive.get()) {
                            svcDetail = apManager.getStatusMessage();
                        }
                        if (ok && btBootstrap != null && !lp0Suspended.get() && !destroyed.get()) {
                            try { Thread.sleep(350L); } catch (InterruptedException ignored) {}
                            if (!lp0Suspended.get() && !destroyed.get() && apManager.isApActive()) {
                                if (!btBootstrap.start()) {
                                    ensureHeadUnitBluetoothEnabled("startHuApAsync");
                                } else {
                                    btBootstrap.kickBondedPhones(true);
                                }
                            }
                        }
                        broadcastState();
                    }
                } finally {
                    apStarting = false;
                }
            }
        }, "WAA-Start5gAp");
        t.setDaemon(true);
        t.start();
    }

    private void stopHuApAsync() {
        if (btBootstrap != null) {
            btBootstrap.stop();
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                synchronized (apLock) {
                    if (apManager != null) {
                        apManager.stopAp();
                    }
                    broadcastState();
                }
            }
        }, "WAA-Stop5gAp");
        t.setDaemon(true);
        t.start();
    }

    private synchronized void acquirePerfLocks() {
        try {
            // IMPORTANT: Do NOT hold WIFI_MODE_FULL_HIGH_PERF on wlan0 in huApMode!
            // On TI WL18xxQ (single shared phy0 for wlan0 + ap0), holding a WifiLock while
            // wlan0 is out of range of home Wi-Fi forces ~60s multi-band wpa_supplicant scans
            // that stall ap0 TX queues and trigger AUTH_TIMEOUT / DEAUTH_LEAVING.
            if (huApMode) {
                if (wifiLock != null && wifiLock.isHeld()) {
                    wifiLock.release();
                }
            } else {
                if (wifiLock == null) {
                    WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                    if (wm != null) {
                        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "WAA-5G-HighPerf");
                        wifiLock.setReferenceCounted(false);
                    }
                }
                if (wifiLock != null && !wifiLock.isHeld()) {
                    wifiLock.acquire();
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "WifiLock update failed: " + t.getMessage());
        }
        // B1: Never hold PARTIAL_WAKE_LOCK while idle; wakeLock is strictly scoped to active
        // TCP bridge sessions via acquireBridgeWakeLock() / releaseBridgeWakeLock().
        if (!sessionActive.get() || lp0Suspended.get()) {
            releaseBridgeWakeLock();
        }
    }

    private synchronized void acquireBridgeWakeLock() {
        if (lp0Suspended.get() || destroyed.get()) return;
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WAA-5G-Bridge");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null && !wakeLock.isHeld()) {
                wakeLock.acquire();
            }
        } catch (Throwable t) {
            Log.w(TAG, "Bridge WakeLock acquire failed: " + t.getMessage());
        }
    }

    private synchronized void releaseBridgeWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignored) {}
    }

    private synchronized void releasePerfLocks() {
        try {
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (Throwable ignored) {}
        releaseBridgeWakeLock();
    }

    private void updateIdleState(String detail) {
        if (sessionActive.get()) return;
        svcState = serverMode ? STATE_LISTENING : STATE_IDLE;
        if (detail != null) {
            svcDetail = detail;
        }
        activePeer = "";
    }

    // =========================================================================
    // MANUAL CONNECT (ENSURES ap0 UP, PROBES ap0 LEASES :5277, OR KICKS BT)
    // =========================================================================
    private void startManualConnect() {
        if (sessionActive.get()) {
            svcDetail = "Session already active (" + activePeer + ")";
            broadcastState();
            return;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                if (destroyed.get() || sessionActive.get() || apManager == null) return;
                if (!huApMode) {
                    prefs.edit().putBoolean(DspContract.PREF_WAA_HU_AP_MODE, true).apply();
                    huApMode = true;
                    acquirePerfLocks();
                    startServerLoop(DspContract.DEFAULT_WAA_SERVER_PORT);
                    startHealthLoop();
                }
                if (!apManager.isApActive()) {
                    startHuApAsync(false);
                    svcDetail = apManager.getStatusMessage();
                    broadcastState();
                    return;
                }
                // Optional DHU fallback: probe any client already leased on 5 GHz ap0 (:5277)
                List<String> apClients = apManager.getConnectedClientIps();
                for (String clientIp : apClients) {
                    if (connectAndBridge(clientIp, DspContract.DEFAULT_WAA_CLIENT_PORT, 1200)) {
                        return;
                    }
                }
                if (btBootstrap != null) {
                    if (!btBootstrap.isRunning()) btBootstrap.start();
                    btBootstrap.kickBondedPhones(true);
                    svcDetail = "5 GHz AP UP (" + apManager.getSsid() + ") — kicked BT RFCOMM handshake";
                    broadcastState();
                }
            }
        }, "WAA-ManualConnect");
        t.start();
    }

    private boolean connectAndBridge(String targetHost, int port, int timeoutMs) {
        if (!sessionActive.compareAndSet(false, true)) {
            return false;
        }
        Socket sock = null;
        try {
            sock = new Socket();
            sock.setTcpNoDelay(true);
            sock.setKeepAlive(true);
            sock.connect(new InetSocketAddress(targetHost, port), timeoutMs);
            Log.i(TAG, "TCP connected to ap0 peer " + targetHost + ":" + port);
            runBridgeSession(sock, targetHost + ":" + port);
            sock = null;
            return true;
        } catch (IOException e) {
            closeQuietly(sock);
            sessionActive.set(false);
            return false;
        }
    }

    // =========================================================================
    // 5 GHZ AP & BT HEALTH MONITOR (AUTO-HEALS AFTER LP0 SLEEP / WAKE)
    // =========================================================================
    private void startHealthLoop() {
        if (healthThreadRunning) return;
        healthThreadRunning = true;
        healthThread = new Thread(new Runnable() {
            @Override
            public void run() {
                Log.i(TAG, "5 GHz AP health monitor started");
                while (healthThreadRunning && !destroyed.get()) {
                    try {
                        if (!lp0Suspended.get() && !sessionActive.get() && huApMode && apManager != null) {
                            apHealthTick++;
                            if (!apManager.isApActive() && (apHealthTick % 3) == 1) {
                                Log.i(TAG, "5 GHz ap0 down (e.g. after LP0 wake) -> restarting AP");
                                startHuApAsync(false);
                            } else if (apManager.isApActive() && btBootstrap != null) {
                                if (!btBootstrap.isRunning()) {
                                    if (btBootstrap.start()) {
                                        btBootstrap.kickBondedPhones(false);
                                    } else {
                                        ensureHeadUnitBluetoothEnabled("healthMonitor");
                                    }
                                }
                            }
                        }
                        Thread.sleep(HEALTH_POLL_MS);
                    } catch (InterruptedException ie) {
                        break;
                    } catch (Throwable t) {
                        Log.e(TAG, "Health monitor error", t);
                    }
                }
                healthThreadRunning = false;
                Log.i(TAG, "5 GHz AP health monitor stopped");
            }
        }, "WAA-ApHealth");
        healthThread.start();
    }

    private void stopHealthLoop() {
        healthThreadRunning = false;
        Thread t = healthThread;
        healthThread = null;
        if (t != null) t.interrupt();
    }

    // =========================================================================
    // INBOUND AAP TCP LISTENER ON :5288 (NATIVE WIRELESS ANDROID AUTO)
    // =========================================================================
    private void startServerLoop(final int port) {
        synchronized (serverLock) {
            if (listenSocket != null && !listenSocket.isClosed() && listenSocket.getLocalPort() == port) {
                serverMode = true;
                return;
            }
        }
        stopServerLoop();
        serverMode = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                ServerSocket ss = null;
                try {
                    ss = new ServerSocket();
                    ss.setReuseAddress(true);
                    ss.bind(new InetSocketAddress(port));
                    synchronized (serverLock) {
                        listenSocket = ss;
                    }
                    Log.i(TAG, "AAP TCP server listening on port " + port);
                    updateIdleState("Listening on " + HeadUnit5gApManager.AP_IP + ":" + port);
                    broadcastState();

                    while (serverMode && !destroyed.get() && !ss.isClosed()) {
                        Socket client = ss.accept();
                        String peer = client.getRemoteSocketAddress() != null
                                ? client.getRemoteSocketAddress().toString() : "peer";
                        Log.i(TAG, "Incoming AAP TCP connection from " + peer);

                        if (!sessionActive.compareAndSet(false, true)) {
                            Log.w(TAG, "Rejecting incoming TCP from " + peer + " (bridge busy)");
                            closeQuietly(client);
                            continue;
                        }
                        try {
                            client.setTcpNoDelay(true);
                            client.setKeepAlive(true);
                            runBridgeSession(client, peer);
                        } catch (Throwable ex) {
                            Log.e(TAG, "Server bridge session error", ex);
                            closeQuietly(client);
                            sessionActive.set(false);
                        }
                    }
                } catch (IOException e) {
                    if (serverMode && !destroyed.get()) {
                        Log.e(TAG, "Server socket error on port " + port, e);
                        svcDetail = "Listen error on :" + port + ": " + e.getMessage();
                    }
                } finally {
                    closeQuietly(ss);
                    synchronized (serverLock) {
                        if (listenSocket == ss) listenSocket = null;
                    }
                    if (!destroyed.get()) {
                        updateIdleState(serverMode ? "Listener stopped" : "5 GHz AP OFF");
                        broadcastState();
                    }
                }
            }
        }, "WAA-TcpServer");
        synchronized (serverLock) {
            listenThread = t;
        }
        t.start();
    }

    private void stopServerLoop() {
        serverMode = false;
        ServerSocket ss;
        synchronized (serverLock) {
            ss = listenSocket;
            listenSocket = null;
            listenThread = null;
        }
        closeQuietly(ss);
    }

    // =========================================================================
    // CORE BRIDGE: EPHEMERAL LocalServerSocket HANDOFF + FULL-DUPLEX PUMP
    // =========================================================================
    private void runBridgeSession(final Socket tcpSock, final String peerDesc) {
        LocalServerSocket lss = null;
        LocalSocket localSock = null;
        final String sockName = "io.github.zansatsu0.hondadsp.waa." + Long.toHexString(rng.nextLong());
        final AtomicBoolean handoffDone = new AtomicBoolean(false);
        final AtomicBoolean handoffTimedOut = new AtomicBoolean(false);
        mainHandler.removeCallbacks(pendingRehandoffTask);
        activeSessionSockName = sockName;

        try {
            svcState = STATE_HANDOFF;
            svcDetail = "Handing off to Honda AndroidAutoService...";
            activePeer = peerDesc;
            rxBytes.set(0L);
            txBytes.set(0L);
            broadcastState();

            acquirePerfLocks();
            acquireBridgeWakeLock();
            try {
                tcpSock.setTcpNoDelay(true);
                tcpSock.setKeepAlive(true);
                tcpSock.setSendBufferSize(131072);
                tcpSock.setReceiveBufferSize(131072);
            } catch (Throwable ignored) {}

            lss = new LocalServerSocket(sockName);
            synchronized (sessionLock) {
                activeTcpSocket = tcpSock;
                activeHandoffServer = lss;
                activeHandoffSockName = sockName;
            }

            // Directed broadcast to Honda's AndroidAutoService Xposed hook
            Intent handoff = new Intent(DspContract.ACTION_WAA_CONNECT);
            handoff.setPackage(DspContract.TARGET_AA_PACKAGE);
            handoff.putExtra(DspContract.EXTRA_WAA_SOCKET, sockName);
            sendBroadcast(handoff);

            // Watchdog to cleanly unblock LocalServerSocket.accept() on Android 4.2.2 Bionic
            final LocalServerSocket lssRef = lss;
            Runnable timeoutWake = new Runnable() {
                @Override
                public void run() {
                    if (handoffDone.compareAndSet(false, true)) {
                        handoffTimedOut.set(true);
                        wakeAndCloseLocalServer(lssRef, sockName);
                    }
                }
            };
            mainHandler.postDelayed(timeoutWake, HANDOFF_TIMEOUT_MS);

            LocalSocket accepted = lss.accept();
            mainHandler.removeCallbacks(timeoutWake);
            synchronized (sessionLock) {
                if (activeHandoffServer == lss) {
                    activeHandoffServer = null;
                    activeHandoffSockName = null;
                }
            }

            if (handoffTimedOut.get() || !handoffDone.compareAndSet(false, true) || destroyed.get()) {
                closeQuietly(accepted);
                throw new IOException("Handoff timed out or cancelled waiting for Honda AndroidAutoService hook");
            }
            localSock = accepted;
            try {
                localSock.setSendBufferSize(131072);
                localSock.setReceiveBufferSize(131072);
            } catch (Throwable ignored) {}

            try {
                Credentials cred = localSock.getPeerCredentials();
                if (cred != null) {
                    Log.i(TAG, "LocalSocket accepted from Honda AA pid=" + cred.getPid() + " uid=" + cred.getUid());
                }
            } catch (Throwable ignored) {}

            closeQuietly(lss);
            lss = null;

            synchronized (sessionLock) {
                activeTcpSocket = tcpSock;
                activeLocalSocket = localSock;
            }

            svcState = STATE_BRIDGING;
            svcDetail = "Bridging AAP <-> " + peerDesc;
            if (huApMode && apManager != null) {
                String wlanIp = getWlan0Ip();
                apManager.setWlan0ScanSuppressed(true, wlanIp != null && wlanIp.length() > 0);
            }
            broadcastState();
            mainHandler.removeCallbacks(statsTicker);
            mainHandler.postDelayed(statsTicker, STATS_TICK_INTERVAL_MS);

            final Socket tSock = tcpSock;
            final LocalSocket lSock = localSock;
            final InputStream tcpIn = tSock.getInputStream();
            final OutputStream tcpOut = tSock.getOutputStream();
            final InputStream localIn = lSock.getInputStream();
            final OutputStream localOut = lSock.getOutputStream();

            Thread localToTcp = new Thread(new Runnable() {
                @Override
                public void run() {
                    pumpStream("Local->TCP", localIn, tcpOut, txBytes);
                    closeActiveSession("Honda AA closed transport");
                }
            }, "WAA-Local2TCP");
            localToTcp.start();

            pumpStream("TCP->Local", tcpIn, localOut, rxBytes);
            closeActiveSession("Phone disconnected TCP");
            sendHookDisconnect(sockName);

            try { localToTcp.join(1500L); } catch (InterruptedException ignored) {}
            Log.i(TAG, "Bridge session closed: rx=" + rxBytes.get() + "B tx=" + txBytes.get() + "B");
        } catch (IOException e) {
            Log.w(TAG, "Bridge session error: " + e.getMessage());
            svcDetail = "Handoff/Bridge error: " + e.getMessage();
        } finally {
            mainHandler.removeCallbacks(statsTicker);
            closeQuietly(lss);
            synchronized (sessionLock) {
                if (activeHandoffServer == lss) {
                    activeHandoffServer = null;
                    activeHandoffSockName = null;
                }
                if (activeTcpSocket == tcpSock) activeTcpSocket = null;
                if (activeLocalSocket == localSock) activeLocalSocket = null;
            }
            closeQuietly(localSock);
            closeQuietly(tcpSock);
            if (sockName.equals(activeSessionSockName)) {
                activeSessionSockName = "";
            }
            sessionActive.set(false);
            releaseBridgeWakeLock();
            if (huApMode && apManager != null && !destroyed.get() && !lp0Suspended.get()) {
                String wlanIp = getWlan0Ip();
                apManager.setWlan0ScanSuppressed(false, wlanIp != null && wlanIp.length() > 0);
                if (apManager.isApActive() && btBootstrap != null) {
                    mainHandler.removeCallbacks(pendingRehandoffTask);
                    mainHandler.postDelayed(pendingRehandoffTask, REHANDOFF_SETTLE_MS);
                }
            }
            updateIdleState(null);
            broadcastState();
        }
    }

    private void pumpStream(String dir, InputStream in, OutputStream out, AtomicLong counter) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        } catch (Throwable ignored) {}
        byte[] buf = new byte[BRIDGE_BUF_SIZE];
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                counter.addAndGet(n);
            }
            Log.i(TAG, dir + " reached EOF");
        } catch (IOException e) {
            Log.i(TAG, dir + " stopped: " + e.getMessage());
        }
    }

    private void closeActiveSession(String reason) {
        Socket t;
        LocalSocket l;
        LocalServerSocket hss;
        String hname;
        synchronized (sessionLock) {
            t = activeTcpSocket;
            l = activeLocalSocket;
            hss = activeHandoffServer;
            hname = activeHandoffSockName;
            activeTcpSocket = null;
            activeLocalSocket = null;
            activeHandoffServer = null;
            activeHandoffSockName = null;
        }
        if (t != null || l != null || hss != null) {
            Log.i(TAG, "Closing active bridge session: " + reason);
            svcDetail = reason;
        }
        if (hss != null && hname != null) {
            wakeAndCloseLocalServer(hss, hname);
        }
        closeQuietly(l);
        closeQuietly(t);
    }

    private void wakeAndCloseLocalServer(LocalServerSocket lss, String sockName) {
        LocalSocket dummy = null;
        try {
            dummy = new LocalSocket();
            dummy.connect(new LocalSocketAddress(sockName, LocalSocketAddress.Namespace.ABSTRACT));
        } catch (Throwable ignored) {
        } finally {
            closeQuietly(dummy);
            closeQuietly(lss);
        }
    }

    // =========================================================================
    // INTERFACE IP & STATE BROADCASTS (INTERNAL + SIGNATURE-GUARDED SHARED AP)
    // =========================================================================
    public String getWlan0Ip() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                DhcpInfo dhcp = wm.getDhcpInfo();
                if (dhcp != null && dhcp.ipAddress != 0) {
                    return intToIpv4(dhcp.ipAddress);
                }
            }
        } catch (Throwable ignored) {}
        return findWlanIpv4();
    }

    private static String intToIpv4(int ip) {
        return (ip & 0xFF) + "."
                + ((ip >> 8) & 0xFF) + "."
                + ((ip >> 16) & 0xFF) + "."
                + ((ip >> 24) & 0xFF);
    }

    private static String findWlanIpv4() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (nif == null || !nif.isUp() || nif.isLoopback()) continue;
                String name = nif.getName();
                if (name == null || !name.startsWith("wlan")) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private void broadcastState() {
        Intent out = new Intent(DspContract.ACTION_WAA_SERVICE_STATE);
        out.setPackage(getPackageName());
        out.putExtra(DspContract.EXTRA_WAA_SVC_STATE, svcState);
        out.putExtra(DspContract.EXTRA_WAA_SVC_DETAIL, svcDetail);
        out.putExtra(DspContract.EXTRA_WAA_LOCAL_IP, getWlan0Ip());
        out.putExtra(DspContract.EXTRA_WAA_PEER, activePeer);
        out.putExtra(DspContract.EXTRA_WAA_LISTENING, serverMode);
        out.putExtra(DspContract.EXTRA_WAA_RX_BYTES, rxBytes.get());
        out.putExtra(DspContract.EXTRA_WAA_TX_BYTES, txBytes.get());
        out.putExtra(DspContract.EXTRA_WAA_HOOK_ALIVE, hookAlive);
        out.putExtra(DspContract.EXTRA_WAA_AA_STATE, hookAaState);
        out.putExtra(DspContract.EXTRA_WAA_WIRELESS_ACTIVE, hookWirelessActive);
        if (apManager != null) {
            out.putExtra(DspContract.EXTRA_WAA_AP_ACTIVE, apManager.isApActive());
            out.putExtra(DspContract.EXTRA_WAA_AP_STATUS, apManager.getStatusMessage());
            out.putExtra(DspContract.EXTRA_WAA_AP_IFACE, apManager.getApIface());
            out.putExtra(DspContract.EXTRA_WAA_AP_IP, apManager.getApIp());
            out.putExtra(DspContract.EXTRA_WAA_AP_SSID, apManager.getSsid());
            out.putExtra(DspContract.EXTRA_WAA_AP_BSSID, apManager.getBssidUpper());
            out.putExtra(DspContract.EXTRA_WAA_AP_CHANNEL, apManager.getChannel());
            out.putExtra(DspContract.EXTRA_WAA_AP_CLIENTS, apManager.getConnectedClientIps().size());
            out.putExtra(DspContract.EXTRA_WAA_AP_CARPLAY_IE, apManager.isCarPlayIeEnabled());
        }
        out.putExtra(DspContract.EXTRA_WAA_BT_STATE, btStatus);
        sendBroadcast(out);
        // Also share non-secret WAA service telemetry with same-signature sibling apps (e.g. io.github.zansatsu0.headunitdiag)
        Intent sharedSvc = new Intent(out);
        sharedSvc.setPackage(null);
        sendBroadcast(sharedSvc, DspContract.PERM_SHARED_AP_STATE);
        broadcastSharedApState();
    }

    private void broadcastSharedApState() {
        if (apManager == null) return;
        Intent ap = new Intent(DspContract.ACTION_WAA_AP_STATE);
        ap.putExtra(DspContract.EXTRA_WAA_AP_ACTIVE, apManager.isApActive());
        ap.putExtra(DspContract.EXTRA_WAA_AP_STATUS, apManager.getStatusMessage());
        ap.putExtra(DspContract.EXTRA_WAA_AP_IFACE, apManager.getApIface());
        ap.putExtra(DspContract.EXTRA_WAA_AP_IP, apManager.getApIp());
        ap.putExtra(DspContract.EXTRA_WAA_AP_SSID, apManager.getSsid());
        ap.putExtra(DspContract.EXTRA_WAA_AP_PSK, apManager.getPassphrase());
        ap.putExtra(DspContract.EXTRA_WAA_AP_BSSID, apManager.getBssidUpper());
        ap.putExtra(DspContract.EXTRA_WAA_AP_CHANNEL, apManager.getChannel());
        ap.putExtra(DspContract.EXTRA_WAA_AP_CLIENTS, apManager.getConnectedClientIps().size());
        ap.putExtra(DspContract.EXTRA_WAA_AP_CARPLAY_IE, apManager.isCarPlayIeEnabled());
        ap.putExtra(DspContract.EXTRA_WAA_AP_VENDOR_IE_HEX, apManager.getVendorElementsHex());
        sendBroadcast(ap, DspContract.PERM_SHARED_AP_STATE);
    }

    private static void closeQuietly(Socket s) {
        if (s == null) return;
        try { s.shutdownInput(); } catch (Throwable ignored) {}
        try { s.shutdownOutput(); } catch (Throwable ignored) {}
        try { s.close(); } catch (Throwable ignored) {}
    }

    private static void closeQuietly(ServerSocket s) {
        if (s == null) return;
        try { s.close(); } catch (Throwable ignored) {}
    }

    private static void closeQuietly(LocalSocket s) {
        if (s == null) return;
        try { s.shutdownInput(); } catch (Throwable ignored) {}
        try { s.shutdownOutput(); } catch (Throwable ignored) {}
        try { s.close(); } catch (Throwable ignored) {}
    }

    private static void closeQuietly(LocalServerSocket s) {
        if (s == null) return;
        try { s.close(); } catch (Throwable ignored) {}
    }
}
