package io.github.zansatsu0.carplay;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 800x480 dark-mode dashboard for Honda MY16ADA Wireless CarPlay Lab (Phase 1 Gate + Bootstrap).
 */
public class MainActivity extends Activity {

    private TextView gateSummaryView;
    private TextView fullReportView;
    private Button btToggleBtn;
    private boolean btRunning = false;

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !CarPlayGateService.ACTION_STATE_UPDATE.equals(intent.getAction())) {
                return;
            }
            btRunning = intent.getBooleanExtra(CarPlayGateService.EXTRA_BT_RUNNING, false);
            String g1 = intent.getStringExtra(CarPlayGateService.EXTRA_GATE1);
            String g2 = intent.getStringExtra(CarPlayGateService.EXTRA_GATE2);
            String g3 = intent.getStringExtra(CarPlayGateService.EXTRA_GATE3);
            String g4 = intent.getStringExtra(CarPlayGateService.EXTRA_GATE4);
            String rep = intent.getStringExtra(CarPlayGateService.EXTRA_REPORT_TEXT);

            gateSummaryView.setText(
                    "Gate 1 (BT deca-fade): " + safe(g1)
                            + "\nGate 2 (5 GHz + Apple IE): " + safe(g2)
                            + "\nGate 3 (Tegra H.264 + V4A): " + safe(g3)
                            + "\nGate 4 (I2C MFi 2.0C): " + safe(g4));
            if (rep != null) {
                fullReportView.setText(rep);
            }
            refreshBtButton();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0D1117"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(14);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("Wireless CarPlay Lab v0.2.0 (MY16ADA Clean-Room Receiver)");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Phase 1 Hardware Gates & iAP2 Bootstrap — shares unified 5 GHz ap0 (waa_ap0_ctl) with Honda Control Studio");
        sub.setTextColor(Color.parseColor("#8B949E"));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sub.setPadding(0, dp(3), 0, dp(10));
        root.addView(sub);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        Button runNonRootBtn = makeBtn("Run Gates 1–3", "#238636");
        runNonRootBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(MainActivity.this, CarPlayGateService.class);
                i.setAction(CarPlayGateService.ACTION_RUN_PROBES);
                i.putExtra(CarPlayGateService.EXTRA_ENABLE, true);
                startService(i);
                Toast.makeText(MainActivity.this, "Running Gates 1–3 + starting BT listener...", Toast.LENGTH_SHORT).show();
            }
        });

        Button probeMfiBtn = makeBtn("Probe MFi Chip (Root)", "#1F6FEB");
        probeMfiBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(MainActivity.this, CarPlayGateService.class);
                i.setAction(CarPlayGateService.ACTION_PROBE_MFI);
                i.putExtra(CarPlayGateService.EXTRA_TIMEOUT_MS, 25000L);
                startService(i);
                Toast.makeText(MainActivity.this, "Probing /dev/i2c-2 @ 0x10 (tap Grant if SuperSU prompts)...", Toast.LENGTH_SHORT).show();
            }
        });

        btToggleBtn = makeBtn("BT UUID: OFF", "#30363D");
        btToggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(MainActivity.this, CarPlayGateService.class);
                i.setAction(CarPlayGateService.ACTION_BT_SERVER);
                i.putExtra(CarPlayGateService.EXTRA_ENABLE, !btRunning);
                startService(i);
            }
        });

        btnRow.addView(runNonRootBtn, weightLp(1.0f, 0, dp(4)));
        btnRow.addView(probeMfiBtn, weightLp(1.15f, dp(4), dp(4)));
        btnRow.addView(btToggleBtn, weightLp(0.85f, dp(4), 0));
        root.addView(btnRow, fullLp(dp(4)));

        gateSummaryView = new TextView(this);
        gateSummaryView.setBackgroundColor(Color.parseColor("#161B22"));
        gateSummaryView.setTextColor(Color.parseColor("#58A6FF"));
        gateSummaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        gateSummaryView.setPadding(dp(10), dp(10), dp(10), dp(10));
        gateSummaryView.setText("Querying gate status...");
        root.addView(gateSummaryView, fullLp(dp(10)));

        fullReportView = new TextView(this);
        fullReportView.setBackgroundColor(Color.parseColor("#090C10"));
        fullReportView.setTextColor(Color.parseColor("#C9D1D9"));
        fullReportView.setTypeface(Typeface.MONOSPACE);
        fullReportView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        fullReportView.setPadding(dp(10), dp(10), dp(10), dp(10));
        fullReportView.setText("Report saved to /sdcard/carplay_gate_report.txt");
        root.addView(fullReportView, fullLp(dp(10)));

        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        registerReceiver(stateReceiver, new IntentFilter(CarPlayGateService.ACTION_STATE_UPDATE));
        Intent q = new Intent(this, CarPlayGateService.class);
        q.setAction(CarPlayGateService.ACTION_QUERY_STATE);
        startService(q);
    }

    @Override
    protected void onPause() {
        try { unregisterReceiver(stateReceiver); } catch (Throwable ignored) {}
        super.onPause();
    }

    private void refreshBtButton() {
        btToggleBtn.setText(btRunning ? "BT UUID: ON" : "BT UUID: OFF");
        btToggleBtn.setBackgroundColor(Color.parseColor(btRunning ? "#8957E5" : "#30363D"));
    }

    private Button makeBtn(String label, String bgHex) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor(bgHex));
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(8), dp(11), dp(8), dp(11));
        return b;
    }

    private LinearLayout.LayoutParams fullLp(int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = top;
        return lp;
    }

    private LinearLayout.LayoutParams weightLp(float w, int l, int r) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
        lp.leftMargin = l;
        lp.rightMargin = r;
        return lp;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private static String safe(String s) {
        return s != null ? s : "--";
    }
}
