package io.github.zansatsu0.my16adacompanion;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.TransportInfo;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Persistent foreground service for MY16ADA Car Companion.
 * Owns:
 *   - CommsHealthManager (Hands-Free BT SCO & AA auto-heal + adjustable 30 s grace period + comms priority gate)
 *   - LogRelayEngine (opt-out by default, audio-safe paced 4 MiB FIFO ring buffer -> Laptop/HAOS)
 *   - OtaRelayEngine (EXEMPT redundant phone-carried OTA <-> MY16ADA + home-network cleanup)
 *   - Localhost JSON IPC server on 127.0.0.1:8767 (for optional local automation / MCP bridge clients)
 */
public final class CompanionService extends Service implements LogRelayEngine.WifiProvider {
    private static final String TAG = "MY16ADA-Service";
    private static final String CHANNEL_ID = "my16ada_companion";
    private static final int NOTIF_ID = 4201;
    public static final int IPC_PORT = 8767;
    private static final String NSD_SERVICE_TYPE = "_my16ada-log._tcp.";

    public static final String ACTION_START = "io.github.zansatsu0.my16adacompanion.SVC_START";
    public static final String ACTION_STOP = "io.github.zansatsu0.my16adacompanion.SVC_STOP";
    public static final String ACTION_HEALTH_CHECK = "io.github.zansatsu0.my16adacompanion.SVC_HEALTH_CHECK";
    public static final String ACTION_PULL_LOGS = "io.github.zansatsu0.my16adacompanion.SVC_PULL_LOGS";
    public static final String ACTION_PUSH_LOGS = "io.github.zansatsu0.my16adacompanion.SVC_PUSH_LOGS";
    public static final String ACTION_OTA_SYNC_HOME = "io.github.zansatsu0.my16adacompanion.SVC_OTA_SYNC_HOME";
    public static final String ACTION_OTA_PUSH_CAR = "io.github.zansatsu0.my16adacompanion.SVC_OTA_PUSH_CAR";

    private static volatile CompanionService instance;

    private CompanionConfig config;
    private CommsHealthManager health;
    private LogRelayEngine logRelay;
    private OtaRelayEngine otaRelay;

    private ConnectivityManager cm;
    private NsdManager nsdManager;
    private ConnectivityManager.NetworkCallback wifiCallback;
    private ConnectivityManager.NetworkCallback localWifiCallback;
    private NsdManager.DiscoveryListener nsdListener;

    private final ExecutorService workerPool = Executors.newCachedThreadPool();
    private final ScheduledExecutorService sched = Executors.newSingleThreadScheduledExecutor();
    private ServerSocket ipcSocket;
    private volatile boolean ipcRunning = false;

    private volatile Network carWifiNet;
    private volatile Network homeWifiNet;
    private volatile String activeWifiIpv4 = "";
    private volatile String carApDetectionMode = "none";
    private volatile boolean onCarAp = false;
    private volatile boolean onHomeLan = false;
    private volatile boolean sawCarSessionSincePull = false;
    private volatile boolean pendingPostDrivePull = false;
    private volatile String discoveredLaptopHost = "";
    private volatile int discoveredLaptopPort = CompanionConfig.DEFAULT_LAPTOP_PORT;
    private volatile boolean nsdDiscovering = false;

    private ScheduledFuture<?> carOtaTask;
    private ScheduledFuture<?> carLogTask;
    private ScheduledFuture<?> homeSyncTask;
    private ScheduledFuture<?> postDrivePullTask;

    public static CompanionService getInstance() {
        return instance;
    }

