package io.github.zansatsu0.hondadsp;

import android.app.Notification;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Locale;

public class DspOverlayService extends Service {

    public static final String ACTION_OPEN_DRAWER = "io.github.zansatsu0.hondadsp.ACTION_OPEN_DRAWER";
    public static final String ACTION_HIDE_OVERLAY = "io.github.zansatsu0.hondadsp.ACTION_HIDE_OVERLAY";

    private static volatile boolean running = false;

    private WindowManager wm;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences uiPrefs;

    // Views
    private View pillView;
    private WindowManager.LayoutParams pillParams;
    private View drawerView;
    private WindowManager.LayoutParams drawerParams;
    private boolean drawerOpen = false;

    private TextView headerSummary;
    private LinearLayout tabContainer;
    private Button[] tabButtons = new Button[4];
    private int currentTab = 0;
    private boolean syncingUi = false;

    // Live Amp state
    private int ampBass = 4, ampMid = -1, ampTreble = -1, ampWoofer = -1;
    private int ampFader = 4, ampBalance = 0, ampLoudness = 0, ampSvc = 0, ampVolume = 15;
    private boolean ampMute = false;

    // Live V4A state
    private boolean v4aEnable = true;
    private boolean v4aEqEnable = true;
    private final float[] eqBands = new float[]{-0.4f, -1.0f, -3.5f, 2.0f, 2.0f, 0.0f, -5.9f, -4.0f, 0.0f, 1.0f};
    private boolean v4aTube = true;
    private boolean v4aAnalogX = true;
    private int v4aAnalogXMode = 2;
    private boolean v4aCure = true;
    private int v4aCureLevel = 2;
    private boolean v4aBass = false;
    private int v4aBassMode = 1;
    private int v4aBassFreq = 100;
    private int v4aBassGain = 50;
    private boolean v4aClarity = false;
    private int v4aClarityMode = 1;
    private int v4aClarityGain = 150;
    private boolean v4aReverb = true;
    private int v4aRevRoom = 53;
    private int v4aRevWet = 5;
    private int v4aRevDry = 100;
    private int v4aOutVol = 90;
    private int v4aLimiter = 100;

    private static final String[] EQ_LABELS = new String[]{
            "31Hz", "62Hz", "125Hz", "250Hz", "500Hz", "1kHz", "2kHz", "4kHz", "8kHz", "16kHz"
    };

    private Runnable pendingEqSend;
    private Runnable pendingAmpSend;

