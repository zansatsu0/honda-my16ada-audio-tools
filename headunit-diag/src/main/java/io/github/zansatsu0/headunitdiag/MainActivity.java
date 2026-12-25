package io.github.zansatsu0.headunitdiag;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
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

import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final long UI_AUTO_REFRESH_MS = 5_000L;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private TextView statusView;
    private TextView outputView;
    private Button btnAdbToggle;
    private Button btnOtaGen;
    private Button btnOtaClear;

    private volatile boolean hasRoot = false;
    private volatile boolean adbEnabled = false;
    private volatile String activeViewMode = "order";
    private boolean diagReceiverRegistered = false;

    private final Runnable autoRefreshTicker = new Runnable() {
        @Override
        public void run() {
            refreshStatus(false);
            mainHandler.postDelayed(this, UI_AUTO_REFRESH_MS);
        }
    };

    private final BroadcastReceiver diagUpdateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshStatus(true);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // Ensure zero-touch Flight Recorder Service + HTTP :8088 are always running
        Intent svc = new Intent(this, WaaFlightRecorderService.class);
        WaaFlightRecorderService.startCompat(this, svc);

        buildUi();
        refreshStatus(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!diagReceiverRegistered) {
            try {
                IntentFilter f = new IntentFilter(DiagContract.ACTION_DIAG_UPDATED);
                if (Build.VERSION.SDK_INT >= 33) {
                    registerReceiver(diagUpdateReceiver, f, Context.RECEIVER_NOT_EXPORTED);
                } else {
                    registerReceiver(diagUpdateReceiver, f);
                }
                diagReceiverRegistered = true;
            } catch (Throwable ignored) {}
        }
        mainHandler.removeCallbacks(autoRefreshTicker);
        mainHandler.postDelayed(autoRefreshTicker, UI_AUTO_REFRESH_MS);
        refreshStatus(true);
    }

    @Override
    protected void onPause() {
        super.onPause();
        mainHandler.removeCallbacks(autoRefreshTicker);
        if (diagReceiverRegistered) {
            try { unregisterReceiver(diagUpdateReceiver); } catch (Throwable ignored) {}
            diagReceiverRegistered = false;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
    }

    private void buildUi() {
        int pad = dp(12);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#111418"));
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("HeadUnit Flight Recorder & Order Profiler (v" + DiagContract.VERSION_NAME + ")");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        statusView = new TextView(this);
        statusView.setText("Starting WaaFlightRecorderService (:8088 + /sdcard/waa-diag)...");
        statusView.setTextColor(Color.parseColor("#B8C4D0"));
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusView.setTypeface(Typeface.MONOSPACE);
        statusView.setBackgroundColor(Color.parseColor("#161B22"));
        statusView.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.topMargin = dp(6);
        statusLp.bottomMargin = dp(8);
        root.addView(statusView, statusLp);

        // Button Row 1: Run Probe + Order Report + Latest JSON + Focused Logcat
        LinearLayout row1 = makeRow();
        Button btnProbe = makeButton("Run Probe", "#238636");
        btnProbe.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                activeViewMode = "order";
                runActiveProbeNow();
            }
        });
        row1.addView(btnProbe, weightParams(1f, 0, dp(4)));

        Button btnOrder = makeButton("Order Report", "#1F6FEB");
        btnOrder.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                activeViewMode = "order";
                loadArtifactView(DiagContract.FILE_ORDER_REPORT, 256 * 1024);
            }
        });
        row1.addView(btnOrder, weightParams(1f, dp(4), dp(4)));

        Button btnLatest = makeButton("Latest JSON", "#1F6FEB");
        btnLatest.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                activeViewMode = "latest";
                loadArtifactView(DiagContract.FILE_LATEST_STATUS, 256 * 1024);
            }
        });
        row1.addView(btnLatest, weightParams(1f, dp(4), dp(4)));

        Button btnLogcat = makeButton("Focused Log", "#9E6A03");
        btnLogcat.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                activeViewMode = "logcat";
                loadArtifactView(DiagContract.FILE_FOCUSED_LOGCAT, 128 * 1024);
            }
        });
        row1.addView(btnLogcat, weightParams(1f, dp(4), 0));
        root.addView(row1);

        // Button Row 2: Wireless ADB + Live Audio Snapshot + Full Report
        LinearLayout row2 = makeRow();
        LinearLayout.LayoutParams row2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        row2Lp.topMargin = dp(6);
        row2Lp.bottomMargin = dp(8);

        btnAdbToggle = makeButton("Enable ADB :5555", "#30363D");
        btnAdbToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleWirelessAdb();
            }
        });
        row2.addView(btnAdbToggle, weightParams(1f, 0, dp(4)));

        Button btnSnap = makeButton("Audio Snapshot", "#8957E5");
        btnSnap.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                activeViewMode = "manual";
                runLiveSnapshot();
            }
        });
        row2.addView(btnSnap, weightParams(1f, dp(4), dp(4)));

        Button btnFull = makeButton("Full Audio & BT Report", "#8957E5");
        btnFull.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                activeViewMode = "manual";
                runFullDiagnostics();
            }
        });
        row2.addView(btnFull, weightParams(1.2f, dp(4), 0));
        root.addView(row2, row2Lp);

        // Button Row 3: Local HTTP OTA v2 Token Management (app-private 0600 files/ota.token)
        LinearLayout row3 = makeRow();
        LinearLayout.LayoutParams row3Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        row3Lp.bottomMargin = dp(8);

        btnOtaGen = makeButton("Generate Local OTA Token", "#1F6FEB");
        btnOtaGen.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                generateLocalOtaToken();
            }
        });
        row3.addView(btnOtaGen, weightParams(1.4f, 0, dp(4)));

        btnOtaClear = makeButton("Disable Local OTA", "#DA3633");
        btnOtaClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                disableLocalOtaToken();
            }
        });
        row3.addView(btnOtaClear, weightParams(1f, dp(4), 0));
        root.addView(row3, row3Lp);

        // Output console
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0D1117"));
        outputView = new TextView(this);
        outputView.setText("Zero-touch flight recorder active.\n"
                + "Files: /sdcard/waa-diag/{timeline.jsonl,latest_status.json,order_of_operations.json,focused_logcat.log}\n"
                + "HTTP :8088: /latest.json  /order.json  /timeline.jsonl  /logcat.txt  /run-probe\n"
                + "Headless ADB trigger: adb shell am broadcast -a io.github.zansatsu0.headunitdiag.ACTION_RUN_PROBE");
        outputView.setTextColor(Color.parseColor("#C9D1D9"));
        outputView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        outputView.setTypeface(Typeface.MONOSPACE);
        outputView.setPadding(dp(10), dp(10), dp(10), dp(10));
        outputView.setTextIsSelectable(true);
        scroll.addView(outputView);

        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(scroll, scrollLp);

        setContentView(root);
    }

    private void refreshStatus(final boolean reloadActivePane) {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean root = ShellRunner.checkRoot();
                hasRoot = root;
                WaaFlightRecorderService svc = WaaFlightRecorderService.getInstance();
                DiagStorage st = svc != null ? svc.getStorage() : new DiagStorage(MainActivity.this);
                DiagHttpServer web = svc != null ? svc.getHttpServer() : null;

                final List<String> ips = DiagCollector.getLocalIpv4Addresses();
                final String primaryIp = DiagCollector.getPrimaryIp();
                final String ap0Ip = DiagCollector.getInterfaceIp("ap0");
                final String adbPort = DiagCollector.getAdbTcpPort();
                adbEnabled = "5555".equals(adbPort);
                final boolean webUp = web != null && web.isRunning();
                final String otaSource = OtaInstaller.getOtaTokenSource(MainActivity.this);

                String latestJson = st.readTextArtifact(DiagContract.FILE_LATEST_STATUS, 256 * 1024);
                String orderJson = st.readTextArtifact(DiagContract.FILE_ORDER_REPORT, 256 * 1024);

                String summaryLine = "Awaiting first readiness probe...";
                try {
                    if (!latestJson.isEmpty()) {
                        JSONObject j = new JSONObject(latestJson);
                        JSONObject ap = j.optJSONObject("ap0_5ghz");
                        JSONObject hook = j.optJSONObject("aa_hook");
                        JSONObject avap = j.optJSONObject("avap_amp");
                        JSONObject bt = j.optJSONObject("bluetooth");
                        String orderSt = "UNKNOWN";
                        int haz = 0;
                        if (!orderJson.isEmpty()) {
                            JSONObject oj = new JSONObject(orderJson);
                            orderSt = oj.optString("status", "UNKNOWN");
                            haz = oj.optInt("hazard_count", 0);
                        }
                        summaryLine = "Order=" + orderSt + " (hazards=" + haz + ")"
                                + " | hostapd=" + (ap != null && ap.optBoolean("hostapd_alive") ? "UP" : "DOWN")
                                + " | Hook=" + (hook != null ? hook.optString("aa_state", "?") : "?")
                                + " | AvAp=" + (avap != null ? avap.optString("last_source_name", "?") : "?")
                                + " | Mic=" + (avap != null ? avap.optString("ceiling_mic_state", "?") : "?")
                                + " | A2DP=" + (bt != null ? bt.optString("a2dp_state", "?") : "?");
                    }
                } catch (Throwable ignored) {}

                final StringBuilder sb = new StringBuilder();
                sb.append("Device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
                        .append(" | Android ").append(Build.VERSION.RELEASE)
                        .append(" (API ").append(Build.VERSION.SDK_INT).append(") | Root=").append(root ? "YES" : "NO").append("\n");
                sb.append("Storage: ").append(st.getActiveDirPath())
                        .append(st.isUsingPublicDir() ? " [SDCARD OK]" : " [FALLBACK]").append("\n");
                sb.append("HTTP :8088: ").append(webUp
                        ? ("http://" + primaryIp + ":" + DiagHttpServer.PORT
                                + (!ap0Ip.isEmpty() && !ap0Ip.equals(primaryIp)
                                        ? (" | http://" + ap0Ip + ":" + DiagHttpServer.PORT) : ""))
                        : "STARTING...")
                        .append(" | ADB=").append(adbEnabled ? (primaryIp + ":5555") : "OFF")
                        .append(" | OTA=").append("disabled".equals(otaSource) ? "OFF" : ("ON(" + otaSource + ")")).append("\n");
                sb.append("IPv4: ").append(ips.isEmpty() ? "(none)" : ips.toString()).append("\n");
                sb.append(summaryLine);

                final String paneContent;
                if (reloadActivePane && !"manual".equals(activeViewMode)) {
                    if ("latest".equals(activeViewMode)) {
                        paneContent = latestJson;
                    } else if ("logcat".equals(activeViewMode)) {
                        paneContent = st.readTextArtifact(DiagContract.FILE_FOCUSED_LOGCAT, 128 * 1024);
                    } else {
                        paneContent = orderJson;
                    }
                } else {
                    paneContent = null;
                }

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        statusView.setText(sb.toString());
                        btnAdbToggle.setText(adbEnabled ? "Disable ADB :5555" : "Enable ADB :5555");
                        if ("build".equals(otaSource)) {
                            btnOtaGen.setText("OTA Token (Build-Fixed)");
                            btnOtaClear.setEnabled(false);
                        } else if ("local_file".equals(otaSource)) {
                            btnOtaGen.setText("Rotate Local OTA Token");
                            btnOtaClear.setEnabled(true);
                        } else {
                            btnOtaGen.setText("Generate Local OTA Token");
                            btnOtaClear.setEnabled(false);
                        }
                        if (paneContent != null && !paneContent.isEmpty()) {
                            outputView.setText(paneContent);
                        }
                    }
                });
            }
        });
    }

    private void runActiveProbeNow() {
        setOutput("Running safe readiness probe (WAA hook + AvAp + V4A + ap0/hostapd/dnsmasq + BT + focused logcat)...");
        executor.execute(new Runnable() {
            @Override
            public void run() {
                WaaFlightRecorderService svc = WaaFlightRecorderService.getInstance();
                String result;
                if (svc != null && svc.getProfiler() != null) {
                    result = svc.getProfiler().runActiveProbe("ui_button", true);
                } else {
                    DiagStorage st = new DiagStorage(MainActivity.this);
                    OrderOfOperationsProfiler tmp = new OrderOfOperationsProfiler(MainActivity.this, st);
                    result = tmp.runActiveProbe("ui_button", true);
                }
                setOutput(result);
                refreshStatus(false);
            }
        });
    }

    private void loadArtifactView(final String filename, final int maxBytes) {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                WaaFlightRecorderService svc = WaaFlightRecorderService.getInstance();
                DiagStorage st = svc != null ? svc.getStorage() : new DiagStorage(MainActivity.this);
                String text = st.readTextArtifact(filename, maxBytes);
                if (text.isEmpty()) {
                    text = "(" + filename + " not generated yet — tap 'Run Probe')";
                }
                setOutput(text);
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
                                    ? "Wireless ADB ENABLED.\n\n  adb connect " + ip + ":5555\n  adb pull /sdcard/waa-diag/"
                                    : "Wireless ADB DISABLED (service.adb.tcp.port = -1).";
                            setOutput(msg);
                            Toast.makeText(MainActivity.this,
                                    targetEnable ? "ADB TCP 5555 enabled" : "ADB TCP disabled",
                                    Toast.LENGTH_SHORT).show();
                        } else {
                            setOutput("Failed to toggle Wireless ADB (exit=" + r.exitCode + "):\n" + r.output);
                        }
                    }
                });
                refreshStatus(false);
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
        setOutput("Running full audio, Bluetooth, and ap0 diagnostics (3-5s)...");
        executor.execute(new Runnable() {
            @Override
            public void run() {
                String report = DiagCollector.captureFullReport(MainActivity.this, hasRoot);
                WaaFlightRecorderService svc = WaaFlightRecorderService.getInstance();
                if (svc != null && svc.getHttpServer() != null) {
                    svc.getHttpServer().setCachedReport(report);
                }
                String savedPath = DiagCollector.saveReport(MainActivity.this, report, hasRoot);
                setOutput("Saved report to: " + savedPath + "\n\n" + report);
            }
        });
    }

    private void generateLocalOtaToken() {
        if ("build".equals(OtaInstaller.getOtaTokenSource(this))) {
            Toast.makeText(this, "Build-time MY16ADA_OTA_TOKEN is active and takes precedence", Toast.LENGTH_LONG).show();
            return;
        }
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final String tok = OtaInstaller.generateAndSaveRuntimeToken(MainActivity.this);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (tok.isEmpty()) {
                            Toast.makeText(MainActivity.this, "Failed generating local OTA token", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("Local HTTP OTA Token (Shown Once)")
                                .setMessage("Enter this token in MY16ADA Companion or Home Assistant (.ota_token):\n\n"
                                        + tok
                                        + "\n\nSaved privately (0600) on this head unit and never served over HTTP. "
                                        + "Uploaded APKs must also match this app's signing certificate.")
                                .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface d, int w) { d.dismiss(); }
                                })
                                .show();
                        refreshStatus(false);
                    }
                });
            }
        });
    }

    private void disableLocalOtaToken() {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean ok = OtaInstaller.clearRuntimeToken(MainActivity.this);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(MainActivity.this,
                                ok ? "Local HTTP OTA disabled" : "Failed clearing local OTA token",
                                Toast.LENGTH_SHORT).show();
                        refreshStatus(false);
                    }
                });
                refreshStatus(false);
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
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(6), dp(10), dp(6), dp(10));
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