    public static void ensureRunning(Context ctx) {
        Intent i = new Intent(ctx, CompanionService.class);
        i.setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        config = new CompanionConfig(this);
        health = new CommsHealthManager(this, config);
        logRelay = new LogRelayEngine(this, config, health, this);
        otaRelay = new OtaRelayEngine(this, config, this);
        cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        nsdManager = (NsdManager) getSystemService(Context.NSD_SERVICE);

        // Track HandsFreeLink HFP connect/disconnect so car 5 GHz AP fallback detection and
        // driveway post-drive log pulls work even when Gearhead's ephemeral WifiNetworkSpecifier
        // is hidden from 3rd-party NetworkCallbacks on Android 13.
        health.setCarPresenceListener(new CommsHealthManager.CarPresenceListener() {
            @Override
            public void onHandsFreeConnected(String deviceLabel) {
                sawCarSessionSincePull = true;
                sched.schedule(new Runnable() {
                    @Override public void run() { scanCarWifiFallback("hfp_connected_2s"); }
                }, 2L, TimeUnit.SECONDS);
                sched.schedule(new Runnable() {
                    @Override public void run() { scanCarWifiFallback("hfp_connected_10s"); }
                }, 10L, TimeUnit.SECONDS);
                sched.schedule(new Runnable() {
                    @Override public void run() { scanCarWifiFallback("hfp_connected_25s"); }
                }, 25L, TimeUnit.SECONDS);
            }

            @Override
            public void onHandsFreeDisconnected() {
                if (sawCarSessionSincePull) {
                    pendingPostDrivePull = true;
                }
                sched.schedule(new Runnable() {
                    @Override public void run() {
                        scanCarWifiFallback("hfp_disconnected");
                        if (onHomeLan && pendingPostDrivePull) {
                            scheduleDrivewayPostDrivePull("hfp_disconnected_home");
                        }
                    }
                }, 3L, TimeUnit.SECONDS);
            }
        });

        // Post-call automated capture obeys opt-out default + comms priority gate!
        health.setCallEndListener(new CommsHealthManager.CallEndListener() {
            @Override
            public void onCallEnded(final boolean wasAnswered, final boolean hadEarpieceDrop) {
                if (!config.isAutoLogCollectionEnabled()) return;
                final String trigger = hadEarpieceDrop
                        ? "call_hfp_drop"
                        : (wasAnswered ? "call_ended" : "call_missed");
                sched.schedule(new Runnable() {
                    @Override public void run() {
                        scanCarWifiFallback("call_ended");
                        if (!config.isAutoLogCollectionEnabled()) return;
                        if (onCarAp || onHomeLan) {
                            JSONObject r = logRelay.pullFromHeadUnit(null, null, trigger, false);
                            if (r != null && r.optBoolean("ok", false)) {
                                sawCarSessionSincePull = false;
                                pendingPostDrivePull = false;
                                if (onHomeLan) {
                                    logRelay.pushUnsyncedBundles(false, "post_call_home");
                                }
                            } else if (sawCarSessionSincePull || hadEarpieceDrop) {
                                pendingPostDrivePull = true;
                            }
                        } else if (sawCarSessionSincePull || hadEarpieceDrop) {
                            pendingPostDrivePull = true;
                        }
                    }
                }, 6L, TimeUnit.SECONDS);
            }
        });

        startForegroundCompat("Monitoring Hands-Free & AA Health · Auto-Logs: "
                + (config.isAutoLogCollectionEnabled() ? "ON (Opt-Out)" : "OFF (Opted Out)"));
        health.start();
        registerWifiMonitor();
        startIpcServer();
        Log.i(TAG, "CompanionService started on 127.0.0.1:" + IPC_PORT);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String act = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(act)) {
            stopSelf();
            return START_NOT_STICKY;
        } else if (ACTION_HEALTH_CHECK.equals(act)) {
            workerPool.execute(new Runnable() {
                @Override public void run() { health.runHeadUnitHealthProbe(true); }
            });
        } else if (ACTION_PULL_LOGS.equals(act)) {
            workerPool.execute(new Runnable() {
                @Override public void run() {
                    scanCarWifiFallback("manual_ui_pull");
                    logRelay.pullFromHeadUnit(null, null, "manual_ui", true);
                }
            });
        } else if (ACTION_PUSH_LOGS.equals(act)) {
            workerPool.execute(new Runnable() {
                @Override public void run() { logRelay.pushUnsyncedBundles(false, "manual_ui"); }
            });
        } else if (ACTION_OTA_SYNC_HOME.equals(act)) {
            workerPool.execute(new Runnable() {
                @Override public void run() { otaRelay.syncWithHomeNetwork("manual_ui"); }
            });
        } else if (ACTION_OTA_PUSH_CAR.equals(act)) {
            workerPool.execute(new Runnable() {
                @Override public void run() {
                    scanCarWifiFallback("manual_ui_ota");
                    otaRelay.checkAndPushToCar(null, null, "manual_ui");
                }
            });
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        ipcRunning = false;
        if (ipcSocket != null) {
            try { ipcSocket.close(); } catch (Throwable ignored) {}
            ipcSocket = null;
        }
        cancelAllScheduledTasks();
        stopNsdDiscovery();
        unregisterWifiMonitor();
        health.stop();
        sched.shutdownNow();
        workerPool.shutdownNow();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    public CompanionConfig getConfig() { return config; }
    public CommsHealthManager getHealth() { return health; }

    public void onPermissionsUpdated() {
        if (health != null) {
            health.onPermissionsUpdated();
        }
    }

    public void onConfigUpdated() {
        workerPool.execute(new Runnable() {
            @Override
            public void run() {
                scanCarWifiFallback("config_updated");
                if (cm != null) {
                    try {
                        Network active = cm.getActiveNetwork();
                        if (active != null) {
                            NetworkCapabilities nc = cm.getNetworkCapabilities(active);
                            if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                                evaluateWifi(active, cm.getLinkProperties(active), "config_updated");
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            }
        });
    }
    public LogRelayEngine getLogRelay() { return logRelay; }
    public OtaRelayEngine getOtaRelay() { return otaRelay; }

    @Override public Network getActiveWifiNetwork() { return onCarAp ? carWifiNet : homeWifiNet; }
    @Override public boolean isOnCarAp() { return onCarAp; }
    @Override public boolean isOnHomeLan() { return onHomeLan; }
    @Override public String getWifiIpv4() { return activeWifiIpv4; }
    @Override public String getCarApDetectionMode() { return carApDetectionMode; }
    @Override public String getDiscoveredLaptopHost() { return discoveredLaptopHost; }
    @Override public int getDiscoveredLaptopPort() { return discoveredLaptopPort; }

    public JSONObject buildCombinedStatusJson() {
        JSONObject j = new JSONObject();
        try {
            j.put("ok", true);
            j.put("service", "my16ada-companion");
            j.put("version", "1.0.1");
            j.put("ipc_port", IPC_PORT);
            j.put("config", config.toPublicJson());
            j.put("health", health.buildHealthStatusJson());
            j.put("logs", logRelay.buildStatusJson());
            j.put("ota", otaRelay.buildStatusJson());
        } catch (Throwable ignored) {}
        return j;
    }

    private void startForegroundCompat(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel chan = new NotificationChannel(
                    CHANNEL_ID, "MY16ADA Car Companion", NotificationManager.IMPORTANCE_LOW);
            chan.setDescription("Hands-Free & Android Auto health auto-heal, redundant OTA, and opt-in log relay");
            chan.setShowBadge(false);
            nm.createNotificationChannel(chan);
        }
        Intent launch = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, launch,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        Notification notif = b
                .setContentTitle("MY16ADA Car Companion")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            int types = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    && checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)
                            == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
            }
            startForeground(NOTIF_ID, notif, types);
        } else {
            startForeground(NOTIF_ID, notif);
        }
    }

