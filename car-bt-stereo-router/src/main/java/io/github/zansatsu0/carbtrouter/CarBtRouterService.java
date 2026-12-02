package io.github.zansatsu0.carbtrouter;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.util.List;
import java.util.Set;

public class CarBtRouterService extends Service {
    private static final String TAG = "CarBtRouter";
    private static final String CHANNEL_ID = "car_bt_stereo_router";
    private static final int NOTIF_ID = 4010;

    public static final String ACTION_START = "io.github.zansatsu0.carbtrouter.ACTION_START";
    public static final String ACTION_STOP = "io.github.zansatsu0.carbtrouter.ACTION_STOP";
    public static final String ACTION_FORCE_STEREO = "io.github.zansatsu0.carbtrouter.ACTION_FORCE_STEREO";
    public static final String ACTION_RESTORE_HFP = "io.github.zansatsu0.carbtrouter.ACTION_RESTORE_HFP";

    private static volatile boolean running = false;

    private static final long MIN_HFP_ACTION_INTERVAL_MS = 5000L;
    private static final long CIRCUIT_BREAKER_WINDOW_MS = 30000L;
    private static final int CIRCUIT_BREAKER_MAX_ATTEMPTS = 3;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private BluetoothAdapter btAdapter;
    private BluetoothHeadset hfpProxy;
    private volatile boolean inPhoneCall = false;
    private volatile boolean carConnected = false;
    private long lastHfpDropTimeMs = 0L;
    private long windowStartMs = 0L;
    private int attemptsInWindow = 0;
    private boolean circuitTripped = false;
    private String lastNotifText = "Monitoring Bluetooth for car head unit...";

    public static boolean isRunning() {
        return running;
    }

