package io.github.zansatsu0.headunitdiag;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private TextView statusView;
    private TextView outputView;
    private Button btnAdbToggle;
    private Button btnWebToggle;

    private DiagHttpServer httpServer;
    private volatile boolean hasRoot = false;
    private volatile boolean adbEnabled = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        httpServer = new DiagHttpServer(this);

        buildUi();
        refreshStatus();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (httpServer != null) {
            httpServer.stop();
        }
        executor.shutdownNow();
    }

    private void buildUi() {
        int pad = dp(14);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#111418"));
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("HeadUnit Wireless Audio Diagnostics");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        statusView = new TextView(this);
        statusView.setText("Checking root, Wi-Fi IP, and ADB status...");
        statusView.setTextColor(Color.parseColor("#B8C4D0"));
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusView.setTypeface(Typeface.MONOSPACE);
        statusView.setBackgroundColor(Color.parseColor("#161B22"));
        statusView.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.topMargin = dp(8);
        statusLp.bottomMargin = dp(10);
        root.addView(statusView, statusLp);

        // Button Row 1: Wireless ADB + Web Console
        LinearLayout row1 = makeRow();
        btnAdbToggle = makeButton("Enable Wireless ADB (5555)", "#1F6FEB");
        btnAdbToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleWirelessAdb();
            }
        });
        row1.addView(btnAdbToggle, weightParams(1f, 0, dp(6)));

        btnWebToggle = makeButton("Start Web Console (:8088)", "#238636");
        btnWebToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleWebServer();
            }
        });
        row1.addView(btnWebToggle, weightParams(1f, dp(6), 0));
        root.addView(row1);

        // Button Row 2: Live Snapshot + Full Diag + Refresh
        LinearLayout row2 = makeRow();
        LinearLayout.LayoutParams row2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        row2Lp.topMargin = dp(8);
        row2Lp.bottomMargin = dp(10);

        Button btnSnap = makeButton("Live Audio Snapshot", "#9E6A03");
        btnSnap.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runLiveSnapshot();
            }
        });
        row2.addView(btnSnap, weightParams(1f, 0, dp(4)));

        Button btnFull = makeButton("Full Audio & BT Report", "#8957E5");
        btnFull.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runFullDiagnostics();
            }
        });
        row2.addView(btnFull, weightParams(1f, dp(4), dp(4)));

        Button btnRefresh = makeButton("Refresh", "#30363D");
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshStatus();
            }
        });
        row2.addView(btnRefresh, weightParams(0.6f, dp(4), 0));
        root.addView(row2, row2Lp);

        // Output console
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0D1117"));
        outputView = new TextView(this);
        outputView.setText("Ready.\n\n1. Connect head unit & phone to the same Wi-Fi (or phone hotspot).\n"
                + "2. Tap 'Enable Wireless ADB (5555)' to connect via adb from phone/PC.\n"
                + "3. Or tap 'Start Web Console (:8088)' and open the shown URL in Chrome on your phone to capture live snapshots while Gemini speaks and download the full report.");
        outputView.setTextColor(Color.parseColor("#C9D1D9"));
        outputView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        outputView.setTypeface(Typeface.MONOSPACE);
        outputView.setPadding(dp(10), dp(10), dp(10), dp(10));
        outputView.setTextIsSelectable(true);
        scroll.addView(outputView);

        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(scroll, scrollLp);

        setContentView(root);
    }

    private void refreshStatus() {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean root = ShellRunner.checkRoot();
                hasRoot = root;
                httpServer.setHasRoot(root);

                final List<String> ips = DiagCollector.getLocalIpv4Addresses();
                final String primaryIp = DiagCollector.getPrimaryIp();
                final String adbPort = DiagCollector.getAdbTcpPort();
                adbEnabled = "5555".equals(adbPort);
                final boolean webUp = httpServer.isRunning();

                final StringBuilder sb = new StringBuilder();
                sb.append("Device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
                        .append(" | Android ").append(Build.VERSION.RELEASE)
                        .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
                sb.append("Root (su): ").append(root ? "GRANTED" : "NOT GRANTED").append("\n");
                sb.append("IPv4: ").append(ips.isEmpty() ? "(no Wi-Fi/LAN IP)" : ips.toString()).append("\n");
                sb.append("Wireless ADB: ").append(adbEnabled
                        ? "ON -> adb connect " + primaryIp + ":5555"
                        : "OFF (port=" + adbPort + ")").append("\n");
                sb.append("Web Console: ").append(webUp
                        ? "RUNNING -> http://" + primaryIp + ":" + DiagHttpServer.PORT
                        : "STOPPED");

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        statusView.setText(sb.toString());
                        btnAdbToggle.setText(adbEnabled ? "Disable Wireless ADB" : "Enable Wireless ADB (5555)");
                        btnWebToggle.setText(webUp ? "Stop Web Console" : "Start Web Console (:8088)");
                    }
                });
            }
        });
    }

    private void toggleWirelessAdb() {
        final boolean targetEnable = !adbEnabled;
        setOutput((targetEnable ? "Enabling" : "Disabling") + " Wireless ADB via root (su)...");
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final ShellRunner.Result r = DiagCollector.setWirelessAdb(targetEnable, 5555);
                final String ip = DiagCollector.getPrimaryIp();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (r.exitCode == 0) {
                            String msg = targetEnable
                                    ? "Wireless ADB ENABLED.\n\nFrom your PC or phone (Termux/Bugjaeger), run:\n  adb connect " + ip + ":5555\n"
                                    : "Wireless ADB DISABLED (service.adb.tcp.port = -1).";
                            setOutput(msg);
                            Toast.makeText(MainActivity.this,
                                    targetEnable ? "ADB TCP 5555 enabled" : "ADB TCP disabled",
                                    Toast.LENGTH_SHORT).show();
                        } else {
                            setOutput("Failed to toggle Wireless ADB (exit=" + r.exitCode + "):\n" + r.output
                                    + "\n\nMake sure root access is granted to this app in Magisk/SuperSU.");
                        }
                    }
                });
                refreshStatus();
            }
        });
    }

    private void toggleWebServer() {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (httpServer.isRunning()) {
                        httpServer.stop();
                        setOutput("Web Console stopped.");
                    } else {
                        httpServer.setHasRoot(hasRoot);
                        httpServer.start();
                        String ip = DiagCollector.getPrimaryIp();
                        setOutput("Web Console started!\n\nOpen this URL in a browser on your phone or PC (connected to the same Wi-Fi/hotspot):\n\n  http://"
                                + ip + ":" + DiagHttpServer.PORT
                                + "\n\nEndpoints (read-only):\n  /           -> Dashboard\n  /snapshot   -> Instant live audio snapshot\n  /refresh    -> Run full audio & BT report\n  /download   -> Download headunit_audio_diag.txt");
                    }
                } catch (final Exception e) {
                    setOutput("Web Console error: " + e.getMessage());
                }
                refreshStatus();
            }
        });
    }

    private void runLiveSnapshot() {
        setOutput("Capturing live audio snapshot...");
        executor.execute(new Runnable() {
            @Override
            public void run() {
                String snap = DiagCollector.captureLiveSnapshot(MainActivity.this, hasRoot);
                setOutput(snap);
            }
        });
    }

    private void runFullDiagnostics() {
        setOutput("Running full audio, Bluetooth, and policy diagnostics (may take 3-5 seconds)...");
        executor.execute(new Runnable() {
            @Override
            public void run() {
                String report = DiagCollector.captureFullReport(MainActivity.this, hasRoot);
                httpServer.setCachedReport(report);
                String savedPath = DiagCollector.saveReport(MainActivity.this, report, hasRoot);
                setOutput("Saved report to: " + savedPath + "\n\n" + report);
            }
        });
    }

    private void setOutput(final String text) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                outputView.setText(text);
            }
        });
    }

    private LinearLayout makeRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        return row;
    }

    private Button makeButton(String label, String hexBg) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor(hexBg));
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(8), dp(12), dp(8), dp(12));
        return b;
    }

    private LinearLayout.LayoutParams weightParams(float weight, int leftMargin, int rightMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        lp.leftMargin = leftMargin;
        lp.rightMargin = rightMargin;
        return lp;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