    public static boolean isRunning() {
        return running;
    }

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String act = intent.getAction();
            if (DspContract.ACTION_AMP_STATE.equals(act)) {
                if (intent.hasExtra(DspContract.EXTRA_BASS)) ampBass = intent.getIntExtra(DspContract.EXTRA_BASS, ampBass);
                if (intent.hasExtra(DspContract.EXTRA_MID)) ampMid = intent.getIntExtra(DspContract.EXTRA_MID, ampMid);
                if (intent.hasExtra(DspContract.EXTRA_TREBLE)) ampTreble = intent.getIntExtra(DspContract.EXTRA_TREBLE, ampTreble);
                if (intent.hasExtra(DspContract.EXTRA_WOOFER)) ampWoofer = intent.getIntExtra(DspContract.EXTRA_WOOFER, ampWoofer);
                if (intent.hasExtra(DspContract.EXTRA_FADER)) ampFader = intent.getIntExtra(DspContract.EXTRA_FADER, ampFader);
                if (intent.hasExtra(DspContract.EXTRA_BALANCE)) ampBalance = intent.getIntExtra(DspContract.EXTRA_BALANCE, ampBalance);
                if (intent.hasExtra(DspContract.EXTRA_LOUDNESS)) ampLoudness = intent.getIntExtra(DspContract.EXTRA_LOUDNESS, ampLoudness);
                if (intent.hasExtra(DspContract.EXTRA_SVC)) ampSvc = intent.getIntExtra(DspContract.EXTRA_SVC, ampSvc);
                if (intent.hasExtra(DspContract.EXTRA_VOLUME)) ampVolume = intent.getIntExtra(DspContract.EXTRA_VOLUME, ampVolume);
                if (intent.hasExtra(DspContract.EXTRA_MUTE)) ampMute = intent.getBooleanExtra(DspContract.EXTRA_MUTE, ampMute);
                updateHeaderSummary();
                if (drawerOpen && currentTab == 0) renderActiveTab();
            } else if (DspContract.ACTION_V4A_STATE.equals(act)) {
                v4aEnable = intent.getBooleanExtra(DspContract.V4A_ENABLE, v4aEnable);
                v4aEqEnable = intent.getBooleanExtra(DspContract.V4A_EQ_ENABLE, v4aEqEnable);
                parseEqString(intent.getStringExtra(DspContract.V4A_EQ_CUSTOM));
                v4aTube = intent.getBooleanExtra(DspContract.V4A_TUBE_ENABLE, v4aTube);
                v4aAnalogX = intent.getBooleanExtra(DspContract.V4A_ANALOGX_ENABLE, v4aAnalogX);
                v4aAnalogXMode = parseInt(intent.getStringExtra(DspContract.V4A_ANALOGX_MODE), v4aAnalogXMode);
                v4aCure = intent.getBooleanExtra(DspContract.V4A_CURE_ENABLE, v4aCure);
                v4aCureLevel = parseInt(intent.getStringExtra(DspContract.V4A_CURE_CROSSFEED), v4aCureLevel);
                v4aBass = intent.getBooleanExtra(DspContract.V4A_BASS_ENABLE, v4aBass);
                v4aBassMode = parseInt(intent.getStringExtra(DspContract.V4A_BASS_MODE), v4aBassMode);
                v4aBassFreq = parseInt(intent.getStringExtra(DspContract.V4A_BASS_FREQ), v4aBassFreq);
                v4aBassGain = parseInt(intent.getStringExtra(DspContract.V4A_BASS_GAIN), v4aBassGain);
                v4aClarity = intent.getBooleanExtra(DspContract.V4A_CLARITY_ENABLE, v4aClarity);
                v4aClarityMode = parseInt(intent.getStringExtra(DspContract.V4A_CLARITY_MODE), v4aClarityMode);
                v4aClarityGain = parseInt(intent.getStringExtra(DspContract.V4A_CLARITY_GAIN), v4aClarityGain);
                v4aReverb = intent.getBooleanExtra(DspContract.V4A_REVERB_ENABLE, v4aReverb);
                v4aRevRoom = parseInt(intent.getStringExtra(DspContract.V4A_REVERB_ROOMSIZE), v4aRevRoom);
                v4aRevWet = parseInt(intent.getStringExtra(DspContract.V4A_REVERB_WET), v4aRevWet);
                v4aRevDry = parseInt(intent.getStringExtra(DspContract.V4A_REVERB_DRY), v4aRevDry);
                v4aOutVol = parseInt(intent.getStringExtra(DspContract.V4A_OUTVOL), v4aOutVol);
                v4aLimiter = parseInt(intent.getStringExtra(DspContract.V4A_LIMITER), v4aLimiter);
                updateHeaderSummary();
                if (drawerOpen && (currentTab == 1 || currentTab == 2)) renderActiveTab();
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        uiPrefs = getSharedPreferences("dsp_overlay_prefs", MODE_PRIVATE);
        startForeground(77, new Notification());

        IntentFilter f = new IntentFilter();
        f.addAction(DspContract.ACTION_AMP_STATE);
        f.addAction(DspContract.ACTION_V4A_STATE);
        registerReceiver(stateReceiver, f);

        createPill();
        requestLiveStates();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_HIDE_OVERLAY.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        } else if (ACTION_OPEN_DRAWER.equals(action)) {
            openDrawer();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacksAndMessages(null);
        try { unregisterReceiver(stateReceiver); } catch (Throwable ignored) {}
        closeDrawer();
        if (pillView != null) {
            try { wm.removeView(pillView); } catch (Throwable ignored) {}
            pillView = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void requestLiveStates() {
        sendBroadcast(new Intent(DspContract.ACTION_GET_AMP));
        sendBroadcast(new Intent(DspContract.ACTION_GET_V4A));
    }

    // =========================================================================
    // FLOATING "DSP" PILL (DRAGGABLE OVER ANDROID AUTO)
    // =========================================================================
    private void createPill() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int defX = uiPrefs.getInt("pill_x", dm.widthPixels - dp(74));
        int defY = uiPrefs.getInt("pill_y", dp(44));

        TextView pill = new TextView(this);
        pill.setText("DSP");
        pill.setTextColor(Color.WHITE);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        pill.setTypeface(Typeface.DEFAULT_BOLD);
        pill.setGravity(Gravity.CENTER);
        pill.setBackgroundColor(Color.argb(215, 31, 111, 235));
        pill.setPadding(dp(14), dp(8), dp(14), dp(8));

        pillParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_SYSTEM_ALERT,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        pillParams.gravity = Gravity.TOP | Gravity.LEFT;
        pillParams.x = defX;
        pillParams.y = defY;

        pill.setOnTouchListener(new View.OnTouchListener() {
            private int startX, startY;
            private float touchX, touchY;
            private boolean dragged;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = pillParams.x;
                        startY = pillParams.y;
                        touchX = e.getRawX();
                        touchY = e.getRawY();
                        dragged = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = Math.round(e.getRawX() - touchX);
                        int dy = Math.round(e.getRawY() - touchY);
                        if (Math.abs(dx) > 10 || Math.abs(dy) > 10) {
                            dragged = true;
                            pillParams.x = startX + dx;
                            pillParams.y = startY + dy;
                            try { wm.updateViewLayout(pillView, pillParams); } catch (Throwable ignored) {}
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (dragged) {
                            uiPrefs.edit()
                                    .putInt("pill_x", pillParams.x)
                                    .putInt("pill_y", pillParams.y)
                                    .apply();
                        } else {
                            if (drawerOpen) closeDrawer();
                            else openDrawer();
                        }
                        return true;
                }
                return false;
            }
        });

        pillView = pill;
        wm.addView(pillView, pillParams);
    }

