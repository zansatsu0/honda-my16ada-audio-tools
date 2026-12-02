package io.github.zansatsu0.hondadsp;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;

public class MainActivity extends Activity {

    private TextView statusView;
    private Button overlayBtn;
    private Button toggleBtn;
    private SharedPreferences uiPrefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        uiPrefs = getSharedPreferences("dsp_overlay_prefs", MODE_PRIVATE);
        ensureWorldReadableDir();

        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#111418"));
        int pad = dp(18);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Honda DSP Studio (MY16ADA)");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        statusView = new TextView(this);
        statusView.setTextColor(Color.parseColor("#C9D1D9"));
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        statusView.setPadding(0, dp(10), 0, dp(14));
        root.addView(statusView);

        // Button 1: Open Floating DSP Drawer Right Now
        Button openNowBtn = makeBtn("Open Floating DSP Drawer Over Android Auto", "#1F6FEB");
        openNowBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                uiPrefs.edit().putBoolean("auto_overlay", true).apply();
                Intent i = new Intent(MainActivity.this, DspOverlayService.class);
                i.setAction(DspOverlayService.ACTION_OPEN_DRAWER);
                startService(i);
                refreshUi();
            }
        });
        root.addView(openNowBtn, fullLp(dp(6)));

        // Button 2: Start / Hide Floating Pill
        overlayBtn = makeBtn("Start Floating DSP Pill", "#238636");
        overlayBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (DspOverlayService.isRunning()) {
                    uiPrefs.edit().putBoolean("auto_overlay", false).apply();
                    Intent i = new Intent(MainActivity.this, DspOverlayService.class);
                    i.setAction(DspOverlayService.ACTION_HIDE_OVERLAY);
                    startService(i);
                } else {
                    uiPrefs.edit().putBoolean("auto_overlay", true).apply();
                    startService(new Intent(MainActivity.this, DspOverlayService.class));
                }
                root.postDelayed(new Runnable() {
                    @Override public void run() { refreshUi(); }
                }, 250);
            }
        });
        root.addView(overlayBtn, fullLp(dp(8)));

        // Button 3: AA Stereo Guidance Toggle
        toggleBtn = makeBtn("AA Stereo Guidance", "#30363D");
        toggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleEnabled();
            }
        });
        root.addView(toggleBtn, fullLp(dp(8)));

        // Button 4: Force Refresh ViPER4Android
        Button kickBtn = makeBtn("Force Refresh ViPER4Android EQ Now", "#8957E5");
        kickBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendBroadcast(new Intent(DspContract.ACTION_KICK_V4A));
                Toast.makeText(MainActivity.this, "Triggered ViPER4Android EQ refresh", Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(kickBtn, fullLp(dp(8)));

        TextView info = new TextView(this);
        info.setText("\n• Floating 'DSP' pill sits on top of Android Auto (drag to move, tap to expand).\n"
                + "• Direct control of Honda Gateway Amp (Bass/Mid/Treble/Sub/Fader/Balance/Loudness/SVC) + ViPER4Android (10-band FIR EQ, Tube, AnalogX, Cure, Bass, Clarity, Reverb, Gain).\n"
                + "• Auto-refreshes ViPER4Android after Tegra LP0 wake (ACC-ON) & cold boot.");
        info.setTextColor(Color.parseColor("#8B949E"));
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        root.addView(info);

        setContentView(root);
        refreshUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshUi();
    }

    private File getDisabledFlagFile() {
        return new File(getFilesDir(), "disabled");
    }

    private void ensureWorldReadableDir() {
        try {
            File filesDir = getFilesDir();
            if (!filesDir.exists()) filesDir.mkdirs();
            filesDir.setReadable(true, false);
            filesDir.setExecutable(true, false);
            File parent = filesDir.getParentFile();
            if (parent != null) parent.setExecutable(true, false);
        } catch (Exception ignored) {}
    }

    private void toggleEnabled() {
        File flag = getDisabledFlagFile();
        try {
            if (flag.exists()) {
                flag.delete();
                Toast.makeText(this, "AA Stereo Guidance ENABLED", Toast.LENGTH_SHORT).show();
            } else {
                ensureWorldReadableDir();
                FileOutputStream fos = new FileOutputStream(flag);
                fos.write('1');
                fos.close();
                flag.setReadable(true, false);
                Toast.makeText(this, "AA Stereo Guidance DISABLED (stock mode)", Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, "Error: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
        refreshUi();
    }

    private void refreshUi() {
        boolean aaEnabled = !getDisabledFlagFile().exists();
        boolean ovRunning = DspOverlayService.isRunning();
        statusView.setText("Floating DSP Pill: " + (ovRunning ? "ACTIVE (Floating over Android Auto)" : "HIDDEN")
                + "\nAA Stereo Guidance: " + (aaEnabled ? "ENABLED (All Speakers 0–40 + V4A)" : "DISABLED (Stock Center 0–11)"));
        overlayBtn.setText(ovRunning ? "Hide Floating DSP Pill" : "Show Floating DSP Pill (Auto-Start ON)");
        overlayBtn.setBackgroundColor(Color.parseColor(ovRunning ? "#6E7681" : "#238636"));
        toggleBtn.setText("AA Stereo Guidance: " + (aaEnabled ? "ON (Tap to Disable)" : "OFF (Tap to Enable)"));
        toggleBtn.setBackgroundColor(Color.parseColor(aaEnabled ? "#238636" : "#DA3633"));
    }

    private Button makeBtn(String label, String hexBg) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor(hexBg));
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(12), dp(14), dp(12), dp(14));
        return b;
    }

    private LinearLayout.LayoutParams fullLp(int topMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topMargin;
        return lp;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
