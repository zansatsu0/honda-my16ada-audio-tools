package io.github.zansatsu0.headunitdiag;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Autonomous zero-touch Head-Unit Flight Recorder & Order-of-Operations Profiler Service.
 *
 * - Auto-starts on boot, package update, Honda ADA_STARTED, and LP0 PRE_STOP / RESTART.
 * - Continuously captures project-scoped broadcasts into /sdcard/waa-diag/timeline.jsonl.
 * - Runs scheduled readiness probes at boot/+15s, LP0 wake/+8s, 60s lightweight heartbeats,
 *   and on-demand via {@code adb shell am broadcast -a io.github.zansatsu0.headunitdiag.ACTION_RUN_PROBE}.
 * - Hosts {@link DiagHttpServer} on :8088 automatically for single-curl inspection with zero user taps.
 */
public final class WaaFlightRecorderService extends Service {

    private static final int FOREGROUND_ID = 88;
    private static final long BOOT_SETTLE_DELAY_MS = 15_000L;
    private static final long LP0_WAKE_SETTLE_DELAY_MS = 8_000L;
    private static final long HEARTBEAT_INTERVAL_MS = 60_000L;
    private static final long POST_SESSION_PROBE_DELAY_MS = 2_500L;

    private static volatile WaaFlightRecorderService instance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService probeExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean destroyed = new AtomicBoolean(false);
    private final AtomicBoolean lp0Suspended = new AtomicBoolean(false);
    private final AtomicBoolean probeInFlight = new AtomicBoolean(false);
    private volatile String lastObservedWaaSvcState = "";

    private DiagStorage storage;
    private OrderOfOperationsProfiler profiler;
    private DiagHttpServer httpServer;
    private boolean receiverRegistered = false;

    private final Runnable heartbeatTask = new Runnable() {
        @Override
        public void run() {
            if (destroyed.get() || lp0Suspended.get()) return;
            scheduleProbe("heartbeat_60s", false);
            mainHandler.postDelayed(this, HEARTBEAT_INTERVAL_MS);
        }
    };

