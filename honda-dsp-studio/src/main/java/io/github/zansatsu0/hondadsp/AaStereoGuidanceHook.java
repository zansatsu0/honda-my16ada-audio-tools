package io.github.zansatsu0.hondadsp;

import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class AaStereoGuidanceHook implements IXposedHookLoadPackage {

    private static final String TAG = "AA-Stereo";
    private static final String TARGET_AA_PKG = "com.mitsubishielectric.ada.app.androidauto";
    private static final String TARGET_AVAP_PKG = "com.mitsubishielectric.ada.appservice.avapservice";
    private static final String TARGET_V4A_PKG = "com.audlabs.viperfx";
    private static final String TARGET_VEH_COORD_PKG = "com.mitsubishielectric.ada.appservice.vehiclecoordination";
    private static final String TARGET_VEH_INFO_PKG = "com.mitsubishielectric.ada.appservice.vehicleinfomanager";
    private static final String TARGET_CAMERA_PKG = "com.mitsubishielectric.ada.appservice.camera";
    private static final String TARGET_PHONE_COORD_PKG = "com.mitsubishielectric.ada.appservice.phonecoordination";
    private static final String TARGET_HONDAHACK_PKG = "cn.autohack.hondahack";

    private static final int STREAM_MUSIC = 0;
    private static final int STREAM_GUIDANCE = 1;
    private static final int STREAM_SYSTEM = 2;
    private static final int DA_STREAM_MUSIC = 12;

    private static final int SOURCE_AA_MUSIC = 45;
    private static final int SOURCE_AA_NAVI = 49;
    private static final int SOURCE_AA_GUIDANCE = 50;
    private static final int SOURCE_AA_SYSTEM = 51;
    private static final int SOURCE_AA_VR_MIC = 52;
    private static final int SOURCE_AA_GUIDANCE_VR = 56;

    // Proven AvApService source IDs & playStatus constants (Honda AvApService AudioSourceControl runtime constants)
    private static final int SOURCE_HFT = 4;
    private static final int SOURCE_RINGBACK = 13;
    private static final int SOURCE_BT_AUDIO = 19;
    private static final int SOURCE_PANDORA = 27;
    private static final int SOURCE_E911 = 32;
    private static final int SOURCE_QQCALL = 33;
    private static final int SOURCE_HELPNET = 34;
    private static final int SOURCE_MOBILE_RINGTONE = 41;
    private static final int SOURCE_CARPLAY_TEL = 53;
    private static final int SOURCE_TCU = 64;
    private static final int SOURCE_E911_GUIDANCE = 65;
    private static final int SOURCE_BT_SIRI = 68;
    private static final int SOURCE_STREAM_VOICE_CALL = 71;
    private static final int SOURCE_STREAM_RING = 73;
    private static final int SOURCE_STREAM_BT_SCO = 76;
    private static final int PLAY_STATUS_PLAYING = 0;
    private static final int PLAY_STATUS_STOPPED = 3;
    private static final int MAX_WIRELESS_EXTRA_RETRIES = 20; // 10 base + 20 extra = 30 retries (3.0s)
    private static final int ENSURE_45_MAX_ATTEMPTS = 4;
    private static final long ENSURE_45_RETRY_DELAY_MS = 40L;
    private static final long HFT_TRANSFER_SETTLE_MS = 1500L;
    private static final long HFT_TRANSFER_RECHECK_MS = 400L;
    private static final String ACTION_ADA_STARTED = "com.honda.displayaudio.system.action.ADA_STARTED";

    private static final int DSP_SIGNAL_PATH_VR = 10;
    private static final int MIC_MODE_CLOSE = 17;
    private static final int MIC_MODE_OPEN = 18;
    private static final long VR_MIC_MUX_SETTLE_MS = 35L;

    private static final int REQ_START = 1;
    private static final int REQ_STOP = 2;
    private static final int RESULT_OK = 1;

    private static final String ACTION_OEM_NOTIFY_PHONE_STATE =
            "com.mitsubishielectric.ada.appservice.phonecoordination.ACTION_NOTIFY_PHONE_STATE";
    private static final String EXTRA_OEM_PHONE_TYPE =
            "com.mitsubishielectric.ada.appservice.phonecoordination.EXTRA_PHONE_TYPE";
    private static final String EXTRA_OEM_PHONE_STATE =
            "com.mitsubishielectric.ada.appservice.phonecoordination.EXTRA_PHONE_STATE";
    private static final int OEM_PHONE_TYPE_ANDROID_AUTO = 2;
    private static final int OEM_AA_STATE_DISCONNECTED = 0;
    private static final int OEM_AA_STATE_AUTHENTICATED = 7;

    private volatile Context aaContext;
    private volatile Object aaServiceRef;
    private volatile Context avapContext;
    private volatile Context phoneCoordContext;
    private volatile LocalSocket wirelessLocalSocket;
    private volatile Object wirelessTransport;
    private volatile String activeWirelessSockName = "";
    private volatile boolean wirelessSessionActive = false;
    private volatile boolean wirelessPhoneStateNotified = false;
    private volatile boolean avapWirelessAaActive = false;
    private volatile boolean phoneCoordWirelessAaActive = false;
    private volatile boolean hhWirelessAaActive = false;
    private volatile int hhShortKey5Override = -1;
    private volatile int hhShortKey6Override = -1;
    private volatile int hhLastSyncedKey5 = -2;
    private volatile int hhLastSyncedKey6 = -2;
    private volatile Object avapDeviceManager;
    private volatile Object avapAudioSourceControl;
    private volatile int avapLastMicMode = MIC_MODE_CLOSE;
    private volatile boolean startupVolEnabled = DspContract.DEFAULT_STARTUP_VOL_ENABLED;
    private volatile int startupVolLevel = DspContract.DEFAULT_STARTUP_VOL_LEVEL;
    private volatile boolean startupVolPendingForWake = true;
    private volatile long lastStartupVolScheduleMs = 0L;
    private final AtomicInteger startupVolGen = new AtomicInteger(0);
    private final AtomicInteger hftInCallGen = new AtomicInteger(0);

    private final Map<Object, Set<Integer>> bypassedByController =
            Collections.synchronizedMap(new WeakHashMap<Object, Set<Integer>>());
    private final AtomicBoolean aaMicOpen = new AtomicBoolean(false);
    private final AtomicInteger aaMicGeneration = new AtomicInteger(0);
    private final Map<Object, Integer> extendedRetryCounts =
            Collections.synchronizedMap(new WeakHashMap<Object, Integer>());
    private final Map<Object, Object> systemIntTracks =
            Collections.synchronizedMap(new WeakHashMap<Object, Object>());
    private final Map<Object, Object> systemMusicTracks =
            Collections.synchronizedMap(new WeakHashMap<Object, Object>());
    private final Map<Object, String> transportSockNames =
            Collections.synchronizedMap(new WeakHashMap<Object, String>());
    private final ThreadLocal<Integer> savedMinBuffer = new ThreadLocal<Integer>();

    private final Map<Object, BroadcastReceiver> aaReceivers =
            Collections.synchronizedMap(new WeakHashMap<Object, BroadcastReceiver>());

    private final Map<Object, BroadcastReceiver> v4aReceivers =
            Collections.synchronizedMap(new WeakHashMap<Object, BroadcastReceiver>());
    private final Map<Object, BroadcastReceiver> avapReceivers =
            Collections.synchronizedMap(new WeakHashMap<Object, BroadcastReceiver>());
    private final Map<Object, BroadcastReceiver> coordReceivers =
            Collections.synchronizedMap(new WeakHashMap<Object, BroadcastReceiver>());
    private final Map<Object, BroadcastReceiver> vehInfoReceivers =
            Collections.synchronizedMap(new WeakHashMap<Object, BroadcastReceiver>());
    private final Map<Object, BroadcastReceiver> camReceivers =
            Collections.synchronizedMap(new WeakHashMap<Object, BroadcastReceiver>());
    private final Map<Object, BroadcastReceiver> phoneCoordReceivers =
            Collections.synchronizedMap(new WeakHashMap<Object, BroadcastReceiver>());
    private final Map<Object, BroadcastReceiver> hhReceivers =
            Collections.synchronizedMap(new WeakHashMap<Object, BroadcastReceiver>());
    private final Set<Class<?>> hookedPhoneCoordBinderClasses =
            Collections.newSetFromMap(new ConcurrentHashMap<Class<?>, Boolean>());

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (TARGET_AA_PKG.equals(lpparam.packageName)) {
            hookAndroidAuto(lpparam.classLoader);
        } else if (TARGET_AVAP_PKG.equals(lpparam.packageName)) {
            hookAvApService(lpparam.classLoader);
        } else if (TARGET_V4A_PKG.equals(lpparam.packageName)) {
            hookViper4Android(lpparam.classLoader);
        } else if (TARGET_VEH_COORD_PKG.equals(lpparam.packageName)) {
            hookVehicleCoordination(lpparam.classLoader);
        } else if (TARGET_VEH_INFO_PKG.equals(lpparam.packageName)) {
            hookVehicleInfoManager(lpparam.classLoader);
        } else if (TARGET_CAMERA_PKG.equals(lpparam.packageName)) {
            hookCameraApService(lpparam.classLoader);
        } else if (TARGET_PHONE_COORD_PKG.equals(lpparam.packageName)) {
            hookPhoneCoordination(lpparam.classLoader);
        } else if (TARGET_HONDAHACK_PKG.equals(lpparam.packageName)) {
            hookHondaHack(lpparam.classLoader);
        }
    }

    // =========================================================================
    // 1. ANDROID AUTO: Stereo Guidance Routing (IO2, 0-40 vol, ViPER4Android)
    // =========================================================================
    private void hookAndroidAuto(final ClassLoader cl) {
        XposedBridge.log("[AA-Stereo] Hooking " + TARGET_AA_PKG);
        Log.i(TAG, "Hooking " + TARGET_AA_PKG);

        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.AndroidAutoService",
                    cl,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.thisObject instanceof Context) {
                                final Object svc = param.thisObject;
                                final Context ctx = (Context) svc;
                                aaContext = ctx;
                                aaServiceRef = svc;
                                registerWirelessAaReceiver(ctx, svc, cl);
                                broadcastWirelessHookState(ctx, cl, true, "Honda AA service ready");
                                getServiceHandler(svc).postDelayed(new Runnable() {
                                    @Override
                                    public void run() {
                                        ensureOemBluetoothPowerOn(svc, "AndroidAutoService.onCreate");
                                    }
                                }, 4000L);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.AndroidAutoService",
                    cl,
                    "onDestroy",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                BroadcastReceiver rx = aaReceivers.remove(param.thisObject);
                                if (rx != null && param.thisObject instanceof Context) {
                                    try { ((Context) param.thisObject).unregisterReceiver(rx); } catch (Throwable ignored) {}
                                }
                                if (aaServiceRef == param.thisObject) {
                                    aaServiceRef = null;
                                }
                                closeWirelessLocalSocket();
                                wirelessTransport = null;
                                String endedSock = activeWirelessSockName;
                                activeWirelessSockName = "";
                                wirelessSessionActive = false;
                                if (param.thisObject instanceof Context) {
                                    Context dCtx = (Context) param.thisObject;
                                    clearWirelessAaPhoneStateIfNeeded(dCtx);
                                    broadcastWirelessHookState(dCtx, cl, false, "Honda AA service destroyed", endedSock, false);
                                }
                                closeAaMicIfOpen("AndroidAutoService.onDestroy");
                                clearAllBypassed();
                            } catch (Throwable t) {
                                Log.e(TAG, "AndroidAutoService.onDestroy cleanup error", t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // Clean up wireless LocalSocket when Honda's AndroidAutoService tears down GAL or StreamTransport
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.AndroidAutoService",
                    cl,
                    "startGAL",
                    "com.google.android.projection.protocol.Transport",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!wirelessSessionActive) return;
                            try {
                                // AndroidAutoService$18.run() already bypassed USB-only controlBluetoothPower()
                                // using mIsBluetoothSkip=true; clear it here so startGAL advertises MY16ADA's
                                // real HandsFreeLink BT MAC instead of "SKIP_THIS_BLUETOOTH" to Gearhead.
                                XposedHelpers.setBooleanField(param.thisObject, "mIsBluetoothSkip", false);
                            } catch (Throwable t) {
                                Log.w(TAG, "[WAA] startGAL clear mIsBluetoothSkip error", t);
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!wirelessSessionActive) return;
                            final Object svc = param.thisObject;
                            try {
                                Handler h = getServiceHandler(svc);
                                Object skipBt = XposedHelpers.getObjectField(svc, "mSkipBluetooth");
                                if (skipBt instanceof Runnable) {
                                    h.removeCallbacks((Runnable) skipBt);
                                }
                                h.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        completeWirelessAaAuthAndLaunch(svc, cl, false);
                                    }
                                });
                            } catch (Throwable t) {
                                Log.e(TAG, "[WAA] startGAL post-auth hook error", t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // Belt-and-suspenders: ensure Settings.isBluetoothSkip() returns false during Wireless AA
        // and Settings.getKeys(int[]) registers KEYCODE_MEDIA_PLAY_PAUSE (85) with GAL InputSource.
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.settings.Settings",
                    cl,
                    "isBluetoothSkip",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (wirelessSessionActive) {
                                param.setResult(Boolean.FALSE);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.settings.Settings",
                    cl,
                    "getKeys",
                    int[].class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!isEnabled()) return;
                            Object res = param.getResult();
                            if (res instanceof int[]) {
                                param.setResult(ensurePlayPauseKeyRegistered((int[]) res));
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // Forward foreground Android media KeyEvents (85/87/88/126/127) to GAL InputSource via sendKey
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.ui.MainActivity",
                    cl,
                    "dispatchKeyEvent",
                    KeyEvent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!isEnabled() || !wirelessSessionActive) return;
                            if (!(param.args[0] instanceof KeyEvent)) return;
                            KeyEvent ev = (KeyEvent) param.args[0];
                            int kc = ev.getKeyCode();
                            if (!isMediaKeyCode(kc)) return;
                            if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
                                dispatchWirelessMediaKey(aaServiceRef, cl, kc, "MainActivity.dispatchKeyEvent");
                            }
                            param.setResult(Boolean.TRUE);
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // Respect Honda Hack short-press 5/6 overrides & allow track skips when FocusState != GAIN
        // (e.g., during Maps/Gemini GAIN_DUCK/GAIN_TRANSIENT or armed/paused SOURCE_AA_MUSIC=45)
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.ui.InputStrgSw",
                    cl,
                    "onSteeringSwitchEvent",
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!isEnabled()) return;
                            int swType = (Integer) param.args[0];
                            int overrideKc = (swType == 0)
                                    ? hhShortKey6Override
                                    : ((swType == 1) ? hhShortKey5Override : -1);
                            if (overrideKc > 0
                                    && isInputStrgSwAuthenticated(cl)
                                    && !isExternalHardwareSourceOwningAmp(aaServiceRef)) {
                                XposedHelpers.callMethod(param.thisObject, "sendKeyEvent", overrideKc);
                                Log.i(TAG, "[WAA] InputStrgSw.onSteeringSwitchEvent(" + swType
                                        + ") -> HondaHack custom keyCode=" + overrideKc);
                                param.setResult(Boolean.TRUE);
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!isEnabled() || !Boolean.FALSE.equals(param.getResult())) return;
                            int swType = (Integer) param.args[0];
                            if ((swType == 0 || swType == 1)
                                    && isInputStrgSwAuthenticated(cl)
                                    && !isExternalHardwareSourceOwningAmp(aaServiceRef)) {
                                int kc = (swType == 0)
                                        ? KeyEvent.KEYCODE_MEDIA_NEXT
                                        : KeyEvent.KEYCODE_MEDIA_PREVIOUS;
                                XposedHelpers.callMethod(param.thisObject, "sendKeyEvent", kc);
                                Log.i(TAG, "[WAA] InputStrgSw.onSteeringSwitchEvent(" + swType
                                        + ") FocusState!=GAIN fallback -> keyCode=" + kc);
                                param.setResult(Boolean.TRUE);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    "com.google.android.projection.protocol.BluetoothEndpoint",
                    cl,
                    "create",
                    int.class,
                    long.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!wirelessSessionActive) return;
                            try {
                                String carMac = (String) XposedHelpers.getObjectField(
                                        param.thisObject, "mCarBluetoothAddress");
                                if (carMac == null || carMac.length() == 0
                                        || "SKIP_THIS_BLUETOOTH".equals(carMac)) {
                                    BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                                    String realMac = (adapter != null) ? adapter.getAddress() : null;
                                    if (realMac != null && realMac.length() == 17
                                            && !"02:00:00:00:00:00".equals(realMac)) {
                                        realMac = realMac.toUpperCase(Locale.US);
                                        XposedHelpers.setObjectField(
                                                param.thisObject, "mCarBluetoothAddress", realMac);
                                        carMac = realMac;
                                    }
                                }
                                Log.i(TAG, "[WAA] BluetoothEndpoint advertising HandsFreeLink MAC: " + carMac);
                            } catch (Throwable t) {
                                Log.e(TAG, "[WAA] BluetoothEndpoint.create hook error", t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    "com.google.android.projection.protocol.BluetoothEndpoint",
                    cl,
                    "onPairingRequest",
                    String.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!wirelessSessionActive) return;
                            try {
                                String phoneAddress = (String) param.args[0];
                                boolean alreadyPaired = true;
                                try {
                                    BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                                    if (adapter != null && phoneAddress != null && phoneAddress.length() == 17) {
                                        BluetoothDevice dev = adapter.getRemoteDevice(
                                                phoneAddress.toUpperCase(Locale.US));
                                        alreadyPaired = (dev == null
                                                || dev.getBondState() == BluetoothDevice.BOND_BONDED);
                                    }
                                } catch (Throwable ignored) {
                                    alreadyPaired = true;
                                }
                                // v3.2.13 (Defect #3 fix): Keep OEM BluetoothConnectionManager &
                                // AndroidAutoBluetooth phone MAC/HFP identity populated even when
                                // short-circuiting delayed pairing for Wireless AA.
                                try {
                                    Object svc = aaServiceRef;
                                    if (svc != null && phoneAddress != null && phoneAddress.length() > 0) {
                                        Object bcm = XposedHelpers.getObjectField(svc, "mBluetoothConnectionManager");
                                        if (bcm != null) {
                                            XposedHelpers.setObjectField(bcm, "mPhoneAddress", phoneAddress);
                                            Object aaBt = XposedHelpers.getObjectField(bcm, "mAndroidAutoBluetooth");
                                            if (aaBt != null) {
                                                int pairingMethod = (Integer) param.args[1];
                                                XposedHelpers.callMethod(aaBt, "setBluetoothPairingRequestInfo",
                                                        phoneAddress, pairingMethod);
                                            }
                                            Log.i(TAG, "[WAA] Synced OEM BluetoothConnectionManager phoneAddress="
                                                    + phoneAddress);
                                        }
                                    }
                                } catch (Throwable syncErr) {
                                    Log.w(TAG, "[WAA] OEM BT phoneAddress sync warning: " + syncErr.getMessage());
                                }
                                XposedHelpers.callMethod(param.thisObject, "onReadyForPairing", alreadyPaired);
                                Log.i(TAG, "[WAA] BluetoothEndpoint.onPairingRequest(" + phoneAddress
                                        + ") -> onReadyForPairing(" + alreadyPaired + ")");
                                param.setResult(null);
                            } catch (Throwable t) {
                                Log.e(TAG, "[WAA] BluetoothEndpoint.onPairingRequest hook error", t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // v3.2.13 (Defect #1 fix): Guard Honda OEM BluetoothConnectionManager.onChangeCallStateInCall()
        // against the incoming-call HFP eSCO toggle race. Stock OEM sleeps 500 ms and loops 8x200 ms
        // calling IHftApService.transferCall() whenever isHandsetMode() transiently returns true;
        // on Android 13 with in-band ringing disabled, eSCO connects right as that toggle lands,
        // flipping call audio back to the phone earpiece ~965 ms after answer.
        // Replace with a settled double-check (1500 ms + 400 ms) that verifies the call is still active,
        // still in handset mode, and AvApService is not already on HandsFreeTelephone (4) before issuing
        // at most ONE transferCall().
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.BluetoothConnectionManager",
                    cl,
                    "onChangeCallStateInCall",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                final Object bcm = param.thisObject;
                                final int gen = hftInCallGen.incrementAndGet();
                                Context appCtx = null;
                                try {
                                    appCtx = (Context) XposedHelpers.getObjectField(bcm, "mAppContext");
                                } catch (Throwable ignored) {}
                                boolean fg = false;
                                boolean auth = false;
                                try {
                                    Class<?> mauCls = XposedHelpers.findClass(
                                            "com.mitsubishielectric.ada.app.androidauto.util.MainActivityUtils", cl);
                                    fg = appCtx != null && Boolean.TRUE.equals(
                                            XposedHelpers.callStaticMethod(mauCls, "isForeground", appCtx));
                                    Class<?> stCls = XposedHelpers.findClass(
                                            "com.mitsubishielectric.ada.app.androidauto.StateManager$State", cl);
                                    Object stAuth = XposedHelpers.getStaticObjectField(stCls, "AUTHENTICATED");
                                    auth = Boolean.TRUE.equals(XposedHelpers.callStaticMethod(
                                            bcm.getClass(), "checkAuthenticateState", stAuth));
                                } catch (Throwable ignored) {}
                                Log.i(TAG, "[HFT-CALL] onChangeCallStateInCall(gen=" + gen
                                        + ", fg=" + fg + ", auth=" + auth + ", wireless=" + wirelessSessionActive
                                        + ") -> guarded settle check (blocking OEM 500ms 8x transferCall loop)");
                                if (fg && auth) {
                                    Thread worker = new Thread(new Runnable() {
                                        @Override
                                        public void run() {
                                            try {
                                                Thread.sleep(HFT_TRANSFER_SETTLE_MS);
                                                if (hftInCallGen.get() != gen) return;
                                                Object aaBt = XposedHelpers.getObjectField(bcm, "mAndroidAutoBluetooth");
                                                if (aaBt == null) return;
                                                boolean inCall1 = Boolean.TRUE.equals(
                                                        XposedHelpers.callMethod(aaBt, "isInCall"));
                                                boolean handset1 = Boolean.TRUE.equals(
                                                        XposedHelpers.callMethod(aaBt, "isHandsetMode"));
                                                int avCur1 = queryAaAvCurrentSource(null, aaServiceRef);
                                                Log.i(TAG, "[HFT-CALL] Settle check #1 (gen=" + gen
                                                        + ", +1500ms): inCall=" + inCall1
                                                        + " handset=" + handset1 + " avCur=" + avCur1);
                                                if (!inCall1 || !handset1 || avCur1 == SOURCE_HFT) {
                                                    return;
                                                }
                                                Thread.sleep(HFT_TRANSFER_RECHECK_MS);
                                                if (hftInCallGen.get() != gen) return;
                                                boolean inCall2 = Boolean.TRUE.equals(
                                                        XposedHelpers.callMethod(aaBt, "isInCall"));
                                                boolean handset2 = Boolean.TRUE.equals(
                                                        XposedHelpers.callMethod(aaBt, "isHandsetMode"));
                                                int avCur2 = queryAaAvCurrentSource(null, aaServiceRef);
                                                Log.i(TAG, "[HFT-CALL] Settle check #2 (gen=" + gen
                                                        + ", +1900ms): inCall=" + inCall2
                                                        + " handset=" + handset2 + " avCur=" + avCur2);
                                                if (inCall2 && handset2 && avCur2 != SOURCE_HFT) {
                                                    Object res = XposedHelpers.callMethod(aaBt, "transferCall");
                                                    Log.i(TAG, "[HFT-CALL] Single-shot transferCall() -> " + res);
                                                }
                                            } catch (InterruptedException ignored) {
                                            } catch (Throwable t) {
                                                Log.w(TAG, "[HFT-CALL] Guarded settle thread error: " + t.getMessage());
                                            }
                                        }
                                    }, "WAA-HftCallGuard");
                                    worker.setDaemon(true);
                                    worker.start();
                                }
                                param.setResult(null);
                            } catch (Throwable t) {
                                Log.e(TAG, "[HFT-CALL] onChangeCallStateInCall hook error", t);
                            }
                        }
                    }
            );

            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.bluetooth.AndroidAutoBluetooth",
                    cl,
                    "transferCall",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Log.i(TAG, "[HFT-CALL] AndroidAutoBluetooth.transferCall() returned " + param.getResult());
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.AndroidAutoService$17",
                    cl,
                    "onVideoFocusRequest",
                    int.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!wirelessSessionActive) return;
                            final int focus = (Integer) param.args[0];
                            if (focus != 1) return; // 1 == VideoSink.VIDEO_FOCUS_PROJECTED
                            try {
                                final Object svc = XposedHelpers.getObjectField(param.thisObject, "this$0");
                                if (svc == null) return;
                                Handler h = getServiceHandler(svc);
                                h.postDelayed(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (wirelessSessionActive) {
                                            completeWirelessAaAuthAndLaunch(svc, cl, true);
                                        }
                                    }
                                }, 250L);
                            } catch (Throwable t) {
                                Log.e(TAG, "[WAA] onVideoFocusRequest hook error", t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            final ThreadLocal<String> finishGalSock = new ThreadLocal<String>();
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.AndroidAutoService",
                    cl,
                    "finishGAL",
                    "com.mitsubishielectric.ada.app.androidauto.StateManager$Error",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            finishGalSock.set(activeWirelessSockName);
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            String endingSock = finishGalSock.get();
                            finishGalSock.remove();
                            closeAaMicIfOpen("finishGAL");
                            clearAllBypassed();
                            if (wirelessSessionActive) {
                                if (endingSock != null && endingSock.length() > 0
                                        && activeWirelessSockName.length() > 0
                                        && !endingSock.equals(activeWirelessSockName)) {
                                    Log.i(TAG, "[WAA] Ignoring stale finishGAL() for superseded session " + endingSock);
                                    return;
                                }
                                Log.i(TAG, "[WAA] finishGAL() -> closing wireless LocalSocket (" + endingSock + ")");
                                closeWirelessLocalSocket();
                                wirelessTransport = null;
                                wirelessSessionActive = false;
                                if (endingSock != null && endingSock.equals(activeWirelessSockName)) {
                                    activeWirelessSockName = "";
                                }
                                Context fCtx = (param.thisObject instanceof Context) ? (Context) param.thisObject : getAaContext();
                                clearWirelessAaPhoneStateIfNeeded(fCtx);
                                if (fCtx != null) {
                                    broadcastWirelessHookState(fCtx, cl, true, "AA session ended", endingSock, false);
                                }
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    "com.google.android.projection.transport.StreamTransport",
                    cl,
                    "stopTransport",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            String endingSock = param.thisObject != null ? transportSockNames.remove(param.thisObject) : null;
                            if (param.thisObject != null && param.thisObject == wirelessTransport) {
                                if (endingSock != null && endingSock.length() > 0
                                        && activeWirelessSockName.length() > 0
                                        && !endingSock.equals(activeWirelessSockName)) {
                                    Log.i(TAG, "[WAA] Ignoring stale StreamTransport.stopTransport() for superseded session " + endingSock);
                                    return;
                                }
                                Log.i(TAG, "[WAA] StreamTransport.stopTransport() -> closing wireless LocalSocket (" + endingSock + ")");
                                closeAaMicIfOpen("StreamTransport.stopTransport");
                                clearAllBypassed();
                                closeWirelessLocalSocket();
                                wirelessTransport = null;
                                wirelessSessionActive = false;
                                if (endingSock != null && endingSock.equals(activeWirelessSockName)) {
                                    activeWirelessSockName = "";
                                }
                                Context ctx = getAaContext();
                                clearWirelessAaPhoneStateIfNeeded(ctx);
                                if (ctx != null) {
                                    broadcastWirelessHookState(ctx, cl, true, "Wireless transport stopped", endingSock, false);
                                }
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // Guard OEM ParkingBrakeSensor & UnitInfoManagerApServiceConnection against null UNIT_DESTINATION (4) NPE
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.service.UnitInfoManagerApServiceConnection",
                    cl,
                    "getUnitInfo",
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (param.args[0] instanceof Integer
                                        && ((Integer) param.args[0]).intValue() == 4
                                        && param.getResult() == null) {
                                    Integer fallbackDest = resolveDefaultDestination(cl);
                                    param.setResult(fallbackDest);
                                    Log.w(TAG, "[WAA] UnitInfoManagerApServiceConnection.getUnitInfo(4) was null -> fallback DESTINATION_KA=" + fallbackDest);
                                }
                            } catch (Throwable t) {
                                Log.w(TAG, "[WAA] getUnitInfo(4) NPE guard error", t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XC_MethodHook parkingBrakeDestGuard = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (XposedHelpers.getObjectField(param.thisObject, "mDestination") == null) {
                            Integer fallbackDest = resolveDefaultDestination(cl);
                            XposedHelpers.setObjectField(param.thisObject, "mDestination", fallbackDest);
                            Log.w(TAG, "[WAA] ParkingBrakeSensor mDestination was null -> restored DESTINATION_KA=" + fallbackDest);
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "[WAA] ParkingBrakeSensor destination guard error", t);
                    }
                }
            };
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.sensors.ParkingBrakeSensor",
                    cl,
                    "registerSensorsImpl",
                    parkingBrakeDestGuard
            );
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.sensors.ParkingBrakeSensor",
                    cl,
                    "unregisterSensorsImpl",
                    parkingBrakeDestGuard
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // Prevent OEM BluetoothConnectionManager (mPhoneBluetoothAddress == null without USB BluetoothEndpoint)
        // from dropping StateManager out of AUTHENTICATED into LIMITED_CONNECTION or STOP on BT profile events.
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.AndroidAutoService",
                    cl,
                    "onChangeStateLimitedConnection",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (wirelessSessionActive) {
                                Log.i(TAG, "[WAA] Suppressed spurious onChangeStateLimitedConnection() during wireless AA");
                                param.setResult(null);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.AndroidAutoService",
                    cl,
                    "onChangeStateStop",
                    "com.mitsubishielectric.ada.app.androidauto.BluetoothConnectionManager$StopReason",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!wirelessSessionActive) return;
                            String reason = param.args[0] != null ? param.args[0].toString() : "";
                            if (!"BLUETOOTH_POWER_OFF".equals(reason)) {
                                Log.i(TAG, "[WAA] Suppressed spurious BluetoothConnectionManager.onChangeStateStop("
                                        + reason + ") during wireless AA");
                                param.setResult(null);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // Prevent BluetoothConnectionManager$6 (LP0 ACTION_HMI_SERVICE_RESTART/START) from poisoning
        // StateManager.sLimitedConnectionByAccOff=true during an active Wireless AA session.
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.StateManager",
                    cl,
                    "setLimitedConnectionByAccOff",
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (wirelessSessionActive && Boolean.TRUE.equals(param.args[0])) {
                                Log.i(TAG, "[WAA] Suppressed StateManager.setLimitedConnectionByAccOff(true) during wireless AA");
                                param.setResult(null);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // Extend AudioController start/stop retry ceiling from 10x100ms (1.0s) to 30x100ms (3.0s)
        // during Wireless AA so transient AvApService transitions never trigger AUDIO_FOCUS_STATE_LOSS.
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.audio.AudioController",
                    cl,
                    "retryRequestExecute",
                    "com.mitsubishielectric.ada.app.androidauto.audio.AudioController$Request",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!wirelessSessionActive || param.args[0] == null) return;
                            try {
                                Object req = param.args[0];
                                int cur = getIntField(req, "mCounter", 0);
                                if (cur >= 9) {
                                    Integer prev = extendedRetryCounts.get(req);
                                    int ext = (prev != null ? prev.intValue() : 0) + 1;
                                    if (ext <= MAX_WIRELESS_EXTRA_RETRIES) {
                                        extendedRetryCounts.put(req, ext);
                                        XposedHelpers.setIntField(req, "mCounter", 8);
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.audio.MediaAudioPlayer",
                    cl,
                    "getAudioTrack",
                    "com.mitsubishielectric.ada.app.androidauto.audio.AudioFocusManager$FocusState",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                avapAudioSourceControl = param.thisObject;
                                if (!isEnabled()) return;
                                int streamType = XposedHelpers.getIntField(param.thisObject, "mStreamType");
                                if (streamType != STREAM_GUIDANCE) return;

                                Object controller = XposedHelpers.getObjectField(param.thisObject, "mAudioController");
                                if (controller != null && shouldRouteAaStereo(controller)) {
                                    Object musicTrack = XposedHelpers.getObjectField(param.thisObject, "mDaMusicAudioTrack");
                                    if (musicTrack != null) {
                                        Log.i(TAG, "Guidance/Gemini -> mDaMusicAudioTrack (IO2 stereo / 0-40)");
                                        param.setResult(musicTrack);
                                    }
                                }
                            } catch (Throwable t) {
                                Log.e(TAG, "getAudioTrack hook error", t);
                                XposedBridge.log(t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // Boost DA_STREAM_MUSIC (12, IO2 stereo) AudioTrack wireless jitter cushions:
        // 100 KB (~533 ms @ 48kHz stereo) for STREAM_MUSIC, 16 KB (512 ms @ 16kHz mono) for Guidance/System.
        // Leaves unused DA_INT (10) tracks at stock size so AudioFlinger's 1 MB MemoryDealer heap stays lean.
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.audio.AudioPlayer",
                    cl,
                    "createAudioTrack",
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!isEnabled()) return;
                                int daStream = (Integer) param.args[0];
                                if (daStream != DA_STREAM_MUSIC) return;
                                int streamType = XposedHelpers.getIntField(param.thisObject, "mStreamType");
                                int curMin = XposedHelpers.getIntField(param.thisObject, "mMinBuffer");
                                int target = curMin;
                                if (streamType == STREAM_MUSIC) {
                                    target = Math.max(curMin, 102400);
                                } else if (streamType == STREAM_GUIDANCE || streamType == STREAM_SYSTEM) {
                                    target = Math.max(curMin, 16384);
                                }
                                if (target > curMin) {
                                    savedMinBuffer.set(curMin);
                                    XposedHelpers.setIntField(param.thisObject, "mMinBuffer", target);
                                    Log.i(TAG, "AudioPlayer.createAudioTrack(DA_STREAM_MUSIC) stream=" + streamType
                                            + " mMinBuffer boosted " + curMin + " -> " + target);
                                }
                            } catch (Throwable t) {
                                Log.e(TAG, "AudioPlayer.createAudioTrack jitter cushion hook error", t);
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Integer orig = savedMinBuffer.get();
                            if (orig != null) {
                                savedMinBuffer.remove();
                                try {
                                    XposedHelpers.setIntField(param.thisObject, "mMinBuffer", orig.intValue());
                                } catch (Throwable ignored) {}
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // Route System stream (mStreamType == STREAM_SYSTEM, source 51) onto IO2 stereo when AA owns main audio
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.audio.AudioPlayer",
                    cl,
                    "doInit",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                int streamType = XposedHelpers.getIntField(param.thisObject, "mStreamType");
                                if (streamType != STREAM_SYSTEM) return;
                                Object intTrack = XposedHelpers.getObjectField(param.thisObject, "mAudioTrack");
                                if (intTrack != null) {
                                    systemIntTracks.put(param.thisObject, intTrack);
                                }
                                Object musicTrack = XposedHelpers.callMethod(param.thisObject, "createAudioTrack", DA_STREAM_MUSIC);
                                if (musicTrack != null) {
                                    systemMusicTracks.put(param.thisObject, musicTrack);
                                }
                            } catch (Throwable t) {
                                Log.e(TAG, "AudioPlayer.doInit system stereo hook error", t);
                            }
                        }
                    }
            );

            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.audio.AudioPlayer",
                    cl,
                    "onStart",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                int streamType = XposedHelpers.getIntField(param.thisObject, "mStreamType");
                                if (streamType != STREAM_SYSTEM) return;
                                Object controller = XposedHelpers.getObjectField(param.thisObject, "mAudioController");
                                boolean useStereo = isEnabled() && controller != null && shouldRouteAaStereo(controller);
                                Object target = useStereo
                                        ? systemMusicTracks.get(param.thisObject)
                                        : systemIntTracks.get(param.thisObject);
                                if (target != null) {
                                    XposedHelpers.setObjectField(param.thisObject, "mAudioTrack", target);
                                }
                            } catch (Throwable t) {
                                Log.e(TAG, "AudioPlayer.onStart system stereo hook error", t);
                            }
                        }
                    }
            );

            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.audio.AudioPlayer",
                    cl,
                    "tearDown",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object intTrack = systemIntTracks.remove(param.thisObject);
                                if (intTrack != null) {
                                    try { XposedHelpers.callMethod(intTrack, "release"); } catch (Throwable ignored) {}
                                }
                                Object musicTrack = systemMusicTracks.remove(param.thisObject);
                                if (musicTrack != null) {
                                    try { XposedHelpers.callMethod(musicTrack, "release"); } catch (Throwable ignored) {}
                                }
                            } catch (Throwable t) {
                                Log.e(TAG, "AudioPlayer.tearDown system stereo hook error", t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.audio.AudioController",
                    cl,
                    "start",
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                final int source = (Integer) param.args[0];
                                if (!isBypassableAaInterrupt(source)) return;
                                if (!isEnabled()) return;

                                final Object ctrl = param.thisObject;
                                if (shouldRouteAaStereo(ctrl)) {
                                    boolean armed45 = ensureAaMusicSourceActive(ctrl, null, cl);
                                    if (!armed45) {
                                        int curLast = -1;
                                        int st45 = PLAY_STATUS_STOPPED;
                                        try {
                                            curLast = (Integer) XposedHelpers.callMethod(ctrl, "getLastSource");
                                            Object avSvc = XposedHelpers.callMethod(ctrl, "getService");
                                            if (avSvc != null) {
                                                st45 = (Integer) XposedHelpers.callMethod(avSvc, "getPlayStatus", SOURCE_AA_MUSIC);
                                            }
                                        } catch (Throwable ignored) {}
                                        if (curLast != SOURCE_AA_MUSIC || st45 != PLAY_STATUS_PLAYING) {
                                            Log.w(TAG, "ensureAaMusicSourceActive failed (last=" + curLast + ", st45=" + st45
                                                    + ", source=" + source + ") -> falling back to OEM AudioController");
                                            return;
                                        }
                                    }
                                    markBypassed(ctrl, source);
                                    if (source == SOURCE_AA_VR_MIC) {
                                        final int micGen = aaMicGeneration.incrementAndGet();
                                        aaMicOpen.set(true);
                                        Log.i(TAG, "Bypassing AvApService VR mic interrupt(52) -> direct mic mux OPEN (gen=" + micGen + ", 0-40 preserved)");
                                        sendAaMicBroadcast(true);
                                        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                                            @Override
                                            public void run() {
                                                try {
                                                    if (aaMicGeneration.get() != micGen || !isBypassed(ctrl, SOURCE_AA_VR_MIC)) {
                                                        Log.i(TAG, "Cancelled stale deferred VR mic sendResponse (gen=" + micGen + ")");
                                                        return;
                                                    }
                                                    XposedHelpers.callMethod(ctrl, "sendResponse", REQ_START, source, RESULT_OK);
                                                } catch (Throwable t) {
                                                    Log.e(TAG, "Deferred VR mic sendResponse error", t);
                                                }
                                            }
                                        }, VR_MIC_MUX_SETTLE_MS);
                                    } else {
                                        Log.i(TAG, "Bypassing AvApService start(source=" + source + ") -> 0-40 stereo preserved");
                                        XposedHelpers.callMethod(ctrl, "sendResponse", REQ_START, source, RESULT_OK);
                                    }
                                    param.setResult(null);
                                }
                            } catch (Throwable t) {
                                Log.e(TAG, "AudioController.start hook error", t);
                                XposedBridge.log(t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.audio.AudioController",
                    cl,
                    "stop",
                    int.class,
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                int source = (Integer) param.args[0];
                                boolean send = (Boolean) param.args[1];
                                Object ctrl = param.thisObject;
                                if (unmarkBypassed(ctrl, source)) {
                                    if (source == SOURCE_AA_VR_MIC) {
                                        Log.i(TAG, "Bypassing AvApService VR mic stop(52, send=" + send + ") -> direct mic mux CLOSE");
                                        closeAaMicIfOpen("AudioController.stop(52)");
                                    } else {
                                        Log.i(TAG, "Bypassing AvApService stop(source=" + source + ", send=" + send + ")");
                                    }
                                    if (send) {
                                        XposedHelpers.callMethod(ctrl, "sendResponse", REQ_STOP, source, RESULT_OK);
                                    }
                                    param.setResult(null);
                                }
                            } catch (Throwable t) {
                                Log.e(TAG, "AudioController.stop(int,boolean) hook error", t);
                                XposedBridge.log(t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.audio.AudioController",
                    cl,
                    "forceStop",
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                int source = (Integer) param.args[0];
                                Object ctrl = param.thisObject;
                                if (unmarkBypassed(ctrl, source)) {
                                    if (source == SOURCE_AA_VR_MIC) {
                                        Log.i(TAG, "Bypassing AvApService VR mic forceStop(52) -> direct mic mux CLOSE");
                                        closeAaMicIfOpen("AudioController.forceStop(52)");
                                    } else {
                                        Log.i(TAG, "Bypassing AvApService forceStop(source=" + source + ")");
                                    }
                                    param.setResult(null);
                                }
                            } catch (Throwable t) {
                                Log.e(TAG, "AudioController.forceStop hook error", t);
                                XposedBridge.log(t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // Prevent stopAll(56/49) on transient/duck focus release from queuing an async OEM stop(45)
        // that would tear down our proactively-armed IO2 stereo input and fire unsolicited LOSS into
        // back-to-back Gemini / Maps / Spotify requests.
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.app.androidauto.audio.AudioController",
                    cl,
                    "stopAll",
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                int source = (Integer) param.args[0];
                                Object ctrl = param.thisObject;
                                if ((source == SOURCE_AA_GUIDANCE_VR || source == SOURCE_AA_NAVI)
                                        && isBypassed(ctrl, source)) {
                                    unmarkBypassed(ctrl, SOURCE_AA_GUIDANCE_VR);
                                    unmarkBypassed(ctrl, SOURCE_AA_NAVI);
                                    Log.i(TAG, "Bypassing stopAll(source=" + source
                                            + ") -> preserving armed SOURCE_AA_MUSIC(45) without async stop(45) race");
                                    XposedHelpers.callMethod(ctrl, "sendResponse", REQ_STOP, source, RESULT_OK);
                                    param.setResult(Boolean.FALSE);
                                }
                            } catch (Throwable t) {
                                Log.e(TAG, "AudioController.stopAll hook error", t);
                                XposedBridge.log(t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private void markBypassed(Object ctrl, int source) {
        if (ctrl == null) return;
        synchronized (bypassedByController) {
            Set<Integer> set = bypassedByController.get(ctrl);
            if (set == null) {
                set = Collections.newSetFromMap(new ConcurrentHashMap<Integer, Boolean>());
                bypassedByController.put(ctrl, set);
            }
            set.add(source);
        }
    }

    private boolean unmarkBypassed(Object ctrl, int source) {
        if (ctrl == null) return false;
        Set<Integer> set;
        synchronized (bypassedByController) {
            set = bypassedByController.get(ctrl);
        }
        return set != null && set.remove(source);
    }

    private boolean isBypassed(Object ctrl, int source) {
        if (ctrl == null) return false;
        Set<Integer> set;
        synchronized (bypassedByController) {
            set = bypassedByController.get(ctrl);
        }
        return set != null && set.contains(source);
    }

    private void clearAllBypassed() {
        synchronized (bypassedByController) {
            bypassedByController.clear();
        }
    }

    private void closeAaMicIfOpen(String reason) {
        aaMicGeneration.incrementAndGet();
        if (aaMicOpen.compareAndSet(true, false)) {
            Log.i(TAG, "Closing AA ceiling mic mux (18 -> 17) due to " + reason);
            sendAaMicBroadcast(false);
        }
    }

    private static boolean isBypassableAaInterrupt(int source) {
        return source == SOURCE_AA_NAVI
                || source == SOURCE_AA_GUIDANCE
                || source == SOURCE_AA_SYSTEM
                || source == SOURCE_AA_VR_MIC
                || source == SOURCE_AA_GUIDANCE_VR;
    }

    /**
     * Proven Honda AvApService telephony/HFT/ringtone/eCall interrupt source IDs (Honda AvApService AudioSourceControl runtime constants).
     * AA Stereo hooks MUST always yield completely while any of these own the amplifier or ceiling mic.
     */
    private static boolean isTelephonyOrHftSource(int source) {
        switch (source) {
            case SOURCE_HFT:              // 4  HandsFreeTelephone
            case SOURCE_RINGBACK:         // 13 RingBackTone
            case SOURCE_E911:             // 32 E911
            case SOURCE_QQCALL:           // 33 QQCall
            case SOURCE_HELPNET:          // 34 HelpNet
            case SOURCE_MOBILE_RINGTONE:  // 41 MobileRingTone
            case SOURCE_CARPLAY_TEL:      // 53 CarPlayTel
            case SOURCE_TCU:              // 64 Tcu
            case SOURCE_E911_GUIDANCE:    // 65 E911Guidance
            case SOURCE_BT_SIRI:          // 68 BtSiri
            case SOURCE_STREAM_VOICE_CALL:// 71 StreamVoiceCall
            case SOURCE_STREAM_RING:      // 73 StreamRing
            case SOURCE_STREAM_BT_SCO:    // 76 StreamBtSco
                return true;
            default:
                return false;
        }
    }

    private static int queryAaAvCurrentSource(Object ctrl, Object svc) {
        try {
            Object avSvc = null;
            if (ctrl != null) {
                try { avSvc = XposedHelpers.callMethod(ctrl, "getService"); } catch (Throwable ignored) {}
            }
            if (avSvc == null && svc != null) {
                try { avSvc = XposedHelpers.callMethod(svc, "getAvApService"); } catch (Throwable ignored) {}
            }
            if (avSvc != null) {
                return (Integer) XposedHelpers.callMethod(avSvc, "getCurrentSource");
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private boolean isAaCallOrHftActive(Object ctrl, Object svc) {
        int curSource = queryAaAvCurrentSource(ctrl, svc);
        if (isTelephonyOrHftSource(curSource)) {
            return true;
        }
        try {
            Object ref = (svc != null) ? svc : aaServiceRef;
            if (ref != null) {
                Object bcm = XposedHelpers.getObjectField(ref, "mBluetoothConnectionManager");
                Object aaBt = (bcm != null) ? XposedHelpers.getObjectField(bcm, "mAndroidAutoBluetooth") : null;
                if (aaBt != null) {
                    boolean callUse = XposedHelpers.getBooleanField(aaBt, "mCallUse");
                    boolean inCall = XposedHelpers.getBooleanField(aaBt, "mInCall");
                    if (callUse || inCall) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * Returns true ONLY when the user explicitly selected a non-AA hardware audio source
     * (FM/AM/LW/DAB/SXM radio, CD/DVD disc, USB/iPod, AUX/HDMI, DTV, or Apple CarPlay)
     * OR a telephony/HFT source owns audio.
     */
    private static boolean isExternalHardwareSource(int source) {
        if (isTelephonyOrHftSource(source)) return true;
        switch (source) {
            case 0:  // FmRadio
            case 1:  // AmRadio
            case 2:  // UsbAudio
            case 10: // UsbVideo
            case 11: // LwRadio
            case 14: // DabRadio
            case 15: // CDDA
            case 16: // CDData
            case 17: // DVDVideo
            case 18: // DVDVR
            case 20: // Ext
            case 21: // T1Radio
            case 22: // TaRadio
            case 23: // EwsRadio
            case 24: // NewsRadio
            case 35: // DTV
            case 36: // AUXVideo
            case 37: // AUXAudio
            case 38: // AUXHDMI
            case 40: // Ipod
            case 42: // SXM
            case 44: // CarPlay
                return true;
            default:
                return false;
        }
    }

    private boolean shouldRouteAaStereo(Object audioController) {
        if (!isEnabled()) return false;
        if (isAaCallOrHftActive(audioController, aaServiceRef)) {
            Log.i(TAG, "[HFT-CALL] shouldRouteAaStereo -> false (HFT/telephony active)");
            return false;
        }
        if (audioController == null) return wirelessSessionActive;
        try {
            int lastSource = (Integer) XposedHelpers.callMethod(audioController, "getLastSource");
            return !isExternalHardwareSource(lastSource);
        } catch (Throwable t) {
            Log.e(TAG, "shouldRouteAaStereo getLastSource failed", t);
            return wirelessSessionActive;
        }
    }

    /**
     * Ensures AvApService has switched the external RS-485 Gateway Amplifier onto SOURCE_AA_MUSIC (45)
     * (IO2 0-40 stereo input) whenever AA is active and no external hardware tuner/disc or HFT call owns the amp.
     */
    private boolean ensureAaMusicSourceActive(Object ctrl, Object svc, ClassLoader cl) {
        if (!isEnabled()) return false;
        if (isAaCallOrHftActive(ctrl, svc)) {
            Log.i(TAG, "[HFT-CALL] ensureAaMusicSourceActive yielding to active HFT/call");
            return false;
        }
        try {
            Object avSvc = null;
            if (ctrl != null) {
                try { avSvc = XposedHelpers.callMethod(ctrl, "getService"); } catch (Throwable ignored) {}
            }
            if (avSvc == null && svc != null) {
                try { avSvc = XposedHelpers.callMethod(svc, "getAvApService"); } catch (Throwable ignored) {}
            }
            if (avSvc == null) return false;

            Class<?> paramCls = XposedHelpers.findClass(
                    "com.mitsubishielectric.ada.appservice.avapservice.data.AvPlayParameter", cl);
            boolean onMainThread = Looper.myLooper() == Looper.getMainLooper();
            int maxAttempts = onMainThread ? 1 : ENSURE_45_MAX_ATTEMPTS;
            for (int attempt = 0; attempt < maxAttempts; attempt++) {
                int curActive = -1;
                try { curActive = (Integer) XposedHelpers.callMethod(avSvc, "getCurrentSource"); } catch (Throwable ignored) {}
                if (isTelephonyOrHftSource(curActive) || isAaCallOrHftActive(ctrl, svc)) {
                    Log.i(TAG, "[HFT-CALL] ensureAaMusicSourceActive yielding to telephony source=" + curActive);
                    return false;
                }
                int curLast = (Integer) XposedHelpers.callMethod(avSvc, "getLastSource");
                if (isExternalHardwareSource(curLast)) {
                    return false;
                }
                int status45 = (Integer) XposedHelpers.callMethod(avSvc, "getPlayStatus", SOURCE_AA_MUSIC);
                if (curLast == SOURCE_AA_MUSIC && status45 == PLAY_STATUS_PLAYING) {
                    return true;
                }
                if (curLast == SOURCE_BT_AUDIO || curLast == SOURCE_PANDORA) {
                    try {
                        int btSt = (Integer) XposedHelpers.callMethod(avSvc, "getPlayStatus", curLast);
                        if (btSt != PLAY_STATUS_STOPPED) {
                            XposedHelpers.callMethod(avSvc, "stop", curLast);
                        }
                    } catch (Throwable ignored) {}
                }
                Object playParam = XposedHelpers.newInstance(paramCls);
                Boolean started = (Boolean) XposedHelpers.callMethod(avSvc, "start", SOURCE_AA_MUSIC, playParam);
                boolean ok = started != null && started.booleanValue();
                Log.i(TAG, "[WAA] ensureAaMusicSourceActive(last=" + curLast
                        + ", attempt=" + (attempt + 1) + "/" + maxAttempts + ") -> start(45)=" + ok);
                if (ok) {
                    return true;
                }
                if (attempt + 1 < maxAttempts) {
                    try { Thread.sleep(ENSURE_45_RETRY_DELAY_MS); } catch (InterruptedException ie) { return false; }
                }
            }
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "[WAA] ensureAaMusicSourceActive warning: " + t.getMessage());
            return false;
        }
    }

    private Context getAaContext() {
        Context ctx = aaContext;
        if (ctx != null) return ctx;
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            ctx = (Context) atCls.getMethod("currentApplication").invoke(null);
            if (ctx != null) {
                aaContext = ctx;
            }
        } catch (Throwable t) {
            Log.e(TAG, "getAaContext reflection failed", t);
        }
        return ctx;
    }

    private void sendAaMicBroadcast(boolean open) {
        try {
            Context ctx = getAaContext();
            if (ctx == null) {
                Log.w(TAG, "Cannot send ACTION_SET_AA_MIC(" + open + "): Context is null");
                return;
            }
            Intent intent = new Intent(DspContract.ACTION_SET_AA_MIC);
            intent.putExtra(DspContract.EXTRA_AA_MIC_OPEN, open);
            ctx.sendBroadcast(intent);
        } catch (Throwable t) {
            Log.e(TAG, "sendAaMicBroadcast error", t);
        }
    }

    // =========================================================================
    // 1B. DIRECT WIRELESS ANDROID AUTO (LocalSocket -> Honda StreamTransport)
    // =========================================================================
    private void registerWirelessAaReceiver(final Context ctx, final Object svc, final ClassLoader cl) {
        if (aaReceivers.containsKey(svc)) return;
        try {
            BroadcastReceiver rx = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent intent) {
                    if (intent == null || intent.getAction() == null) return;
                    String act = intent.getAction();
                    if (DspContract.ACTION_WAA_QUERY_HOOK.equals(act)) {
                        broadcastWirelessHookState(ctx, cl, true, null);
                    } else if (DspContract.ACTION_WAA_CONNECT.equals(act)) {
                        String sockName = intent.getStringExtra(DspContract.EXTRA_WAA_SOCKET);
                        handleWirelessAaConnect(ctx, svc, cl, sockName);
                    } else if (DspContract.ACTION_WAA_DISCONNECT.equals(act)) {
                        String discSock = intent.getStringExtra(DspContract.EXTRA_WAA_SOCKET);
                        handleWirelessAaDisconnect(ctx, svc, cl, discSock);
                    } else if (DspContract.ACTION_WAA_LAUNCH_UI.equals(act)) {
                        if (wirelessSessionActive) {
                            Log.i(TAG, "[WAA] ACTION_WAA_LAUNCH_UI -> re-launching Honda AA MainActivity");
                            getServiceHandler(svc).post(new Runnable() {
                                @Override
                                public void run() {
                                    completeWirelessAaAuthAndLaunch(svc, cl, true);
                                }
                            });
                        } else {
                            Log.w(TAG, "[WAA] Ignoring ACTION_WAA_LAUNCH_UI: wirelessSessionActive=false");
                        }
                    } else if (DspContract.ACTION_WAA_ENSURE_BT_ON.equals(act)) {
                        ensureOemBluetoothPowerOn(svc, "ACTION_WAA_ENSURE_BT_ON");
                    } else if (DspContract.ACTION_WAA_HH_MAP_SYNC.equals(act)) {
                        hhShortKey5Override = intent.getIntExtra(DspContract.EXTRA_WAA_HH_KEY5_SHORT, -1);
                        hhShortKey6Override = intent.getIntExtra(DspContract.EXTRA_WAA_HH_KEY6_SHORT, -1);
                        Log.i(TAG, "[WAA] Synced HondaHack short-press overrides: key5="
                                + hhShortKey5Override + ", key6=" + hhShortKey6Override);
                    } else if (DspContract.ACTION_WAA_STEERING_SW.equals(act)) {
                        final int swType = intent.getIntExtra(DspContract.EXTRA_WAA_SW_TYPE, -1);
                        if ((swType == 0 || swType == 1) && isEnabled()) {
                            getServiceHandler(svc).post(new Runnable() {
                                @Override
                                public void run() {
                                    handleWirelessSteeringSwitchEvent(svc, cl, swType);
                                }
                            });
                        }
                    } else if (DspContract.ACTION_WAA_MEDIA_KEY.equals(act)) {
                        final int kc = intent.getIntExtra(DspContract.EXTRA_WAA_KEYCODE, -1);
                        if (isMediaKeyCode(kc) && isEnabled()) {
                            getServiceHandler(svc).post(new Runnable() {
                                @Override
                                public void run() {
                                    dispatchWirelessMediaKey(svc, cl, kc, "ACTION_WAA_MEDIA_KEY");
                                }
                            });
                        }
                    } else if (BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(act)) {
                        int st = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                        if (wirelessSessionActive && st == BluetoothProfile.STATE_CONNECTED) {
                            Log.i(TAG, "[WAA] Mid-drive Bluetooth A2DP reconnect detected -> dropping A2DP (preserving HFP)");
                            disconnectWirelessAaA2dpAsync(svc, ctx, 150L);
                        }
                    }
                }
            };
            IntentFilter f = new IntentFilter();
            f.addAction(DspContract.ACTION_WAA_CONNECT);
            f.addAction(DspContract.ACTION_WAA_DISCONNECT);
            f.addAction(DspContract.ACTION_WAA_LAUNCH_UI);
            f.addAction(DspContract.ACTION_WAA_ENSURE_BT_ON);
            f.addAction(DspContract.ACTION_WAA_STEERING_SW);
            f.addAction(DspContract.ACTION_WAA_MEDIA_KEY);
            f.addAction(DspContract.ACTION_WAA_HH_MAP_SYNC);
            f.addAction(DspContract.ACTION_WAA_QUERY_HOOK);
            f.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
            ctx.registerReceiver(rx, f);
            aaReceivers.put(svc, rx);
            Log.i(TAG, "[WAA] Wireless AA LocalSocket receiver registered on AndroidAutoService");
        } catch (Throwable t) {
            Log.e(TAG, "[WAA] Failed to register receiver", t);
        }
    }

    private void handleWirelessAaConnect(final Context ctx, final Object svc, final ClassLoader cl, final String sockName) {
        if (sockName == null || sockName.length() == 0) {
            broadcastWirelessHookState(ctx, cl, true, "Missing LocalSocket name");
            return;
        }
        String curState = getHondaAaStateName(cl);
        boolean needStaleReset = false;
        if (!"NONE".equals(curState) && !"STOP".equals(curState)) {
            Object usbConn = null;
            try { usbConn = XposedHelpers.getObjectField(svc, "mConnection"); } catch (Throwable ignored) {}
            if (usbConn != null || wirelessSessionActive) {
                Log.w(TAG, "[WAA] Ignoring wireless connect: AndroidAutoService busy in state=" + curState);
                broadcastWirelessHookState(ctx, cl, true, "AA busy (" + curState + ")");
                return;
            }
            Log.w(TAG, "[WAA] Scheduling off-main-thread reset of stale non-USB AA state (" + curState + ")");
            needStaleReset = true;
        }

        activeWirelessSockName = sockName;
        final boolean resetStaleFirst = needStaleReset;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                if (resetStaleFirst) {
                    try {
                        Class<?> errCls = XposedHelpers.findClass(
                                "com.mitsubishielectric.ada.app.androidauto.StateManager$Error", cl);
                        final Object errEnd = XposedHelpers.getStaticObjectField(errCls, "END");
                        final CountDownLatch resetLatch = new CountDownLatch(1);
                        getServiceHandler(svc).post(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    XposedHelpers.callMethod(svc, "finishGAL", errEnd);
                                } catch (Throwable ignored) {
                                } finally {
                                    resetLatch.countDown();
                                }
                            }
                        });
                        resetLatch.await(400L, TimeUnit.MILLISECONDS);
                        Thread.sleep(150L);
                    } catch (Throwable ignored) {}
                }
                LocalSocket ls = null;
                try {
                    ls = new LocalSocket();
                    ls.connect(new LocalSocketAddress(sockName, LocalSocketAddress.Namespace.ABSTRACT));
                    InputStream in = ls.getInputStream();
                    OutputStream out = ls.getOutputStream();

                    Class<?> stCls = XposedHelpers.findClass(
                            "com.google.android.projection.transport.StreamTransport", cl);
                    final Object transport = XposedHelpers.newInstance(stCls, in, out);

                    closeWirelessLocalSocket();
                    wirelessLocalSocket = ls;
                    wirelessTransport = transport;
                    transportSockNames.put(transport, sockName);
                    activeWirelessSockName = sockName;
                    wirelessSessionActive = true;
                    ls = null;

                    Handler h = getServiceHandler(svc);
                    h.post(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                Class<?> smCls = XposedHelpers.findClass(
                                        "com.mitsubishielectric.ada.app.androidauto.StateManager", cl);
                                Class<?> stEnumCls = XposedHelpers.findClass(
                                        "com.mitsubishielectric.ada.app.androidauto.StateManager$State", cl);
                                Object sm = XposedHelpers.callStaticMethod(smCls, "getInstance");
                                Object stateStart = XposedHelpers.getStaticObjectField(stEnumCls, "START");
                                XposedHelpers.callMethod(sm, "changeState", stateStart);
                                XposedHelpers.setBooleanField(svc, "mIsBluetoothSkip", true);
                                XposedHelpers.setObjectField(svc, "mConnection", null);
                                XposedHelpers.callMethod(svc, "onConnected", transport);
                                Log.i(TAG, "[WAA] Attached StreamTransport -> AndroidAutoService.onConnected()!");
                                broadcastWirelessHookState(ctx, cl, true, "Wireless AA connected", sockName, true);
                            } catch (Throwable err) {
                                Log.e(TAG, "[WAA] onConnected handoff failed", err);
                                closeWirelessLocalSocket();
                                wirelessTransport = null;
                                if (sockName.equals(activeWirelessSockName)) {
                                    wirelessSessionActive = false;
                                    activeWirelessSockName = "";
                                }
                                broadcastWirelessHookState(ctx, cl, true, "Handoff error: " + err.getMessage(), sockName, false);
                            }
                        }
                    });
                } catch (Throwable e) {
                    Log.e(TAG, "[WAA] LocalSocket connect failed (" + sockName + ")", e);
                    if (ls != null) {
                        try { ls.close(); } catch (Throwable ignored) {}
                    }
                    if (sockName.equals(activeWirelessSockName) && !wirelessSessionActive) {
                        activeWirelessSockName = "";
                    }
                    broadcastWirelessHookState(ctx, cl, true, "LocalSocket err: " + e.getMessage(), sockName, false);
                }
            }
        }, "WAA-HookConnect");
        t.start();
    }

    private void completeWirelessAaAuthAndLaunch(final Object svc, final ClassLoader cl, boolean forceLaunch) {
        if (!wirelessSessionActive || svc == null) return;
        try {
            Class<?> smCls = XposedHelpers.findClass(
                    "com.mitsubishielectric.ada.app.androidauto.StateManager", cl);
            Class<?> stEnumCls = XposedHelpers.findClass(
                    "com.mitsubishielectric.ada.app.androidauto.StateManager$State", cl);
            Object sm = XposedHelpers.callStaticMethod(smCls, "getInstance");
            Object curState = sm != null ? XposedHelpers.callMethod(sm, "getState") : null;
            Object stateAuth = XposedHelpers.getStaticObjectField(stEnumCls, "AUTHENTICATED");

            if (sm != null && curState != stateAuth) {
                try {
                    XposedHelpers.callStaticMethod(smCls, "setLimitedConnectionByAccOff", false);
                } catch (Throwable ignored) {}
                XposedHelpers.callMethod(sm, "changeState", stateAuth);
                Log.i(TAG, "[WAA] StateManager -> AUTHENTICATED (bypassed 8s mSkipBluetooth bug)");

                Object galLock = XposedHelpers.getObjectField(svc, "mGalLock");
                if (galLock != null) {
                    synchronized (galLock) {
                        Object gal = XposedHelpers.getObjectField(svc, "mGal");
                        Object sensorMgr = XposedHelpers.getObjectField(svc, "mSensorDispatcher");
                        if (gal != null && sensorMgr != null) {
                            XposedHelpers.callMethod(sensorMgr, "start", gal);
                            Log.i(TAG, "[WAA] Started Honda SensorManager for wireless AA");
                        }
                    }
                }

                Object listenersObj = XposedHelpers.getObjectField(svc, "mBTConnectionEventListener");
                if (listenersObj instanceof List) {
                    List<?> listeners = new ArrayList<Object>((Collection<?>) listenersObj);
                    for (Object l : listeners) {
                        if (l != null) {
                            try {
                                XposedHelpers.callMethod(l, "onBTConnectionEvent", stateAuth);
                            } catch (Throwable lt) {
                                Log.w(TAG, "[WAA] onBTConnectionEvent listener error", lt);
                            }
                        }
                    }
                }

                // Mirror OEM AndroidAutoService$11 + BluetoothConnectionManager:
                // 1) Notify PhoneCoordination/AvApService/HftApService that AA is AUTHENTICATED (state=7, avp=false)
                // 2) Sever Bluetooth A2DP (preserving HFP for calls) so phone streams media over 5 GHz AA IO2
                try {
                    Object ctrlCb = XposedHelpers.getObjectField(svc, "mAndroidAutoControlCallback");
                    if (ctrlCb != null) {
                        XposedHelpers.callMethod(ctrlCb, "onChangeState", 3);
                        Log.i(TAG, "[WAA] mAndroidAutoControlCallback.onChangeState(3) notified");
                    }
                } catch (Throwable cbErr) {
                    Log.w(TAG, "[WAA] mAndroidAutoControlCallback.onChangeState(3) error", cbErr);
                }
                final Context authCtx = (svc instanceof Context) ? (Context) svc : getAaContext();
                if (authCtx != null) {
                    // Sync PhoneCoordinationApService's getSmartPhoneState() hook BEFORE firing
                    // ACTION_NOTIFY_PHONE_STATE so DaLauncher/AVPlayer/DaSettings immediately see (type=2, state=7).
                    broadcastWirelessHookState(authCtx, cl, true, "Wireless AA active (AUTHENTICATED)");
                }
                notifyWirelessAaPhoneState(authCtx, OEM_AA_STATE_AUTHENTICATED);
                wirelessPhoneStateNotified = true;
                disconnectWirelessAaA2dpAsync(svc, authCtx, 0L);
                disconnectWirelessAaA2dpAsync(svc, authCtx, 1800L);
                getServiceHandler(svc).postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (!wirelessSessionActive) return;
                        Thread armThread = new Thread(new Runnable() {
                            @Override
                            public void run() {
                                if (wirelessSessionActive) {
                                    ensureAaMusicSourceActive(null, svc, cl);
                                }
                            }
                        }, "WAA-Arm45");
                        armThread.setDaemon(true);
                        armThread.start();
                    }
                }, 400L);
            }

            boolean wantStart = forceLaunch;
            try {
                wantStart = wantStart || XposedHelpers.getBooleanField(svc, "mIsStartActivity");
            } catch (Throwable ignored) {}

            if (wantStart) {
                Context appCtx = (Context) XposedHelpers.callMethod(svc, "getApplicationContext");
                Class<?> mauCls = XposedHelpers.findClass(
                        "com.mitsubishielectric.ada.app.androidauto.util.MainActivityUtils", cl);
                boolean fg = (Boolean) XposedHelpers.callStaticMethod(mauCls, "isForeground", appCtx);
                if (!fg) {
                    Intent launchIntent = (Intent) XposedHelpers.callStaticMethod(mauCls, "createIntent");
                    int prio = (Integer) XposedHelpers.callMethod(svc, "getMainActivityPriority");
                    XposedHelpers.setBooleanField(svc, "mIsStartActivity", false);
                    XposedHelpers.callMethod(svc, "startActivity", launchIntent, prio);
                    Log.i(TAG, "[WAA] Launched Honda AndroidAuto MainActivity (prio=" + prio + ")");
                }
            }
            Context ctx = getAaContext();
            if (ctx != null) {
                broadcastWirelessHookState(ctx, cl, true, "Wireless AA active (AUTHENTICATED)");
            }
        } catch (Throwable t) {
            Log.e(TAG, "[WAA] completeWirelessAaAuthAndLaunch error", t);
        }
    }

    private void handleWirelessAaDisconnect(final Context ctx, final Object svc, final ClassLoader cl, final String discSock) {
        if (discSock != null && discSock.length() > 0
                && activeWirelessSockName.length() > 0
                && !discSock.equals(activeWirelessSockName)) {
            Log.i(TAG, "[WAA] Ignoring stale WAA_DISCONNECT for superseded session " + discSock
                    + " (active=" + activeWirelessSockName + ")");
            return;
        }
        if (!wirelessSessionActive) {
            broadcastWirelessHookState(ctx, cl, true, null);
            return;
        }
        final String endingSock = (discSock != null && discSock.length() > 0) ? discSock : activeWirelessSockName;
        Log.i(TAG, "[WAA] Disconnecting active wireless AA session (" + endingSock + ")");
        closeAaMicIfOpen("handleWirelessAaDisconnect");
        clearAllBypassed();
        closeWirelessLocalSocket();
        wirelessTransport = null;
        if (endingSock == null || endingSock.length() == 0 || endingSock.equals(activeWirelessSockName)) {
            wirelessSessionActive = false;
            activeWirelessSockName = "";
        }
        clearWirelessAaPhoneStateIfNeeded(ctx);
        Handler h = getServiceHandler(svc);
        h.post(new Runnable() {
            @Override
            public void run() {
                try {
                    Class<?> errCls = XposedHelpers.findClass(
                            "com.mitsubishielectric.ada.app.androidauto.StateManager$Error", cl);
                    Object errEnd = XposedHelpers.getStaticObjectField(errCls, "END");
                    XposedHelpers.callMethod(svc, "finishGAL", errEnd);
                } catch (Throwable t) {
                    Log.e(TAG, "[WAA] finishGAL(END) error", t);
                }
                broadcastWirelessHookState(ctx, cl, true, "Wireless AA disconnected", endingSock, false);
            }
        });
    }

    private static Integer resolveDefaultDestination(ClassLoader cl) {
        try {
            Class<?> uic = XposedHelpers.findClass(
                    "com.mitsubishielectric.ada.appservice.unitinfomanager.UnitInfoManagerConst", cl);
            Object val = XposedHelpers.getStaticObjectField(uic, "DESTINATION_KA");
            if (val instanceof Integer) {
                return (Integer) val;
            }
        } catch (Throwable ignored) {}
        return Integer.valueOf(0);
    }

    private Handler getServiceHandler(Object svc) {
        try {
            Object h = XposedHelpers.getObjectField(svc, "mHandler");
            if (h instanceof Handler) return (Handler) h;
        } catch (Throwable ignored) {}
        return new Handler(Looper.getMainLooper());
    }

    private String getHondaAaStateName(ClassLoader cl) {
        try {
            Class<?> smCls = XposedHelpers.findClass(
                    "com.mitsubishielectric.ada.app.androidauto.StateManager", cl);
            Object sm = XposedHelpers.callStaticMethod(smCls, "getInstance");
            Object st = sm != null ? XposedHelpers.callMethod(sm, "getState") : null;
            return st != null ? st.toString() : "NONE";
        } catch (Throwable t) {
            return "NONE";
        }
    }

    private void broadcastWirelessHookState(Context ctx, ClassLoader cl, boolean alive, String msg) {
        broadcastWirelessHookState(ctx, cl, alive, msg, activeWirelessSockName, wirelessSessionActive);
    }

    private void broadcastWirelessHookState(Context ctx, ClassLoader cl, boolean alive, String msg,
                                            String sockNameForBroadcast, boolean wActiveFlag) {
        try {
            Intent out = new Intent(DspContract.ACTION_WAA_HOOK_STATE);
            out.putExtra(DspContract.EXTRA_WAA_HOOK_ALIVE, alive);
            out.putExtra(DspContract.EXTRA_WAA_AA_STATE, alive ? getHondaAaStateName(cl) : "STOPPED");
            out.putExtra(DspContract.EXTRA_WAA_WIRELESS_ACTIVE, wActiveFlag);
            out.putExtra(DspContract.EXTRA_WAA_LAUNCH_UI_SUPPORTED, true);
            if (sockNameForBroadcast != null && sockNameForBroadcast.length() > 0) {
                out.putExtra(DspContract.EXTRA_WAA_SOCKET, sockNameForBroadcast);
            }
            if (msg != null && msg.length() > 0) {
                out.putExtra(DspContract.EXTRA_WAA_HOOK_MSG, msg);
            }
            ctx.sendBroadcast(out);
        } catch (Throwable t) {
            Log.e(TAG, "[WAA] broadcastWirelessHookState error", t);
        }
    }

    private void closeWirelessLocalSocket() {
        LocalSocket ls = wirelessLocalSocket;
        wirelessLocalSocket = null;
        if (ls != null) {
            try { ls.shutdownInput(); } catch (Throwable ignored) {}
            try { ls.shutdownOutput(); } catch (Throwable ignored) {}
            try { ls.close(); } catch (Throwable ignored) {}
        }
    }

    private void notifyWirelessAaPhoneState(Context ctx, int state) {
        if (ctx == null) return;
        try {
            Intent ps = new Intent(ACTION_OEM_NOTIFY_PHONE_STATE);
            ps.putExtra(EXTRA_OEM_PHONE_TYPE, OEM_PHONE_TYPE_ANDROID_AUTO);
            ps.putExtra(EXTRA_OEM_PHONE_STATE, state);
            ctx.sendBroadcast(ps);
            Log.i(TAG, "[WAA] Broadcast ACTION_NOTIFY_PHONE_STATE (type=2, state=" + state + ")");
        } catch (Throwable t) {
            Log.w(TAG, "[WAA] notifyWirelessAaPhoneState error", t);
        }
    }

    private void clearWirelessAaPhoneStateIfNeeded(Context ctx) {
        if (!wirelessPhoneStateNotified) return;
        wirelessPhoneStateNotified = false;
        notifyWirelessAaPhoneState(ctx != null ? ctx : getAaContext(), OEM_AA_STATE_DISCONNECTED);
    }

    private void ensureOemBluetoothPowerOn(final Object svc, final String reason) {
        if (svc == null) return;
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                    if (adapter != null && (adapter.isEnabled()
                            || adapter.getState() == BluetoothAdapter.STATE_TURNING_ON)) {
                        return;
                    }
                    boolean oemEnabled = false;
                    try {
                        Object bcm = XposedHelpers.getObjectField(svc, "mBluetoothConnectionManager");
                        Object aaBt = (bcm != null) ? XposedHelpers.getObjectField(bcm, "mAndroidAutoBluetooth") : null;
                        if (aaBt != null) {
                            Boolean pwrOn = (Boolean) XposedHelpers.callMethod(aaBt, "getBluetoothPower");
                            if (pwrOn == null || !pwrOn.booleanValue()) {
                                Boolean res = (Boolean) XposedHelpers.callMethod(aaBt, "changeBluetoothPowerOn");
                                oemEnabled = (res != null && res.booleanValue());
                                Log.i(TAG, "[WAA] OEM AndroidAutoBluetooth.changeBluetoothPowerOn("
                                        + reason + ") -> " + oemEnabled);
                            }
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "[WAA] changeBluetoothPowerOn reflection warning: " + t.getMessage());
                    }
                    if (!oemEnabled && adapter != null && !adapter.isEnabled()
                            && adapter.getState() != BluetoothAdapter.STATE_TURNING_ON) {
                        boolean en = adapter.enable();
                        Log.i(TAG, "[WAA] Fallback BluetoothAdapter.enable(" + reason + ") -> " + en);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "[WAA] ensureOemBluetoothPowerOn error", t);
                }
            }
        }, "WAA-HookBtOn");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * Mirrors OEM wired AA setup (BluetoothConnectionManager + AndroidAutoBluetooth.disconnectA2dp):
     * disconnects Bluetooth A2DP media sink ONLY (leaving Bluetooth HFP active for phone calls) so
     * Android 13 routes Spotify/media audio over the 5 GHz AA GAL AudioSink instead of MY16ADA's
     * suspended A2DP sink (which otherwise triggers an immediate AVRCP PAUSE).
     */
    private void disconnectWirelessAaA2dpAsync(final Object svc, final Context ctx, final long delayMs) {
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                if (delayMs > 0L) {
                    try { Thread.sleep(delayMs); } catch (InterruptedException ignored) { return; }
                }
                if (!wirelessSessionActive || svc == null) return;

                boolean oemDropped = false;
                try {
                    Object bcm = XposedHelpers.getObjectField(svc, "mBluetoothConnectionManager");
                    Object aaBt = (bcm != null) ? XposedHelpers.getObjectField(bcm, "mAndroidAutoBluetooth") : null;
                    if (aaBt != null) {
                        String hfpAddr = null;
                        try {
                            hfpAddr = (String) XposedHelpers.callMethod(aaBt, "getHfpConnectAddress");
                        } catch (Throwable ignored) {}
                        if (hfpAddr != null && hfpAddr.length() > 0) {
                            boolean a2dpConn = true;
                            try {
                                a2dpConn = (Boolean) XposedHelpers.callMethod(aaBt, "isA2dpConnect", hfpAddr);
                            } catch (Throwable ignored) {}
                            if (a2dpConn) {
                                Boolean ok = (Boolean) XposedHelpers.callMethod(aaBt, "disconnectA2dp", hfpAddr);
                                oemDropped = (ok != null && ok.booleanValue());
                                Log.i(TAG, "[WAA] OEM disconnectA2dp(" + hfpAddr + ") -> " + oemDropped);
                            }
                        }
                        // Also check IHftApService.getConnectedDevices(2 == HFT_BLUETOOTH_A2DP) in case HFP addr differed
                        Object hftSvc = null;
                        try { hftSvc = XposedHelpers.getObjectField(aaBt, "mIHftApService"); } catch (Throwable ignored) {}
                        if (hftSvc != null) {
                            Object devListObj = XposedHelpers.callMethod(hftSvc, "getConnectedDevices", 2);
                            if (devListObj instanceof List) {
                                for (Object devWrap : (List<?>) devListObj) {
                                    if (devWrap == null) continue;
                                    String addr = (String) XposedHelpers.callMethod(devWrap, "getAddress");
                                    if (addr != null && addr.length() > 0 && !addr.equalsIgnoreCase(hfpAddr)) {
                                        Boolean ok2 = (Boolean) XposedHelpers.callMethod(aaBt, "disconnectA2dp", addr);
                                        Log.i(TAG, "[WAA] OEM disconnectA2dp(extra=" + addr + ") -> " + ok2);
                                        if (ok2 != null && ok2.booleanValue()) oemDropped = true;
                                    }
                                }
                            }
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "[WAA] OEM disconnectA2dp reflection error", t);
                }

                // Fallback: standard Android BluetoothA2dp profile proxy disconnect
                if (!oemDropped && ctx != null) {
                    try {
                        final BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                        if (adapter != null && adapter.isEnabled()) {
                            adapter.getProfileProxy(ctx, new BluetoothProfile.ServiceListener() {
                                @Override
                                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                                    try {
                                        List<BluetoothDevice> devs = proxy.getConnectedDevices();
                                        if (devs != null) {
                                            for (BluetoothDevice d : devs) {
                                                if (d != null) {
                                                    Object r = XposedHelpers.callMethod(proxy, "disconnect", d);
                                                    Log.i(TAG, "[WAA] Fallback BluetoothA2dp.disconnect(" + d.getAddress() + ") -> " + r);
                                                }
                                            }
                                        }
                                    } catch (Throwable ignored) {
                                    } finally {
                                        try { adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy); } catch (Throwable ignored) {}
                                    }
                                }

                                @Override
                                public void onServiceDisconnected(int profile) {}
                            }, BluetoothProfile.A2DP);
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }, "WAA-DropA2dp");
        worker.setDaemon(true);
        worker.start();
    }

    // =========================================================================
    // 2. HONDA AVAPSERVICE: Direct Gateway Amplifier (RS-485) Control Bridge
    // =========================================================================
    private void hookAvApService(final ClassLoader cl) {
        XposedBridge.log("[AA-Stereo] Hooking " + TARGET_AVAP_PKG);
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.appservice.avapservice.AvApService",
                    cl,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                final Context ctx = (Context) param.thisObject;
                                avapContext = ctx;
                                if (avapReceivers.containsKey(ctx)) return;
                                final Class<?> ascCls = Class.forName(
                                        "com.mitsubishielectric.ada.appservice.avapservice.setting.AudioSettingControl",
                                        false, cl);
                                BroadcastReceiver rx = new BroadcastReceiver() {
                                    @Override
                                    public void onReceive(Context c, Intent intent) {
                                        if (intent == null || intent.getAction() == null) return;
                                        try {
                                            String action = intent.getAction();
                                            if (DspContract.ACTION_WAA_HOOK_STATE.equals(action)) {
                                                avapWirelessAaActive = intent.getBooleanExtra(
                                                        DspContract.EXTRA_WAA_WIRELESS_ACTIVE, false);
                                                if (avapWirelessAaActive && avapDeviceManager != null) {
                                                    try {
                                                        XposedHelpers.callMethod(avapDeviceManager,
                                                                "cancelRetryBluetoothConnectTimer");
                                                    } catch (Throwable ignored) {}
                                                }
                                                return;
                                            }
                                            if (ACTION_OEM_NOTIFY_PHONE_STATE.equals(action)) {
                                                int pType = intent.getIntExtra(EXTRA_OEM_PHONE_TYPE, -1);
                                                int pState = intent.getIntExtra(EXTRA_OEM_PHONE_STATE, 0);
                                                if (pType == OEM_PHONE_TYPE_ANDROID_AUTO) {
                                                    avapWirelessAaActive = (pState == OEM_AA_STATE_AUTHENTICATED);
                                                    if (avapWirelessAaActive && avapDeviceManager != null) {
                                                        try {
                                                            XposedHelpers.callMethod(avapDeviceManager,
                                                                    "cancelRetryBluetoothConnectTimer");
                                                        } catch (Throwable ignored) {}
                                                    }
                                                }
                                                return;
                                            }
                                            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                                                startupVolPendingForWake = true;
                                                Log.i(TAG, "[StartupVol] Armed for next LP0 wake (SCREEN_OFF)");
                                                return;
                                            }
                                            if (Intent.ACTION_SCREEN_ON.equals(action)
                                                    || ACTION_ADA_STARTED.equals(action)) {
                                                scheduleStartupVolumeIfArmed(c, cl, action);
                                                return;
                                            }
                                            Object asc = ascCls.getMethod("getInstance").invoke(null);
                                            if (asc == null) return;
                                            if (DspContract.ACTION_SET_STARTUP_VOL.equals(action)) {
                                                startupVolEnabled = intent.getBooleanExtra(
                                                        DspContract.EXTRA_STARTUP_VOL_ENABLED, startupVolEnabled);
                                                startupVolLevel = DspContract.clampVolume(intent.getIntExtra(
                                                        DspContract.EXTRA_STARTUP_VOL_LEVEL, startupVolLevel));
                                                Log.i(TAG, "[StartupVol] Updated config: enabled="
                                                        + startupVolEnabled + " level=" + startupVolLevel);
                                                if (intent.getBooleanExtra(DspContract.EXTRA_APPLY_NOW, false)) {
                                                    applyMainVolume(asc, cl, startupVolLevel, "ACTION_SET_STARTUP_VOL(apply_now)");
                                                }
                                                broadcastAmpState(c, asc, cl);
                                                return;
                                            }
                                            if (DspContract.ACTION_SET_AA_MIC.equals(action)) {
                                                int curSrc = getAvapCurrentSourceSafe(cl);
                                                if (isTelephonyOrHftSource(curSrc)) {
                                                    Log.i(TAG, "[HFT-CALL] Ignoring ACTION_SET_AA_MIC while telephony source="
                                                            + curSrc + " owns ceiling mic");
                                                    return;
                                                }
                                                boolean open = intent.getBooleanExtra(DspContract.EXTRA_AA_MIC_OPEN, false);
                                                XposedHelpers.callMethod(asc, "changeDspSignalPath", DSP_SIGNAL_PATH_VR);
                                                XposedHelpers.callMethod(asc, "setMicMode", open ? MIC_MODE_OPEN : MIC_MODE_CLOSE);
                                                avapLastMicMode = open ? MIC_MODE_OPEN : MIC_MODE_CLOSE;
                                                Log.i(TAG, "AA VR Mic hardware mux -> " + (open ? "OPEN (18)" : "CLOSE (17)"));
                                                return;
                                            }
                                            if (DspContract.ACTION_SET_AMP.equals(action)) {
                                                applyAmpChanges(asc, intent, cl);
                                            }
                                            broadcastAmpState(c, asc, cl);
                                        } catch (Throwable t) {
                                            Log.e(TAG, "AvApService bridge error", t);
                                        }
                                    }
                                };
                                IntentFilter f = new IntentFilter();
                                f.addAction(DspContract.ACTION_GET_AMP);
                                f.addAction(DspContract.ACTION_SET_AMP);
                                f.addAction(DspContract.ACTION_SET_AA_MIC);
                                f.addAction(DspContract.ACTION_SET_STARTUP_VOL);
                                f.addAction(DspContract.ACTION_WAA_HOOK_STATE);
                                f.addAction(ACTION_OEM_NOTIFY_PHONE_STATE);
                                f.addAction(Intent.ACTION_SCREEN_ON);
                                f.addAction(Intent.ACTION_SCREEN_OFF);
                                f.addAction(ACTION_ADA_STARTED);
                                ctx.registerReceiver(rx, f);
                                avapReceivers.put(ctx, rx);
                                reloadStartupVolConfig();
                                startupVolPendingForWake = true;
                                scheduleStartupVolumeIfArmed(ctx, cl, "AvApService.onCreate");
                                try {
                                    Intent qh = new Intent(DspContract.ACTION_WAA_QUERY_HOOK);
                                    qh.setPackage(DspContract.TARGET_AA_PACKAGE);
                                    ctx.sendBroadcast(qh);
                                } catch (Throwable ignored) {}
                                Log.i(TAG, "AvApService RS-485 Amp DSP + AA Mic + StartupVol("
                                        + startupVolLevel + ") bridge registered");
                            } catch (Throwable t) {
                                Log.e(TAG, "AvApService onCreate hook error", t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // Apply adjustable Default Startup Volume once on AudioSourceControl.doAudioPowerOn()
        // when armed from cold boot or LP0 sleep (never overrides driver knob turns mid-drive).
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.appservice.avapservice.AudioSourceControl",
                    cl,
                    "doAudioPowerOn",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                avapAudioSourceControl = param.thisObject;
                                scheduleStartupVolumeIfArmed(avapContext, cl, "AudioSourceControl.doAudioPowerOn");
                            } catch (Throwable t) {
                                Log.w(TAG, "[StartupVol] doAudioPowerOn hook error: " + t.getMessage());
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // Belt-and-suspenders guard: keep volume knob/HUD on 0-40 (volumeType=0) if an AA interrupt ever queries it while AA owns main audio
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.appservice.avapservice.AudioSourceControl",
                    cl,
                    "getCurrentVolumeType",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                avapAudioSourceControl = param.thisObject;
                                if (!isEnabled()) return;
                                int cur = (Integer) XposedHelpers.callMethod(param.thisObject, "getCurrentSource");
                                if (isTelephonyOrHftSource(cur)) return;
                                if (isBypassableAaInterrupt(cur)) {
                                    int last = (Integer) XposedHelpers.callMethod(param.thisObject, "getLastSource");
                                    if (!isExternalHardwareSource(last)) {
                                        param.setResult(0);
                                    }
                                }
                            } catch (Throwable t) {
                                Log.e(TAG, "getCurrentVolumeType hook error", t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // Prevent AvApService DeviceManager$RetryBluetoothConnectTask from re-attaching Bluetooth A2DP
        // (Pandora=27 / BTAudio=19) mid-drive while Android Auto is AUTHENTICATED.
        try {
            XC_MethodHook blockBtAttachHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        avapDeviceManager = param.thisObject;
                        int aaState = getIntField(param.thisObject, "mAndroidAutoState", 0);
                        if (avapWirelessAaActive || aaState == OEM_AA_STATE_AUTHENTICATED) {
                            try {
                                XposedHelpers.callMethod(param.thisObject, "cancelRetryBluetoothConnectTimer");
                            } catch (Throwable ignored) {}
                            Log.i(TAG, "[WAA] Blocked AvApService DeviceManager.attachBluetoothDevice(type="
                                    + param.args[0] + ") while AA AUTHENTICATED");
                            param.setResult(-1);
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "DeviceManager.attachBluetoothDevice hook error", t);
                    }
                }
            };
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.appservice.avapservice.utility.DeviceManager",
                    cl,
                    "attachBluetoothDevice",
                    int.class,
                    BluetoothDevice.class,
                    boolean.class,
                    blockBtAttachHook
            );
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.appservice.avapservice.utility.DeviceManager",
                    cl,
                    "attachBluetoothDevice",
                    int.class,
                    blockBtAttachHook
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // v3.2.12: Fallback when AudioSequence.playListControl(45, 2|3, ...) returns false while
        // Wireless AA is AUTHENTICATED (e.g., AA music paused/stopped, mid-transition, or
        // aa45_play_status == 3 before mStateMachine.getCurrentState(45).getStage() reaches 2).
        // Leaves OEM Anti-Theft and external hardware sources (FM/AM/SXM/CD/AUX) completely untouched.
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.appservice.avapservice.sequence.AudioSequence",
                    cl,
                    "playListControl",
                    int.class,
                    int.class,
                    int.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!isEnabled()) return;
                                if (!Boolean.FALSE.equals(param.getResult())) return;

                                int source = (Integer) param.args[0];
                                int control = (Integer) param.args[1];
                                if (source != SOURCE_AA_MUSIC || (control != 2 && control != 3)) return;

                                boolean waaActive = avapWirelessAaActive
                                        || (avapDeviceManager != null
                                                && getIntField(avapDeviceManager, "mAndroidAutoState", 0)
                                                        == OEM_AA_STATE_AUTHENTICATED);
                                if (!waaActive) return;

                                int curSrc = callInt(param.thisObject, "getCurrentSourceInternal", -1);
                                if (isExternalHardwareSource(curSrc)) return;

                                // 1. Prefer OEM AndroidAuto.playListControl(control) so PhoneCoordinationApService
                                //    stays primary router (control=2 -> swType=0 Next, control=3 -> swType=1 Prev).
                                boolean forwarded = false;
                                try {
                                    Object sourcesObj = XposedHelpers.getObjectField(param.thisObject, "mAudioSource");
                                    if (sourcesObj instanceof Object[]) {
                                        Object[] sources = (Object[]) sourcesObj;
                                        if (source >= 0 && source < sources.length && sources[source] != null) {
                                            Object ret = XposedHelpers.callMethod(sources[source], "playListControl", control);
                                            if (Boolean.TRUE.equals(ret)) {
                                                forwarded = true;
                                                Log.i(TAG, "[AvAp] AudioSequence.playListControl(45, " + control
                                                        + ") fallback -> AndroidAuto.playListControl OK");
                                            }
                                        }
                                    }
                                } catch (Throwable inner) {
                                    Log.w(TAG, "[AvAp] AndroidAuto.playListControl fallback error", inner);
                                }

                                // 2. Only if AndroidAuto.playListControl returned false/null/threw, fall back to
                                //    direct ACTION_WAA_STEERING_SW broadcast (prevents double-skip).
                                if (!forwarded) {
                                    int swType = (control == 2) ? 0 : 1;
                                    forwarded = sendWirelessSteeringBroadcastFromAvAp(swType, "AudioSequenceFallback");
                                }

                                if (forwarded) {
                                    param.setResult(Boolean.TRUE);
                                }
                            } catch (Throwable t) {
                                Log.w(TAG, "[AvAp] AudioSequence.playListControl hook error", t);
                            }
                        }
                    }
            );
            Log.i(TAG, "[AvAp] Hooked AudioSequence.playListControl(IIII) fallback");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private boolean sendWirelessSteeringBroadcastFromAvAp(int swType, String origin) {
        Context ctx = avapContext;
        if (ctx == null || (swType != 0 && swType != 1)) return false;
        try {
            Intent swIntent = new Intent(DspContract.ACTION_WAA_STEERING_SW);
            swIntent.setPackage(DspContract.TARGET_AA_PACKAGE);
            swIntent.putExtra(DspContract.EXTRA_WAA_SW_TYPE, swType);
            ctx.sendBroadcast(swIntent);
            Log.i(TAG, "[AvAp] Forwarded steering switch (" + origin + ", swType=" + swType + ") -> ACTION_WAA_STEERING_SW");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "[AvAp] Failed to send ACTION_WAA_STEERING_SW", t);
            return false;
        }
    }

    private void reloadStartupVolConfig() {
        int[] cfg = DspContract.readStartupVolConfig();
        startupVolEnabled = (cfg[0] != 0);
        startupVolLevel = DspContract.clampVolume(cfg[1]);
    }

    private Object getAvapSourceControlSafe(ClassLoader cl) {
        Object srcCtrl = avapAudioSourceControl;
        if (srcCtrl == null && cl != null) {
            try {
                Class<?> srcCls = Class.forName(
                        "com.mitsubishielectric.ada.appservice.avapservice.AudioSourceControl", false, cl);
                srcCtrl = srcCls.getMethod("getInstance").invoke(null);
                if (srcCtrl != null) avapAudioSourceControl = srcCtrl;
            } catch (Throwable ignored) {}
        }
        return srcCtrl;
    }

    private int getAvapCurrentSourceSafe(ClassLoader cl) {
        try {
            Object srcCtrl = getAvapSourceControlSafe(cl);
            if (srcCtrl != null) {
                return (Integer) XposedHelpers.callMethod(srcCtrl, "getCurrentSource");
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private void scheduleStartupVolumeIfArmed(final Context ctx, final ClassLoader cl, final String trigger) {
        reloadStartupVolConfig();
        if (!startupVolEnabled) {
            startupVolPendingForWake = false;
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (!startupVolPendingForWake) {
            return;
        }
        if (lastStartupVolScheduleMs > 0L && (now - lastStartupVolScheduleMs) < 10000L) {
            return;
        }
        startupVolPendingForWake = false;
        lastStartupVolScheduleMs = now;
        final int gen = startupVolGen.incrementAndGet();
        final int target = DspContract.clampVolume(startupVolLevel);
        Log.i(TAG, "[StartupVol] Triggered by " + trigger + " -> scheduling default volume=" + target + " (gen=" + gen + ")");
        final Handler h = new Handler(Looper.getMainLooper());
        final long[] delays = new long[]{600L, 2200L, 4200L};
        final AtomicBoolean confirmed = new AtomicBoolean(false);
        for (int idx = 0; idx < delays.length; idx++) {
            final int pass = idx + 1;
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (startupVolGen.get() != gen || confirmed.get() || !startupVolEnabled) return;
                    try {
                        Class<?> ascCls = Class.forName(
                                "com.mitsubishielectric.ada.appservice.avapservice.setting.AudioSettingControl",
                                false, cl);
                        Object asc = ascCls.getMethod("getInstance").invoke(null);
                        if (asc == null) return;
                        boolean ok = applyMainVolume(asc, cl, target, trigger + " pass#" + pass);
                        if (ok) {
                            confirmed.set(true);
                            if (ctx != null) {
                                broadcastAmpState(ctx, asc, cl);
                            }
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "[StartupVol] pass#" + pass + " error: " + t.getMessage());
                    }
                }
            }, delays[idx]);
        }
    }

    private boolean applyMainVolume(Object asc, ClassLoader cl, int rawTarget, String reason) {
        int target = DspContract.clampVolume(rawTarget);
        int curSrc = getAvapCurrentSourceSafe(cl);
        if (isTelephonyOrHftSource(curSrc)) {
            Log.i(TAG, "[StartupVol] Skipping applyMainVolume(" + target + ", " + reason
                    + ") while telephony source=" + curSrc + " active");
            return false;
        }
        boolean applied = false;
        try {
            Object srcCtrl = getAvapSourceControlSafe(cl);
            if (srcCtrl != null && cl != null) {
                Class<?> vrCls = Class.forName(
                        "com.mitsubishielectric.ada.appservice.avapservice.data.VolumeRequest", false, cl);
                Object vr = XposedHelpers.newInstance(vrCls);
                XposedHelpers.callMethod(vr, "setVolume", target);
                XposedHelpers.callMethod(vr, "setReqestor", 0);
                Object r = XposedHelpers.callMethod(srcCtrl, "setVolume", 0, vr);
                if (Boolean.TRUE.equals(r)) {
                    applied = true;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "[StartupVol] AudioSourceControl.setVolume warning: " + t.getMessage());
        }
        try {
            int curMain = -1;
            try { curMain = (Integer) XposedHelpers.callMethod(asc, "getVolume", 0); } catch (Throwable ignored) {}
            if (!applied || curMain != target) {
                Object r2 = XposedHelpers.callMethod(asc, "setVolume", 0, target, true);
                if (Boolean.TRUE.equals(r2)) {
                    applied = true;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "[StartupVol] AudioSettingControl.setVolume warning: " + t.getMessage());
        }
        Log.i(TAG, "[StartupVol] applyMainVolume(target=" + target + ", reason=" + reason + ") -> " + applied);
        return applied;
    }

    private void applyAmpChanges(Object asc, Intent intent, ClassLoader cl) throws Throwable {
        boolean soundChanged = false;
        Object audioSetting = XposedHelpers.callMethod(asc, "getAudioSetting");
        Object sound = audioSetting != null ? XposedHelpers.callMethod(audioSetting, "getSound") : null;
        if (sound != null) {
            if (intent.hasExtra(DspContract.EXTRA_BASS)) {
                XposedHelpers.callMethod(sound, "setBass", intent.getIntExtra(DspContract.EXTRA_BASS, 0));
                soundChanged = true;
            }
            if (intent.hasExtra(DspContract.EXTRA_MID)) {
                XposedHelpers.callMethod(sound, "setMiddle", intent.getIntExtra(DspContract.EXTRA_MID, 0));
                soundChanged = true;
            }
            if (intent.hasExtra(DspContract.EXTRA_TREBLE)) {
                XposedHelpers.callMethod(sound, "setTreble", intent.getIntExtra(DspContract.EXTRA_TREBLE, 0));
                soundChanged = true;
            }
            if (intent.hasExtra(DspContract.EXTRA_WOOFER)) {
                XposedHelpers.callMethod(sound, "setWoofer", intent.getIntExtra(DspContract.EXTRA_WOOFER, 0));
                soundChanged = true;
            }
            if (intent.hasExtra(DspContract.EXTRA_FADER)) {
                XposedHelpers.callMethod(sound, "setFader", intent.getIntExtra(DspContract.EXTRA_FADER, 0));
                soundChanged = true;
            }
            if (intent.hasExtra(DspContract.EXTRA_BALANCE)) {
                XposedHelpers.callMethod(sound, "setBalance", intent.getIntExtra(DspContract.EXTRA_BALANCE, 0));
                soundChanged = true;
            }
            if (soundChanged) {
                XposedHelpers.callMethod(audioSetting, "setSound", sound);
                XposedHelpers.callMethod(asc, "setAudioSetting", audioSetting);
            }
        }
        if (intent.hasExtra(DspContract.EXTRA_LOUDNESS)) {
            XposedHelpers.callMethod(asc, "setLoudness", intent.getIntExtra(DspContract.EXTRA_LOUDNESS, 0));
        }
        if (intent.hasExtra(DspContract.EXTRA_SVC)) {
            XposedHelpers.callMethod(asc, "setSpeedVolumeControl", intent.getIntExtra(DspContract.EXTRA_SVC, 0));
        }
        if (intent.hasExtra(DspContract.EXTRA_MUTE)) {
            XposedHelpers.callMethod(asc, "setMute", 0, intent.getBooleanExtra(DspContract.EXTRA_MUTE, false));
        }
        if (intent.hasExtra(DspContract.EXTRA_VOLUME)) {
            applyMainVolume(asc, cl, intent.getIntExtra(DspContract.EXTRA_VOLUME, DspContract.DEFAULT_STARTUP_VOL_LEVEL),
                    "ACTION_SET_AMP");
        }
    }

    private void broadcastAmpState(Context ctx, Object asc, ClassLoader cl) {
        try {
            Intent out = new Intent(DspContract.ACTION_AMP_STATE);
            Object audioSetting = XposedHelpers.callMethod(asc, "getAudioSetting");
            Object sound = audioSetting != null ? XposedHelpers.callMethod(audioSetting, "getSound") : null;
            if (sound != null) {
                out.putExtra(DspContract.EXTRA_BASS, (Integer) XposedHelpers.callMethod(sound, "getBass"));
                out.putExtra(DspContract.EXTRA_MID, (Integer) XposedHelpers.callMethod(sound, "getMiddle"));
                out.putExtra(DspContract.EXTRA_TREBLE, (Integer) XposedHelpers.callMethod(sound, "getTreble"));
                out.putExtra(DspContract.EXTRA_WOOFER, (Integer) XposedHelpers.callMethod(sound, "getWoofer"));
                out.putExtra(DspContract.EXTRA_FADER, (Integer) XposedHelpers.callMethod(sound, "getFader"));
                out.putExtra(DspContract.EXTRA_BALANCE, (Integer) XposedHelpers.callMethod(sound, "getBalance"));
            }
            try { out.putExtra(DspContract.EXTRA_LOUDNESS, (Integer) XposedHelpers.callMethod(asc, "getLoudness")); } catch (Throwable ignored) {}
            try { out.putExtra(DspContract.EXTRA_SVC, (Integer) XposedHelpers.callMethod(asc, "getSpeedVolumeControl", 0)); } catch (Throwable ignored) {}
            try { out.putExtra(DspContract.EXTRA_VOLUME, (Integer) XposedHelpers.callMethod(asc, "getVolume", 255)); } catch (Throwable ignored) {}
            try { out.putExtra(DspContract.EXTRA_MUTE, (Boolean) XposedHelpers.callMethod(asc, "getMute")); } catch (Throwable ignored) {}
            try {
                Object srcCtrl = avapAudioSourceControl;
                if (srcCtrl == null && cl != null) {
                    Class<?> srcCls = Class.forName(
                            "com.mitsubishielectric.ada.appservice.avapservice.AudioSourceControl", false, cl);
                    srcCtrl = srcCls.getMethod("getInstance").invoke(null);
                    if (srcCtrl != null) avapAudioSourceControl = srcCtrl;
                }
                if (srcCtrl != null) {
                    out.putExtra("avap_last_source", (Integer) XposedHelpers.callMethod(srcCtrl, "getLastSource"));
                    out.putExtra("avap_current_source", (Integer) XposedHelpers.callMethod(srcCtrl, "getCurrentSource"));
                    try {
                        out.putExtra("avap_aa45_status",
                                (Integer) XposedHelpers.callMethod(srcCtrl, "getPlayStatus", SOURCE_AA_MUSIC));
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
            out.putExtra("avap_mic_mode", avapLastMicMode);
            out.putExtra("avap_wireless_aa", avapWirelessAaActive);
            out.putExtra(DspContract.EXTRA_STARTUP_VOL_ENABLED, startupVolEnabled);
            out.putExtra(DspContract.EXTRA_STARTUP_VOL_LEVEL, startupVolLevel);
            ctx.sendBroadcast(out);
            Log.i(TAG, "Amp state broadcast OK (vol=" + out.getIntExtra(DspContract.EXTRA_VOLUME, -1) + ")");
        } catch (Throwable t) {
            Log.e(TAG, "broadcastAmpState error", t);
        }
    }

    // =========================================================================
    // 3. VIPER4ANDROID: Auto LP0/Boot Re-Apply + Direct Live EQ/FX Bridge
    // =========================================================================
    private void hookViper4Android(final ClassLoader cl) {
        XposedBridge.log("[AA-Stereo] Hooking " + TARGET_V4A_PKG);
        try {
            XposedHelpers.findAndHookMethod(
                    "com.audlabs.viperfx.service.ViPER4AndroidService",
                    cl,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            final Object service = param.thisObject;
                            final Context ctx = (Context) service;
                            if (v4aReceivers.containsKey(service)) return;

                            final Handler h = new Handler(Looper.getMainLooper());
                            final Runnable delayedKick = new Runnable() {
                                @Override
                                public void run() {
                                    try {
                                        ctx.startService(new Intent(ctx, service.getClass()));
                                        h.postDelayed(new Runnable() {
                                            @Override
                                            public void run() {
                                                try {
                                                    XposedHelpers.callMethod(service, "a", true);
                                                    broadcastV4aState(ctx);
                                                    Log.i(TAG, "V4A auto-kick a(true) applied");
                                                } catch (Throwable t) {
                                                    Log.e(TAG, "V4A auto-kick error", t);
                                                }
                                            }
                                        }, 600L);
                                    } catch (Throwable t) {
                                        Log.e(TAG, "V4A auto-kick start error", t);
                                    }
                                }
                            };

                            BroadcastReceiver rx = new BroadcastReceiver() {
                                @Override
                                public void onReceive(Context c, Intent intent) {
                                    if (intent == null || intent.getAction() == null) return;
                                    String act = intent.getAction();
                                    if (DspContract.ACTION_GET_V4A.equals(act)) {
                                        broadcastV4aState(c);
                                    } else if (DspContract.ACTION_SET_V4A.equals(act)) {
                                        applyV4aIntent(c, service, intent);
                                        broadcastV4aState(c);
                                    } else if (DspContract.ACTION_KICK_V4A.equals(act)) {
                                        h.removeCallbacks(delayedKick);
                                        h.post(delayedKick);
                                    } else {
                                        Log.i(TAG, "V4A wake event: " + act + " -> scheduling updateSystem(true)");
                                        h.removeCallbacks(delayedKick);
                                        h.postDelayed(delayedKick, 1800);
                                        h.postDelayed(delayedKick, 5500);
                                    }
                                }
                            };

                            IntentFilter filter = new IntentFilter();
                            filter.addAction(DspContract.ACTION_GET_V4A);
                            filter.addAction(DspContract.ACTION_SET_V4A);
                            filter.addAction(DspContract.ACTION_KICK_V4A);
                            filter.addAction(Intent.ACTION_SCREEN_ON);
                            filter.addAction("com.honda.displayaudio.system.action.ADA_STARTED");
                            filter.addAction("com.mitsubishielectric.ada.appservice.powermanager.ACTION_HMI_SERVICE_START");
                            filter.addAction("com.mitsubishielectric.ada.appservice.powermanager.ACTION_HMI_SERVICE_RESTART");
                            filter.addAction("com.mitsubishielectric.ada.appservice.hft.ACTION_HFT_BLUETOOTH_CONNECTION_STATE_CHANGED");
                            ctx.registerReceiver(rx, filter);
                            v4aReceivers.put(service, rx);

                            h.postDelayed(delayedKick, 5000);
                            h.postDelayed(delayedKick, 20000);
                            Log.i(TAG, "V4A LP0 wake & DSP bridge registered");
                        }
                    }
            );

            XposedHelpers.findAndHookMethod(
                    "com.audlabs.viperfx.service.ViPER4AndroidService",
                    cl,
                    "onDestroy",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            BroadcastReceiver rx = v4aReceivers.remove(param.thisObject);
                            if (rx != null) {
                                try { ((Context) param.thisObject).unregisterReceiver(rx); } catch (Throwable ignored) {}
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private SharedPreferences getActiveV4aPrefs(Context ctx) {
        SharedPreferences settings = ctx.getSharedPreferences("com.audlabs.viperfx.settings", Context.MODE_PRIVATE);
        String lock = settings.getString("viper4android.settings.lock_effect", "bluetooth");
        if (lock == null || lock.length() == 0 || "none".equals(lock)) {
            lock = "bluetooth";
        }
        return ctx.getSharedPreferences("com.audlabs.viperfx." + lock, Context.MODE_PRIVATE);
    }

    private void applyV4aIntent(Context ctx, Object service, Intent intent) {
        try {
            SharedPreferences sp = getActiveV4aPrefs(ctx);
            SharedPreferences.Editor ed = sp.edit();
            Bundle extras = intent.getExtras();
            if (extras != null) {
                for (String key : extras.keySet()) {
                    Object val = extras.get(key);
                    if (val instanceof Boolean) {
                        ed.putBoolean(key, (Boolean) val);
                    } else if (val instanceof String) {
                        ed.putString(key, (String) val);
                    } else if (val instanceof Integer) {
                        ed.putString(key, String.valueOf(val));
                    }
                }
            }
            ed.commit();
            XposedHelpers.callMethod(service, "a", true);
        } catch (Throwable t) {
            Log.e(TAG, "applyV4aIntent error", t);
        }
    }

    private void broadcastV4aState(Context ctx) {
        try {
            SharedPreferences sp = getActiveV4aPrefs(ctx);
            Intent out = new Intent(DspContract.ACTION_V4A_STATE);
            out.putExtra(DspContract.V4A_ENABLE, sp.getBoolean(DspContract.V4A_ENABLE, false));
            out.putExtra(DspContract.V4A_EQ_ENABLE, sp.getBoolean(DspContract.V4A_EQ_ENABLE, false));
            out.putExtra(DspContract.V4A_EQ_PRESET, sp.getString(DspContract.V4A_EQ_PRESET, "custom"));
            out.putExtra(DspContract.V4A_EQ_CUSTOM, sp.getString(DspContract.V4A_EQ_CUSTOM,
                    "0.0;0.0;0.0;0.0;0.0;0.0;0.0;0.0;0.0;0.0;"));
            out.putExtra(DspContract.V4A_TUBE_ENABLE, sp.getBoolean(DspContract.V4A_TUBE_ENABLE, false));
            out.putExtra(DspContract.V4A_ANALOGX_ENABLE, sp.getBoolean(DspContract.V4A_ANALOGX_ENABLE, false));
            out.putExtra(DspContract.V4A_ANALOGX_MODE, sp.getString(DspContract.V4A_ANALOGX_MODE, "0"));
            out.putExtra(DspContract.V4A_CURE_ENABLE, sp.getBoolean(DspContract.V4A_CURE_ENABLE, false));
            out.putExtra(DspContract.V4A_CURE_CROSSFEED, sp.getString(DspContract.V4A_CURE_CROSSFEED, "0"));
            out.putExtra(DspContract.V4A_BASS_ENABLE, sp.getBoolean(DspContract.V4A_BASS_ENABLE, false));
            out.putExtra(DspContract.V4A_BASS_MODE, sp.getString(DspContract.V4A_BASS_MODE, "0"));
            out.putExtra(DspContract.V4A_BASS_FREQ, sp.getString(DspContract.V4A_BASS_FREQ, "100"));
            out.putExtra(DspContract.V4A_BASS_GAIN, sp.getString(DspContract.V4A_BASS_GAIN, "50"));
            out.putExtra(DspContract.V4A_CLARITY_ENABLE, sp.getBoolean(DspContract.V4A_CLARITY_ENABLE, false));
            out.putExtra(DspContract.V4A_CLARITY_MODE, sp.getString(DspContract.V4A_CLARITY_MODE, "0"));
            out.putExtra(DspContract.V4A_CLARITY_GAIN, sp.getString(DspContract.V4A_CLARITY_GAIN, "50"));
            out.putExtra(DspContract.V4A_REVERB_ENABLE, sp.getBoolean(DspContract.V4A_REVERB_ENABLE, false));
            out.putExtra(DspContract.V4A_REVERB_ROOMSIZE, sp.getString(DspContract.V4A_REVERB_ROOMSIZE, "0"));
            out.putExtra(DspContract.V4A_REVERB_WET, sp.getString(DspContract.V4A_REVERB_WET, "0"));
            out.putExtra(DspContract.V4A_REVERB_DRY, sp.getString(DspContract.V4A_REVERB_DRY, "100"));
            out.putExtra(DspContract.V4A_OUTVOL, sp.getString(DspContract.V4A_OUTVOL, "100"));
            out.putExtra(DspContract.V4A_LIMITER, sp.getString(DspContract.V4A_LIMITER, "100"));
            ctx.sendBroadcast(out);
        } catch (Throwable t) {
            Log.e(TAG, "broadcastV4aState error", t);
        }
    }

    // =========================================================================
    // 4. VEHICLE COORDINATION: Live B-CAN Climate Control + Engine/Trip Telemetry
    // =========================================================================
    private void hookVehicleCoordination(final ClassLoader cl) {
        XposedBridge.log("[AA-Stereo] Hooking " + TARGET_VEH_COORD_PKG);
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.appservice.vehiclecoordination.VehicleCoordinationService",
                    cl,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            final Object svc = param.thisObject;
                            final Context ctx = (Context) svc;
                            if (coordReceivers.containsKey(svc)) return;

                            BroadcastReceiver rx = new BroadcastReceiver() {
                                @Override
                                public void onReceive(Context c, Intent intent) {
                                    handleClimateIntent(c, svc, intent);
                                }
                            };
                            IntentFilter f = new IntentFilter();
                            f.addAction(DspContract.ACTION_GET_CLIMATE);
                            f.addAction(DspContract.ACTION_CLIMATE_TOUCH);
                            f.addAction(DspContract.ACTION_CLIMATE_CMD);
                            ctx.registerReceiver(rx, f);
                            coordReceivers.put(svc, rx);
                            Log.i(TAG, "VehicleCoordination Climate bridge registered");
                        }
                    }
            );

            // Auto-push live HVAC telemetry whenever CAN updates AirDisplayData
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.appservice.vehiclecoordination.VehicleCoordinationService",
                    cl,
                    "notifyAirDisplayData",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            broadcastClimateState((Context) param.thisObject, param.thisObject, Integer.MIN_VALUE);
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private void handleClimateIntent(Context ctx, Object svc, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        int cmdRes = Integer.MIN_VALUE;
        try {
            Object binder = findAirConBinder(svc);
            if (DspContract.ACTION_CLIMATE_TOUCH.equals(intent.getAction())) {
                int cmd = intent.getIntExtra(DspContract.EXTRA_CMD, -1);
                if (cmd >= 0 && binder != null) {
                    cmdRes = (Integer) XposedHelpers.callMethod(binder, "sendAirConditionerInputCommand", cmd);
                    Log.i(TAG, "Climate TOUCH cmd=" + cmd + " -> res=" + cmdRes);
                }
            } else if (DspContract.ACTION_CLIMATE_CMD.equals(intent.getAction())) {
                int cmd = intent.getIntExtra(DspContract.EXTRA_CMD, -1);
                if (cmd >= 0 && binder != null) {
                    cmdRes = (Integer) XposedHelpers.callMethod(binder, "sendControlCommand", cmd);
                    Log.i(TAG, "Climate VOICE/CTRL cmd=" + cmd + " -> res=" + cmdRes);
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "handleClimateIntent error", t);
            cmdRes = -99;
        }
        broadcastClimateState(ctx, svc, cmdRes);
    }

    private Object findAirConBinder(Object svc) {
        // VehicleCoordinationService stores its IAirConditionerManager$Stub in mAirConditionerManager / mBinder
        String[] names = new String[]{"mAirConditionerManager", "mBinder", "mAirConditionerBinder", "mAirBinder"};
        for (String n : names) {
            try {
                Object o = XposedHelpers.getObjectField(svc, n);
                if (o != null && hasMethod(o, "sendControlCommand")) return o;
            } catch (Throwable ignored) {}
        }
        // Fallback: scan declared fields of VehicleCoordinationService
        try {
            java.lang.reflect.Field[] fields = svc.getClass().getDeclaredFields();
            for (java.lang.reflect.Field f : fields) {
                f.setAccessible(true);
                Object o = f.get(svc);
                if (o != null && hasMethod(o, "sendControlCommand")) return o;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private void broadcastClimateState(Context ctx, Object svc, int cmdRes) {
        try {
            Intent out = new Intent(DspContract.ACTION_CLIMATE_STATE);
            if (cmdRes != Integer.MIN_VALUE) {
                out.putExtra(DspContract.EXTRA_CMD_RESULT, cmdRes);
            }
            Object raw = XposedHelpers.getObjectField(svc, "mVehicleCoordinationCanRawData");
            if (raw != null) {
                out.putExtra(DspContract.EXTRA_CLIM_CONN, getIntField(raw, "mStatusAcState", 0) == 0);
                out.putExtra(DspContract.EXTRA_CLIM_ACTIVE, getIntField(raw, "mAcStateActiveAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_AC_ON, getIntField(raw, "mAcStateFracAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_FULL_AUTO, getIntField(raw, "mAcStateFrFullAutoAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_FAN_AUTO, getIntField(raw, "mAcStateFrFanAutoAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_FAN, getIntField(raw, "mAcStateFrFanAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_DR_MODE, getIntField(raw, "mAcStateDrModeAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_AS_MODE, getIntField(raw, "mAcStateAsModeAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_DR_TEMP, getIntField(raw, "mAcStateDrTempAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_AS_TEMP, getIntField(raw, "mAcStateAsTempAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_DR_MAX_COOL, getIntField(raw, "mAcStateDrMaxCoolAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_DR_MAX_HOT, getIntField(raw, "mAcStateDrMaxHotAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_AS_MAX_COOL, getIntField(raw, "mAcStateAsMaxCoolAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_AS_MAX_HOT, getIntField(raw, "mAcStateAsMaxHotAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_FR_DEF, getIntField(raw, "mAcStateFrDefAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_RR_DEF, getIntField(raw, "mAcStateRrDefAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_RECFRE, getIntField(raw, "mAcStateRecfreAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_SYNC, getIntField(raw, "mAcStateSyncAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_STEP05, getIntField(raw, "mAcState05TempStepAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_VARIATION, getIntField(raw, "mAcStateAcVariation", 0));
                out.putExtra(DspContract.EXTRA_CLIM_NO_RESP_VOICE, getIntField(raw, "mAcStateNoResponseVoiceAc", 0));
                out.putExtra(DspContract.EXTRA_CLIM_NO_RESP_PANEL, getIntField(raw, "mAcStateNoResponsePanelAc", 0));
                out.putExtra(DspContract.EXTRA_ENG_COOLANT, getIntField(raw, "mEngEngCoolantTemp", -1));
                out.putExtra(DspContract.EXTRA_ENG_OIL_LAMP, getIntField(raw, "mEngEngOilPuressurLamp", 0));
                out.putExtra(DspContract.EXTRA_TRIP_MPG, getIntField(raw, "mMeterEcoAvgFuelCorrent", -1));
                out.putExtra(DspContract.EXTRA_TRIP_A, getIntField(raw, "mDisplayTripa", -1));
                Log.i(TAG, "Climate state OK: conn=" + out.getBooleanExtra(DspContract.EXTRA_CLIM_CONN, false)
                        + " act=" + out.getIntExtra(DspContract.EXTRA_CLIM_ACTIVE, 0)
                        + " ac=" + out.getIntExtra(DspContract.EXTRA_CLIM_AC_ON, 0)
                        + " fan=" + out.getIntExtra(DspContract.EXTRA_CLIM_FAN, 0)
                        + " drT=" + out.getIntExtra(DspContract.EXTRA_CLIM_DR_TEMP, 0)
                        + " asT=" + out.getIntExtra(DspContract.EXTRA_CLIM_AS_TEMP, 0)
                        + " mode=" + out.getIntExtra(DspContract.EXTRA_CLIM_DR_MODE, 0)
                        + " sync=" + out.getIntExtra(DspContract.EXTRA_CLIM_SYNC, 0)
                        + " coolant=" + out.getIntExtra(DspContract.EXTRA_ENG_COOLANT, -1));
            }
            ctx.sendBroadcast(out);
        } catch (Throwable t) {
            Log.e(TAG, "broadcastClimateState error", t);
        }
    }

    // =========================================================================
    // 5. VEHICLE INFO MANAGER: Dynamic Car Customization + Telemetry + TPMS/Maint
    // =========================================================================
    private void hookVehicleInfoManager(final ClassLoader cl) {
        XposedBridge.log("[AA-Stereo] Hooking " + TARGET_VEH_INFO_PKG);
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.appservice.vehicleinfomanager.VehicleInfoManagerApService",
                    cl,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            final Object svc = param.thisObject;
                            final Context ctx = (Context) svc;
                            if (vehInfoReceivers.containsKey(svc)) return;

                            BroadcastReceiver rx = new BroadcastReceiver() {
                                @Override
                                public void onReceive(Context c, Intent intent) {
                                    handleVehicleInfoIntent(c, svc, cl, intent);
                                }
                            };
                            IntentFilter f = new IntentFilter();
                            f.addAction(DspContract.ACTION_GET_VEHICLE);
                            f.addAction(DspContract.ACTION_GET_CUSTOMIZE_CAT);
                            f.addAction(DspContract.ACTION_SET_CUSTOMIZE);
                            f.addAction(DspContract.ACTION_VEHICLE_ACTION);
                            ctx.registerReceiver(rx, f);
                            vehInfoReceivers.put(svc, rx);
                            Log.i(TAG, "VehicleInfoManager bridge registered");
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private void handleVehicleInfoIntent(final Context ctx, final Object svc, final ClassLoader cl, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String msg = "";
        try {
            Object binder = XposedHelpers.getObjectField(svc, "mBinder");
            String act = intent.getAction();
            if (DspContract.ACTION_GET_VEHICLE.equals(act)) {
                if (binder != null) {
                    try { XposedHelpers.callMethod(binder, "requestCustomizeMode", true); } catch (Throwable ignored) {}
                    try { XposedHelpers.callMethod(binder, "requestCustomizeCategory"); } catch (Throwable ignored) {}
                    try { XposedHelpers.callMethod(binder, "requestIGVoltage"); } catch (Throwable ignored) {}
                }
            } else if (DspContract.ACTION_GET_CUSTOMIZE_CAT.equals(act)) {
                int cat = intent.getIntExtra(DspContract.EXTRA_VEH_CAT, 0);
                if (binder != null && cat > 0) {
                    try { XposedHelpers.callMethod(binder, "requestCustomizeMode", true); } catch (Throwable ignored) {}
                    int res = (Integer) XposedHelpers.callMethod(binder, "requestCustomizeSettingValue", cat);
                    msg = "Queried cat 0x" + Integer.toHexString(cat) + " (res=" + res + ")";
                    // Re-broadcast after ECU responds (~600ms)
                    new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                        @Override public void run() { broadcastVehicleState(ctx, svc, ""); }
                    }, 700);
                }
            } else if (DspContract.ACTION_SET_CUSTOMIZE.equals(act)) {
                int cat = intent.getIntExtra(DspContract.EXTRA_VEH_CAT, 0);
                int id = intent.getIntExtra(DspContract.EXTRA_VEH_ID, 0);
                int val = intent.getIntExtra(DspContract.EXTRA_VEH_VAL, 0);
                if (binder != null && cat > 0 && id > 0) {
                    Class<?> dataCls = XposedHelpers.findClass(
                            "com.mitsubishielectric.ada.appservice.vehicleinfomanager.CustomizeSettingData", cl);
                    Object data = XposedHelpers.newInstance(dataCls);
                    XposedHelpers.setIntField(data, "mCategory", cat);
                    XposedHelpers.setIntField(data, "mId", id);
                    XposedHelpers.setIntField(data, "mValue", val);
                    try { XposedHelpers.callMethod(binder, "requestCustomizeMode", true); } catch (Throwable ignored) {}
                    int res = (Integer) XposedHelpers.callMethod(binder, "requestCustomizeSettingChange", data);
                    msg = String.format("Set [0x%02X:0x%02X]=%d (res=%d)", cat, id, val, res);
                    Log.i(TAG, msg);
                    new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                        @Override public void run() { broadcastVehicleState(ctx, svc, ""); }
                    }, 700);
                }
            } else if (DspContract.ACTION_VEHICLE_ACTION.equals(act)) {
                String va = intent.getStringExtra(DspContract.EXTRA_VEH_ACTION);
                if (binder != null && va != null) {
                    if ("tpms".equals(va)) {
                        int res = (Integer) XposedHelpers.callMethod(binder, "requestTPMSCalibration");
                        msg = "TPMS Calibration requested (res=" + res + ")";
                    } else if ("custom_reset".equals(va)) {
                        int res = (Integer) XposedHelpers.callMethod(binder, "requestCustomizeReset");
                        msg = "Vehicle Customize Reset requested (res=" + res + ")";
                    } else if ("maint_reset".equals(va)) {
                        try { XposedHelpers.callMethod(binder, "requestMaintenanceResetMode", true); } catch (Throwable ignored) {}
                        int res = (Integer) XposedHelpers.callMethod(binder, "requestMaintenanceReset", 0, 0);
                        msg = "Maintenance Reset requested (res=" + res + ")";
                    } else if ("ig_volt".equals(va)) {
                        int res = (Integer) XposedHelpers.callMethod(binder, "requestIGVoltage");
                        msg = "IG Voltage requested (res=" + res + ")";
                    }
                    Log.i(TAG, msg);
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "handleVehicleInfoIntent error", t);
            msg = "Error: " + t.getMessage();
        }
        broadcastVehicleState(ctx, svc, msg);
    }

    private void broadcastVehicleState(Context ctx, Object svc, String msg) {
        try {
            Intent out = new Intent(DspContract.ACTION_VEHICLE_STATE);
            out.putExtra(DspContract.EXTRA_VEH_BRIDGE_OK, true);
            if (msg != null && msg.length() > 0) {
                out.putExtra(DspContract.EXTRA_VEH_MSG, msg);
            }
            Object binder = XposedHelpers.getObjectField(svc, "mBinder");
            if (binder != null) {
                // VehicleInfoManagerConst: TYPE_GEAR=9 (1=P,2=R,4=N,8=D), TYPE_SHIFT_POSITION=1 (0=P,1=R,2=N,3=Other),
                // TYPE_PARKING_BRAKE=6 (0=OFF,1=ON), getTransmissionInformation() (0=MT..3=CVT..7=7AT)
                try { out.putExtra(DspContract.EXTRA_VEH_GEAR, (Integer) XposedHelpers.callMethod(binder, "getVehicleInformation", 9)); } catch (Throwable ignored) {}
                try { out.putExtra(DspContract.EXTRA_VEH_SHIFT, (Integer) XposedHelpers.callMethod(binder, "getVehicleInformation", 1)); } catch (Throwable ignored) {}
                try { out.putExtra(DspContract.EXTRA_VEH_PARK_BRAKE, (Integer) XposedHelpers.callMethod(binder, "getVehicleInformation", 6)); } catch (Throwable ignored) {}
                out.putExtra(DspContract.EXTRA_VEH_TRANS, callInt(binder, "getTransmissionInformation", -1));
                out.putExtra(DspContract.EXTRA_VEH_BRAKE, callInt(binder, "getFootBrakeStatus", -1));
                try {
                    int drv = (Integer) XposedHelpers.callMethod(binder, "getDrivingOperationStatus", 0);
                    out.putExtra(DspContract.EXTRA_VEH_DRIVING, drv);
                } catch (Throwable ignored) {}
                try {
                    int[] turns = (int[]) XposedHelpers.callMethod(binder, "getTurnSignalStatus");
                    if (turns != null && turns.length >= 2) {
                        out.putExtra(DspContract.EXTRA_VEH_TURN_L, turns[0]);
                        out.putExtra(DspContract.EXTRA_VEH_TURN_R, turns[1]);
                    }
                } catch (Throwable ignored) {}
            }

            // Read live voltage field (VehicleInfoManagerApService.mVoltage)
            int igVolt = -1;
            for (String f : new String[]{"mVoltage", "mIGVoltage", "mIgVoltage", "mBatteryVoltage"}) {
                int v = getIntField(svc, f, -1);
                if (v > 0) { igVolt = v; break; }
            }
            out.putExtra(DspContract.EXTRA_VEH_IG_VOLT, igVolt);

            // Serialize live CustomizeSettingData items from mCustomizeSettingControl
            ArrayList<String> items = new ArrayList<String>();
            Object ctrl = XposedHelpers.getObjectField(svc, "mCustomizeSettingControl");
            if (ctrl != null) {
                collectCustomizeSet(ctrl, "mCustomizeSettingDataListDirect", 1, items);
                collectCustomizeSet(ctrl, "mCustomizeSettingDataListIndirect", 1, items);
                // Also inspect mVehicleCustomControlTable for all items with mFunctionFlg == true
                try {
                    Object tblObj = XposedHelpers.getObjectField(ctrl, "mVehicleCustomControlTable");
                    if (tblObj instanceof List) {
                        List<?> tbl = (List<?>) tblObj;
                        Set<String> seen = new java.util.HashSet<String>();
                        for (String s : items) {
                            String[] p = s.split("\\|");
                            if (p.length >= 2) seen.add(p[0] + ":" + p[1]);
                        }
                        for (Object row : tbl) {
                            if (row == null) continue;
                            boolean func = false;
                            try { func = XposedHelpers.getBooleanField(row, "mFunctionFlg"); } catch (Throwable ignored) {}
                            int cat = getIntField(row, "mCategory", getIntField(row, "mCategoryId", -1));
                            int id = getIntField(row, "mId", getIntField(row, "mItemId", -1));
                            if (cat < 0 || id < 0) continue;
                            String k = cat + ":" + id;
                            if (seen.contains(k)) continue;
                            if (!func) continue;
                            seen.add(k);
                            int val = getIntField(row, "mDataValue", 0);
                            items.add(cat + "|" + id + "|" + val + "|1|");
                        }
                    }
                } catch (Throwable ignored) {}
            }
            out.putStringArrayListExtra(DspContract.EXTRA_VEH_ITEMS, items);
            Log.i(TAG, "VehicleInfo state OK: gear=" + out.getIntExtra(DspContract.EXTRA_VEH_GEAR, -1)
                    + " shift=" + out.getIntExtra(DspContract.EXTRA_VEH_SHIFT, -1)
                    + " trans=" + out.getIntExtra(DspContract.EXTRA_VEH_TRANS, -1)
                    + " pbrk=" + out.getIntExtra(DspContract.EXTRA_VEH_PARK_BRAKE, -1)
                    + " brake=" + out.getIntExtra(DspContract.EXTRA_VEH_BRAKE, -1)
                    + " igV=" + igVolt + " items=" + items.size()
                    + (items.size() > 0 ? (" sample=" + items.subList(0, Math.min(8, items.size()))) : ""));
            ctx.sendBroadcast(out);
        } catch (Throwable t) {
            Log.e(TAG, "broadcastVehicleState error", t);
        }
    }

    private void collectCustomizeSet(Object ctrl, String fieldName, int funcFlag, ArrayList<String> out) {
        try {
            Object obj = XposedHelpers.getObjectField(ctrl, fieldName);
            if (!(obj instanceof Collection)) return;
            for (Object item : (Collection<?>) obj) {
                if (item == null) continue;
                int cat = getIntField(item, "mCategory", -1);
                int id = getIntField(item, "mId", -1);
                int val = getIntField(item, "mValue", 0);
                if (cat < 0 || id < 0) continue;
                StringBuilder range = new StringBuilder();
                try {
                    int[] r = (int[]) XposedHelpers.getObjectField(item, "mDataRange");
                    if (r != null) {
                        for (int i = 0; i < r.length; i++) {
                            if (i > 0) range.append(",");
                            range.append(r[i]);
                        }
                    }
                } catch (Throwable ignored) {}
                out.add(cat + "|" + id + "|" + val + "|" + funcFlag + "|" + range.toString());
            }
        } catch (Throwable ignored) {}
    }

    // =========================================================================
    // 6. CAMERA AP SERVICE: Display Brightness/Mode + Touring LaneWatch & RWC
    // =========================================================================
    private void hookCameraApService(final ClassLoader cl) {
        XposedBridge.log("[AA-Stereo] Hooking " + TARGET_CAMERA_PKG);
        try {
            XposedHelpers.findAndHookMethod(
                    "com.mitsubishielectric.ada.appservice.camera.CameraAPService",
                    cl,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            final Object svc = param.thisObject;
                            final Context ctx = (Context) svc;
                            if (camReceivers.containsKey(svc)) return;

                            BroadcastReceiver rx = new BroadcastReceiver() {
                                @Override
                                public void onReceive(Context c, Intent intent) {
                                    handleCameraIntent(c, svc, cl, intent);
                                }
                            };
                            IntentFilter f = new IntentFilter();
                            f.addAction(DspContract.ACTION_GET_CAMERA);
                            f.addAction(DspContract.ACTION_SET_CAMERA);
                            ctx.registerReceiver(rx, f);
                            camReceivers.put(svc, rx);
                            Log.i(TAG, "CameraAPService Display & LaneWatch bridge registered");
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private Object findCameraBinder(Object svc) {
        for (String n : new String[]{"mBinder", "mCameraAPServiceBinder", "mServiceBinder"}) {
            try {
                Object o = XposedHelpers.getObjectField(svc, n);
                if (o != null && hasMethod(o, "getDisplayMode")) return o;
            } catch (Throwable ignored) {}
        }
        try {
            for (java.lang.reflect.Field f : svc.getClass().getDeclaredFields()) {
                f.setAccessible(true);
                Object o = f.get(svc);
                if (o != null && hasMethod(o, "getDisplayMode")) return o;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private void handleCameraIntent(Context ctx, Object svc, ClassLoader cl, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        try {
            Object binder = findCameraBinder(svc);
            if (binder == null) return;

            Class<?> camIdCls = XposedHelpers.findClass("com.mitsubishielectric.ada.appservice.camera.CameraId", cl);
            Class<?> dispIdCls = XposedHelpers.findClass("com.mitsubishielectric.ada.appservice.camera.CameraDisplayId", cl);
            Class<?> guideCls = XposedHelpers.findClass("com.mitsubishielectric.ada.appservice.camera.GuidelineMode", cl);
            Class<?> viewCls = XposedHelpers.findClass("com.mitsubishielectric.ada.appservice.camera.ViewMode", cl);
            Class<?> brightCls = XposedHelpers.findClass("com.mitsubishielectric.ada.appservice.camera.CameraBrightnessParameter", cl);

            if (DspContract.ACTION_SET_CAMERA.equals(intent.getAction())) {
                if (intent.hasExtra(DspContract.EXTRA_DISP_MODE)) {
                    int dm = intent.getIntExtra(DspContract.EXTRA_DISP_MODE, 1);
                    XposedHelpers.callMethod(binder, "setDisplayMode", dm);
                    Log.i(TAG, "setDisplayMode(" + dm + ")");
                }
                if (intent.hasExtra(DspContract.EXTRA_BACKLIGHT)) {
                    int b = intent.getIntExtra(DspContract.EXTRA_BACKLIGHT, 5);
                    Object cur = null;
                    try { cur = XposedHelpers.callMethod(binder, "getBacklightBrightness"); } catch (Throwable ignored) {}
                    if (cur == null) cur = XposedHelpers.newInstance(brightCls);
                    XposedHelpers.setIntField(cur, "mBrightness", b);
                    if (intent.hasExtra(DspContract.EXTRA_BACKLIGHT_MODE)) {
                        XposedHelpers.setIntField(cur, "mMode", intent.getIntExtra(DspContract.EXTRA_BACKLIGHT_MODE, 0));
                    }
                    XposedHelpers.callMethod(binder, "setBacklightBrightness", cur);
                    Log.i(TAG, "setBacklightBrightness(" + b + ")");
                }
                if (intent.hasExtra(DspContract.EXTRA_LWC_TURN)
                        || intent.hasExtra(DspContract.EXTRA_LWC_GUIDE)
                        || intent.hasExtra(DspContract.EXTRA_LWC_OFF_WAIT)) {
                    Object lwcId = XposedHelpers.newInstance(camIdCls, 4); // CAMERA_ID_LANEWATCH
                    Bundle b = new Bundle();
                    try { XposedHelpers.callMethod(binder, "getCameraSettings", lwcId, b); } catch (Throwable ignored) {}
                    if (intent.hasExtra(DspContract.EXTRA_LWC_TURN)) {
                        b.putInt("LANEWATCH_TURN_SW", intent.getIntExtra(DspContract.EXTRA_LWC_TURN, 1));
                    }
                    if (intent.hasExtra(DspContract.EXTRA_LWC_GUIDE)) {
                        b.putInt("LANEWATCH_GUIDE_LINE", intent.getIntExtra(DspContract.EXTRA_LWC_GUIDE, 1));
                    }
                    if (intent.hasExtra(DspContract.EXTRA_LWC_OFF_WAIT)) {
                        b.putInt("LANEWATCH_DISPLAY_TIME", intent.getIntExtra(DspContract.EXTRA_LWC_OFF_WAIT, 0));
                    }
                    XposedHelpers.callMethod(binder, "setCameraSettings", lwcId, b);
                    Log.i(TAG, "setCameraSettings(LWC) updated: turn=" + b.getInt("LANEWATCH_TURN_SW", -1)
                            + " guide=" + b.getInt("LANEWATCH_GUIDE_LINE", -1)
                            + " time=" + b.getInt("LANEWATCH_DISPLAY_TIME", -1));
                }
                if (intent.hasExtra(DspContract.EXTRA_RWC_GUIDE)) {
                    int g = intent.getIntExtra(DspContract.EXTRA_RWC_GUIDE, 1);
                    Object dispId = XposedHelpers.newInstance(dispIdCls, 0); // CAMAPSV_DISP_REWD
                    Object gm = XposedHelpers.newInstance(guideCls, g);
                    XposedHelpers.callMethod(binder, "setGuidelineMode", dispId, gm);
                    Log.i(TAG, "setGuidelineMode(" + g + ")");
                }
                if (intent.hasExtra(DspContract.EXTRA_RWC_VIEW)) {
                    int vm = intent.getIntExtra(DspContract.EXTRA_RWC_VIEW, 1);
                    Object rwcId = XposedHelpers.newInstance(camIdCls, 0); // CAMAPSV_ID_REWD
                    Object viewObj = XposedHelpers.newInstance(viewCls, vm);
                    XposedHelpers.callMethod(binder, "setViewMode", rwcId, viewObj);
                    Log.i(TAG, "setViewMode(" + vm + ")");
                }
            }

            // Read & broadcast live Camera/Display state
            Intent out = new Intent(DspContract.ACTION_CAMERA_STATE);
            out.putExtra(DspContract.EXTRA_CAM_BRIDGE_OK, true);
            out.putExtra(DspContract.EXTRA_DISP_MODE, callInt(binder, "getDisplayMode", 1));
            try {
                Object bp = XposedHelpers.callMethod(binder, "getBacklightBrightness");
                if (bp != null) {
                    out.putExtra(DspContract.EXTRA_BACKLIGHT, getIntField(bp, "mBrightness", 5));
                    out.putExtra(DspContract.EXTRA_BACKLIGHT_MODE, getIntField(bp, "mMode", 0));
                    out.putExtra(DspContract.EXTRA_BACKLIGHT_TYPE, getIntField(bp, "mType", 0));
                }
            } catch (Throwable ignored) {}
            try {
                Object lwcId = XposedHelpers.newInstance(camIdCls, 4);
                Bundle b = new Bundle();
                XposedHelpers.callMethod(binder, "getCameraSettings", lwcId, b);
                if (b.containsKey("LANEWATCH_TURN_SW")) out.putExtra(DspContract.EXTRA_LWC_TURN, b.getInt("LANEWATCH_TURN_SW", 1));
                if (b.containsKey("LANEWATCH_GUIDE_LINE")) out.putExtra(DspContract.EXTRA_LWC_GUIDE, b.getInt("LANEWATCH_GUIDE_LINE", 1));
                if (b.containsKey("LANEWATCH_DISPLAY_TIME")) out.putExtra(DspContract.EXTRA_LWC_OFF_WAIT, b.getInt("LANEWATCH_DISPLAY_TIME", 0));
            } catch (Throwable ignored) {}
            try {
                Object dispId = XposedHelpers.newInstance(dispIdCls, 0);
                Object gm = XposedHelpers.newInstance(guideCls);
                XposedHelpers.callMethod(binder, "getGuidelineMode", dispId, gm);
                out.putExtra(DspContract.EXTRA_RWC_GUIDE, getIntField(gm, "mGuidelineMode", 1));
            } catch (Throwable ignored) {}
            try {
                Object rwcId = XposedHelpers.newInstance(camIdCls, 0);
                Object vm = XposedHelpers.newInstance(viewCls);
                XposedHelpers.callMethod(binder, "getViewMode", rwcId, vm);
                out.putExtra(DspContract.EXTRA_RWC_VIEW, getIntField(vm, "mViewMode", 1));
            } catch (Throwable ignored) {}
            ctx.sendBroadcast(out);
            Log.i(TAG, "Camera state OK: disp=" + out.getIntExtra(DspContract.EXTRA_DISP_MODE, -1)
                    + " bright=" + out.getIntExtra(DspContract.EXTRA_BACKLIGHT, -1)
                    + " lwcTurn=" + out.getIntExtra(DspContract.EXTRA_LWC_TURN, -1)
                    + " lwcGuide=" + out.getIntExtra(DspContract.EXTRA_LWC_GUIDE, -1)
                    + " rwcGuide=" + out.getIntExtra(DspContract.EXTRA_RWC_GUIDE, -1)
                    + " rwcView=" + out.getIntExtra(DspContract.EXTRA_RWC_VIEW, -1));
        } catch (Throwable t) {
            Log.e(TAG, "handleCameraIntent error", t);
        }
    }

    // =========================================================================
    // 7. PHONE COORDINATION AP SERVICE: Native Home Tile & Audio Source Re-Entry
    // =========================================================================
    private void hookPhoneCoordination(final ClassLoader cl) {
        XposedBridge.log("[AA-Stereo] Hooking " + TARGET_PHONE_COORD_PKG);
        Log.i(TAG, "Hooking " + TARGET_PHONE_COORD_PKG);
        try {
            final Class<?> svcCls = XposedHelpers.findClass(
                    "com.mitsubishielectric.ada.appservice.phonecoordination.PhoneCoordinationApService", cl);

            java.lang.reflect.Method mCreate = svcCls.getMethod("onCreate");
            if (mCreate.getDeclaringClass() != android.app.Service.class) {
                XposedHelpers.findAndHookMethod(
                        mCreate.getDeclaringClass().getName(),
                        cl,
                        "onCreate",
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (param.thisObject instanceof Context) {
                                    ensurePhoneCoordInitialized((Context) param.thisObject, param.thisObject, cl);
                                }
                            }
                        }
                );
            }

            java.lang.reflect.Method mBind = svcCls.getMethod("onBind", Intent.class);
            XposedHelpers.findAndHookMethod(
                    mBind.getDeclaringClass().getName(),
                    cl,
                    "onBind",
                    Intent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.thisObject instanceof Context) {
                                ensurePhoneCoordInitialized((Context) param.thisObject, param.thisObject, cl);
                            }
                            Object binder = param.getResult();
                            if (binder != null) {
                                hookPhoneCoordBinderClass(binder.getClass(), cl);
                            }
                        }
                    }
            );

            java.lang.reflect.Method mDestroy = svcCls.getMethod("onDestroy");
            if (mDestroy.getDeclaringClass() != android.app.Service.class) {
                XposedHelpers.findAndHookMethod(
                        mDestroy.getDeclaringClass().getName(),
                        cl,
                        "onDestroy",
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                phoneCoordWirelessAaActive = false;
                                if (phoneCoordContext == param.thisObject) {
                                    phoneCoordContext = null;
                                }
                                BroadcastReceiver rx = phoneCoordReceivers.remove(param.thisObject);
                                if (rx != null && param.thisObject instanceof Context) {
                                    try { ((Context) param.thisObject).unregisterReceiver(rx); } catch (Throwable ignored) {}
                                }
                            }
                        }
                );
            }

            // Finding #1: PhoneCoordinationApService$2.onSteeringSwitchEvent reads
            // CommonAuthentication.getmSmartPhoneInfo() directly rather than getSmartPhoneState().
            try {
                XposedHelpers.findAndHookMethod(
                        "com.mitsubishielectric.ada.appservice.phonecoordination.CommonAuthentication",
                        cl,
                        "getmSmartPhoneInfo",
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (!phoneCoordWirelessAaActive || !isEnabled()) return;
                                try {
                                    Object orig = param.getResult();
                                    if (orig != null) {
                                        int origType = callInt(orig, "getType", 0);
                                        int origState = callInt(orig, "getState", 0);
                                        if (origType == OEM_PHONE_TYPE_ANDROID_AUTO && origState == OEM_AA_STATE_AUTHENTICATED) {
                                            return;
                                        }
                                        if (origState != OEM_AA_STATE_DISCONNECTED && origType != OEM_PHONE_TYPE_ANDROID_AUTO) {
                                            // Preserve active non-AA wired session (CarPlay / MirrorLink)
                                            return;
                                        }
                                    }
                                    Object wirelessInfo = createWirelessAaSmartPhoneInfo(cl, orig);
                                    if (wirelessInfo != null) {
                                        param.setResult(wirelessInfo);
                                    }
                                } catch (Throwable t) {
                                    Log.w(TAG, "[PhoneCoord] getmSmartPhoneInfo hook error", t);
                                }
                            }
                        }
                );
            } catch (Throwable t) {
                Log.w(TAG, "[PhoneCoord] CommonAuthentication.getmSmartPhoneInfo hook warning", t);
            }

            // Forward steering-wheel Next(0)/Prev(1) when AndroidAutoManager.mIAndroidAutoControl is unbound (no USB)
            try {
                XposedHelpers.findAndHookMethod(
                        "com.mitsubishielectric.ada.appservice.phonecoordination.androidauto.AndroidAutoManager",
                        cl,
                        "onSteeringSwitchEvent",
                        int.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (!phoneCoordWirelessAaActive || !isEnabled()) return;
                                try {
                                    Object usbCtrl = XposedHelpers.getObjectField(param.thisObject, "mIAndroidAutoControl");
                                    if (usbCtrl != null) {
                                        // Real USB-bound Android Auto session owns IAndroidAutoControl
                                        return;
                                    }
                                    int swType = (Integer) param.args[0];
                                    if (sendWirelessSteeringBroadcastFromPhoneCoord(swType, "AndroidAutoManager")) {
                                        param.setResult(null);
                                    }
                                } catch (Throwable t) {
                                    Log.w(TAG, "[PhoneCoord] AndroidAutoManager.onSteeringSwitchEvent hook error", t);
                                }
                            }
                        }
                );
            } catch (Throwable t) {
                Log.w(TAG, "[PhoneCoord] AndroidAutoManager.onSteeringSwitchEvent hook warning", t);
            }
        } catch (Throwable t) {
            Log.e(TAG, "[PhoneCoord] hookPhoneCoordination error", t);
            XposedBridge.log(t);
        }
    }

    private void ensurePhoneCoordInitialized(final Context ctx, final Object svc, final ClassLoader cl) {
        phoneCoordContext = ctx;
        scanAndHookPhoneCoordBinders(svc, cl);
        if (phoneCoordReceivers.containsKey(svc)) return;
        BroadcastReceiver rx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                if (intent == null || !DspContract.ACTION_WAA_HOOK_STATE.equals(intent.getAction())) {
                    return;
                }
                boolean alive = intent.getBooleanExtra(DspContract.EXTRA_WAA_HOOK_ALIVE, false);
                boolean wActive = intent.getBooleanExtra(DspContract.EXTRA_WAA_WIRELESS_ACTIVE, false);
                String aaState = intent.getStringExtra(DspContract.EXTRA_WAA_AA_STATE);
                boolean nowActive = alive && wActive && "AUTHENTICATED".equals(aaState);
                boolean prevActive = phoneCoordWirelessAaActive;
                phoneCoordWirelessAaActive = nowActive;
                if (nowActive != prevActive) {
                    Log.i(TAG, "[PhoneCoord] Wireless AA SmartPhoneState -> "
                            + (nowActive ? "AUTHENTICATED (type=2, state=7)" : "DISCONNECTED"));
                    notifyWirelessAaPhoneState(ctx,
                            nowActive ? OEM_AA_STATE_AUTHENTICATED : OEM_AA_STATE_DISCONNECTED);
                }
            }
        };
        ctx.registerReceiver(rx, new IntentFilter(DspContract.ACTION_WAA_HOOK_STATE));
        phoneCoordReceivers.put(svc, rx);
        try {
            Intent qh = new Intent(DspContract.ACTION_WAA_QUERY_HOOK);
            qh.setPackage(DspContract.TARGET_AA_PACKAGE);
            ctx.sendBroadcast(qh);
        } catch (Throwable ignored) {}
        Log.i(TAG, "[PhoneCoord] PhoneCoordinationApService Wireless AA state bridge ready");
    }

    private void scanAndHookPhoneCoordBinders(Object svc, ClassLoader cl) {
        if (svc == null) return;
        for (Class<?> cur = svc.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                for (java.lang.reflect.Field f : cur.getDeclaredFields()) {
                    f.setAccessible(true);
                    Object val = f.get(svc);
                    if (val != null && hasMethod(val, "getSmartPhoneState")) {
                        hookPhoneCoordBinderClass(val.getClass(), cl);
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    private void hookPhoneCoordBinderClass(final Class<?> binderCls, final ClassLoader cl) {
        if (binderCls == null) return;
        try {
            java.lang.reflect.Method m = binderCls.getMethod("getSmartPhoneState");
            Class<?> declCls = m.getDeclaringClass();
            if (!hookedPhoneCoordBinderClasses.add(declCls)) return;
            ClassLoader targetCl = declCls.getClassLoader() != null ? declCls.getClassLoader() : cl;
            XposedHelpers.findAndHookMethod(
                    declCls.getName(),
                    targetCl,
                    "getSmartPhoneState",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!phoneCoordWirelessAaActive) return;
                            try {
                                Object orig = param.getResult();
                                if (orig != null) {
                                    int origType = callInt(orig, "getType", 0);
                                    int origState = callInt(orig, "getState", 0);
                                    if (origType == OEM_PHONE_TYPE_ANDROID_AUTO && origState == OEM_AA_STATE_AUTHENTICATED) {
                                        return;
                                    }
                                    if (origState != OEM_AA_STATE_DISCONNECTED && origType != OEM_PHONE_TYPE_ANDROID_AUTO) {
                                        // Preserve active non-AA OEM wired session (e.g., CarPlay / MirrorLink)
                                        return;
                                    }
                                }
                                Object wirelessInfo = createWirelessAaSmartPhoneInfo(cl, orig);
                                if (wirelessInfo != null) {
                                    param.setResult(wirelessInfo);
                                }
                            } catch (Throwable t) {
                                Log.w(TAG, "[PhoneCoord] getSmartPhoneState hook error", t);
                            }
                        }
                    }
            );
            Log.i(TAG, "[PhoneCoord] Hooked getSmartPhoneState() on " + declCls.getName());
            try {
                XposedHelpers.findAndHookMethod(
                        declCls.getName(),
                        targetCl,
                        "onSteeringSwitchEvent",
                        int.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (!phoneCoordWirelessAaActive || !isEnabled()) return;
                                if (!Boolean.FALSE.equals(param.getResult())) return;
                                int swType = (Integer) param.args[0];
                                if ((swType == 0 || swType == 1)
                                        && sendWirelessSteeringBroadcastFromPhoneCoord(swType, "BinderFallback")) {
                                    param.setResult(Boolean.TRUE);
                                }
                            }
                        }
                );
                Log.i(TAG, "[PhoneCoord] Hooked onSteeringSwitchEvent(int) on " + declCls.getName());
            } catch (Throwable swErr) {
                Log.w(TAG, "[PhoneCoord] Could not hook onSteeringSwitchEvent on " + declCls.getName(), swErr);
            }
        } catch (Throwable t) {
            Log.w(TAG, "[PhoneCoord] Could not hook getSmartPhoneState on " + binderCls.getName(), t);
        }
    }

    private Object createWirelessAaSmartPhoneInfo(ClassLoader cl, Object templateInfo) {
        try {
            Class<?> infoCls = (templateInfo != null)
                    ? templateInfo.getClass()
                    : XposedHelpers.findClass(
                            "com.mitsubishielectric.ada.appservice.phonecoordination.SmartPhoneInfo", cl);

            // 1. Try 2-int constructors: (type, state) or (state, type)
            try {
                java.lang.reflect.Constructor<?> ctor2 = infoCls.getDeclaredConstructor(int.class, int.class);
                ctor2.setAccessible(true);
                Object candA = ctor2.newInstance(OEM_PHONE_TYPE_ANDROID_AUTO, OEM_AA_STATE_AUTHENTICATED);
                if (isSmartPhoneInfoAaAuth(candA)) return candA;
                Object candB = ctor2.newInstance(OEM_AA_STATE_AUTHENTICATED, OEM_PHONE_TYPE_ANDROID_AUTO);
                if (isSmartPhoneInfoAaAuth(candB)) return candB;
            } catch (Throwable ignored) {}

            // 2. Construct fresh blank/cloned instance via no-arg constructor or Parcelable CREATOR
            Object cand = null;
            try {
                java.lang.reflect.Constructor<?> ctor0 = infoCls.getDeclaredConstructor();
                ctor0.setAccessible(true);
                cand = ctor0.newInstance();
            } catch (Throwable ignored) {}

            if (cand == null && templateInfo instanceof android.os.Parcelable) {
                android.os.Parcel parcel = android.os.Parcel.obtain();
                try {
                    ((android.os.Parcelable) templateInfo).writeToParcel(parcel, 0);
                    parcel.setDataPosition(0);
                    Object creator = XposedHelpers.getStaticObjectField(infoCls, "CREATOR");
                    if (creator != null) {
                        cand = XposedHelpers.callMethod(creator, "createFromParcel", parcel);
                    }
                } catch (Throwable ignored) {
                } finally {
                    parcel.recycle();
                }
            }
            if (cand == null) return null;

            // 3. Try setter methods first
            try { XposedHelpers.callMethod(cand, "setType", OEM_PHONE_TYPE_ANDROID_AUTO); } catch (Throwable ignored) {}
            try { XposedHelpers.callMethod(cand, "setState", OEM_AA_STATE_AUTHENTICATED); } catch (Throwable ignored) {}
            if (isSmartPhoneInfoAaAuth(cand)) return cand;

            // 4. Probe non-static int fields directly and verify via getType()/getState()
            List<java.lang.reflect.Field> intFields = new ArrayList<java.lang.reflect.Field>();
            for (Class<?> cur = infoCls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                for (java.lang.reflect.Field f : cur.getDeclaredFields()) {
                    int mod = f.getModifiers();
                    if (!java.lang.reflect.Modifier.isStatic(mod) && f.getType() == int.class) {
                        f.setAccessible(true);
                        intFields.add(f);
                    }
                }
            }
            java.lang.reflect.Field typeField = null;
            java.lang.reflect.Field stateField = null;
            for (java.lang.reflect.Field f : intFields) {
                int origVal = f.getInt(cand);
                f.setInt(cand, 91);
                if (callInt(cand, "getType", -1) == 91) {
                    typeField = f;
                }
                if (callInt(cand, "getState", -1) == 91) {
                    stateField = f;
                }
                f.setInt(cand, origVal);
            }
            if (typeField != null && stateField != null) {
                typeField.setInt(cand, OEM_PHONE_TYPE_ANDROID_AUTO);
                stateField.setInt(cand, OEM_AA_STATE_AUTHENTICATED);
                if (isSmartPhoneInfoAaAuth(cand)) return cand;
            }
        } catch (Throwable t) {
            Log.w(TAG, "[PhoneCoord] createWirelessAaSmartPhoneInfo failed", t);
        }
        return null;
    }

    private boolean isSmartPhoneInfoAaAuth(Object info) {
        return info != null
                && callInt(info, "getType", -1) == OEM_PHONE_TYPE_ANDROID_AUTO
                && callInt(info, "getState", -1) == OEM_AA_STATE_AUTHENTICATED;
    }

    private boolean sendWirelessSteeringBroadcastFromPhoneCoord(int swType, String origin) {
        Context ctx = phoneCoordContext;
        if (ctx == null || (swType != 0 && swType != 1)) return false;
        try {
            Intent swIntent = new Intent(DspContract.ACTION_WAA_STEERING_SW);
            swIntent.setPackage(DspContract.TARGET_AA_PACKAGE);
            swIntent.putExtra(DspContract.EXTRA_WAA_SW_TYPE, swType);
            ctx.sendBroadcast(swIntent);
            Log.i(TAG, "[PhoneCoord] Forwarded steering switch (" + origin + ", swType=" + swType + ") -> ACTION_WAA_STEERING_SW");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "[PhoneCoord] Failed to send ACTION_WAA_STEERING_SW", t);
            return false;
        }
    }

    // =========================================================================
    // 8. HONDA HACK: Respect Custom Steering-Wheel Media Remappings on Source 45
    // =========================================================================
    private void hookHondaHack(final ClassLoader cl) {
        XposedBridge.log("[AA-Stereo] Hooking " + TARGET_HONDAHACK_PKG);
        Log.i(TAG, "Hooking " + TARGET_HONDAHACK_PKG);
        try {
            final Class<?> myAppCls = XposedHelpers.findClass("cn.autohack.hondahack.MyApplication", cl);
            final Class<?> mySvcCls = XposedHelpers.findClass("cn.autohack.hondahack.MyService", cl);

            java.lang.reflect.Method mCreate = mySvcCls.getMethod("onCreate");
            XposedHelpers.findAndHookMethod(
                    mCreate.getDeclaringClass().getName(),
                    cl,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!(param.thisObject instanceof Context)) return;
                            final Context ctx = (Context) param.thisObject;
                            ensureHondaHackReceiver(ctx, param.thisObject, myAppCls);
                            syncHondaHackShortOverrides(ctx, myAppCls, true);
                        }
                    }
            );

            java.lang.reflect.Method mDestroy = mySvcCls.getMethod("onDestroy");
            if (mDestroy.getDeclaringClass() != android.app.Service.class) {
                XposedHelpers.findAndHookMethod(
                        mDestroy.getDeclaringClass().getName(),
                        cl,
                        "onDestroy",
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                hhWirelessAaActive = false;
                                BroadcastReceiver rx = hhReceivers.remove(param.thisObject);
                                if (rx != null && param.thisObject instanceof Context) {
                                    try { ((Context) param.thisObject).unregisterReceiver(rx); } catch (Throwable ignored) {}
                                }
                            }
                        }
                );
            }

            // MyService.a(int keyCode, int pressType) runs for every remapped button press;
            // on Mitsubishi MY16ADA, MyApplication.d() returns false when MyApplication.e == 45 (SOURCE_AA_MUSIC),
            // so custom special:media_* mappings are otherwise dropped silently.
            XposedHelpers.findAndHookMethod(
                    "cn.autohack.hondahack.MyService",
                    cl,
                    "a",
                    int.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!isEnabled() || !(param.thisObject instanceof Context)) return;
                            try {
                                Context ctx = (Context) param.thisObject;
                                syncHondaHackShortOverrides(ctx, myAppCls, false);
                                Object srcObj = XposedHelpers.getStaticObjectField(myAppCls, "e");
                                int curSource = (srcObj instanceof Integer) ? ((Integer) srcObj).intValue() : -1;
                                if (curSource != SOURCE_AA_MUSIC) return;
                                int hhKey = (Integer) param.args[0];
                                int pressType = (Integer) param.args[1];
                                boolean isLongPress = (pressType == 1);
                                int mediaKc = resolveHondaHackMediaKey(myAppCls, hhKey, isLongPress);
                                if (mediaKc <= 0) return;

                                // Anti-double-skip guard: short-press 5/6 already traverse OEM StrgSw ->
                                // PhoneCoordination -> InputStrgSw (which honors hhShortKey5Override/6Override
                                // and keeps the gauge-cluster skip popup alive).
                                if (!isLongPress && (hhKey == 5 || hhKey == 6) && hhWirelessAaActive) {
                                    return;
                                }

                                Intent mk = new Intent(DspContract.ACTION_WAA_MEDIA_KEY);
                                mk.setPackage(DspContract.TARGET_AA_PACKAGE);
                                mk.putExtra(DspContract.EXTRA_WAA_KEYCODE, mediaKc);
                                ctx.sendBroadcast(mk);
                                Log.i(TAG, "[HondaHack] Forwarded custom media mapping (hhKey=" + hhKey
                                        + ", long=" + isLongPress + ") -> keyCode=" + mediaKc);
                            } catch (Throwable t) {
                                Log.w(TAG, "[HondaHack] MyService.a media forward error", t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            Log.w(TAG, "[HondaHack] hookHondaHack warning: " + t.getMessage());
        }
    }

    private void ensureHondaHackReceiver(final Context ctx, Object svc, final Class<?> myAppCls) {
        if (hhReceivers.containsKey(svc)) return;
        BroadcastReceiver rx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                if (intent == null || !DspContract.ACTION_WAA_HOOK_STATE.equals(intent.getAction())) return;
                boolean alive = intent.getBooleanExtra(DspContract.EXTRA_WAA_HOOK_ALIVE, false);
                boolean wActive = intent.getBooleanExtra(DspContract.EXTRA_WAA_WIRELESS_ACTIVE, false);
                String aaState = intent.getStringExtra(DspContract.EXTRA_WAA_AA_STATE);
                hhWirelessAaActive = alive && wActive && "AUTHENTICATED".equals(aaState);
                syncHondaHackShortOverrides(ctx, myAppCls, true);
            }
        };
        ctx.registerReceiver(rx, new IntentFilter(DspContract.ACTION_WAA_HOOK_STATE));
        hhReceivers.put(svc, rx);
        try {
            Intent qh = new Intent(DspContract.ACTION_WAA_QUERY_HOOK);
            qh.setPackage(DspContract.TARGET_AA_PACKAGE);
            ctx.sendBroadcast(qh);
        } catch (Throwable ignored) {}
    }

    private void syncHondaHackShortOverrides(Context ctx, Class<?> myAppCls, boolean force) {
        if (ctx == null || myAppCls == null) return;
        int k5 = resolveHondaHackMediaKey(myAppCls, 5, false);
        int k6 = resolveHondaHackMediaKey(myAppCls, 6, false);
        if (!force && k5 == hhLastSyncedKey5 && k6 == hhLastSyncedKey6) return;
        hhLastSyncedKey5 = k5;
        hhLastSyncedKey6 = k6;
        try {
            Intent sync = new Intent(DspContract.ACTION_WAA_HH_MAP_SYNC);
            sync.setPackage(DspContract.TARGET_AA_PACKAGE);
            sync.putExtra(DspContract.EXTRA_WAA_HH_KEY5_SHORT, k5);
            sync.putExtra(DspContract.EXTRA_WAA_HH_KEY6_SHORT, k6);
            ctx.sendBroadcast(sync);
        } catch (Throwable ignored) {}
    }

    private int resolveHondaHackMediaKey(Class<?> myAppCls, int hhKey, boolean isLongPress) {
        try {
            Object isPro = XposedHelpers.getStaticObjectField(myAppCls, "i");
            if (!Boolean.TRUE.equals(isPro)) return -1;
            Object sObj = XposedHelpers.getStaticObjectField(myAppCls, "h");
            if (sObj == null) return -1;
            Object entry = XposedHelpers.callMethod(sObj, "a", hhKey, Boolean.valueOf(isLongPress));
            if (entry == null) return -1;
            String func = (String) XposedHelpers.getObjectField(entry, "b");
            if (func == null || func.length() == 0) return -1;
            Object isMedia = XposedHelpers.callMethod(sObj, "a", func);
            if (!Boolean.TRUE.equals(isMedia)) return -1;
            Object kcObj = XposedHelpers.callMethod(sObj, "c", func);
            return (kcObj instanceof Integer) ? ((Integer) kcObj).intValue() : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private void handleWirelessSteeringSwitchEvent(Object svc, ClassLoader cl, int swType) {
        if (svc == null || (swType != 0 && swType != 1)) return;
        try {
            Object inputStrgSw = XposedHelpers.getObjectField(svc, "mInputStrgSw");
            if (inputStrgSw != null) {
                Object ret = XposedHelpers.callMethod(inputStrgSw, "onSteeringSwitchEvent", swType);
                Log.i(TAG, "[WAA] ACTION_WAA_STEERING_SW(swType=" + swType + ") -> InputStrgSw ret=" + ret);
                if (Boolean.TRUE.equals(ret)) {
                    return;
                }
            }
            int overrideKc = (swType == 0) ? hhShortKey6Override : hhShortKey5Override;
            int kc = (overrideKc > 0)
                    ? overrideKc
                    : ((swType == 0) ? KeyEvent.KEYCODE_MEDIA_NEXT : KeyEvent.KEYCODE_MEDIA_PREVIOUS);
            dispatchWirelessMediaKey(svc, cl, kc, "ACTION_WAA_STEERING_SW:fallback");
        } catch (Throwable t) {
            Log.w(TAG, "[WAA] handleWirelessSteeringSwitchEvent error", t);
        }
    }

    private void dispatchWirelessMediaKey(Object svc, ClassLoader cl, int keyCode, String origin) {
        if (svc == null || !isMediaKeyCode(keyCode)) return;
        try {
            if (!"AUTHENTICATED".equals(getHondaAaStateName(cl))) {
                Log.w(TAG, "[WAA] Ignoring media key " + keyCode + " from " + origin + ": AA not AUTHENTICATED");
                return;
            }
            XposedHelpers.callMethod(svc, "sendKey", keyCode);
            Log.i(TAG, "[WAA] Dispatched media keyCode=" + keyCode + " -> AndroidAutoService.sendKey (" + origin + ")");
        } catch (Throwable t) {
            Log.w(TAG, "[WAA] dispatchWirelessMediaKey(" + keyCode + ") error", t);
        }
    }

    private boolean isInputStrgSwAuthenticated(ClassLoader cl) {
        try {
            Class<?> issCls = XposedHelpers.findClass(
                    "com.mitsubishielectric.ada.app.androidauto.ui.InputStrgSw", cl);
            Object auth = XposedHelpers.callStaticMethod(issCls, "isAuthentication");
            return Boolean.TRUE.equals(auth);
        } catch (Throwable ignored) {
            return wirelessSessionActive && "AUTHENTICATED".equals(getHondaAaStateName(cl));
        }
    }

    private boolean isExternalHardwareSourceOwningAmp(Object svc) {
        if (svc == null) return false;
        try {
            Object avSvc = XposedHelpers.callMethod(svc, "getAvApService");
            if (avSvc == null) return false;
            int curLast = (Integer) XposedHelpers.callMethod(avSvc, "getLastSource");
            return isExternalHardwareSource(curLast);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isMediaKeyCode(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                || keyCode == KeyEvent.KEYCODE_MEDIA_NEXT
                || keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS
                || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY
                || keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE;
    }

    private static int[] ensurePlayPauseKeyRegistered(int[] keys) {
        if (keys == null) return new int[]{KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE};
        for (int k : keys) {
            if (k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                return keys;
            }
        }
        int[] expanded = Arrays.copyOf(keys, keys.length + 1);
        expanded[keys.length] = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
        return expanded;
    }

    // =========================================================================
    // HELPERS
    // =========================================================================
    private boolean hasMethod(Object target, String name) {
        try {
            for (java.lang.reflect.Method m : target.getClass().getMethods()) {
                if (name.equals(m.getName())) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private int getIntField(Object target, String fieldName, int defVal) {
        try {
            return XposedHelpers.getIntField(target, fieldName);
        } catch (Throwable t) {
            return defVal;
        }
    }

    private int callInt(Object target, String method, int defVal) {
        try {
            Object r = XposedHelpers.callMethod(target, method);
            if (r instanceof Integer) return (Integer) r;
            if (r instanceof Number) return ((Number) r).intValue();
        } catch (Throwable ignored) {}
        return defVal;
    }

    private int callIntOrBool(Object target, String method, int defVal) {
        try {
            Object r = XposedHelpers.callMethod(target, method);
            if (r instanceof Boolean) return ((Boolean) r) ? 1 : 0;
            if (r instanceof Number) return ((Number) r).intValue();
        } catch (Throwable ignored) {}
        return defVal;
    }

    private boolean isEnabled() {
        return !new File(DspContract.DISABLED_FLAG).exists();
    }
}
