package io.github.zansatsu0.hondadsp;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Compact head-unit launcher for Honda Control Studio (MY16ADA Touring).
 * All 5 GHz AP / Wireless AA controls live inside the CAR floating pill (CAR -> 5G AP)
 * and customizable magnetic pill-group settings live inside CAR -> DOCK.
 */
public class MainActivity extends Activity {

    private TextView statusView;
    private Button overlayBtn;
    private Button lockBtn;
    private Button toggleBtn;
    private Button startupVolToggleBtn;
    private SharedPreferences uiPrefs;

    private String waaApStatus = "5 GHz AP initializing...";
    private String waaSvcState = WirelessAaService.STATE_IDLE;
    private int waaApClients = 0;

    private final BroadcastReceiver waaReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !DspContract.ACTION_WAA_SERVICE_STATE.equals(intent.getAction())) return;
            String st = intent.getStringExtra(DspContract.EXTRA_WAA_SVC_STATE);
            if (st != null) waaSvcState = st;
            String apSt = intent.getStringExtra(DspContract.EXTRA_WAA_AP_STATUS);
            if (apSt != null) waaApStatus = apSt;
            waaApClients = intent.getIntExtra(DspContract.EXTRA_WAA_AP_CLIENTS, waaApClients);
            refreshUi();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        uiPrefs = getSharedPreferences("dsp_overlay_prefs", MODE_PRIVATE);
        ensureWorldReadableDir();

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#111418"));

        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("Honda Control Studio v3.2.13 (MY16ADA Touring)");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        statusView = new TextView(this);
        statusView.setTextColor(Color.parseColor("#C9D1D9"));
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusView.setPadding(0, dp(8), 0, dp(10));
        root.addView(statusView);

        // Row 1: Quick Open Overlays (A/C | DSP | CAR | AA)
        LinearLayout openRow = new LinearLayout(this);
        openRow.setOrientation(LinearLayout.HORIZONTAL);
        Button bAc = makeBtn("Open A/C", "#0E7490");
        bAc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openOverlay(DspOverlayService.ACTION_OPEN_AC); }
        });
        Button bDsp = makeBtn("Open DSP", "#1F6FEB");
        bDsp.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openOverlay(DspOverlayService.ACTION_OPEN_DRAWER); }
        });
        Button bCar = makeBtn("Open CAR (5G AP)", "#9A6700");
        bCar.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openOverlay(DspOverlayService.ACTION_OPEN_CAR); }
        });
        Button bOpenAa = makeBtn("Open AA", "#238636");
        bOpenAa.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { launchAndroidAutoUi(); }
        });
        openRow.addView(bAc, weightLp(0.85f, 0, dp(3)));
        openRow.addView(bDsp, weightLp(0.85f, dp(3), dp(3)));
        openRow.addView(bCar, weightLp(1.2f, dp(3), dp(3)));
        openRow.addView(bOpenAa, weightLp(0.85f, dp(3), 0));
        root.addView(openRow, fullLp(dp(4)));

        // Row 2: Show/Hide Floating Pills + Lock/Unlock Position
        LinearLayout dockRow = new LinearLayout(this);
        dockRow.setOrientation(LinearLayout.HORIZONTAL);
        overlayBtn = makeBtn("Show Floating Pills", "#238636");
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
        lockBtn = makeBtn("Pill Position", "#30363D");
        lockBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean locked = !uiPrefs.getBoolean("dock_locked", false);
                uiPrefs.edit().putBoolean("dock_locked", locked).apply();
                if (DspOverlayService.isRunning()) {
                    Intent i = new Intent(MainActivity.this, DspOverlayService.class);
                    i.setAction(DspOverlayService.ACTION_REFRESH_DOCK);
                    startService(i);
                }
                refreshUi();
            }
        });
        dockRow.addView(overlayBtn, weightLp(1f, 0, dp(4)));
        dockRow.addView(lockBtn, weightLp(1f, dp(4), 0));
        root.addView(dockRow, fullLp(dp(8)));

        // Row 3: AA Stereo Guidance + Force Refresh V4A
        LinearLayout audioRow = new LinearLayout(this);
        audioRow.setOrientation(LinearLayout.HORIZONTAL);
        toggleBtn = makeBtn("AA Stereo Guidance", "#30363D");
        toggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleEnabled(); }
        });
        Button kickBtn = makeBtn("Refresh V4A EQ", "#8957E5");
        kickBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendBroadcast(new Intent(DspContract.ACTION_KICK_V4A));
                Toast.makeText(MainActivity.this, "Triggered ViPER4Android EQ refresh", Toast.LENGTH_SHORT).show();
            }
        });
        audioRow.addView(toggleBtn, weightLp(1.2f, 0, dp(4)));
        audioRow.addView(kickBtn, weightLp(0.8f, dp(4), 0));
        root.addView(audioRow, fullLp(dp(8)));

        // Row 4: Adjustable Default Startup Volume (prevents loud startup after LP0 / boot)
        LinearLayout startupVolRow = new LinearLayout(this);
        startupVolRow.setOrientation(LinearLayout.HORIZONTAL);
        Button volMinusBtn = makeBtn("Vol -", "#30363D");
        volMinusBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { adjustStartupVol(-1); }
        });
        startupVolToggleBtn = makeBtn("Startup Vol: 15 (ON)", "#238636");
        startupVolToggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleStartupVol(); }
        });
        Button volPlusBtn = makeBtn("Vol +", "#30363D");
        volPlusBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { adjustStartupVol(1); }
        });
        Button volApplyBtn = makeBtn("Apply Now", "#0E7490");
        volApplyBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { applyStartupVolNow(); }
        });
        startupVolRow.addView(volMinusBtn, weightLp(0.6f, 0, dp(3)));
        startupVolRow.addView(startupVolToggleBtn, weightLp(1.4f, dp(3), dp(3)));
        startupVolRow.addView(volPlusBtn, weightLp(0.6f, dp(3), dp(3)));
        startupVolRow.addView(volApplyBtn, weightLp(0.85f, dp(3), 0));
        root.addView(startupVolRow, fullLp(dp(8)));

        Button carPlayLabBtn = makeBtn("Open Wireless CarPlay Lab (io.github.zansatsu0.carplay)", "#1F6FEB");
        carPlayLabBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent cp = getPackageManager().getLaunchIntentForPackage("io.github.zansatsu0.carplay");
                if (cp != null) {
                    cp.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(cp);
                } else {
                    Toast.makeText(MainActivity.this,
                            "io.github.zansatsu0.carplay is not installed yet", Toast.LENGTH_SHORT).show();
                }
            }
        });
        root.addView(carPlayLabBtn, fullLp(dp(12)));

        TextView info = new TextView(this);
        info.setText("\n• Floating pills [A/C], [DSP], [CAR] can be solo or magnetically fused into custom groups: "
                + "drag any two into proximity with Snap-To enabled in at least one to fuse them; long-press a fused pill to detach.\n"
                + "• 5 GHz WL18xxQ AP (ap0 / waa_ap0_ctl) & Wireless AA controls live inside CAR -> 5G AP (zero phone app, zero Shizuku).\n"
                + "• Native 5 GHz Wireless AA preserves Tegra H.264 decode, steering-wheel controls, 0–40 Stereo Guidance & ViPER4Android.");
        info.setTextColor(Color.parseColor("#8B949E"));
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        root.addView(info);

        setContentView(scroll);
        refreshUi();
    }

    private void openOverlay(String action) {
        uiPrefs.edit().putBoolean("auto_overlay", true).apply();
        Intent i = new Intent(MainActivity.this, DspOverlayService.class);
        i.setAction(action);
        startService(i);
        refreshUi();
    }

    private void launchAndroidAutoUi() {
        Intent req = new Intent(DspContract.ACTION_WAA_LAUNCH_UI);
        req.setPackage(DspContract.TARGET_AA_PACKAGE);
        sendBroadcast(req);
        try {
            Intent fb = new Intent(Intent.ACTION_MAIN);
            fb.addCategory(Intent.CATEGORY_LAUNCHER);
            fb.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            fb.setClassName(DspContract.TARGET_AA_PACKAGE,
                    "com.mitsubishielectric.ada.app.androidauto.ui.MainActivity");
            fb.putExtra("LAUNCH_MODE", "LASTFUNC");
            startActivity(fb);
        } catch (Throwable t) {
            Toast.makeText(this, "AA launch error: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        registerReceiver(waaReceiver, new IntentFilter(DspContract.ACTION_WAA_SERVICE_STATE));
        Intent qw = new Intent(this, WirelessAaService.class);
        qw.setAction(WirelessAaService.ACTION_SYNC_CONFIG);
        startService(qw);
        refreshUi();
    }

    @Override
    protected void onPause() {
        try { unregisterReceiver(waaReceiver); } catch (Throwable ignored) {}
        super.onPause();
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

    private boolean isStartupVolEnabled() {
        return uiPrefs.getBoolean(DspContract.PREF_STARTUP_VOL_ENABLED, DspContract.DEFAULT_STARTUP_VOL_ENABLED);
    }

    private int getStartupVolLevel() {
        return DspContract.clampVolume(
                uiPrefs.getInt(DspContract.PREF_STARTUP_VOL_LEVEL, DspContract.DEFAULT_STARTUP_VOL_LEVEL));
    }

    private void broadcastStartupVolConfig(boolean enabled, int level, boolean applyNow) {
        int clamped = DspContract.clampVolume(level);
        DspContract.writeStartupVolConfig(this, enabled, clamped);
        Intent i = new Intent(DspContract.ACTION_SET_STARTUP_VOL);
        i.putExtra(DspContract.EXTRA_STARTUP_VOL_ENABLED, enabled);
        i.putExtra(DspContract.EXTRA_STARTUP_VOL_LEVEL, clamped);
        i.putExtra(DspContract.EXTRA_APPLY_NOW, applyNow);
        sendBroadcast(i);
    }

    private void toggleStartupVol() {
        boolean next = !isStartupVolEnabled();
        int level = getStartupVolLevel();
        broadcastStartupVolConfig(next, level, false);
        Toast.makeText(this, "Default Startup Volume " + (next ? ("ON (" + level + ")") : "OFF"),
                Toast.LENGTH_SHORT).show();
        refreshUi();
    }

    private void adjustStartupVol(int delta) {
        int next = DspContract.clampVolume(getStartupVolLevel() + delta);
        broadcastStartupVolConfig(isStartupVolEnabled(), next, false);
        refreshUi();
    }

    private void applyStartupVolNow() {
        int level = getStartupVolLevel();
        broadcastStartupVolConfig(isStartupVolEnabled(), level, true);
        Toast.makeText(this, "Applied volume " + level + " to Gateway Amp", Toast.LENGTH_SHORT).show();
    }

    private void refreshUi() {
        boolean aaEnabled = !getDisabledFlagFile().exists();
        boolean ovRunning = DspOverlayService.isRunning();
        boolean locked = uiPrefs.getBoolean("dock_locked", false);
        boolean svEn = isStartupVolEnabled();
        int svLvl = getStartupVolLevel();
        statusView.setText("Floating Pills (A/C, DSP, CAR): " + (ovRunning ? "ACTIVE" : "HIDDEN")
                + "  |  Position: " + (locked ? "LOCKED" : "UNLOCKED")
                + "\nAA Stereo Guidance: " + (aaEnabled ? "ENABLED (All Speakers 0–40 + V4A)" : "DISABLED (Stock Center 0–11)")
                + "\nDefault Startup Volume: " + (svEn ? (svLvl + " / 40 (ON)") : ("OFF (saved " + svLvl + ")"))
                + "\n5 GHz AP (in CAR -> 5G AP): " + waaApStatus
                + "  |  Bridge: " + waaSvcState
                + (waaApClients > 0 ? ("  |  Clients: " + waaApClients) : ""));
        overlayBtn.setText(ovRunning ? "Hide Floating Pills" : "Show Floating Pills");
        overlayBtn.setBackgroundColor(Color.parseColor(ovRunning ? "#6E7681" : "#238636"));
        lockBtn.setText(locked ? "Unlock Pill Pos" : "Lock Pill Pos");
        lockBtn.setBackgroundColor(Color.parseColor(locked ? "#D29922" : "#30363D"));
        toggleBtn.setText("AA Stereo: " + (aaEnabled ? "ON" : "OFF"));
        toggleBtn.setBackgroundColor(Color.parseColor(aaEnabled ? "#238636" : "#DA3633"));
        if (startupVolToggleBtn != null) {
            startupVolToggleBtn.setText("Startup Vol: " + svLvl + (svEn ? " (ON)" : " (OFF)"));
            startupVolToggleBtn.setBackgroundColor(Color.parseColor(svEn ? "#238636" : "#6E7681"));
        }
    }

    private Button makeBtn(String label, String hexBg) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor(hexBg));
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(10), dp(12), dp(10), dp(12));
        return b;
    }

    private LinearLayout.LayoutParams fullLp(int topMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topMargin;
        return lp;
    }

    private LinearLayout.LayoutParams weightLp(float w, int l, int r) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
        lp.leftMargin = l;
        lp.rightMargin = r;
        return lp;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