    private final BluetoothProfile.ServiceListener hfpListener = new BluetoothProfile.ServiceListener() {
        @Override
        public void onServiceConnected(int profile, BluetoothProfile proxy) {
            if (profile == BluetoothProfile.HEADSET) {
                hfpProxy = (BluetoothHeadset) proxy;
                Prefs.log("HFP profile proxy ready");
                evaluateCarState("proxy connected");
            }
        }

        @Override
        public void onServiceDisconnected(int profile) {
            if (profile == BluetoothProfile.HEADSET) {
                hfpProxy = null;
            }
        }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();

            if (BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
                BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                if (isTargetCar(dev)) {
                    Prefs.log("Car HFP state -> " + stateName(state));
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        carConnected = true;
                        if (!inPhoneCall) {
                            scheduleForceStereo(dev, 800, false);
                        } else {
                            updateNotif("Phone Call Active — Car HFP Enabled");
                        }
                    } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                        if (!inPhoneCall) {
                            updateNotif("Stereo Mode Active — Car HFP Off (A2DP Stereo)");
                        }
                    }
                }
            } else if (BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
                BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                if (isTargetCar(dev)) {
                    Prefs.log("Car A2DP Stereo state -> " + stateName(state));
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        carConnected = true;
                        circuitTripped = false;
                    } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                        carConnected = false;
                        circuitTripped = false;
                        updateNotif("Waiting for car head unit...");
                    }
                }
            } else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
                BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (isTargetCar(dev)) {
                    carConnected = true;
                    circuitTripped = false;
                    Prefs.log("Car ACL connected: " + safeName(dev));
                }
            } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
                BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (isTargetCar(dev)) {
                    carConnected = false;
                    circuitTripped = false;
                    Prefs.log("Car disconnected: " + safeName(dev));
                    updateNotif("Waiting for car head unit...");
                }
            } else if (TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(action)) {
                String stateStr = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
                handlePhoneState(stateStr);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        Prefs.setServiceEnabled(this, true);
        createNotificationChannel();
        startForeground(NOTIF_ID, buildNotification(lastNotifText));

        btAdapter = BluetoothAdapter.getDefaultAdapter();
        if (btAdapter != null) {
            try {
                btAdapter.getProfileProxy(this, hfpListener, BluetoothProfile.HEADSET);
            } catch (SecurityException se) {
                Prefs.log("Missing BLUETOOTH_CONNECT permission");
            }
        }

        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
        filter.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        filter.addAction(TelephonyManager.ACTION_PHONE_STATE_CHANGED);
        registerReceiver(receiver, filter);

        Prefs.log("Car BT Stereo Router service started");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            Prefs.log("Stopping Car BT Stereo Router service");
            Prefs.setServiceEnabled(this, false);
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        } else if (ACTION_FORCE_STEREO.equals(action)) {
            BluetoothDevice car = findTargetCarDevice();
            if (car != null) {
                circuitTripped = false;
                forceStereoNow(car, true);
            } else {
                Prefs.log("No target car Bluetooth device selected yet");
            }
        } else if (ACTION_RESTORE_HFP.equals(action)) {
            BluetoothDevice car = findTargetCarDevice();
            if (car != null) {
                restoreHfpNow(car);
            } else {
                Prefs.log("No target car Bluetooth device selected yet");
            }
        } else {
            evaluateCarState("service start");
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacksAndMessages(null);
        try {
            unregisterReceiver(receiver);
        } catch (Throwable ignored) {
        }
        if (btAdapter != null && hfpProxy != null) {
            try {
                btAdapter.closeProfileProxy(BluetoothProfile.HEADSET, hfpProxy);
            } catch (Throwable ignored) {
            }
            hfpProxy = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void handlePhoneState(String stateStr) {
        if (stateStr == null) return;
        boolean autoCall = Prefs.isAutoCallRestore(this);
        if (TelephonyManager.EXTRA_STATE_RINGING.equals(stateStr)
                || TelephonyManager.EXTRA_STATE_OFFHOOK.equals(stateStr)) {
            if (!inPhoneCall) {
                inPhoneCall = true;
                Prefs.log("Cellular call active (" + stateStr + ")");
                if (autoCall) {
                    BluetoothDevice car = findTargetCarDevice();
                    if (car != null && carConnected) {
                        Prefs.log("Auto-restoring car HFP for phone call...");
                        restoreHfpNow(car);
                    }
                }
            }
        } else if (TelephonyManager.EXTRA_STATE_IDLE.equals(stateStr)) {
            if (inPhoneCall) {
                inPhoneCall = false;
                Prefs.log("Cellular call ended (IDLE)");
                if (autoCall) {
                    BluetoothDevice car = findTargetCarDevice();
                    if (car != null && carConnected) {
                        Prefs.log("Re-enabling Stereo-Only mode in 1.5s...");
                        scheduleForceStereo(car, 1500, true);
                    }
                }
            }
        }
    }

    private void evaluateCarState(String reason) {
        BluetoothDevice car = findTargetCarDevice();
        if (car == null) {
            updateNotif("Select your car head unit in the app");
            return;
        }
        try {
            if (hfpProxy != null) {
                int hfpState = hfpProxy.getConnectionState(car);
                if (hfpState == BluetoothProfile.STATE_CONNECTED) {
                    carConnected = true;
                    Prefs.log("Detected car HFP connected (" + reason + ") -> forcing Stereo mode");
                    if (!inPhoneCall) {
                        forceStereoNow(car, false);
                    }
                    return;
                }
            }
            updateNotif("Monitoring " + Prefs.getCarName(this) + " ("
                    + (ShizukuBluetoothController.isShizukuReady() ? "Shizuku Auto" : "Grant Shizuku Permission") + ")");
        } catch (SecurityException se) {
            Prefs.log("Bluetooth permission missing: " + se.getMessage());
        }
    }

    private void scheduleForceStereo(final BluetoothDevice dev, long delayMs, final boolean manual) {
        handler.removeCallbacksAndMessages(null);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!inPhoneCall) {
                    forceStereoNow(dev, manual);
                }
            }
        }, delayMs);
    }

    private void forceStereoNow(BluetoothDevice car, boolean manual) {
        if (!ShizukuBluetoothController.isShizukuReady()) {
            Prefs.log("Shizuku permission NOT granted — tap 'Setup / Grant Shizuku' (no SCO hammering)");
            updateNotif("Grant Shizuku permission in app for auto HFP control");
            return;
        }
        long now = System.currentTimeMillis();
        if (!manual) {
            if (circuitTripped) {
                Prefs.log("Safety circuit breaker active (HFP bounced repeatedly) — paused until car reconnects or manual tap");
                updateNotif("Paused: HFP reconnect limit reached (tap Force Stereo to retry)");
                return;
            }
            if (now - lastHfpDropTimeMs < MIN_HFP_ACTION_INTERVAL_MS) {
                Prefs.log("Cooldown active (" + (MIN_HFP_ACTION_INTERVAL_MS / 1000) + "s) — skipping duplicate HFP drop");
                return;
            }
            if (now - windowStartMs > CIRCUIT_BREAKER_WINDOW_MS) {
                windowStartMs = now;
                attemptsInWindow = 0;
            }
            attemptsInWindow++;
            if (attemptsInWindow > CIRCUIT_BREAKER_MAX_ATTEMPTS) {
                circuitTripped = true;
                Prefs.log("SAFETY CIRCUIT BREAKER TRIPPED: HFP reconnected >3x in 30s — halting auto-disconnect to protect head unit");
                updateNotif("Paused: Head unit kept reconnecting HFP (safety stop)");
                return;
            }
        }
        lastHfpDropTimeMs = now;
        boolean ok = ShizukuBluetoothController.setHfpDisabled(hfpProxy, car, true);
        if (ok) {
            updateNotif("STEREO MODE ACTIVE — HFP Off / A2DP Stereo (" + safeName(car) + ")");
        } else {
            updateNotif("HFP drop failed — check Live Routing Log");
        }
    }

    private void restoreHfpNow(BluetoothDevice car) {
        circuitTripped = false;
        if (ShizukuBluetoothController.isShizukuReady()) {
            boolean ok = ShizukuBluetoothController.setHfpDisabled(hfpProxy, car, false);
            if (ok) {
                updateNotif("CAR CALLS RESTORED — HFP Enabled (" + safeName(car) + ")");
            }
        } else {
            Prefs.log("Shizuku not granted — enable Phone Calls in Bluetooth settings");
        }
    }

    private boolean isTargetCar(BluetoothDevice dev) {
        if (dev == null) return false;
        String targetMac = Prefs.getCarMac(this);
        return !targetMac.isEmpty() && targetMac.equalsIgnoreCase(dev.getAddress());
    }

    private BluetoothDevice findTargetCarDevice() {
        String targetMac = Prefs.getCarMac(this);
        if (targetMac.isEmpty() || btAdapter == null) return null;
        try {
            Set<BluetoothDevice> bonded = btAdapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice d : bonded) {
                    if (targetMac.equalsIgnoreCase(d.getAddress())) {
                        return d;
                    }
                }
            }
        } catch (SecurityException ignored) {
        }
        return null;
    }

    private String safeName(BluetoothDevice dev) {
        try {
            String n = dev.getName();
            return (n != null && !n.isEmpty()) ? n : dev.getAddress();
        } catch (SecurityException se) {
            return dev.getAddress();
        }
    }

    private static String stateName(int s) {
        switch (s) {
            case BluetoothProfile.STATE_CONNECTED: return "CONNECTED";
            case BluetoothProfile.STATE_CONNECTING: return "CONNECTING";
            case BluetoothProfile.STATE_DISCONNECTED: return "DISCONNECTED";
            case BluetoothProfile.STATE_DISCONNECTING: return "DISCONNECTING";
            default: return String.valueOf(s);
        }
    }

    private void createNotificationChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Car BT Stereo Router", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Keeps car Bluetooth in A2DP Stereo mode for Gemini");
            nm.createNotificationChannel(ch);
        }
    }

    private void updateNotif(String text) {
        lastNotifText = text;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID, buildNotification(text));
        }
    }

    private Notification buildNotification(String text) {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        PendingIntent stereoPi = PendingIntent.getService(
                this, 1, new Intent(this, CarBtRouterService.class).setAction(ACTION_FORCE_STEREO),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        PendingIntent restorePi = PendingIntent.getService(
                this, 2, new Intent(this, CarBtRouterService.class).setAction(ACTION_RESTORE_HFP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Car BT Stereo Router")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentIntent(openPi)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Force Stereo", stereoPi).build())
                .addAction(new Notification.Action.Builder(null, "Restore HFP", restorePi).build())
                .build();
    }
}