    private void registerWifiMonitor() {
        if (cm == null) return;
        try {
            NetworkRequest req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build();
            wifiCallback = createWifiNetworkCallback("std_cb");
            cm.registerNetworkCallback(req, wifiCallback);

            // Android 13 local/ephemeral APs (such as Gearhead WifiNetworkSpecifier HondaAA-5G4)
            // lack NET_CAPABILITY_TRUSTED and/or NET_CAPABILITY_NOT_RESTRICTED. Register a second
            // relaxed listener in a guarded try/catch so restricted/untrusted Wi-Fi triggers too.
            try {
                NetworkRequest localReq = new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .removeCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED)
                        .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
                        .build();
                localWifiCallback = createWifiNetworkCallback("local_cb");
                cm.registerNetworkCallback(localReq, localWifiCallback);
            } catch (Throwable t) {
                Log.i(TAG, "Relaxed local Wi-Fi callback unavailable on this Android build ("
                        + t.getClass().getSimpleName() + "); using interface fallback");
                localWifiCallback = null;
            }

            Network cur = cm.getActiveNetwork();
            if (cur != null) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(cur);
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    evaluateWifi(cur, cm.getLinkProperties(cur), "initial");
                }
            }
            scanCarWifiFallback("startup");
        } catch (Throwable t) {
            Log.e(TAG, "registerWifiMonitor error", t);
        }
    }

    private ConnectivityManager.NetworkCallback createWifiNetworkCallback(final String tag) {
        return new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                evaluateWifi(network, null, tag + "_available");
            }

            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties lp) {
                evaluateWifi(network, lp, tag + "_link_changed");
            }

            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                if (onCarAp && network.equals(carWifiNet)) {
                    int[] metrics = extractWifiMetrics(caps);
                    health.updateCarWifiMetrics(metrics[0], metrics[1]);
                }
            }

            @Override
            public void onLost(Network network) {
                if (network.equals(carWifiNet)) {
                    carWifiNet = null;
                    if (onCarAp) {
                        onCarAp = false;
                        carApDetectionMode = "none";
                        if (!onHomeLan) activeWifiIpv4 = "";
                        cancelCarTasks();
                        health.onCarApLost();
                    }
                }
                if (network.equals(homeWifiNet)) {
                    homeWifiNet = null;
                    if (onHomeLan) {
                        onHomeLan = false;
                        if (!onCarAp) activeWifiIpv4 = "";
                        cancelHomeTasks();
                        stopNsdDiscovery();
                    }
                }
            }
        };
    }

    private void unregisterWifiMonitor() {
        if (cm != null && wifiCallback != null) {
            try { cm.unregisterNetworkCallback(wifiCallback); } catch (Throwable ignored) {}
            wifiCallback = null;
        }
        if (cm != null && localWifiCallback != null) {
            try { cm.unregisterNetworkCallback(localWifiCallback); } catch (Throwable ignored) {}
            localWifiCallback = null;
        }
    }

    private void evaluateWifi(Network net, LinkProperties lpIn, String reason) {
        LinkProperties lp = lpIn != null ? lpIn : cm.getLinkProperties(net);
        String ipv4 = "";
        if (lp != null) {
            for (LinkAddress la : lp.getLinkAddresses()) {
                if (la.getAddress() instanceof Inet4Address && !la.getAddress().isLoopbackAddress()) {
                    ipv4 = la.getAddress().getHostAddress();
                    break;
                }
            }
        }
        if (ipv4 == null || ipv4.isEmpty()) return;

        CompanionConfig.Secrets s = config.loadSecrets();
        String carPrefix = ipv4SubnetPrefix(s.headunitApHost);
        String homeAnchor = !s.haosHost.isEmpty() ? s.haosHost : s.laptopHost;
        String homePrefix = ipv4SubnetPrefix(homeAnchor);

        boolean isCar = !carPrefix.isEmpty() && ipv4.startsWith(carPrefix);
        boolean isHome = !isCar && (!homePrefix.isEmpty() ? ipv4.startsWith(homePrefix) : isPrivateIpv4(ipv4));

        Log.i(TAG, "Wi-Fi " + reason + ": ip=" + ipv4 + " isCar=" + isCar + " isHome=" + isHome);

        if (isCar) {
            boolean wasCar = onCarAp;
            carWifiNet = net;
            activeWifiIpv4 = ipv4;
            onCarAp = true;
            onHomeLan = false;
            carApDetectionMode = "network_callback";
            sawCarSessionSincePull = true;
            int[] metrics = extractWifiMetrics(cm.getNetworkCapabilities(net));
            health.onCarApDetected(net, metrics[0], metrics[1]);
            if (!wasCar) {
                stopNsdDiscovery();
                cancelHomeTasks();
                scheduleCarApTasks();
            }
            return;
        }

        if (isHome) {
            boolean wasHome = onHomeLan;
            homeWifiNet = net;
            activeWifiIpv4 = ipv4;
            onHomeLan = true;
            if (onCarAp && (carWifiNet == null || net.equals(carWifiNet))) {
                carWifiNet = null;
                onCarAp = false;
                carApDetectionMode = "none";
                cancelCarTasks();
                health.onCarApLost();
            }
            if (!wasHome) {
                startNsdDiscovery();
                scheduleHomeLanTasks();
                if (pendingPostDrivePull && config.isAutoLogCollectionEnabled()) {
                    scheduleDrivewayPostDrivePull("home_wifi_return");
                }
            } else if (!nsdDiscovering) {
                startNsdDiscovery();
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void scanCarWifiFallback(String reason) {
        try {
            CompanionConfig.Secrets s = config.loadSecrets();
            String carPrefix = ipv4SubnetPrefix(s.headunitApHost);
            if (carPrefix.isEmpty()) return;

            // Pass 1: inspect ConnectivityManager.getAllNetworks() for a Network matching carPrefix.
            if (cm != null) {
                try {
                    Network[] nets = cm.getAllNetworks();
                    if (nets != null) {
                        for (Network n : nets) {
                            LinkProperties lp = cm.getLinkProperties(n);
                            if (lp == null) continue;
                            for (LinkAddress la : lp.getLinkAddresses()) {
                                if (la.getAddress() instanceof Inet4Address
                                        && !la.getAddress().isLoopbackAddress()) {
                                    String ip = la.getAddress().getHostAddress();
                                    if (ip != null && ip.startsWith(carPrefix)) {
                                        evaluateWifi(n, lp, "scan_all_nets_" + reason);
                                        return;
                                    }
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }

            // Pass 2: inspect Linux NetworkInterfaces directly for 192.168.49.x (visible even when
            // Android 13 scopes Gearhead's ephemeral WifiNetworkSpecifier NetworkCallback to Gearhead).
            String foundCarIp = "";
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (nif == null || !nif.isUp() || nif.isLoopback()) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        if (ip != null && ip.startsWith(carPrefix)) {
                            foundCarIp = ip;
                            break;
                        }
                    }
                }
                if (!foundCarIp.isEmpty()) break;
            }

            if (!foundCarIp.isEmpty()) {
                boolean wasCar = onCarAp;
                activeWifiIpv4 = foundCarIp;
                onCarAp = true;
                carApDetectionMode = (carWifiNet != null) ? "network_callback" : "iface_fallback";
                sawCarSessionSincePull = true;
                health.onCarApDetected(carWifiNet, 0, 0);
                if (!wasCar) {
                    Log.i(TAG, "Car 5 GHz AP detected via " + carApDetectionMode + " (" + reason + ", ip=" + foundCarIp + ")");
                    stopNsdDiscovery();
                    cancelHomeTasks();
                    scheduleCarApTasks();
                }
            } else if (onCarAp && carWifiNet == null) {
                onCarAp = false;
                carApDetectionMode = "none";
                if (!onHomeLan) activeWifiIpv4 = "";
                cancelCarTasks();
                health.onCarApLost();
            }
        } catch (Throwable t) {
            Log.w(TAG, "scanCarWifiFallback warning (" + reason + "): " + t.getMessage());
        }
    }

    private void scheduleDrivewayPostDrivePull(final String reason) {
        if (postDrivePullTask != null) {
            postDrivePullTask.cancel(false);
            postDrivePullTask = null;
        }
        postDrivePullTask = sched.schedule(new Runnable() {
            @Override
            public void run() {
                if (!onHomeLan || !pendingPostDrivePull || !config.isAutoLogCollectionEnabled()) return;
                JSONObject res = logRelay.pullFromHeadUnit(null, null, "driveway_" + reason, false);
                if (res != null && res.optBoolean("ok", false)) {
                    sawCarSessionSincePull = false;
                    pendingPostDrivePull = false;
                    logRelay.pushUnsyncedBundles(false, "driveway_post_pull");
                }
            }
        }, 8L, TimeUnit.SECONDS);
    }

    private static int[] extractWifiMetrics(NetworkCapabilities caps) {
        int rssi = 0;
        int mbps = 0;
        if (caps != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                TransportInfo ti = caps.getTransportInfo();
                if (ti instanceof WifiInfo) {
                    WifiInfo wi = (WifiInfo) ti;
                    rssi = wi.getRssi();
                    mbps = wi.getLinkSpeed();
                }
            } catch (Throwable ignored) {}
        }
        return new int[]{rssi, mbps};
    }

    private void scheduleCarApTasks() {
        cancelCarTasks();
        // Requirement #3: Redundant Phone OTA is EXEMPT from log opt-out, grace period, and log throttling!
        // Wait only 6 s for Wi-Fi/DHCP settle, then check live /api/ota/status and push if not yet updated.
        carOtaTask = sched.schedule(new Runnable() {
            @Override
            public void run() {
                if (onCarAp) {
                    otaRelay.checkAndPushToCar(null, null, "car_ap_connect_exempt");
                }
            }
        }, 6L, TimeUnit.SECONDS);

        // Automated log collection checks every 60 s, strictly gated by:
        //   1) opt-out default (OFF unless enabled by user)
        //   2) adjustable car connection grace period (default 30 s)
        //   3) CommsHealthManager priority gate (call/audio/RTT/RSSI/AA healthy)
        final long periodSec = Math.max(60, config.loadSecrets().periodicLogSec);
        final long initialDelay = Math.max(5L, config.getCarGracePeriodSec() + 3L);
        carLogTask = sched.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                scanCarWifiFallback("car_periodic");
                if (!onCarAp) return;
                if (!config.isAutoLogCollectionEnabled()) return;
                JSONObject r = logRelay.pullFromHeadUnit(null, null, "car_ap_auto", false);
                if (r != null && r.optBoolean("ok", false)) {
                    sawCarSessionSincePull = false;
                    pendingPostDrivePull = false;
                }
            }
        }, initialDelay, periodSec, TimeUnit.SECONDS);
    }

    private void scheduleHomeLanTasks() {
        cancelHomeTasks();
        homeSyncTask = sched.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                if (!onHomeLan) return;
                if (logRelay.countUnsynced() > 0) {
                    logRelay.pushUnsyncedBundles(false, "home_wifi_auto");
                }
                otaRelay.syncWithHomeNetwork("home_wifi_auto");
            }
        }, 3L, 15L * 60L, TimeUnit.SECONDS);
    }

    private void cancelCarTasks() {
        if (carOtaTask != null) { carOtaTask.cancel(false); carOtaTask = null; }
        if (carLogTask != null) { carLogTask.cancel(false); carLogTask = null; }
    }

    private void cancelHomeTasks() {
        if (homeSyncTask != null) { homeSyncTask.cancel(false); homeSyncTask = null; }
        if (postDrivePullTask != null) { postDrivePullTask.cancel(false); postDrivePullTask = null; }
    }

    private void cancelAllScheduledTasks() {
        cancelCarTasks();
        cancelHomeTasks();
    }

    private void startNsdDiscovery() {
        if (nsdManager == null || nsdDiscovering) return;
        try {
            nsdListener = new NsdManager.DiscoveryListener() {
                @Override public void onStartDiscoveryFailed(String st, int err) { nsdDiscovering = false; }
                @Override public void onStopDiscoveryFailed(String st, int err) { nsdDiscovering = false; }
                @Override public void onDiscoveryStarted(String st) { nsdDiscovering = true; }
                @Override public void onDiscoveryStopped(String st) { nsdDiscovering = false; }

                @Override
                public void onServiceFound(NsdServiceInfo info) {
                    if (info.getServiceType() != null && info.getServiceType().contains("my16ada-log")) {
                        try {
                            @SuppressWarnings("deprecation")
                            NsdManager.ResolveListener rl = new NsdManager.ResolveListener() {
                                @Override public void onResolveFailed(NsdServiceInfo si, int err) {}
                                @Override
                                public void onServiceResolved(NsdServiceInfo si) {
                                    @SuppressWarnings("deprecation")
                                    InetAddress host = si.getHost();
                                    if (host != null && host.getHostAddress() != null) {
                                        discoveredLaptopHost = host.getHostAddress();
                                        discoveredLaptopPort = si.getPort();
                                        Log.i(TAG, "NSD resolved laptop receiver: " + discoveredLaptopHost + ":" + discoveredLaptopPort);
                                        if (logRelay.countUnsynced() > 0) {
                                            workerPool.execute(new Runnable() {
                                                @Override public void run() {
                                                    logRelay.pushUnsyncedBundles(false, "nsd_laptop_found");
                                                }
                                            });
                                        }
                                    }
                                }
                            };
                            nsdManager.resolveService(info, rl);
                        } catch (Throwable ignored) {}
                    }
                }

                @Override
                public void onServiceLost(NsdServiceInfo info) {
                    if (info.getServiceType() != null && info.getServiceType().contains("my16ada-log")) {
                        discoveredLaptopHost = "";
                    }
                }
            };
            nsdManager.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, nsdListener);
        } catch (Throwable t) {
            Log.w(TAG, "NSD start error: " + t.getMessage());
        }
    }

    private void stopNsdDiscovery() {
        if (nsdManager != null && nsdListener != null) {
            try { nsdManager.stopServiceDiscovery(nsdListener); } catch (Throwable ignored) {}
            nsdListener = null;
        }
        nsdDiscovering = false;
    }

    // =========================================================================
    // LOOPBACK HTTP JSON IPC (127.0.0.1:8767) FOR LOCAL AUTOMATION BRIDGE
    // =========================================================================
    private void startIpcServer() {
        if (ipcRunning) return;
        ipcRunning = true;
        workerPool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    ServerSocket ss = new ServerSocket();
                    ss.setReuseAddress(true);
                    ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), IPC_PORT), 16);
                    ipcSocket = ss;
                    while (ipcRunning && !ss.isClosed()) {
                        final Socket client = ss.accept();
                        workerPool.execute(new Runnable() {
                            @Override public void run() { handleIpcClient(client); }
                        });
                    }
                } catch (Throwable t) {
                    if (ipcRunning) Log.e(TAG, "IPC server error", t);
                }
            }
        });
    }

    private void handleIpcClient(Socket sock) {
        try {
            sock.setSoTimeout(30_000);
            InputStream in = sock.getInputStream();
            OutputStream out = sock.getOutputStream();
            String reqLine = readLine(in);
            if (reqLine == null || reqLine.isEmpty()) return;
            String[] parts = reqLine.split(" ");
            String method = parts.length > 0 ? parts[0].toUpperCase(Locale.US) : "GET";
            String path = parts.length > 1 ? parts[1].split("\\?", 2)[0] : "/";

            Map<String, String> headers = new HashMap<String, String>();
            String h;
            while ((h = readLine(in)) != null && !h.isEmpty()) {
                int c = h.indexOf(':');
                if (c > 0) headers.put(h.substring(0, c).trim().toLowerCase(Locale.US), h.substring(c + 1).trim());
            }
            int contentLen = 0;
            if (headers.containsKey("content-length")) {
                try { contentLen = Integer.parseInt(headers.get("content-length")); } catch (Throwable ignored) {}
            }
            String bodyStr = "";
            if (contentLen > 0 && contentLen < 256 * 1024) {
                byte[] buf = new byte[contentLen];
                int off = 0;
                while (off < contentLen) {
                    int n = in.read(buf, off, contentLen - off);
                    if (n <= 0) break;
                    off += n;
                }
                bodyStr = new String(buf, 0, off, StandardCharsets.UTF_8);
            }
            JSONObject reqBody = bodyStr.trim().startsWith("{") ? new JSONObject(bodyStr) : new JSONObject();

            JSONObject resp;
            if ("/status".equals(path)) {
                resp = buildCombinedStatusJson();
            } else if ("/health".equals(path)) {
                resp = health.buildHealthStatusJson();
            } else if ("/health/probe".equals(path)) {
                resp = health.runHeadUnitHealthProbe(true);
            } else if ("/health/test-sco".equals(path)) {
                resp = health.triggerManualScoHealTest();
            } else if ("/health/clear-comm-device".equals(path)) {
                boolean cleared = health.clearOwnCommDeviceReservation("ipc_manual");
                resp = health.buildHealthStatusJson().put("cleared_own_comm_device", cleared);
            } else if ("/config".equals(path) && "POST".equals(method)) {
                resp = config.applyConfigPatch(reqBody);
            } else if ("/config".equals(path)) {
                resp = config.toPublicJson();
            } else if ("/logs/status".equals(path)) {
                resp = logRelay.buildStatusJson();
            } else if ("/logs/pull".equals(path)) {
                scanCarWifiFallback("ipc_pull");
                String host = reqBody.optString("host", "").trim();
                Integer port = reqBody.has("port") ? reqBody.optInt("port") : null;
                String trig = reqBody.optString("trigger", "mcp_manual");
                boolean manual = reqBody.optBoolean("manual", true);
                resp = logRelay.pullFromHeadUnit(host.isEmpty() ? null : host, port, trig, manual);
            } else if ("/logs/push".equals(path)) {
                resp = logRelay.pushUnsyncedBundles(reqBody.optBoolean("force_all", false), "mcp_manual");
            } else if ("/logs/excerpt".equals(path)) {
                String bn = reqBody.optString("bundle_name", "");
                resp = logRelay.extractTriageExcerptJson(bn.isEmpty() ? null : bn, 5400);
            } else if ("/ota/status".equals(path)) {
                resp = otaRelay.buildStatusJson();
            } else if ("/ota/sync-home".equals(path)) {
                resp = otaRelay.syncWithHomeNetwork("mcp_manual");
            } else if ("/ota/push-car".equals(path)) {
                scanCarWifiFallback("ipc_ota");
                String host = reqBody.optString("host", "").trim();
                Integer port = reqBody.has("port") ? reqBody.optInt("port") : null;
                resp = otaRelay.checkAndPushToCar(host.isEmpty() ? null : host, port, "mcp_manual");
            } else {
                writeHttpJson(out, 404, new JSONObject().put("ok", false).put("error", "not_found"));
                return;
            }
            writeHttpJson(out, 200, resp);
        } catch (Throwable t) {
            Log.w(TAG, "IPC handler error: " + t.getMessage());
        } finally {
            try { sock.close(); } catch (Throwable ignored) {}
        }
    }

    private static String ipv4SubnetPrefix(String host) {
        if (host == null || host.isEmpty()) return "";
        int dot = host.lastIndexOf('.');
        return dot > 0 ? host.substring(0, dot + 1) : "";
    }

    private static boolean isPrivateIpv4(String ip) {
        if (ip == null) return false;
        if (ip.startsWith("192.168.") || ip.startsWith("10.")) return true;
        if (ip.startsWith("172.")) {
            int dot2 = ip.indexOf('.', 4);
            if (dot2 > 4) {
                try {
                    int b = Integer.parseInt(ip.substring(4, dot2));
                    return b >= 16 && b <= 31;
                } catch (NumberFormatException ignored) {}
            }
        }
        return false;
    }

    private static String readLine(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(128);
        boolean saw = false;
        while (bos.size() < 4096) {
            int b = in.read();
            if (b == -1) return saw ? bos.toString("ISO-8859-1") : null;
            saw = true;
            if (b == '\n') break;
            if (b != '\r') bos.write(b);
        }
        return bos.toString("ISO-8859-1");
    }

    private static void writeHttpJson(OutputStream out, int code, JSONObject obj) throws Exception {
        byte[] body = obj.toString(2).getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + code + (code == 200 ? " OK" : " Error") + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }
}
