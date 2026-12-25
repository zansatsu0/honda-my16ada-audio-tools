package io.github.zansatsu0.carplay;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.util.Log;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.UUID;

/**
 * Gate 1 & Phase 2 Bootstrap: Registers Apple's Wireless CarPlay iAP2 UUID
 * (00000000-deca-fade-deca-deafdecacafe) in MY16ADA's Bluedroid SDP & EIR via
 * standard Android RFCOMM server socket (zero root required) and listens for
 * incoming iPhone iAP2 link-detect sequences (FF 55 02 00 EE 10).
 */
public final class CarPlayBtBootstrap {

    private static final String TAG = "CarPlay-Gate";

    public static final UUID CARPLAY_IAP2_UUID =
            UUID.fromString("00000000-deca-fade-deca-deafdecacafe");
    public static final String SERVICE_NAME = "Wireless iAP";

    private static final byte[] IAP2_DETECT = new byte[]{
            (byte) 0xFF, 0x55, 0x02, 0x00, (byte) 0xEE, 0x10
    };

    public interface Listener {
        void onBtStateChanged();
    }

    private final Listener listener;
    private volatile boolean running = false;
    private BluetoothServerSocket serverSocket;
    private Thread acceptThread;
    private volatile String statusSummary = "Stopped";
    private volatile String localBtName = "";
    private volatile String localBtMac = "";
    private volatile String lastClientEvent = "None";

    public CarPlayBtBootstrap(Listener listener) {
        this.listener = listener;
        refreshAdapterInfo();
    }

    public void refreshAdapterInfo() {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null) {
                localBtName = safe(adapter.getName());
                localBtMac = safe(adapter.getAddress());
            }
        } catch (Throwable t) {
            Log.w(TAG, "Adapter info read failed", t);
        }
    }

    public synchronized boolean start() {
        refreshAdapterInfo();
        if (running && serverSocket != null) {
            return true;
        }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            statusSummary = "FAIL: No BluetoothAdapter";
            notifyChanged();
            return false;
        }
        boolean autoEnabledBt = false;
        if (!adapter.isEnabled()) {
            Log.i(TAG, "BluetoothAdapter disabled (e.g. suppressed by active AA); calling adapter.enable()...");
            try {
                adapter.enable();
                for (int i = 0; i < 35; i++) {
                    Thread.sleep(200L);
                    if (adapter.isEnabled()) {
                        autoEnabledBt = true;
                        break;
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "adapter.enable() wait failed: " + t.getMessage());
            }
            refreshAdapterInfo();
        }
        if (!adapter.isEnabled()) {
            statusSummary = "FAIL: BluetoothAdapter remained disabled after enable()";
            notifyChanged();
            return false;
        }
        try {
            serverSocket = adapter.listenUsingRfcommWithServiceRecord(SERVICE_NAME, CARPLAY_IAP2_UUID);
            running = true;
            statusSummary = "PASS — Listening RFCOMM + BlueZ SDP/EIR UUID " + CARPLAY_IAP2_UUID
                    + " on " + localBtName + " (" + localBtMac + ")"
                    + (autoEnabledBt ? " [auto-enabled BT]" : "");
            Log.i(TAG, statusSummary);
            acceptThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    acceptLoop();
                }
            }, "carplay-bt-rfcomm");
            acceptThread.setDaemon(true);
            acceptThread.start();
            notifyChanged();
            return true;
        } catch (Throwable t) {
            running = false;
            statusSummary = "FAIL: listenUsingRfcomm failed: " + t.getClass().getSimpleName()
                    + ": " + t.getMessage();
            Log.e(TAG, statusSummary, t);
            notifyChanged();
            return false;
        }
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (Throwable ignored) {}
            serverSocket = null;
        }
        statusSummary = "Stopped (" + localBtName + " " + localBtMac + ")";
        notifyChanged();
    }

    public boolean isRunning() {
        return running;
    }

    public String getStatusSummary() {
        return statusSummary;
    }

    public String getLocalBtMac() {
        refreshAdapterInfo();
        return localBtMac;
    }

    public String getLocalBtName() {
        refreshAdapterInfo();
        return localBtName;
    }

    public String getLastClientEvent() {
        return lastClientEvent;
    }

    private void acceptLoop() {
        while (running) {
            BluetoothServerSocket srv = serverSocket;
            if (srv == null) break;
            BluetoothSocket sock = null;
            try {
                sock = srv.accept();
                if (sock != null) {
                    handleIncomingClient(sock);
                }
            } catch (Throwable t) {
                if (running) {
                    Log.w(TAG, "RFCOMM accept interrupted: " + t.getMessage());
                }
                if (sock != null) {
                    try { sock.close(); } catch (Throwable ignored) {}
                }
                break;
            }
        }
    }

    private void handleIncomingClient(final BluetoothSocket sock) {
        BluetoothDevice dev = sock.getRemoteDevice();
        final String peer = (dev != null)
                ? (safe(dev.getName()) + " [" + safe(dev.getAddress()) + "]")
                : "unknown";
        lastClientEvent = "Connected from " + peer;
        Log.i(TAG, "Incoming CarPlay RFCOMM connection: " + peer);
        notifyChanged();

        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    InputStream in = sock.getInputStream();
                    OutputStream out = sock.getOutputStream();
                    byte[] buf = new byte[256];
                    int n = in.read(buf);
                    if (n > 0) {
                        byte[] rx = new byte[n];
                        System.arraycopy(buf, 0, rx, 0, n);
                        String hex = MfiAuthBridge.bytesToHex(rx);
                        Log.i(TAG, "RFCOMM RX (" + n + "B) from " + peer + ": " + hex);
                        lastClientEvent = "RX " + n + "B from " + peer + ": " + hex;
                        if (startsWithDetect(rx)) {
                            out.write(IAP2_DETECT);
                            out.flush();
                            lastClientEvent += " -> Echoed iAP2 Detect (FF550200EE10)";
                            Log.i(TAG, "Echoed iAP2 Detect to " + peer);
                        }
                        notifyChanged();
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Client session ended (" + peer + "): " + t.getMessage());
                } finally {
                    try { sock.close(); } catch (Throwable ignored) {}
                }
            }
        }, "carplay-iap2-peer");
        worker.setDaemon(true);
        worker.start();
    }

    private static boolean startsWithDetect(byte[] rx) {
        if (rx == null || rx.length < IAP2_DETECT.length) return false;
        for (int i = 0; i < IAP2_DETECT.length; i++) {
            if (rx[i] != IAP2_DETECT[i]) return false;
        }
        return true;
    }

    private void notifyChanged() {
        if (listener != null) {
            try { listener.onBtStateChanged(); } catch (Throwable ignored) {}
        }
    }

    private static String safe(String s) {
        return s != null ? s : "";
    }

    public String formatGateReport() {
        return String.format(Locale.US,
                "Gate 1 [BT CarPlay Bootstrap]: %s | Local=%s (%s) | Peer=%s",
                statusSummary, localBtName, localBtMac, lastClientEvent);
    }
}
