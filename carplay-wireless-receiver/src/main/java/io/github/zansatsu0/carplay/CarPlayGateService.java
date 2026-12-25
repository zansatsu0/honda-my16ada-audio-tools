package io.github.zansatsu0.carplay;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Environment;
import android.os.IBinder;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Orchestrates Phase 1 Wireless CarPlay Hardware Gates (and holds the live
 * Bluetooth RFCOMM CarPlay SDP/EIR listener open in the background).
 */
public class CarPlayGateService extends Service implements CarPlayBtBootstrap.Listener {

    public static final String TAG = "CarPlay-Gate";

    public static final String ACTION_RUN_PROBES = "io.github.zansatsu0.carplay.ACTION_RUN_PROBES";
    public static final String ACTION_PROBE_MFI = "io.github.zansatsu0.carplay.ACTION_PROBE_MFI";
    public static final String ACTION_BT_SERVER = "io.github.zansatsu0.carplay.ACTION_BT_SERVER";
    public static final String ACTION_QUERY_STATE = "io.github.zansatsu0.carplay.ACTION_QUERY_STATE";
    public static final String ACTION_STATE_UPDATE = "io.github.zansatsu0.carplay.ACTION_STATE_UPDATE";

    public static final String EXTRA_ENABLE = "enable";
    public static final String EXTRA_TIMEOUT_MS = "timeout_ms";
    public static final String EXTRA_REPORT_TEXT = "report_text";
    public static final String EXTRA_BT_RUNNING = "bt_running";
    public static final String EXTRA_GATE1 = "gate1";
    public static final String EXTRA_GATE2 = "gate2";
    public static final String EXTRA_GATE3 = "gate3";
    public static final String EXTRA_GATE4 = "gate4";

    private CarPlayBtBootstrap btBootstrap;
    private volatile CarPlayApConfig.SharedApSnapshot sharedApSnapshot = new CarPlayApConfig.SharedApSnapshot();
    private volatile CarPlayApConfig.ApProbeResult lastApProbe;
    private volatile MediaPipelineProbe.MediaProbeResult lastMediaProbe;
    private volatile MfiAuthBridge.ProbeResult lastMfiProbe = new MfiAuthBridge.ProbeResult();
    private volatile String lastFullReport = "Ready — tap 'Run Non-Root Gates (1-3)' or 'Probe MFi Chip (Root)'";
    private volatile boolean mfiBusy = false;

