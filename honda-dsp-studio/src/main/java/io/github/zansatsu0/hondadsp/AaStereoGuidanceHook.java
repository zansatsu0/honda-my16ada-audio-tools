package io.github.zansatsu0.hondadsp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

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

    private static final int STREAM_GUIDANCE = 1;
    private static final int SOURCE_AA_MUSIC = 45;
    private static final int SOURCE_AA_NAVI = 49;
    private static final int SOURCE_AA_VR_MIC = 52;
    private static final int SOURCE_AA_GUIDANCE_VR = 56;

    private static final int REQ_START = 1;
    private static final int REQ_STOP = 2;
    private static final int RESULT_OK = 1;

    private final Set<Integer> bypassedSources =
            Collections.newSetFromMap(new ConcurrentHashMap<Integer, Boolean>());

    private final Map<Object, BroadcastReceiver> v4aReceivers =
            Collections.synchronizedMap(new WeakHashMap<Object, BroadcastReceiver>());
    private final Map<Object, BroadcastReceiver> avapReceivers =
            Collections.synchronizedMap(new WeakHashMap<Object, BroadcastReceiver>());

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (TARGET_AA_PKG.equals(lpparam.packageName)) {
            hookAndroidAuto(lpparam.classLoader);
        } else if (TARGET_AVAP_PKG.equals(lpparam.packageName)) {
            hookAvApService(lpparam.classLoader);
        } else if (TARGET_V4A_PKG.equals(lpparam.packageName)) {
            hookViper4Android(lpparam.classLoader);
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
                    "com.mitsubishielectric.ada.app.androidauto.audio.MediaAudioPlayer",
                    cl,
                    "getAudioTrack",
                    "com.mitsubishielectric.ada.app.androidauto.audio.AudioFocusManager$FocusState",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!isEnabled()) return;
                                int streamType = XposedHelpers.getIntField(param.thisObject, "mStreamType");
                                if (streamType != STREAM_GUIDANCE) return;

                                Object controller = XposedHelpers.getObjectField(param.thisObject, "mAudioController");
                                if (controller != null && isAaMainAudioActive(controller)) {
                                    Object musicTrack = XposedHelpers.getObjectField(param.thisObject, "mDaMusicAudioTrack");
                                    if (musicTrack != null) {
                                        Log.i(TAG, "Guidance -> mDaMusicAudioTrack (IO2 stereo / 0-40)");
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
                                int source = (Integer) param.args[0];
                                if (source != SOURCE_AA_GUIDANCE_VR && source != SOURCE_AA_NAVI) return;
                                if (!isEnabled()) return;

                                if (isAaMainAudioActive(param.thisObject)) {
                                    bypassedSources.add(source);
                                    Log.i(TAG, "Bypassing AvApService start(source=" + source + ")");
                                    XposedHelpers.callMethod(param.thisObject, "sendResponse", REQ_START, source, RESULT_OK);
                                    param.setResult(null);
                                } else {
                                    bypassedSources.remove(source);
                                }
                            } catch (Throwable t) {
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
                                if (bypassedSources.remove(source)) {
                                    if (send) {
                                        XposedHelpers.callMethod(param.thisObject, "sendResponse", REQ_STOP, source, RESULT_OK);
                                    }
                                    param.setResult(null);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        XposedBridge.log("[AA-Stereo] All 3 AndroidAuto audio hooks installed");
    }

    // =========================================================================
    // 2. HONDA AVAPSERVICE: Direct Gateway Amplifier (RS-485) Control Bridge
    // =========================================================================
    private void hookAvApService(final ClassLoader cl) {
        XposedBridge.log("[AA-Stereo] Hooking " + TARGET_AVAP_PKG + " for live RS-485 Amp DSP bridge");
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
                                final Class<?> ascCls = Class.forName(
                                        "com.mitsubishielectric.ada.appservice.avapservice.setting.AudioSettingControl",
                                        false, cl);

                                BroadcastReceiver ampReceiver = new BroadcastReceiver() {
                                    @Override
                                    public void onReceive(Context context, Intent intent) {
                                        if (intent == null || intent.getAction() == null) return;
                                        try {
                                            Object asc = ascCls.getMethod("getInstance").invoke(null);
                                            if (asc == null) return;

                                            String action = intent.getAction();
                                            if (DspContract.ACTION_SET_AMP.equals(action)) {
                                                applyAmpChanges(asc, intent);
                                                broadcastAmpState(ctx, asc);
                                            } else if (DspContract.ACTION_GET_AMP.equals(action)) {
                                                broadcastAmpState(ctx, asc);
                                            }
                                        } catch (Throwable t) {
                                            Log.e(TAG, "AvApService DSP bridge error", t);
                                            XposedBridge.log(t);
                                        }
                                    }
                                };

                                IntentFilter f = new IntentFilter();
                                f.addAction(DspContract.ACTION_GET_AMP);
                                f.addAction(DspContract.ACTION_SET_AMP);
                                ctx.registerReceiver(ampReceiver, f);
                                avapReceivers.put(param.thisObject, ampReceiver);
                                XposedBridge.log("[AA-Stereo] AvApService RS-485 Amp DSP bridge ready");
                            } catch (Throwable t) {
                                Log.e(TAG, "AvApService onCreate hook error", t);
                                XposedBridge.log(t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static void applyAmpChanges(Object asc, Intent intent) throws Throwable {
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
            int loud = intent.getIntExtra(DspContract.EXTRA_LOUDNESS, 0);
            XposedHelpers.callMethod(asc, "setLoudness", loud);
        }
        if (intent.hasExtra(DspContract.EXTRA_SVC)) {
            int svc = intent.getIntExtra(DspContract.EXTRA_SVC, 0);
            XposedHelpers.callMethod(asc, "setSpeedVolumeControl", svc);
        }
        if (intent.hasExtra(DspContract.EXTRA_MUTE)) {
            boolean mute = intent.getBooleanExtra(DspContract.EXTRA_MUTE, false);
            XposedHelpers.callMethod(asc, "setMute", 0, mute);
        }
    }

    private static void broadcastAmpState(Context ctx, Object asc) {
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
            try {
                out.putExtra(DspContract.EXTRA_LOUDNESS, (Integer) XposedHelpers.callMethod(asc, "getLoudness"));
            } catch (Throwable ignored) {}
            try {
                out.putExtra(DspContract.EXTRA_SVC, (Integer) XposedHelpers.callMethod(asc, "getSpeedVolumeControl", 0));
            } catch (Throwable ignored) {}
            try {
                out.putExtra(DspContract.EXTRA_VOLUME, (Integer) XposedHelpers.callMethod(asc, "getVolume", 255));
            } catch (Throwable ignored) {}
            try {
                out.putExtra(DspContract.EXTRA_MUTE, (Boolean) XposedHelpers.callMethod(asc, "getMute"));
            } catch (Throwable ignored) {}
            ctx.sendBroadcast(out);
        } catch (Throwable t) {
            Log.e(TAG, "broadcastAmpState error", t);
        }
    }

    // =========================================================================
    // 3. VIPER4ANDROID: Auto LP0/Boot Re-Apply + Direct Live EQ/FX Control Bridge
    // =========================================================================
    private void hookViper4Android(final ClassLoader cl) {
        XposedBridge.log("[AA-Stereo] Hooking " + TARGET_V4A_PKG + " for auto LP0/boot + live DSP bridge");
        try {
            XposedHelpers.findAndHookMethod(
                    "com.audlabs.viperfx.service.ViPER4AndroidService",
                    cl,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                final Object serviceObj = param.thisObject;
                                final Context ctx = (Context) serviceObj;
                                final Handler handler = new Handler(Looper.getMainLooper());

                                final Runnable refreshTask = new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            Log.i(TAG, "V4A auto-kick: startService + updateSystem(true)");
                                            XposedBridge.log("[AA-Stereo] V4A auto-kick executing");
                                            ctx.startService(new Intent(ctx, serviceObj.getClass()));
                                            handler.postDelayed(new Runnable() {
                                                @Override
                                                public void run() {
                                                    try {
                                                        XposedHelpers.callMethod(serviceObj, "a", true);
                                                        broadcastV4aState(ctx);
                                                        Log.i(TAG, "V4A updateSystem(true) applied");
                                                    } catch (Throwable t) {
                                                        XposedBridge.log(t);
                                                    }
                                                }
                                            }, 600L);
                                        } catch (Throwable t) {
                                            XposedBridge.log(t);
                                        }
                                    }
                                };

                                BroadcastReceiver v4aReceiver = new BroadcastReceiver() {
                                    @Override
                                    public void onReceive(Context context, Intent intent) {
                                        if (intent == null || intent.getAction() == null) return;
                                        String act = intent.getAction();
                                        try {
                                            if (DspContract.ACTION_GET_V4A.equals(act)) {
                                                broadcastV4aState(ctx);
                                            } else if (DspContract.ACTION_SET_V4A.equals(act)) {
                                                applyV4aChanges(ctx, serviceObj, intent);
                                                broadcastV4aState(ctx);
                                            } else if (DspContract.ACTION_KICK_V4A.equals(act)) {
                                                handler.removeCallbacks(refreshTask);
                                                handler.post(refreshTask);
                                            } else {
                                                Log.i(TAG, "V4A wake event: " + act + " -> EQ refresh in 3s");
                                                handler.removeCallbacks(refreshTask);
                                                handler.postDelayed(refreshTask, 3000L);
                                            }
                                        } catch (Throwable t) {
                                            Log.e(TAG, "V4A receiver error", t);
                                            XposedBridge.log(t);
                                        }
                                    }
                                };

                                IntentFilter filter = new IntentFilter();
                                filter.addAction("com.mitsubishielectric.ada.appservice.powermanager.ACTION_HMI_SERVICE_START");
                                filter.addAction("com.mitsubishielectric.ada.appservice.powermanager.ACTION_HMI_SERVICE_RESTART");
                                filter.addAction("com.honda.displayaudio.system.action.ADA_STARTED");
                                filter.addAction(Intent.ACTION_SCREEN_ON);
                                filter.addAction("com.mitsubishielectric.ada.action.hft.ACTION_HFT_BLUETOOTH_CONNECTION_STATE_CHANGED");
                                filter.addAction(DspContract.ACTION_GET_V4A);
                                filter.addAction(DspContract.ACTION_SET_V4A);
                                filter.addAction(DspContract.ACTION_KICK_V4A);

                                ctx.registerReceiver(v4aReceiver, filter);
                                v4aReceivers.put(serviceObj, v4aReceiver);

                                handler.postDelayed(refreshTask, 20000L);
                                XposedBridge.log("[AA-Stereo] V4A wake + live DSP bridge armed");
                            } catch (Throwable t) {
                                XposedBridge.log(t);
                            }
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
                            try {
                                BroadcastReceiver r = v4aReceivers.remove(param.thisObject);
                                if (r != null) ((Context) param.thisObject).unregisterReceiver(r);
                            } catch (Throwable ignored) {}
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static SharedPreferences getV4aActivePrefs(Context ctx) {
        SharedPreferences settings = ctx.getSharedPreferences("com.audlabs.viperfx.settings", Context.MODE_PRIVATE);
        String lock = settings.getString("viper4android.settings.lock_effect", "bluetooth");
        if (lock == null || lock.isEmpty() || "none".equalsIgnoreCase(lock)) {
            lock = "bluetooth";
        }
        return ctx.getSharedPreferences("com.audlabs.viperfx." + lock, Context.MODE_PRIVATE);
    }

    private static void applyV4aChanges(Context ctx, Object serviceObj, Intent intent) throws Throwable {
        Bundle extras = intent.getExtras();
        if (extras == null) return;
        SharedPreferences sp = getV4aActivePrefs(ctx);
        SharedPreferences.Editor ed = sp.edit();
        for (String key : extras.keySet()) {
            Object val = extras.get(key);
            if (val instanceof Boolean) {
                ed.putBoolean(key, (Boolean) val);
            } else if (val instanceof String) {
                ed.putString(key, (String) val);
            }
        }
        if (extras.containsKey(DspContract.V4A_EQ_CUSTOM)) {
            ed.putString(DspContract.V4A_EQ_PRESET, "custom");
        }
        ed.commit();
        XposedHelpers.callMethod(serviceObj, "a", true);
    }

    private static void broadcastV4aState(Context ctx) {
        try {
            SharedPreferences sp = getV4aActivePrefs(ctx);
            Intent out = new Intent(DspContract.ACTION_V4A_STATE);
            String[] boolKeys = new String[]{
                    DspContract.V4A_ENABLE,
                    DspContract.V4A_EQ_ENABLE,
                    DspContract.V4A_TUBE_ENABLE,
                    DspContract.V4A_ANALOGX_ENABLE,
                    DspContract.V4A_CURE_ENABLE,
                    DspContract.V4A_BASS_ENABLE,
                    DspContract.V4A_CLARITY_ENABLE,
                    DspContract.V4A_REVERB_ENABLE
            };
            for (String k : boolKeys) {
                out.putExtra(k, sp.getBoolean(k, false));
            }
            String[] strKeys = new String[]{
                    DspContract.V4A_EQ_CUSTOM,
                    DspContract.V4A_ANALOGX_MODE,
                    DspContract.V4A_CURE_CROSSFEED,
                    DspContract.V4A_BASS_MODE,
                    DspContract.V4A_BASS_FREQ,
                    DspContract.V4A_BASS_GAIN,
                    DspContract.V4A_CLARITY_MODE,
                    DspContract.V4A_CLARITY_GAIN,
                    DspContract.V4A_REVERB_ROOMSIZE,
                    DspContract.V4A_REVERB_WET,
                    DspContract.V4A_REVERB_DRY,
                    DspContract.V4A_OUTVOL,
                    DspContract.V4A_LIMITER
            };
            for (String k : strKeys) {
                String v = sp.getString(k, "");
                if (v != null) out.putExtra(k, v);
            }
            ctx.sendBroadcast(out);
        } catch (Throwable t) {
            Log.e(TAG, "broadcastV4aState error", t);
        }
    }

    private static boolean isEnabled() {
        return !new File(DspContract.DISABLED_FLAG).exists();
    }

    private static boolean isAaMainAudioActive(Object audioController) {
        try {
            int lastSource = (Integer) XposedHelpers.callMethod(audioController, "getLastSource");
            int curSource = -1;
            Object svc = XposedHelpers.callMethod(audioController, "getService");
            if (svc != null) {
                curSource = (Integer) XposedHelpers.callMethod(svc, "getCurrentSource");
            }
            return lastSource == SOURCE_AA_MUSIC && curSource != SOURCE_AA_VR_MIC;
        } catch (Throwable t) {
            return false;
        }
    }
}
