package io.github.zansatsu0.hondadsp;

import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Native Android Auto Wireless Bluetooth Classic RFCOMM Bootstrapper (Zero Phone App / Zero Shizuku).
 *
 * Hosts the official Head-Unit Wireless Projection Protocol (WPP) RFCOMM server on UUID
 * 4de17a00-52cb-11e6-bdf4-0800200c9a66:
 *   - Frame format: [u16_be payload_len][u16_be msg_id][protobuf payload]
 *   - MSG_WIFI_START_REQUEST   (1): HU -> Phone { ip_address="192.168.49.1", port=5288 }
 *   - MSG_WIFI_INFO_REQUEST    (2): Phone -> HU
 *   - MSG_WIFI_INFO_RESPONSE   (3): HU -> Phone { ssid, key, bssid, WPA2_PERSONAL=8, DYNAMIC=1 }
 *   - MSG_WIFI_VERSION_REQUEST (4) / RESPONSE (5)
 *   - MSG_WIFI_CONNECT_STATUS  (6): Phone -> HU
 *   - MSG_WIFI_START_RESPONSE  (7): Phone -> HU
 *
 * Avoids outbound 4de17a00 polling (phones never host a 4de17a00 server, and paging absent
 * bonded devices ties up MY16ADA's WL18xxQ Bluetooth baseband). Instead, keeps the passive
 * 4de17a00 RFCOMM server completely unobstructed and nudges ONLY the currently connected
 * Android phone via fetchUuidsWithSdp() + a brief HSP_AG (00001112) poke when requested.
 */
public final class AaWirelessBtBootstrap {

    private static final String TAG = "WAA-BT";

    public static final UUID AA_WIRELESS_UUID =
            UUID.fromString("4de17a00-52cb-11e6-bdf4-0800200c9a66");
    private static final UUID HSP_AG_UUID =
            UUID.fromString("00001112-0000-1000-8000-00805f9b34fb");
    private static final String SDP_NAME = "AndroidAuto";

    private static final int MSG_WIFI_START_REQUEST = 1;
    private static final int MSG_WIFI_INFO_REQUEST = 2;
    private static final int MSG_WIFI_INFO_RESPONSE = 3;
    private static final int MSG_WIFI_VERSION_REQUEST = 4;
    private static final int MSG_WIFI_VERSION_RESPONSE = 5;
    private static final int MSG_WIFI_CONNECT_STATUS = 6;
    private static final int MSG_WIFI_START_RESPONSE = 7;

    private static final int SECURITY_WPA2_PERSONAL = 8;
    private static final int AP_TYPE_DYNAMIC = 1;

    private static final long NUDGE_COOLDOWN_MS = 15000L;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    public interface CredentialProvider {
        boolean isApReady();
        boolean isTcpSessionActive();
        String getApIp();
        int getTcpPort();
        String getSsid();
        String getPassphrase();
        String getBssidUpper();
        void onBtStateChanged(String btStatus);
    }

    private final Context appCtx;
    private final CredentialProvider provider;
    private final Map<String, Long> lastNudgeByMac = new ConcurrentHashMap<String, Long>();
    private final Object wppSessionLock = new Object();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile boolean running = false;
    private volatile String statusText = "BT Bootstrap OFF";
    private volatile BluetoothA2dp a2dpProxy;
    private volatile BluetoothDevice lastConnectedAndroid;
    private volatile BluetoothSocket activeWppSocket;
    private volatile DataOutputStream activeWppOut;
    private volatile BluetoothServerSocket serverSocket;
    private Thread acceptThread;
    private boolean receiverRegistered = false;

    private final BluetoothProfile.ServiceListener profileListener = new BluetoothProfile.ServiceListener() {
        @Override
        public void onServiceConnected(int profile, BluetoothProfile proxy) {
            if (profile == BluetoothProfile.A2DP && proxy instanceof BluetoothA2dp) {
                a2dpProxy = (BluetoothA2dp) proxy;
            }
        }

        @Override
        public void onServiceDisconnected(int profile) {
            if (profile == BluetoothProfile.A2DP) {
                a2dpProxy = null;
            }
        }
    };

    private final BroadcastReceiver btEventReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!running || intent == null || intent.getAction() == null) return;
            String act = intent.getAction();
            BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (dev == null || isAppleDevice(dev)) return;

            if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(act)) {
                lastConnectedAndroid = dev;
                Log.i(TAG, "BT ACL connected: " + safeDev(dev) + " -> scheduling SDP/HSP nudge");
                nudgeDeviceAsync(dev, 2000L, false);
            } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(act)) {
                BluetoothDevice cur = lastConnectedAndroid;
                if (cur != null && dev.getAddress() != null && dev.getAddress().equals(cur.getAddress())) {
                    lastConnectedAndroid = null;
                }
            } else if ("android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED".equals(act)
                    || "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED".equals(act)
                    || "com.mitsubishielectric.ada.appservice.hft.ACTION_HFT_BLUETOOTH_CONNECTION_STATE_CHANGED".equals(act)) {
                int st = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                if (st == BluetoothProfile.STATE_CONNECTED || st == -1) {
                    lastConnectedAndroid = dev;
                    Log.i(TAG, "BT HFP connected (" + safeDev(dev) + ") -> scheduling SDP/HSP nudge");
                    nudgeDeviceAsync(dev, 1400L, false);
                }
            }
        }
    };

    public AaWirelessBtBootstrap(Context context, CredentialProvider provider) {
        this.appCtx = context.getApplicationContext();
        this.provider = provider;
    }

    public String getStatusText() {
        return statusText;
    }

    public boolean isRunning() {
        return running && serverSocket != null;
    }

    public synchronized boolean start() {
        if (running && serverSocket != null) {
            return true;
        }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            updateStatus("BT unavailable");
            return false;
        }
        if (!adapter.isEnabled()) {
            updateStatus("BT adapter disabled");
            return false;
        }

        try {
            if (a2dpProxy == null) {
                try {
                    adapter.getProfileProxy(appCtx, profileListener, BluetoothProfile.A2DP);
                } catch (Throwable ignored) {}
            }
            serverSocket = adapter.listenUsingRfcommWithServiceRecord(SDP_NAME, AA_WIRELESS_UUID);
            running = true;
            registerBtReceiver();
            updateStatus("BT RFCOMM Ready (SDP 4de17a00)");
            Log.i(TAG, "Listening for native AA Wireless RFCOMM on " + AA_WIRELESS_UUID);

            final BluetoothServerSocket startedSrv = serverSocket;
            acceptThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    acceptLoop(startedSrv);
                }
            }, "WAA-BtAccept");
            acceptThread.setDaemon(true);
            acceptThread.start();
            return true;
        } catch (Throwable t) {
            running = false;
            updateStatus("BT RFCOMM err: " + t.getMessage());
            Log.e(TAG, "listenUsingRfcomm failed", t);
            return false;
        }
    }

    public synchronized void stop() {
        running = false;
        unregisterBtReceiver();
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (Throwable ignored) {}
            serverSocket = null;
        }
        BluetoothSocket clientToClose;
        synchronized (wppSessionLock) {
            clientToClose = activeWppSocket;
            activeWppSocket = null;
            activeWppOut = null;
        }
        closeQuietly(clientToClose);
        BluetoothA2dp proxy = a2dpProxy;
        a2dpProxy = null;
        if (proxy != null) {
            try {
                BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                if (adapter != null) {
                    adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy);
                }
            } catch (Throwable ignored) {}
        }
        updateStatus("BT Bootstrap OFF");
    }

    /**
     * Nudges ONLY the currently connected Android phone (never paging absent bonded devices
     * or iPhones) so Android's Bluetooth stack refreshes HandsFreeLink's SDP table and sees
     * our 4de17a00-52cb-11e6-bdf4-0800200c9a66 server.
     */
    public void kickBondedPhones(final boolean force) {
        if (!running || !provider.isApReady() || provider.isTcpSessionActive()) return;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    List<BluetoothDevice> targets = getActiveAndroidTargets(force);
                    if (targets.isEmpty()) {
                        Log.i(TAG, "kickBondedPhones: no connected Android phone right now (passive 4de17a00 listener ready)");
                        return;
                    }
                    for (BluetoothDevice dev : targets) {
                        if (!running || provider.isTcpSessionActive()) break;
                        nudgeDeviceSync(dev, force);
                    }
                } catch (Throwable ex) {
                    Log.w(TAG, "kickBondedPhones error: " + ex.getMessage());
                }
            }
        }, "WAA-BtKick");
        t.setDaemon(true);
        t.start();
    }

    private List<BluetoothDevice> getActiveAndroidTargets(boolean includeAllAndroidIfManual) {
        List<BluetoothDevice> out = new ArrayList<BluetoothDevice>();
        BluetoothA2dp proxy = a2dpProxy;
        if (proxy != null) {
            try {
                List<BluetoothDevice> conn = proxy.getConnectedDevices();
                if (conn != null) {
                    for (BluetoothDevice d : conn) {
                        if (d != null && !isAppleDevice(d) && !containsDevice(out, d)) {
                            out.add(d);
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        BluetoothDevice recent = lastConnectedAndroid;
        if (recent != null && !isAppleDevice(recent) && !containsDevice(out, recent)) {
            out.add(recent);
        }
        if (out.isEmpty() && includeAllAndroidIfManual) {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null && adapter.isEnabled()) {
                Set<BluetoothDevice> bonded = adapter.getBondedDevices();
                if (bonded != null) {
                    for (BluetoothDevice d : bonded) {
                        if (d != null && !isAppleDevice(d) && !containsDevice(out, d)) {
                            out.add(d);
                        }
                    }
                }
            }
        }
        return out;
    }

    private static boolean containsDevice(List<BluetoothDevice> list, BluetoothDevice cand) {
        String addr = cand.getAddress();
        if (addr == null) return false;
        for (BluetoothDevice d : list) {
            if (addr.equals(d.getAddress())) return true;
        }
        return false;
    }

    private static boolean isAppleDevice(BluetoothDevice dev) {
        String name = dev.getName();
        if (name == null) return false;
        String low = name.toLowerCase(Locale.US);
        return low.contains("iphone") || low.contains("ipad") || low.contains("ipod");
    }

    private void nudgeDeviceAsync(final BluetoothDevice dev, final long delayMs, final boolean force) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                if (delayMs > 0) {
                    try { Thread.sleep(delayMs); } catch (InterruptedException ignored) { return; }
                }
                if (!running || provider.isTcpSessionActive()) return;
                nudgeDeviceSync(dev, force);
            }
        }, "WAA-BtNudge");
        t.setDaemon(true);
        t.start();
    }

    private void nudgeDeviceSync(BluetoothDevice dev, boolean force) {
        if (!provider.isApReady() || provider.isTcpSessionActive() || isAppleDevice(dev)) return;
        String mac = dev.getAddress();
        if (mac == null) return;
        long now = System.currentTimeMillis();
        Long last = lastNudgeByMac.get(mac);
        if (!force && last != null && (now - last.longValue()) < NUDGE_COOLDOWN_MS) {
            return;
        }
        lastNudgeByMac.put(mac, now);

        try {
            dev.fetchUuidsWithSdp();
        } catch (Throwable ignored) {}

        BluetoothSocket hspSock = null;
        try {
            Log.i(TAG, "Nudging connected Android phone via HSP_AG -> " + safeDev(dev));
            hspSock = dev.createRfcommSocketToServiceRecord(HSP_AG_UUID);
            hspSock.connect();
            updateStatus("BT nudged " + safeDev(dev) + " — awaiting AA 4de17a00 connect");
            try { Thread.sleep(350L); } catch (InterruptedException ignored) {}
        } catch (IOException e) {
            Log.d(TAG, "HSP_AG nudge to " + safeDev(dev) + " finished/skipped: " + e.getMessage());
        } catch (Throwable t) {
            Log.w(TAG, "HSP_AG nudge error: " + t.getMessage());
        } finally {
            closeQuietly(hspSock);
        }
    }

    private void acceptLoop(final BluetoothServerSocket mySrv) {
        try {
            while (running) {
                BluetoothServerSocket srv = serverSocket;
                if (srv == null || srv != mySrv) break;
                BluetoothSocket sock = null;
                try {
                    sock = srv.accept();
                    if (sock != null) {
                        final BluetoothSocket clientSock = sock;
                        final String peer = safeDev(sock.getRemoteDevice());
                        Log.i(TAG, "Accepted inbound AA Wireless RFCOMM from " + peer);
                        Thread worker = new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    runWppSession(clientSock, peer);
                                } finally {
                                    closeQuietly(clientSock);
                                }
                            }
                        }, "WAA-BtPeer");
                        worker.setDaemon(true);
                        worker.start();
                    }
                } catch (IOException e) {
                    if (running) {
                        Log.w(TAG, "RFCOMM accept stopped (will auto-rebind on BT/LP0 recovery): " + e.getMessage());
                    }
                    closeQuietly(sock);
                    break;
                }
            }
        } finally {
            synchronized (this) {
                if (serverSocket == mySrv) {
                    try { mySrv.close(); } catch (Throwable ignored) {}
                    serverSocket = null;
                    running = false;
                }
            }
        }
    }

    private void runWppSession(final BluetoothSocket sock, final String peer) {
        DataOutputStream out = null;
        final AtomicBoolean handshakeCompleted = new AtomicBoolean(false);
        Runnable handshakeWatchdog = new Runnable() {
            @Override
            public void run() {
                if (!handshakeCompleted.get() && activeWppSocket == sock) {
                    Log.w(TAG, "WPP pre-handshake 25s timeout (" + peer + ") -> closing stalled RFCOMM socket");
                    closeQuietly(sock);
                }
            }
        };
        try {
            DataInputStream in = new DataInputStream(sock.getInputStream());
            out = new DataOutputStream(sock.getOutputStream());
            BluetoothSocket prevSock;
            synchronized (wppSessionLock) {
                prevSock = (activeWppSocket != sock) ? activeWppSocket : null;
                activeWppSocket = sock;
                activeWppOut = out;
            }
            if (prevSock != null) {
                Log.i(TAG, "Closing superseded WPP RFCOMM socket before new peer " + peer);
                closeQuietly(prevSock);
            }

            updateStatus("BT Handshake with " + peer + "...");
            mainHandler.postDelayed(handshakeWatchdog, 25000L);

            // Gate WPP advertisement behind 5 GHz ap0 + hostapd readiness (prevents phone Wi-Fi status=-11)
            long apWaitDeadline = System.currentTimeMillis() + 6000L;
            while (running && !provider.isApReady() && System.currentTimeMillis() < apWaitDeadline) {
                try { Thread.sleep(150L); } catch (InterruptedException ie) { return; }
            }
            if (!running || !provider.isApReady()) {
                Log.w(TAG, "WPP peer " + peer + " connected while 5 GHz AP not ready after 6000ms -> closing RFCOMM");
                return;
            }

            // Stage 1: Advertise our ready 5 GHz AP TCP endpoint (192.168.49.1:5288)
            sendWifiStartRequest(out);

            long handshakeDeadline = System.currentTimeMillis() + 25000L;
            while (running && (handshakeCompleted.get() || System.currentTimeMillis() < handshakeDeadline)) {
                int len = in.readUnsignedShort();
                int msgId = in.readUnsignedShort();
                if (len > 4096) {
                    Log.w(TAG, "Ignoring oversized WPP frame len=" + len + " msgId=" + msgId);
                    break;
                }
                byte[] payload = new byte[len];
                if (len > 0) {
                    in.readFully(payload);
                }
                Log.i(TAG, "WPP RX from " + peer + ": msgId=" + msgId + " len=" + len);

                if (msgId == MSG_WIFI_INFO_REQUEST) {
                    if (handshakeCompleted.compareAndSet(false, true)) {
                        mainHandler.removeCallbacks(handshakeWatchdog);
                    }
                    sendWifiInfoResponse(out);
                    updateStatus("BT sent 5 GHz creds (" + provider.getSsid() + ") to " + peer);
                } else if (msgId == MSG_WIFI_VERSION_REQUEST) {
                    if (handshakeCompleted.compareAndSet(false, true)) {
                        mainHandler.removeCallbacks(handshakeWatchdog);
                    }
                    sendWifiVersionResponse(out);
                    sendWifiStartRequest(out);
                } else if (msgId == MSG_WIFI_START_RESPONSE) {
                    if (handshakeCompleted.compareAndSet(false, true)) {
                        mainHandler.removeCallbacks(handshakeWatchdog);
                    }
                    int st = readFirstVarintField(payload, 1, 0);
                    Log.i(TAG, "WPP WifiStartResponse status=" + st);
                    updateStatus("BT StartResp(" + st + ") from " + peer);
                } else if (msgId == MSG_WIFI_CONNECT_STATUS) {
                    if (handshakeCompleted.compareAndSet(false, true)) {
                        mainHandler.removeCallbacks(handshakeWatchdog);
                    }
                    int st = readFirstVarintField(payload, 1, 0);
                    Log.i(TAG, "WPP WifiConnectStatus status=" + st + " from " + peer);
                    if (st == 0) {
                        updateStatus("Phone joined 5 GHz AP (" + peer + ") -> WPP channel active");
                    } else {
                        updateStatus("Phone Wi-Fi status=" + st + " (" + peer + ") -> re-advertising AP");
                        if (provider.isApReady() && !provider.isTcpSessionActive()) {
                            sendWifiStartRequest(out);
                        }
                    }
                } else {
                    Log.d(TAG, "Unhandled WPP msgId=" + msgId);
                }
            }
        } catch (IOException e) {
            Log.i(TAG, "WPP RFCOMM session ended (" + peer + "): " + e.getMessage());
        } catch (Throwable t) {
            Log.w(TAG, "WPP RFCOMM session error (" + peer + "): " + t.getMessage());
        } finally {
            mainHandler.removeCallbacks(handshakeWatchdog);
            synchronized (wppSessionLock) {
                if (activeWppOut == out) {
                    activeWppOut = null;
                }
                if (activeWppSocket == sock) {
                    activeWppSocket = null;
                }
            }
        }
    }

    /**
     * Re-sends MSG_WIFI_START_REQUEST over an already-open Gearhead WPP RFCOMM socket
     * if the 5 GHz Wi-Fi TCP projection session drops mid-drive.
     */
    public boolean requestWifiRehandoff() {
        DataOutputStream out = activeWppOut;
        if (out == null || !running || !provider.isApReady()) return false;
        try {
            synchronized (out) {
                sendWifiStartRequest(out);
            }
            Log.i(TAG, "Sent fast WPP MSG_WIFI_START_REQUEST re-handoff over live RFCOMM");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "Fast WPP re-handoff failed: " + t.getMessage());
            return false;
        }
    }

    private void sendWifiStartRequest(DataOutputStream out) throws IOException {
        ByteArrayOutputStream pb = new ByteArrayOutputStream();
        writePbString(pb, 1, provider.getApIp());
        writePbVarint(pb, 2, provider.getTcpPort());
        writeWppFrame(out, MSG_WIFI_START_REQUEST, pb.toByteArray());
        Log.i(TAG, "WPP TX WifiStartRequest(" + provider.getApIp() + ":" + provider.getTcpPort() + ")");
    }

    private void sendWifiInfoResponse(DataOutputStream out) throws IOException {
        ByteArrayOutputStream pb = new ByteArrayOutputStream();
        writePbString(pb, 1, provider.getSsid());
        writePbString(pb, 2, provider.getPassphrase());
        writePbString(pb, 3, provider.getBssidUpper());
        writePbVarint(pb, 4, SECURITY_WPA2_PERSONAL);
        writePbVarint(pb, 5, AP_TYPE_DYNAMIC);
        writeWppFrame(out, MSG_WIFI_INFO_RESPONSE, pb.toByteArray());
        Log.i(TAG, "WPP TX WifiInfoResponse(ssid=" + provider.getSsid()
                + ", bssid=" + provider.getBssidUpper() + ", WPA2_PERSONAL, DYNAMIC)");
    }

    private void sendWifiVersionResponse(DataOutputStream out) throws IOException {
        ByteArrayOutputStream pb = new ByteArrayOutputStream();
        writePbVarint(pb, 1, 1); // major_version
        writePbVarint(pb, 2, 0); // minor_version
        writePbVarint(pb, 3, 0); // status OK
        writeWppFrame(out, MSG_WIFI_VERSION_RESPONSE, pb.toByteArray());
        Log.i(TAG, "WPP TX WifiVersionResponse(1.0, OK)");
    }

    private static void writeWppFrame(DataOutputStream out, int msgId, byte[] payload) throws IOException {
        synchronized (out) {
            out.writeShort(payload.length);
            out.writeShort(msgId);
            if (payload.length > 0) {
                out.write(payload);
            }
            out.flush();
        }
    }

    private static void writePbString(ByteArrayOutputStream out, int fieldNum, String value) throws IOException {
        byte[] bytes = (value != null ? value : "").getBytes(UTF8);
        writeRawVarint(out, (fieldNum << 3) | 2);
        writeRawVarint(out, bytes.length);
        out.write(bytes);
    }

    private static void writePbVarint(ByteArrayOutputStream out, int fieldNum, int value) {
        writeRawVarint(out, (fieldNum << 3));
        writeRawVarint(out, value);
    }

    private static void writeRawVarint(ByteArrayOutputStream out, int v) {
        int u = v;
        while ((u & ~0x7F) != 0) {
            out.write((u & 0x7F) | 0x80);
            u >>>= 7;
        }
        out.write(u & 0x7F);
    }

    private static int readFirstVarintField(byte[] data, int targetField, int defVal) {
        int i = 0;
        while (i < data.length) {
            int tag = 0, shift = 0;
            while (i < data.length && shift < 32) {
                int b = data[i++] & 0xFF;
                tag |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) break;
                shift += 7;
            }
            int field = tag >>> 3;
            int wire = tag & 7;
            if (wire == 0) {
                int val = 0;
                shift = 0;
                while (i < data.length && shift < 32) {
                    int b = data[i++] & 0xFF;
                    val |= (b & 0x7F) << shift;
                    if ((b & 0x80) == 0) break;
                    shift += 7;
                }
                if (field == targetField) return val;
            } else if (wire == 2) {
                int len = 0;
                shift = 0;
                while (i < data.length && shift < 32) {
                    int b = data[i++] & 0xFF;
                    len |= (b & 0x7F) << shift;
                    if ((b & 0x80) == 0) break;
                    shift += 7;
                }
                if (len < 0 || i + len > data.length) break;
                i += len;
            } else if (wire == 5) {
                i += 4;
            } else if (wire == 1) {
                i += 8;
            } else {
                break;
            }
        }
        return defVal;
    }

    private void registerBtReceiver() {
        if (receiverRegistered) return;
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
            f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
            f.addAction("android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED");
            f.addAction("android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED");
            f.addAction("com.mitsubishielectric.ada.appservice.hft.ACTION_HFT_BLUETOOTH_CONNECTION_STATE_CHANGED");
            appCtx.registerReceiver(btEventReceiver, f);
            receiverRegistered = true;
        } catch (Throwable t) {
            Log.w(TAG, "registerBtReceiver failed: " + t.getMessage());
        }
    }

    private void unregisterBtReceiver() {
        if (!receiverRegistered) return;
        try { appCtx.unregisterReceiver(btEventReceiver); } catch (Throwable ignored) {}
        receiverRegistered = false;
    }

    private void updateStatus(String msg) {
        statusText = msg;
        if (provider != null) {
            provider.onBtStateChanged(msg);
        }
    }

    private static String safeDev(BluetoothDevice dev) {
        if (dev == null) return "phone";
        String n = dev.getName();
        return (n != null && n.length() > 0) ? n : dev.getAddress();
    }

    private static void closeQuietly(BluetoothSocket s) {
        if (s == null) return;
        try { s.close(); } catch (Throwable ignored) {}
    }
}