    // =========================================================================
    // EXPANDED FLOATING DSP DRAWER (FLOATS RIGHT ON TOP OF ANDROID AUTO)
    // =========================================================================
    private void openDrawer() {
        if (drawerOpen) return;
        requestLiveStates();

        DisplayMetrics dm = getResources().getDisplayMetrics();
        int width = Math.min(dp(560), (int) (dm.widthPixels * 0.72f));
        int height = (int) (dm.heightPixels * 0.88f);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.argb(242, 17, 20, 24));
        root.setPadding(dp(10), dp(8), dp(10), dp(8));

        // Header bar
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("Honda DSP Studio");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleCol.addView(title);

        headerSummary = new TextView(this);
        headerSummary.setTextColor(Color.parseColor("#8B949E"));
        headerSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        titleCol.addView(headerSummary);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnClose = makeSmallBtn("✕ Close", "#DA3633");
        btnClose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { closeDrawer(); }
        });
        header.addView(btnClose);
        root.addView(header);

        // Tabs row
        LinearLayout tabsRow = new LinearLayout(this);
        tabsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trLp.topMargin = dp(6);
        trLp.bottomMargin = dp(6);
        String[] tabNames = new String[]{"AMP (RS485)", "V4A EQ", "V4A FX", "ROUTING"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            Button tb = makeSmallBtn(tabNames[i], "#21262D");
            tb.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    currentTab = idx;
                    updateTabStyles();
                    renderActiveTab();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.leftMargin = (i == 0) ? 0 : dp(3);
            lp.rightMargin = (i == 3) ? 0 : dp(3);
            tabsRow.addView(tb, lp);
            tabButtons[i] = tb;
        }
        root.addView(tabsRow, trLp);

        // Scrollable content area
        ScrollView scroll = new ScrollView(this);
        tabContainer = new LinearLayout(this);
        tabContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(tabContainer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        drawerParams = new WindowManager.LayoutParams(
                width, height,
                WindowManager.LayoutParams.TYPE_SYSTEM_ALERT,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        drawerParams.gravity = Gravity.CENTER_VERTICAL | Gravity.RIGHT;
        drawerParams.x = dp(6);

        drawerView = root;
        wm.addView(drawerView, drawerParams);
        drawerOpen = true;
        updateHeaderSummary();
        updateTabStyles();
        renderActiveTab();
    }

    private void closeDrawer() {
        if (!drawerOpen) return;
        drawerOpen = false;
        if (drawerView != null) {
            try { wm.removeView(drawerView); } catch (Throwable ignored) {}
            drawerView = null;
        }
    }

    private void updateHeaderSummary() {
        if (headerSummary == null) return;
        headerSummary.setText(String.format(Locale.US,
                "Amp: B%+d M%+d T%+d Sub%+d F%+d | V4A: %s (EQ %s)",
                ampBass, ampMid, ampTreble, ampWoofer, ampFader,
                v4aEnable ? "ON" : "OFF", v4aEqEnable ? "ON" : "OFF"));
    }

    private void updateTabStyles() {
        for (int i = 0; i < 4; i++) {
            if (tabButtons[i] != null) {
                tabButtons[i].setBackgroundColor(Color.parseColor(i == currentTab ? "#1F6FEB" : "#21262D"));
            }
        }
    }

    private void renderActiveTab() {
        if (tabContainer == null) return;
        syncingUi = true;
        tabContainer.removeAllViews();
        if (currentTab == 0) buildAmpTab(tabContainer);
        else if (currentTab == 1) buildV4aEqTab(tabContainer);
        else if (currentTab == 2) buildV4aFxTab(tabContainer);
        else buildRoutingTab(tabContainer);
        syncingUi = false;
    }

    // =========================================================================
    // TAB 0: HONDA GATEWAY AMP (RS-485 via AvApService)
    // =========================================================================
    private void buildAmpTab(LinearLayout p) {
        LinearLayout presets = makeRow();
        addPresetBtn(presets, "Flat (0)", new Runnable() {
            @Override public void run() { applyAmpPreset(0, 0, 0, 0, 0, 0); }
        });
        addPresetBtn(presets, "Balanced", new Runnable() {
            @Override public void run() { applyAmpPreset(2, 0, 1, 1, 0, 0); }
        });
        addPresetBtn(presets, "Warm Bass", new Runnable() {
            @Override public void run() { applyAmpPreset(5, 1, -1, 3, 2, 0); }
        });
        addPresetBtn(presets, "Vocal Clear", new Runnable() {
            @Override public void run() { applyAmpPreset(1, 3, 2, 0, 3, 0); }
        });
        p.addView(presets);

        addIntSlider(p, "Bass", -6, 6, ampBass, new IntCallback() {
            @Override public void onValue(int v) { ampBass = v; queueAmpUpdate(DspContract.EXTRA_BASS, v); }
        });
        addIntSlider(p, "Midrange", -6, 6, ampMid, new IntCallback() {
            @Override public void onValue(int v) { ampMid = v; queueAmpUpdate(DspContract.EXTRA_MID, v); }
        });
        addIntSlider(p, "Treble", -6, 6, ampTreble, new IntCallback() {
            @Override public void onValue(int v) { ampTreble = v; queueAmpUpdate(DspContract.EXTRA_TREBLE, v); }
        });
        addIntSlider(p, "Subwoofer", -6, 6, ampWoofer, new IntCallback() {
            @Override public void onValue(int v) { ampWoofer = v; queueAmpUpdate(DspContract.EXTRA_WOOFER, v); }
        });
        addIntSlider(p, "Fader (R- / F+)", -9, 9, ampFader, new IntCallback() {
            @Override public void onValue(int v) { ampFader = v; queueAmpUpdate(DspContract.EXTRA_FADER, v); }
        });
        addIntSlider(p, "Balance (L- / R+)", -9, 9, ampBalance, new IntCallback() {
            @Override public void onValue(int v) { ampBalance = v; queueAmpUpdate(DspContract.EXTRA_BALANCE, v); }
        });

        // Loudness & Mute row
        LinearLayout row = makeRow();
        Button btnLoud = makeSmallBtn("Loudness: " + (ampLoudness != 0 ? "ON" : "OFF"),
                ampLoudness != 0 ? "#238636" : "#30363D");
        btnLoud.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                ampLoudness = (ampLoudness == 0) ? 1 : 0;
                sendAmpExtra(DspContract.EXTRA_LOUDNESS, ampLoudness);
                renderActiveTab();
            }
        });
        row.addView(btnLoud, weightLp(1f));

        Button btnMute = makeSmallBtn("Amp Mute: " + (ampMute ? "MUTED" : "OFF"),
                ampMute ? "#DA3633" : "#30363D");
        btnMute.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                ampMute = !ampMute;
                Intent i = new Intent(DspContract.ACTION_SET_AMP);
                i.putExtra(DspContract.EXTRA_MUTE, ampMute);
                sendBroadcast(i);
                renderActiveTab();
            }
        });
        row.addView(btnMute, weightLp(1f));
        p.addView(row);

        // SVC (Speed-Sensitive Volume)
        addSegmentedRow(p, "SVC Speed Vol", new String[]{"Off", "Low", "Mid", "High"}, ampSvc, new IntCallback() {
            @Override public void onValue(int v) {
                ampSvc = v;
                sendAmpExtra(DspContract.EXTRA_SVC, v);
                renderActiveTab();
            }
        });
    }

    private void applyAmpPreset(int b, int m, int t, int w, int f, int bal) {
        ampBass = b; ampMid = m; ampTreble = t; ampWoofer = w; ampFader = f; ampBalance = bal;
        Intent i = new Intent(DspContract.ACTION_SET_AMP);
        i.putExtra(DspContract.EXTRA_BASS, b);
        i.putExtra(DspContract.EXTRA_MID, m);
        i.putExtra(DspContract.EXTRA_TREBLE, t);
        i.putExtra(DspContract.EXTRA_WOOFER, w);
        i.putExtra(DspContract.EXTRA_FADER, f);
        i.putExtra(DspContract.EXTRA_BALANCE, bal);
        sendBroadcast(i);
        updateHeaderSummary();
        renderActiveTab();
    }

    private void queueAmpUpdate(final String key, final int val) {
        updateHeaderSummary();
        if (pendingAmpSend != null) handler.removeCallbacks(pendingAmpSend);
        pendingAmpSend = new Runnable() {
            @Override public void run() { sendAmpExtra(key, val); }
        };
        handler.postDelayed(pendingAmpSend, 100L);
    }

    private void sendAmpExtra(String key, int val) {
        Intent i = new Intent(DspContract.ACTION_SET_AMP);
        i.putExtra(key, val);
        sendBroadcast(i);
    }

    // =========================================================================
    // TAB 1: VIPER4ANDROID 10-BAND FIR EQUALIZER
    // =========================================================================
    private void buildV4aEqTab(LinearLayout p) {
        LinearLayout top = makeRow();
        Button bMaster = makeSmallBtn("V4A Master: " + (v4aEnable ? "ON" : "OFF"),
                v4aEnable ? "#238636" : "#DA3633");
        bMaster.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                v4aEnable = !v4aEnable;
                sendV4aBool(DspContract.V4A_ENABLE, v4aEnable);
                updateHeaderSummary();
                renderActiveTab();
            }
        });
        top.addView(bMaster, weightLp(1f));

        Button bEq = makeSmallBtn("10-Band FIR EQ: " + (v4aEqEnable ? "ON" : "OFF"),
                v4aEqEnable ? "#238636" : "#30363D");
        bEq.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                v4aEqEnable = !v4aEqEnable;
                sendV4aBool(DspContract.V4A_EQ_ENABLE, v4aEqEnable);
                updateHeaderSummary();
                renderActiveTab();
            }
        });
        top.addView(bEq, weightLp(1f));
        p.addView(top);

        // EQ Presets
        LinearLayout presets = makeRow();
        addPresetBtn(presets, "Balanced", new Runnable() {
            @Override public void run() { applyEqPreset(new float[]{1.5f, 1.0f, 0.0f, 0.0f, 0.5f, 0.5f, 0.0f, 1.0f, 1.5f, 1.0f}); }
        });
        addPresetBtn(presets, "Flat", new Runnable() {
            @Override public void run() { applyEqPreset(new float[]{0, 0, 0, 0, 0, 0, 0, 0, 0, 0}); }
        });
        addPresetBtn(presets, "Bass Punch", new Runnable() {
            @Override public void run() { applyEqPreset(new float[]{3.5f, 2.5f, 0.5f, -1.0f, 0.0f, 1.0f, 0.5f, 2.0f, 3.0f, 2.5f}); }
        });
        addPresetBtn(presets, "Vocal/Voice", new Runnable() {
            @Override public void run() { applyEqPreset(new float[]{-2.0f, -1.0f, 0.0f, 1.5f, 3.0f, 3.5f, 2.5f, 1.0f, 0.0f, -1.0f}); }
        });
        p.addView(presets);

        for (int i = 0; i < 10; i++) {
            final int band = i;
            addEqSlider(p, EQ_LABELS[i], eqBands[i], new FloatCallback() {
                @Override public void onValue(float db) {
                    eqBands[band] = db;
                    queueEqUpdate();
                }
            });
        }
    }

    private void applyEqPreset(float[] vals) {
        System.arraycopy(vals, 0, eqBands, 0, 10);
        v4aEqEnable = true;
        Intent i = new Intent(DspContract.ACTION_SET_V4A);
        i.putExtra(DspContract.V4A_EQ_ENABLE, true);
        i.putExtra(DspContract.V4A_EQ_CUSTOM, formatEqString());
        sendBroadcast(i);
        updateHeaderSummary();
        renderActiveTab();
    }

    private void queueEqUpdate() {
        if (pendingEqSend != null) handler.removeCallbacks(pendingEqSend);
        pendingEqSend = new Runnable() {
            @Override public void run() {
                sendV4aStr(DspContract.V4A_EQ_CUSTOM, formatEqString());
            }
        };
        handler.postDelayed(pendingEqSend, 120L);
    }

    // =========================================================================
    // TAB 2: VIPER4ANDROID FX (TUBE, ANALOGX, CURE, BASS, CLARITY, REVERB, GAIN)
    // =========================================================================
    private void buildV4aFxTab(LinearLayout p) {
        // Row 1: Tube + AnalogX + Cure toggles
        LinearLayout r1 = makeRow();
        addToggleBtn(r1, "Tube Sim", v4aTube, new Runnable() {
            @Override public void run() { v4aTube = !v4aTube; sendV4aBool(DspContract.V4A_TUBE_ENABLE, v4aTube); renderActiveTab(); }
        });
        addToggleBtn(r1, "AnalogX", v4aAnalogX, new Runnable() {
            @Override public void run() { v4aAnalogX = !v4aAnalogX; sendV4aBool(DspContract.V4A_ANALOGX_ENABLE, v4aAnalogX); renderActiveTab(); }
        });
        addToggleBtn(r1, "Cure+", v4aCure, new Runnable() {
            @Override public void run() { v4aCure = !v4aCure; sendV4aBool(DspContract.V4A_CURE_ENABLE, v4aCure); renderActiveTab(); }
        });
        p.addView(r1);

        addSegmentedRow(p, "AnalogX Level", new String[]{"Slight", "Moderate", "Extreme"}, v4aAnalogXMode, new IntCallback() {
            @Override public void onValue(int v) { v4aAnalogXMode = v; sendV4aStr(DspContract.V4A_ANALOGX_MODE, String.valueOf(v)); renderActiveTab(); }
        });
        addSegmentedRow(p, "Cure Crossfeed", new String[]{"Slight", "Moderate", "Extreme"}, v4aCureLevel, new IntCallback() {
            @Override public void onValue(int v) { v4aCureLevel = v; sendV4aStr(DspContract.V4A_CURE_CROSSFEED, String.valueOf(v)); renderActiveTab(); }
        });

        // Row 2: ViPER Bass + Clarity + Reverb toggles
        LinearLayout r2 = makeRow();
        addToggleBtn(r2, "ViPER Bass", v4aBass, new Runnable() {
            @Override public void run() { v4aBass = !v4aBass; sendV4aBool(DspContract.V4A_BASS_ENABLE, v4aBass); renderActiveTab(); }
        });
        addToggleBtn(r2, "ViPER Clarity", v4aClarity, new Runnable() {
            @Override public void run() { v4aClarity = !v4aClarity; sendV4aBool(DspContract.V4A_CLARITY_ENABLE, v4aClarity); renderActiveTab(); }
        });
        addToggleBtn(r2, "Reverb", v4aReverb, new Runnable() {
            @Override public void run() { v4aReverb = !v4aReverb; sendV4aBool(DspContract.V4A_REVERB_ENABLE, v4aReverb); renderActiveTab(); }
        });
        p.addView(r2);

        addSegmentedRow(p, "Bass Mode", new String[]{"Natural", "Pure+", "Subwoofer"}, v4aBassMode, new IntCallback() {
            @Override public void onValue(int v) { v4aBassMode = v; sendV4aStr(DspContract.V4A_BASS_MODE, String.valueOf(v)); renderActiveTab(); }
        });
        addIntSlider(p, "Bass Freq (Hz)", 40, 100, v4aBassFreq, new IntCallback() {
            @Override public void onValue(int v) { v4aBassFreq = v; sendV4aStr(DspContract.V4A_BASS_FREQ, String.valueOf(v)); }
        });
        addIntSlider(p, "Bass Gain (50-600)", 50, 600, v4aBassGain, new IntCallback() {
            @Override public void onValue(int v) { v4aBassGain = v; sendV4aStr(DspContract.V4A_BASS_GAIN, String.valueOf(v)); }
        });

        addSegmentedRow(p, "Clarity Mode", new String[]{"Natural", "OZone+", "XHiFi"}, v4aClarityMode, new IntCallback() {
            @Override public void onValue(int v) { v4aClarityMode = v; sendV4aStr(DspContract.V4A_CLARITY_MODE, String.valueOf(v)); renderActiveTab(); }
        });
        addIntSlider(p, "Clarity Gain (50-450)", 50, 450, v4aClarityGain, new IntCallback() {
            @Override public void onValue(int v) { v4aClarityGain = v; sendV4aStr(DspContract.V4A_CLARITY_GAIN, String.valueOf(v)); }
        });

        addIntSlider(p, "Reverb Room Size", 0, 100, v4aRevRoom, new IntCallback() {
            @Override public void onValue(int v) { v4aRevRoom = v; sendV4aStr(DspContract.V4A_REVERB_ROOMSIZE, String.valueOf(v)); }
        });
        addIntSlider(p, "Reverb Wet %", 0, 100, v4aRevWet, new IntCallback() {
            @Override public void onValue(int v) { v4aRevWet = v; sendV4aStr(DspContract.V4A_REVERB_WET, String.valueOf(v)); }
        });
        addIntSlider(p, "Reverb Dry %", 0, 100, v4aRevDry, new IntCallback() {
            @Override public void onValue(int v) { v4aRevDry = v; sendV4aStr(DspContract.V4A_REVERB_DRY, String.valueOf(v)); }
        });
        addIntSlider(p, "V4A Output Gain %", 50, 100, v4aOutVol, new IntCallback() {
            @Override public void onValue(int v) { v4aOutVol = v; sendV4aStr(DspContract.V4A_OUTVOL, String.valueOf(v)); }
        });
        addIntSlider(p, "V4A Output Limiter %", 50, 100, v4aLimiter, new IntCallback() {
            @Override public void onValue(int v) { v4aLimiter = v; sendV4aStr(DspContract.V4A_LIMITER, String.valueOf(v)); }
        });
    }

    // =========================================================================
    // TAB 3: ROUTING & QUICK TOOLS
    // =========================================================================
    private void buildRoutingTab(LinearLayout p) {
        final boolean aaStereoOn = !new File(DspContract.DISABLED_FLAG).exists();
        Button btnAaStereo = makeBigBtn(
                "AA Stereo Guidance: " + (aaStereoOn ? "ENABLED (All Speakers 0–40 + V4A)" : "DISABLED (Stock Center 0–11)"),
                aaStereoOn ? "#238636" : "#DA3633");
        btnAaStereo.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                toggleAaStereoFlag();
                renderActiveTab();
            }
        });
        p.addView(btnAaStereo, fullLp(dp(6)));

        Button btnKickV4a = makeBigBtn("Force Refresh ViPER4Android EQ Now", "#1F6FEB");
        btnKickV4a.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sendBroadcast(new Intent(DspContract.ACTION_KICK_V4A));
                Toast.makeText(DspOverlayService.this, "ViPER4Android EQ refreshed", Toast.LENGTH_SHORT).show();
            }
        });
        p.addView(btnKickV4a, fullLp(dp(6)));

        Button btnSync = makeBigBtn("Sync Live Values from Amp & V4A", "#30363D");
        btnSync.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                requestLiveStates();
                Toast.makeText(DspOverlayService.this, "Syncing live DSP values...", Toast.LENGTH_SHORT).show();
            }
        });
        p.addView(btnSync, fullLp(dp(6)));

        Button btnHide = makeBigBtn("Hide Floating DSP Pill", "#6E7681");
        btnHide.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                uiPrefs.edit().putBoolean("auto_overlay", false).apply();
                stopSelf();
            }
        });
        p.addView(btnHide, fullLp(dp(12)));
    }

    private void toggleAaStereoFlag() {
        try {
            File filesDir = getFilesDir();
            if (!filesDir.exists()) filesDir.mkdirs();
            filesDir.setReadable(true, false);
            filesDir.setExecutable(true, false);
            File parent = filesDir.getParentFile();
            if (parent != null) parent.setExecutable(true, false);

            File flag = new File(filesDir, "disabled");
            if (flag.exists()) {
                flag.delete();
                Toast.makeText(this, "AA Stereo Guidance ENABLED", Toast.LENGTH_SHORT).show();
            } else {
                FileOutputStream fos = new FileOutputStream(flag);
                fos.write('1');
                fos.close();
                flag.setReadable(true, false);
                Toast.makeText(this, "AA Stereo Guidance DISABLED (Stock)", Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable t) {
            Toast.makeText(this, "Toggle error: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    // =========================================================================
    // HELPERS & UI BUILDERS
    // =========================================================================
    private void sendV4aBool(String key, boolean val) {
        Intent i = new Intent(DspContract.ACTION_SET_V4A);
        i.putExtra(key, val);
        sendBroadcast(i);
    }

    private void sendV4aStr(String key, String val) {
        Intent i = new Intent(DspContract.ACTION_SET_V4A);
        i.putExtra(key, val);
        sendBroadcast(i);
    }

    private void parseEqString(String s) {
        if (s == null || s.isEmpty()) return;
        String[] parts = s.split(";");
        for (int i = 0; i < Math.min(10, parts.length); i++) {
            try { eqBands[i] = Float.parseFloat(parts[i].trim()); } catch (Exception ignored) {}
        }
    }

    private String formatEqString() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            sb.append(String.format(Locale.US, "%.1f;", eqBands[i]));
        }
        return sb.toString();
    }

    private int parseInt(String s, int def) {
        if (s == null || s.isEmpty()) return def;
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private interface IntCallback { void onValue(int v); }
    private interface FloatCallback { void onValue(float v); }

    private void addIntSlider(LinearLayout p, String label, final int min, int max, int cur, final IntCallback cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(3), 0, dp(3));

        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(Color.parseColor("#E6EDF3"));
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        row.addView(lbl, new LinearLayout.LayoutParams(dp(118), ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView valTxt = new TextView(this);
        valTxt.setText(formatSigned(min, cur));
        valTxt.setTextColor(Color.parseColor("#58A6FF"));
        valTxt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        valTxt.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        valTxt.setGravity(Gravity.RIGHT);

        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        int clamped = Math.max(min, Math.min(max, cur));
        sb.setProgress(clamped - min);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int v = min + progress;
                valTxt.setText(formatSigned(min, v));
                if (fromUser && !syncingUi) cb.onValue(v);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                if (!syncingUi) cb.onValue(min + seekBar.getProgress());
            }
        });
        row.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(valTxt, new LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        p.addView(row);
    }

    private void addEqSlider(LinearLayout p, String label, float curDb, final FloatCallback cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(2), 0, dp(2));

        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(Color.parseColor("#E6EDF3"));
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        lbl.setTypeface(Typeface.MONOSPACE);
        row.addView(lbl, new LinearLayout.LayoutParams(dp(54), ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView valTxt = new TextView(this);
        valTxt.setText(String.format(Locale.US, "%+.1f", curDb));
        valTxt.setTextColor(Color.parseColor("#3FB950"));
        valTxt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        valTxt.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        valTxt.setGravity(Gravity.RIGHT);

        SeekBar sb = new SeekBar(this);
        sb.setMax(48); // -12.0 to +12.0 in 0.5 dB steps
        int prog = Math.round((curDb + 12.0f) * 2.0f);
        sb.setProgress(Math.max(0, Math.min(48, prog)));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                float db = (progress - 24) * 0.5f;
                valTxt.setText(String.format(Locale.US, "%+.1f", db));
                if (fromUser && !syncingUi) cb.onValue(db);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                if (!syncingUi) cb.onValue((seekBar.getProgress() - 24) * 0.5f);
            }
        });
        row.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(valTxt, new LinearLayout.LayoutParams(dp(46), ViewGroup.LayoutParams.WRAP_CONTENT));
        p.addView(row);
    }

    private void addSegmentedRow(LinearLayout p, String label, String[] opts, int active, final IntCallback cb) {
        LinearLayout row = makeRow();
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(Color.parseColor("#8B949E"));
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        row.addView(lbl, new LinearLayout.LayoutParams(dp(100), ViewGroup.LayoutParams.WRAP_CONTENT));
        for (int i = 0; i < opts.length; i++) {
            final int idx = i;
            Button b = makeSmallBtn(opts[i], i == active ? "#1F6FEB" : "#21262D");
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { cb.onValue(idx); }
            });
            row.addView(b, weightLp(1f));
        }
        p.addView(row);
    }

    private void addPresetBtn(LinearLayout row, String label, final Runnable r) {
        Button b = makeSmallBtn(label, "#30363D");
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { r.run(); }
        });
        row.addView(b, weightLp(1f));
    }

    private void addToggleBtn(LinearLayout row, String label, boolean on, final Runnable r) {
        Button b = makeSmallBtn(label + ": " + (on ? "ON" : "OFF"), on ? "#238636" : "#30363D");
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { r.run(); }
        });
        row.addView(b, weightLp(1f));
    }

    private String formatSigned(int min, int v) {
        if (min < 0) return String.format(Locale.US, "%+d", v);
        return String.valueOf(v);
    }

    private LinearLayout makeRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(3);
        lp.bottomMargin = dp(3);
        row.setLayoutParams(lp);
        return row;
    }

    private Button makeSmallBtn(String txt, String bg) {
        Button b = new Button(this);
        b.setText(txt);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor(bg));
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setPadding(dp(6), dp(6), dp(6), dp(6));
        b.setMinimumHeight(dp(34));
        return b;
    }

    private Button makeBigBtn(String txt, String bg) {
        Button b = new Button(this);
        b.setText(txt);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor(bg));
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setPadding(dp(12), dp(14), dp(12), dp(14));
        return b;
    }

    private LinearLayout.LayoutParams weightLp(float w) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
        lp.leftMargin = dp(2);
        lp.rightMargin = dp(2);
        return lp;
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