    private final BroadcastReceiver sharedApReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !CarPlayApConfig.ACTION_WAA_AP_STATE.equals(intent.getAction())) {
                return;
            }
            sharedApSnapshot = CarPlayApConfig.SharedApSnapshot.fromIntent(intent);
            Log.i(TAG, "Received shared ap0 state from honda-dsp-studio: " + sharedApSnapshot.status);
            if (lastApProbe != null && btBootstrap != null) {
                lastApProbe = CarPlayApConfig.probeSharedAp(
                        CarPlayGateService.this, btBootstrap.getLocalBtMac(), sharedApSnapshot);
                rebuildAndPublishReport();
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        btBootstrap = new CarPlayBtBootstrap(this);
        lastMfiProbe.helperVersion = MfiAuthBridge.checkHelperNonRoot(this);
        registerReceiver(sharedApReceiver,
                new IntentFilter(CarPlayApConfig.ACTION_WAA_AP_STATE),
                CarPlayApConfig.PERM_SHARED_AP_STATE,
                null);
        CarPlayApConfig.requestSharedApState(this, false);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_RUN_PROBES.equals(action)) {
            final boolean startBt = intent.getBooleanExtra(EXTRA_ENABLE, true);
            new Thread(new Runnable() {
                @Override
                public void run() {
                    runNonRootGates(startBt);
                }
            }, "carplay-gates-123").start();
        } else if (ACTION_PROBE_MFI.equals(action)) {
            final long timeoutMs = intent.getLongExtra(EXTRA_TIMEOUT_MS, 7000L);
            new Thread(new Runnable() {
                @Override
                public void run() {
                    runRootMfiGate(timeoutMs);
                }
            }, "carplay-gate-4-mfi").start();
        } else if (ACTION_BT_SERVER.equals(action)) {
            boolean enable = intent.getBooleanExtra(EXTRA_ENABLE, true);
            if (enable) {
                btBootstrap.start();
            } else {
                btBootstrap.stop();
            }
            rebuildAndPublishReport();
        } else if (ACTION_QUERY_STATE.equals(action)) {
            broadcastState();
        }
        return START_STICKY;
    }

    private synchronized void runNonRootGates(boolean startBt) {
        Log.i(TAG, "=== Starting Wireless CarPlay Phase 1 Non-Root Gates (1-3) ===");
        if (startBt) {
            btBootstrap.start();
        }
        CarPlayApConfig.requestSharedApState(this, true);
        if (!sharedApSnapshot.received) {
            try { Thread.sleep(1000L); } catch (InterruptedException ignored) {}
        }
        lastApProbe = CarPlayApConfig.probeSharedAp(this, btBootstrap.getLocalBtMac(), sharedApSnapshot);
        Log.i(TAG, "Gate 2 [Shared 5 GHz ap0 + Apple IE]: " + lastApProbe.summary);
        Log.i(TAG, "Gate 2 vendor_elements=" + lastApProbe.vendorElementsHex);

        lastMediaProbe = MediaPipelineProbe.runProbe();
        Log.i(TAG, "Gate 3 [MediaCodec + AudioTrack]: " + lastMediaProbe.summary);

        if (lastMfiProbe.helperVersion == null || lastMfiProbe.helperVersion.length() == 0) {
            lastMfiProbe.helperVersion = MfiAuthBridge.checkHelperNonRoot(this);
        }
        rebuildAndPublishReport();
    }

    private void runRootMfiGate(long timeoutMs) {
        if (mfiBusy) {
            Log.i(TAG, "Gate 4 MFi probe already in progress");
            return;
        }
        mfiBusy = true;
        try {
            Log.i(TAG, "=== Starting Gate 4 Root MFi 2.0C Probe (/dev/i2c-2 @ 0x10, timeout=" + timeoutMs + "ms) ===");
            lastMfiProbe = MfiAuthBridge.probeHardwareWithRoot(this, timeoutMs);
            Log.i(TAG, "Gate 4 [MFi 2.0C]: " + lastMfiProbe.summary);
            for (String ext : lastMfiProbe.extensionLines) {
                Log.i(TAG, "Gate 4 Cert " + ext);
            }
            rebuildAndPublishReport();
        } finally {
            mfiBusy = false;
        }
    }

    private synchronized void rebuildAndPublishReport() {
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        StringBuilder sb = new StringBuilder(2048);
        sb.append("=== Honda MY16ADA Wireless CarPlay Phase 1 Hardware Gate Report ===\n");
        sb.append("Timestamp: ").append(ts).append("\n\n");

        sb.append("[Gate 1] Bluetooth iAP2 Bootstrap (00000000-deca-fade-deca-deafdecacafe)\n");
        sb.append("  Status: ").append(btBootstrap.getStatusSummary()).append("\n");
        sb.append("  Peer Event: ").append(btBootstrap.getLastClientEvent()).append("\n\n");

        sb.append("[Gate 2] Shared 5 GHz Wi-Fi AP (ap0 via honda-dsp-studio / waa_ap0_ctl) + Apple OUI 00:A0:40 IE\n");
        if (lastApProbe != null) {
            sb.append("  Status: ").append(lastApProbe.summary).append("\n");
            sb.append("  Owner: ").append(CarPlayApConfig.OWNER_PACKAGE)
                    .append(" (linked=").append(lastApProbe.sharedOwnerLinked)
                    .append(", ap0Live=").append(lastApProbe.ap0Live).append(")\n");
            sb.append("  Interfaces: ").append(lastApProbe.netIfaces).append("\n");
            sb.append("  Shared AP: ").append(lastApProbe.ssid)
                    .append(" (Ch ").append(lastApProbe.channel)
                    .append(" @ ").append(lastApProbe.apIp)
                    .append(", PSK len=").append(lastApProbe.pskLength).append(")\n");
            sb.append("  Apple Vendor IE (").append(lastApProbe.carPlayIeEnabled ? "ENABLED" : "DISABLED")
                    .append("): ").append(lastApProbe.vendorElementsHex).append("\n\n");
        } else {
            sb.append("  Status: Not run yet\n\n");
        }

        sb.append("[Gate 3] Tegra 3 H.264 800x480 MediaCodec + AudioTrack (-> ViPER4Android)\n");
        if (lastMediaProbe != null) {
            sb.append("  Status: ").append(lastMediaProbe.summary).append("\n");
            sb.append("  AVC Decoders: ").append(lastMediaProbe.avcDecoders).append("\n\n");
        } else {
            sb.append("  Status: Not run yet\n\n");
        }

        sb.append("[Gate 4] On-Board Apple MFi 2.0C Coprocessor (/dev/i2c-2 @ 0x10)\n");
        sb.append("  Helper Binary: ").append(lastMfiProbe.helperVersion).append("\n");
        sb.append("  Status: ").append(lastMfiProbe.summary).append("\n");
        if (lastMfiProbe.status == MfiAuthBridge.Status.PASS) {
            sb.append("  Issuer: ").append(lastMfiProbe.issuerDn).append("\n");
            sb.append("  Serial: ").append(lastMfiProbe.serialHex).append("\n");
            sb.append("  Validity: ").append(lastMfiProbe.validity).append("\n");
            for (String ext : lastMfiProbe.extensionLines) {
                sb.append("  ").append(ext).append("\n");
            }
            if (lastMfiProbe.certificateDer != null) {
                File certOut = new File(getFilesDir(), "mfi_accessory_cert.der");
                writeBytesQuiet(certOut, lastMfiProbe.certificateDer);
                sb.append("  Saved Cert DER: ").append(certOut.getAbsolutePath())
                        .append(" (").append(lastMfiProbe.certificateDer.length).append(" bytes)\n");
            }
        }

        lastFullReport = sb.toString();
        byte[] reportBytes;
        try {
            reportBytes = lastFullReport.getBytes("UTF-8");
        } catch (Exception e) {
            reportBytes = lastFullReport.getBytes();
        }
        writeBytesQuiet(new File(getFilesDir(), "carplay_gate_report.txt"), reportBytes);
        try {
            File extReport = new File(Environment.getExternalStorageDirectory(), "carplay_gate_report.txt");
            writeBytesQuiet(extReport, reportBytes);
        } catch (Throwable ignored) {}

        broadcastState();
    }

    private void broadcastState() {
        Intent u = new Intent(ACTION_STATE_UPDATE);
        u.putExtra(EXTRA_BT_RUNNING, btBootstrap != null && btBootstrap.isRunning());
        u.putExtra(EXTRA_GATE1, btBootstrap != null ? btBootstrap.getStatusSummary() : "--");
        u.putExtra(EXTRA_GATE2, lastApProbe != null ? lastApProbe.summary : "Not run yet");
        u.putExtra(EXTRA_GATE3, lastMediaProbe != null ? lastMediaProbe.summary : "Not run yet");
        u.putExtra(EXTRA_GATE4, lastMfiProbe != null ? lastMfiProbe.summary : "Not run yet");
        u.putExtra(EXTRA_REPORT_TEXT, lastFullReport);
        sendBroadcast(u);
    }

    private static void writeBytesQuiet(File f, byte[] data) {
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(f);
            fos.write(data);
        } catch (Throwable ignored) {
        } finally {
            if (fos != null) {
                try { fos.close(); } catch (Throwable ignored) {}
            }
        }
    }

    @Override
    public void onBtStateChanged() {
        rebuildAndPublishReport();
    }

    @Override
    public void onDestroy() {
        try { unregisterReceiver(sharedApReceiver); } catch (Throwable ignored) {}
        if (btBootstrap != null) {
            btBootstrap.stop();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