    private final BroadcastReceiver telemetryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null || destroyed.get()) return;
            String act = intent.getAction();
            if (DiagContract.ACTION_HMI_SERVICE_PRE_STOP.equals(act)
                    || DiagContract.ACTION_HMI_SERVICE_STOP.equals(act)
                    || DiagContract.ACTION_HMI_SERVICE_STOP_I.equals(act)) {
                handleLp0PreStopAsync(act);
            } else if (DiagContract.ACTION_HMI_SERVICE_RESTART.equals(act)
                    || DiagContract.ACTION_HMI_SERVICE_START.equals(act)
                    || DiagContract.ACTION_ADA_STARTED.equals(act)) {
                handleLp0Wake(act);
            } else if (DiagContract.ACTION_RUN_PROBE.equals(act)) {
                String reason = intent.getStringExtra(DiagContract.EXTRA_PROBE_REASON);
                boolean micTest = intent.getBooleanExtra(DiagContract.EXTRA_ALLOW_MIC_ROUNDTRIP, true);
                scheduleProbe(reason != null ? reason : "broadcast_run_probe", micTest);
            } else {
                if (DiagContract.ACTION_WAA_SERVICE_STATE.equals(act)) {
                    String newState = intent.getStringExtra(DiagContract.EXTRA_WAA_SVC_STATE);
                    if (newState != null) {
                        if ("BRIDGING".equals(lastObservedWaaSvcState)
                                && ("LISTENING".equals(newState) || "IDLE".equals(newState))) {
                            mainHandler.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    if (!destroyed.get() && !lp0Suspended.get()) {
                                        scheduleProbe("session_ended", false);
                                    }
                                }
                            }, POST_SESSION_PROBE_DELAY_MS);
                        }
                        lastObservedWaaSvcState = newState;
                    }
                }
                final OrderOfOperationsProfiler prof = profiler;
                if (prof != null) {
                    final Intent intentCopy = new Intent(intent);
                    dispatchIo(new Runnable() {
                        @Override
                        public void run() {
                            prof.onBroadcastEvent(intentCopy);
                        }
                    });
                }
            }
        }
    };

    public static WaaFlightRecorderService getInstance() {
        return instance;
    }

    public static void startCompat(Context ctx, Intent svcIntent) {
        if (ctx == null || svcIntent == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(svcIntent);
            } else {
                ctx.startService(svcIntent);
            }
        } catch (Throwable t) {
            Log.w(DiagContract.LOG_TAG, "startCompat error: " + t.getMessage());
            try {
                ctx.startService(svcIntent);
            } catch (Throwable ignored) {}
        }
    }

    public DiagStorage getStorage() {
        return storage;
    }

    public OrderOfOperationsProfiler getProfiler() {
        return profiler;
    }

    public DiagHttpServer getHttpServer() {
        return httpServer;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        destroyed.set(false);
        startForegroundCompat();

        storage = new DiagStorage(this);
        profiler = new OrderOfOperationsProfiler(this, storage);
        httpServer = new DiagHttpServer(this, storage, profiler);

        registerTelemetryReceiver();
        startHttpServerAsync();

        profiler.startNewCycle("BOOT", "service_onCreate");
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                scheduleProbe("boot_early_2s", false);
            }
        }, 2_000L);
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                scheduleProbe("boot_settle_15s", true);
            }
        }, BOOT_SETTLE_DELAY_MS);
        mainHandler.postDelayed(heartbeatTask, HEARTBEAT_INTERVAL_MS);

        Log.i(DiagContract.LOG_TAG, "WaaFlightRecorderService v" + DiagContract.VERSION_NAME + " started");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String trigger = intent != null ? intent.getStringExtra("trigger_action") : null;
        if (trigger == null && intent != null) {
            trigger = intent.getAction();
        }
        if (trigger != null) {
            if (DiagContract.ACTION_HMI_SERVICE_PRE_STOP.equals(trigger)
                    || DiagContract.ACTION_HMI_SERVICE_STOP.equals(trigger)
                    || DiagContract.ACTION_HMI_SERVICE_STOP_I.equals(trigger)) {
                handleLp0PreStopAsync(trigger);
            } else if (DiagContract.ACTION_HMI_SERVICE_RESTART.equals(trigger)
                    || DiagContract.ACTION_HMI_SERVICE_START.equals(trigger)) {
                handleLp0Wake(trigger);
            } else if (DiagContract.ACTION_ADA_STARTED.equals(trigger)
                    || Intent.ACTION_BOOT_COMPLETED.equals(trigger)
                    || Intent.ACTION_MY_PACKAGE_REPLACED.equals(trigger)) {
                lp0Suspended.set(false);
                profiler.startNewCycle("BOOT", trigger);
                mainHandler.removeCallbacks(heartbeatTask);
                mainHandler.postDelayed(heartbeatTask, HEARTBEAT_INTERVAL_MS);
                mainHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (!lp0Suspended.get()) {
                            scheduleProbe("boot_settle_15s", true);
                        }
                    }
                }, BOOT_SETTLE_DELAY_MS);
            } else if (DiagContract.ACTION_RUN_PROBE.equals(trigger)) {
                String reason = intent.getStringExtra(DiagContract.EXTRA_PROBE_REASON);
                boolean micTest = intent.getBooleanExtra(DiagContract.EXTRA_ALLOW_MIC_ROUNDTRIP, true);
                scheduleProbe(reason != null ? reason : "headless_am_broadcast", micTest);
            }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        destroyed.set(true);
        mainHandler.removeCallbacksAndMessages(null);
        unregisterTelemetryReceiver();
        if (httpServer != null) {
            httpServer.stop();
        }
        probeExecutor.shutdownNow();
        ioExecutor.shutdownNow();
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
        Log.i(DiagContract.LOG_TAG, "WaaFlightRecorderService stopped");
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void dispatchIo(final Runnable task) {
        if (destroyed.get() || task == null) return;
        try {
            ioExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    if (destroyed.get()) return;
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    } catch (Throwable ignored) {}
                    try {
                        task.run();
                    } catch (Throwable t) {
                        Log.w(DiagContract.LOG_TAG, "Async ioExecutor task error: " + t.getMessage());
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    public void scheduleProbe(final String reason, final boolean allowIdleMicTest) {
        if (destroyed.get() || profiler == null) return;
        if (lp0Suspended.get() && (reason == null || !reason.startsWith("http:"))) {
            Log.d(DiagContract.LOG_TAG, "Skipping background probe during LP0 suspend (" + reason + ")");
            return;
        }
        if (!probeInFlight.compareAndSet(false, true)) {
            Log.d(DiagContract.LOG_TAG, "Skipping overlapping probe (" + reason + ")");
            return;
        }
        try {
            probeExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        try {
                            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                        } catch (Throwable ignored) {}
                        profiler.runActiveProbe(reason, allowIdleMicTest);
                        if (httpServer != null) {
                            httpServer.setHasRoot(profiler.hasRoot());
                        }
                    } catch (Throwable t) {
                        Log.e(DiagContract.LOG_TAG, "Probe error (" + reason + ")", t);
                    } finally {
                        probeInFlight.set(false);
                    }
                }
            });
        } catch (Throwable t) {
            probeInFlight.set(false);
        }
    }

    private void handleLp0PreStopAsync(final String act) {
        if (destroyed.get()) return;
        lp0Suspended.set(true);
        // Cancel 60s heartbeat and any pending delayed probes so nothing wakes the CPU during LP0 sleep.
        mainHandler.removeCallbacksAndMessages(null);
        Log.i(DiagContract.LOG_TAG, "LP0 suspend (" + act + ") -> paused heartbeat & cancelled pending probes");
        try {
            probeExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    } catch (Throwable ignored) {}
                    if (profiler != null) {
                        profiler.onLp0PreStop(act);
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private void handleLp0Wake(final String act) {
        lp0Suspended.set(false);
        final OrderOfOperationsProfiler prof = profiler;
        if (prof != null) {
            dispatchIo(new Runnable() {
                @Override
                public void run() {
                    prof.startNewCycle("LP0_WAKE", act);
                }
            });
        }
        startHttpServerAsync();
        mainHandler.removeCallbacks(heartbeatTask);
        mainHandler.postDelayed(heartbeatTask, HEARTBEAT_INTERVAL_MS);
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!lp0Suspended.get()) {
                    scheduleProbe("lp0_wake_early_2s", false);
                }
            }
        }, 2_000L);
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!lp0Suspended.get()) {
                    scheduleProbe("lp0_wake_settle_8s", true);
                }
            }
        }, LP0_WAKE_SETTLE_DELAY_MS);
    }

    private void startHttpServerAsync() {
        if (destroyed.get()) return;
        try {
            probeExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    } catch (Throwable ignored) {}
                    if (destroyed.get() || httpServer == null) return;
                    if (!httpServer.isRunning()) {
                        try {
                            httpServer.setHasRoot(ShellRunner.checkRoot());
                            httpServer.start();
                            Log.i(DiagContract.LOG_TAG, "DiagHttpServer listening on :" + DiagHttpServer.PORT);
                        } catch (Throwable t) {
                            Log.w(DiagContract.LOG_TAG, "DiagHttpServer start failed: " + t.getMessage());
                        }
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private void registerTelemetryReceiver() {
        if (receiverRegistered) return;
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(DiagContract.ACTION_WAA_SERVICE_STATE);
            f.addAction(DiagContract.ACTION_WAA_AP_STATE);
            f.addAction(DiagContract.ACTION_WAA_HOOK_STATE);
            f.addAction(DiagContract.ACTION_AMP_STATE);
            f.addAction(DiagContract.ACTION_SET_AA_MIC);
            f.addAction(DiagContract.ACTION_V4A_STATE);
            f.addAction(DiagContract.ACTION_HMI_SERVICE_PRE_STOP);
            f.addAction(DiagContract.ACTION_HMI_SERVICE_STOP);
            f.addAction(DiagContract.ACTION_HMI_SERVICE_STOP_I);
            f.addAction(DiagContract.ACTION_HMI_SERVICE_START);
            f.addAction(DiagContract.ACTION_HMI_SERVICE_RESTART);
            f.addAction(DiagContract.ACTION_ADA_STARTED);
            f.addAction(DiagContract.ACTION_OEM_NOTIFY_PHONE_STATE);
            f.addAction(DiagContract.ACTION_HFT_BT_STATE);
            f.addAction(DiagContract.ACTION_RUN_PROBE);
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
            f.addAction("android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED");
            f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
            f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);

            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(telemetryReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(telemetryReceiver, f);
            }
            receiverRegistered = true;
        } catch (Throwable t) {
            Log.e(DiagContract.LOG_TAG, "registerTelemetryReceiver failed", t);
        }
    }

    private void unregisterTelemetryReceiver() {
        if (!receiverRegistered) return;
        try {
            unregisterReceiver(telemetryReceiver);
        } catch (Throwable ignored) {}
        receiverRegistered = false;
    }

    private void startForegroundCompat() {
        try {
            Notification notif;
            if (Build.VERSION.SDK_INT >= 26) {
                String chId = "waa_flight_recorder";
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) {
                    NotificationChannel ch = new NotificationChannel(
                            chId, "HeadUnit Flight Recorder", NotificationManager.IMPORTANCE_LOW);
                    nm.createNotificationChannel(ch);
                }
                notif = new Notification.Builder(this, chId)
                        .setContentTitle("HeadUnit Flight Recorder")
                        .setContentText("Recording to /sdcard/waa-diag & :8088")
                        .setSmallIcon(android.R.drawable.ic_menu_info_details)
                        .build();
            } else {
                notif = new Notification();
            }
            startForeground(FOREGROUND_ID, notif);
        } catch (Throwable t) {
            Log.w(DiagContract.LOG_TAG, "startForegroundCompat warning: " + t.getMessage());
        }
    }
}
