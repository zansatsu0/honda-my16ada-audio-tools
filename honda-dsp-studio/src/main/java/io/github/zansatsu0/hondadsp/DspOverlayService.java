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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Floating Customizable Pill Groups [ A/C ] [ DSP ] [ CAR ] + 3 Independent Full-Screen Overlays.
 * - Pills can be solo or fused in any custom group; dragging two pills/groups into proximity
 *   when Snap-To is enabled on at least one magnetically fuses them on release.
 * - Long-press any pill in a fused group (when unlocked) to detach it, or manage groups in CAR -> DOCK.
 * - 5 GHz AP / Wireless AA settings live inside CAR -> 5G AP (not top-level).
 * - Top-left Close button on every overlay for immediate driver reach.
 * - Full-Screen (800x480 over StatusBar via TYPE_SYSTEM_ERROR) vs Fit-Below-Bar (800x417) toggle.
 * - Independent configurable auto-close inactivity timer per overlay:
 *     A/C: default 15s, ENABLED
 *     DSP: default 30s, DISABLED
 *     CAR: default 30s, ENABLED
 */
public class DspOverlayService extends Service {

    public static final String ACTION_OPEN_DRAWER = "io.github.zansatsu0.hondadsp.ACTION_OPEN_DRAWER";
    public static final String ACTION_OPEN_AC = "io.github.zansatsu0.hondadsp.ACTION_OPEN_AC";
    public static final String ACTION_OPEN_CAR = "io.github.zansatsu0.hondadsp.ACTION_OPEN_CAR";
    public static final String ACTION_OPEN_CAR_AP = "io.github.zansatsu0.hondadsp.ACTION_OPEN_CAR_AP";
    public static final String ACTION_HIDE_OVERLAY = "io.github.zansatsu0.hondadsp.ACTION_HIDE_OVERLAY";
    public static final String ACTION_REFRESH_DOCK = "io.github.zansatsu0.hondadsp.ACTION_REFRESH_DOCK";

    private static final int MODE_NONE = -1;
    private static final int MODE_AC = 0;
    private static final int MODE_DSP = 1;
    private static final int MODE_CAR = 2;

    private static final int STATUS_BAR_PX = 63;
    private static final long LONG_PRESS_DETACH_MS = 550L;

    private static volatile boolean running = false;

    private WindowManager wm;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences uiPrefs;

    // Customizable Magnetic/Proximity-Fused Floating Pill Groups
    private final List<List<Integer>> pillGroups = new ArrayList<List<Integer>>();
    private final List<LinearLayout> groupViews = new ArrayList<LinearLayout>();
    private final List<WindowManager.LayoutParams> groupParams = new ArrayList<WindowManager.LayoutParams>();
    private final List<TextView> groupLockBadges = new ArrayList<TextView>();
    private TextView dockAcBtn;
    private TextView dockDspBtn;
    private TextView dockCarBtn;
    private int snapDragGroupIdx = -1;
    private int snapTargetGroupIdx = -1;

    // Active Overlay Drawer Views
    private View drawerView;
    private WindowManager.LayoutParams drawerParams;
    private int activeMode = MODE_NONE;

    private TextView headerTitle;
    private TextView headerSummary;
    private TextView headerCountdown;
    private Button btnLaunchAaHeader;
    private Button btnFullToggle;
    private Button btnLockToggle;
    private LinearLayout tabsRow;
    private LinearLayout tabContainer;

    private int dspTab = 0;
    private int carTab = 0;
    private int carCatFilter = 0; // 0=ALL, else category hex
    private boolean syncingUi = false;
    private String pendingConfirmAction = null;

    // Auto-close countdown state
    private int countdownRemaining = 0;
    private final Runnable countdownTick = new Runnable() {
        @Override
        public void run() {
            if (activeMode == MODE_NONE) return;
            if (!isTimeoutEnabled(activeMode)) {
                updateCountdownBadge();
                return;
            }
            countdownRemaining--;
            if (countdownRemaining <= 0) {
                closeDrawer();
            } else {
                updateCountdownBadge();
                handler.postDelayed(this, 1000);
            }
        }
    };

    // =========================================================================
    // LIVE STATE: AMP (RS-485)
    // =========================================================================
    private int ampBass = 4, ampMid = -1, ampTreble = -1, ampWoofer = -1;
    private int ampFader = 4, ampBalance = 0, ampLoudness = 0, ampSvc = 0, ampVolume = 15;
    private boolean ampMute = false;
    private boolean startupVolEnabled = DspContract.DEFAULT_STARTUP_VOL_ENABLED;
    private int startupVolLevel = DspContract.DEFAULT_STARTUP_VOL_LEVEL;
    private Runnable pendingStartupVolSend;

    // =========================================================================
    // LIVE STATE: VIPER4ANDROID
    // =========================================================================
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

    // =========================================================================
    // LIVE STATE: CLIMATE / HVAC + ENGINE TELEMETRY (VehicleCoordinationService)
    // =========================================================================
    private boolean climConnected = false;
    private int climActive = 0;
    private int climAcOn = 0;
    private int climFullAuto = 0;
    private int climFanAuto = 0;
    private int climFan = 0;
    private int climDrMode = 0;
    private int climAsMode = 0;
    private int climDrTemp = 70;
    private int climAsTemp = 70;
    private int climDrMaxCool = 0;
    private int climDrMaxHot = 0;
    private int climAsMaxCool = 0;
    private int climAsMaxHot = 0;
    private int climFrDef = 0;
    private int climRrDef = 0;
    private int climRecfre = 0;
    private int climSync = 0;
    private int climStep05 = 0;
    private int climNoRespVoice = 0;
    private int climNoRespPanel = 0;
    private int lastClimCmdRes = Integer.MIN_VALUE;
    private int engCoolant = -1;
    private int engOilLamp = 0;
    private int tripMpg = -1;
    private int tripA = -1;

    // =========================================================================
    // LIVE STATE: VEHICLE CUSTOMIZATION & TELEMETRY (VehicleInfoManager)
    // =========================================================================
    private boolean vehBridgeOk = false;
    private int vehGear = -1;
    private int vehShift = -1;
    private int vehTrans = -1;
    private int vehParkBrake = -1;
    private int vehBrake = -1;
    private int vehDriving = -1;
    private int vehIgVolt = -1;
    private int vehTurnL = 0;
    private int vehTurnR = 0;
    private String vehStatusMsg = "";
    private final List<CustomItem> customItems = new ArrayList<CustomItem>();

    private static final class CustomItem {
        final int cat;
        final int id;
        final int val;
        final int[] range;
        CustomItem(int c, int i, int v, int[] r) {
            cat = c; id = i; val = v; range = r;
        }
    }

    // =========================================================================
    // LIVE STATE: DISPLAY & CAMERA / LANEWATCH (CameraAPService)
    // =========================================================================
    private boolean camBridgeOk = false;
    private int dispMode = 1;       // 0=OFF, 1=DAY, 2=NIGHT, 3=ON
    private int backlightLevel = 6;
    private int backlightMode = 0;
    private int lwcTurnLink = 1;
    private int lwcGuide = 1;
    private int lwcOffWait = 0;
    private int rwcGuide = 1;       // 0=Fixed, 1=Dynamic, 2=Off
    private int rwcView = 1;        // 0=Normal, 1=Wide, 2=Top-Down

    // =========================================================================
    // LIVE STATE: NATIVE 5 GHZ WIRELESS AA & UNIFIED ap0 (waa_ap0_ctl)
    // =========================================================================
    private String waaSvcState = WirelessAaService.STATE_IDLE;
    private String waaDetail = "Idle";
    private String waaLocalIp = "";
    private String waaPeer = "";
    private boolean waaListening = false;
    private long waaRxBytes = 0L;
    private long waaTxBytes = 0L;
    private boolean waaHookAlive = false;
    private String waaAaState = "UNKNOWN";
    private boolean waaWirelessActive = false;
    private boolean waaLaunchUiSupported = false;
    private boolean waaApActive = false;
    private String waaApStatus = "5 GHz AP OFF";
    private String waaApSsid = HeadUnit5gApManager.DEFAULT_SSID;
    private String waaApBssid = "";
    private int waaApChannel = HeadUnit5gApManager.DEFAULT_CHANNEL_5G;
    private int waaApClients = 0;
    private boolean waaApCarPlayIe = true;
    private String waaBtState = "BT Bootstrap OFF";

    private static final String[] EQ_LABELS = new String[]{
            "31Hz", "62Hz", "125Hz", "250Hz", "500Hz", "1kHz", "2kHz", "4kHz", "8kHz", "16kHz"
    };

    private Runnable pendingEqSend;
    private Runnable pendingAmpSend;
    private Runnable pendingBacklightSend;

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
                if (intent.hasExtra(DspContract.EXTRA_STARTUP_VOL_ENABLED)) {
                    startupVolEnabled = intent.getBooleanExtra(DspContract.EXTRA_STARTUP_VOL_ENABLED, startupVolEnabled);
                }
                if (intent.hasExtra(DspContract.EXTRA_STARTUP_VOL_LEVEL)) {
                    startupVolLevel = DspContract.clampVolume(
                            intent.getIntExtra(DspContract.EXTRA_STARTUP_VOL_LEVEL, startupVolLevel));
                }
                if (activeMode == MODE_DSP) {
                    updateHeaderSummary();
                    if (dspTab == 0) renderContent();
                }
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
                if (activeMode == MODE_DSP) {
                    updateHeaderSummary();
                    if (dspTab == 1 || dspTab == 2) renderContent();
                }
            } else if (DspContract.ACTION_CLIMATE_STATE.equals(act)) {
                climConnected = intent.getBooleanExtra(DspContract.EXTRA_CLIM_CONN, climConnected);
                climActive = intent.getIntExtra(DspContract.EXTRA_CLIM_ACTIVE, climActive);
                climAcOn = intent.getIntExtra(DspContract.EXTRA_CLIM_AC_ON, climAcOn);
                climFullAuto = intent.getIntExtra(DspContract.EXTRA_CLIM_FULL_AUTO, climFullAuto);
                climFanAuto = intent.getIntExtra(DspContract.EXTRA_CLIM_FAN_AUTO, climFanAuto);
                climFan = intent.getIntExtra(DspContract.EXTRA_CLIM_FAN, climFan);
                climDrMode = intent.getIntExtra(DspContract.EXTRA_CLIM_DR_MODE, climDrMode);
                climAsMode = intent.getIntExtra(DspContract.EXTRA_CLIM_AS_MODE, climAsMode);
                climDrTemp = intent.getIntExtra(DspContract.EXTRA_CLIM_DR_TEMP, climDrTemp);
                climAsTemp = intent.getIntExtra(DspContract.EXTRA_CLIM_AS_TEMP, climAsTemp);
                climDrMaxCool = intent.getIntExtra(DspContract.EXTRA_CLIM_DR_MAX_COOL, climDrMaxCool);
                climDrMaxHot = intent.getIntExtra(DspContract.EXTRA_CLIM_DR_MAX_HOT, climDrMaxHot);
                climAsMaxCool = intent.getIntExtra(DspContract.EXTRA_CLIM_AS_MAX_COOL, climAsMaxCool);
                climAsMaxHot = intent.getIntExtra(DspContract.EXTRA_CLIM_AS_MAX_HOT, climAsMaxHot);
                climFrDef = intent.getIntExtra(DspContract.EXTRA_CLIM_FR_DEF, climFrDef);
                climRrDef = intent.getIntExtra(DspContract.EXTRA_CLIM_RR_DEF, climRrDef);
                climRecfre = intent.getIntExtra(DspContract.EXTRA_CLIM_RECFRE, climRecfre);
                climSync = intent.getIntExtra(DspContract.EXTRA_CLIM_SYNC, climSync);
                climStep05 = intent.getIntExtra(DspContract.EXTRA_CLIM_STEP05, climStep05);
                climNoRespVoice = intent.getIntExtra(DspContract.EXTRA_CLIM_NO_RESP_VOICE, climNoRespVoice);
                climNoRespPanel = intent.getIntExtra(DspContract.EXTRA_CLIM_NO_RESP_PANEL, climNoRespPanel);
                if (intent.hasExtra(DspContract.EXTRA_CMD_RESULT)) {
                    lastClimCmdRes = intent.getIntExtra(DspContract.EXTRA_CMD_RESULT, Integer.MIN_VALUE);
                }
                engCoolant = intent.getIntExtra(DspContract.EXTRA_ENG_COOLANT, engCoolant);
                engOilLamp = intent.getIntExtra(DspContract.EXTRA_ENG_OIL_LAMP, engOilLamp);
                tripMpg = intent.getIntExtra(DspContract.EXTRA_TRIP_MPG, tripMpg);
                tripA = intent.getIntExtra(DspContract.EXTRA_TRIP_A, tripA);
                updateDockAppearance();
                if (activeMode == MODE_AC || (activeMode == MODE_CAR && carTab == 3)) {
                    updateHeaderSummary();
                    renderContent();
                }
            } else if (DspContract.ACTION_VEHICLE_STATE.equals(act)) {
                vehBridgeOk = intent.getBooleanExtra(DspContract.EXTRA_VEH_BRIDGE_OK, vehBridgeOk);
                vehGear = intent.getIntExtra(DspContract.EXTRA_VEH_GEAR, vehGear);
                vehShift = intent.getIntExtra(DspContract.EXTRA_VEH_SHIFT, vehShift);
                vehTrans = intent.getIntExtra(DspContract.EXTRA_VEH_TRANS, vehTrans);
                vehParkBrake = intent.getIntExtra(DspContract.EXTRA_VEH_PARK_BRAKE, vehParkBrake);
                vehBrake = intent.getIntExtra(DspContract.EXTRA_VEH_BRAKE, vehBrake);
                vehDriving = intent.getIntExtra(DspContract.EXTRA_VEH_DRIVING, vehDriving);
                vehIgVolt = intent.getIntExtra(DspContract.EXTRA_VEH_IG_VOLT, vehIgVolt);
                vehTurnL = intent.getIntExtra(DspContract.EXTRA_VEH_TURN_L, vehTurnL);
                vehTurnR = intent.getIntExtra(DspContract.EXTRA_VEH_TURN_R, vehTurnR);
                String m = intent.getStringExtra(DspContract.EXTRA_VEH_MSG);
                if (m != null && m.length() > 0) vehStatusMsg = m;
                ArrayList<String> rawItems = intent.getStringArrayListExtra(DspContract.EXTRA_VEH_ITEMS);
                if (rawItems != null) {
                    customItems.clear();
                    for (String row : rawItems) {
                        String[] p = row.split("\\|", -1);
                        if (p.length >= 4) {
                            int cat = parseInt(p[0], -1);
                            int id = parseInt(p[1], -1);
                            int val = parseInt(p[2], 0);
                            int[] range = parseIntCsv(p.length >= 5 ? p[4] : "");
                            if (cat >= 0 && id >= 0) {
                                customItems.add(new CustomItem(cat, id, val, range));
                            }
                        }
                    }
                }
                if (activeMode == MODE_CAR && (carTab == 1 || carTab == 3)) {
                    updateHeaderSummary();
                    renderContent();
                }
            } else if (DspContract.ACTION_CAMERA_STATE.equals(act)) {
                camBridgeOk = intent.getBooleanExtra(DspContract.EXTRA_CAM_BRIDGE_OK, camBridgeOk);
                dispMode = intent.getIntExtra(DspContract.EXTRA_DISP_MODE, dispMode);
                backlightLevel = intent.getIntExtra(DspContract.EXTRA_BACKLIGHT, backlightLevel);
                backlightMode = intent.getIntExtra(DspContract.EXTRA_BACKLIGHT_MODE, backlightMode);
                lwcTurnLink = intent.getIntExtra(DspContract.EXTRA_LWC_TURN, lwcTurnLink);
                lwcGuide = intent.getIntExtra(DspContract.EXTRA_LWC_GUIDE, lwcGuide);
                lwcOffWait = intent.getIntExtra(DspContract.EXTRA_LWC_OFF_WAIT, lwcOffWait);
                rwcGuide = intent.getIntExtra(DspContract.EXTRA_RWC_GUIDE, rwcGuide);
                rwcView = intent.getIntExtra(DspContract.EXTRA_RWC_VIEW, rwcView);
                if (activeMode == MODE_CAR && carTab == 0) {
                    updateHeaderSummary();
                    renderContent();
                }
            } else if (DspContract.ACTION_WAA_SERVICE_STATE.equals(act)) {
                String st = intent.getStringExtra(DspContract.EXTRA_WAA_SVC_STATE);
                if (st != null) waaSvcState = st;
                String dt = intent.getStringExtra(DspContract.EXTRA_WAA_SVC_DETAIL);
                if (dt != null) waaDetail = dt;
                String lip = intent.getStringExtra(DspContract.EXTRA_WAA_LOCAL_IP);
                if (lip != null) waaLocalIp = lip;
                String pr = intent.getStringExtra(DspContract.EXTRA_WAA_PEER);
                if (pr != null) waaPeer = pr;
                waaListening = intent.getBooleanExtra(DspContract.EXTRA_WAA_LISTENING, waaListening);
                waaRxBytes = intent.getLongExtra(DspContract.EXTRA_WAA_RX_BYTES, waaRxBytes);
                waaTxBytes = intent.getLongExtra(DspContract.EXTRA_WAA_TX_BYTES, waaTxBytes);
                waaHookAlive = intent.getBooleanExtra(DspContract.EXTRA_WAA_HOOK_ALIVE, waaHookAlive);
                String ast = intent.getStringExtra(DspContract.EXTRA_WAA_AA_STATE);
                if (ast != null) waaAaState = ast;
                waaWirelessActive = intent.getBooleanExtra(DspContract.EXTRA_WAA_WIRELESS_ACTIVE, waaWirelessActive);
                waaApActive = intent.getBooleanExtra(DspContract.EXTRA_WAA_AP_ACTIVE, waaApActive);
                String apSt = intent.getStringExtra(DspContract.EXTRA_WAA_AP_STATUS);
                if (apSt != null) waaApStatus = apSt;
                String apSs = intent.getStringExtra(DspContract.EXTRA_WAA_AP_SSID);
                if (apSs != null) waaApSsid = apSs;
                String apBs = intent.getStringExtra(DspContract.EXTRA_WAA_AP_BSSID);
                if (apBs != null) waaApBssid = apBs;
                waaApChannel = intent.getIntExtra(DspContract.EXTRA_WAA_AP_CHANNEL, waaApChannel);
                waaApClients = intent.getIntExtra(DspContract.EXTRA_WAA_AP_CLIENTS, waaApClients);
                waaApCarPlayIe = intent.getBooleanExtra(DspContract.EXTRA_WAA_AP_CARPLAY_IE, waaApCarPlayIe);
                String btSt = intent.getStringExtra(DspContract.EXTRA_WAA_BT_STATE);
                if (btSt != null) waaBtState = btSt;
                updateHeaderButtons();
                if (activeMode == MODE_CAR && carTab == 2) {
                    updateHeaderSummary();
                    renderContent();
                }
            } else if (DspContract.ACTION_WAA_HOOK_STATE.equals(act)) {
                waaHookAlive = intent.getBooleanExtra(DspContract.EXTRA_WAA_HOOK_ALIVE, waaHookAlive);
                String ast = intent.getStringExtra(DspContract.EXTRA_WAA_AA_STATE);
                if (ast != null) waaAaState = ast;
                waaWirelessActive = intent.getBooleanExtra(DspContract.EXTRA_WAA_WIRELESS_ACTIVE, waaWirelessActive);
                waaLaunchUiSupported = intent.getBooleanExtra(
                        DspContract.EXTRA_WAA_LAUNCH_UI_SUPPORTED, waaLaunchUiSupported);
                updateHeaderButtons();
                if (activeMode == MODE_CAR && carTab == 2) {
                    updateHeaderSummary();
                    renderContent();
                }
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        uiPrefs = getSharedPreferences("dsp_overlay_prefs", MODE_PRIVATE);
        startupVolEnabled = uiPrefs.getBoolean(
                DspContract.PREF_STARTUP_VOL_ENABLED, DspContract.DEFAULT_STARTUP_VOL_ENABLED);
        startupVolLevel = DspContract.clampVolume(uiPrefs.getInt(
                DspContract.PREF_STARTUP_VOL_LEVEL, DspContract.DEFAULT_STARTUP_VOL_LEVEL));
        DspContract.writeStartupVolConfig(this, startupVolEnabled, startupVolLevel);
        startForeground(77, new Notification());

        IntentFilter f = new IntentFilter();
        f.addAction(DspContract.ACTION_AMP_STATE);
        f.addAction(DspContract.ACTION_V4A_STATE);
        f.addAction(DspContract.ACTION_CLIMATE_STATE);
        f.addAction(DspContract.ACTION_VEHICLE_STATE);
        f.addAction(DspContract.ACTION_CAMERA_STATE);
        f.addAction(DspContract.ACTION_WAA_SERVICE_STATE);
        f.addAction(DspContract.ACTION_WAA_HOOK_STATE);
        registerReceiver(stateReceiver, f);

        loadPillGroups();
        rebuildAllPillWindows();
        SharedPreferences waaPrefsInit = getSharedPreferences(DspContract.PREF_WAA, MODE_PRIVATE);
        if (waaPrefsInit.getBoolean(DspContract.PREF_WAA_HU_AP_MODE, true)) {
            Intent wi = new Intent(this, WirelessAaService.class);
            wi.setAction(WirelessAaService.ACTION_SYNC_CONFIG);
            startService(wi);
        }
        requestAllLiveStates();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_HIDE_OVERLAY.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        } else if (ACTION_OPEN_AC.equals(action)) {
            openDrawer(MODE_AC);
        } else if (ACTION_OPEN_DRAWER.equals(action)) {
            openDrawer(MODE_DSP);
        } else if (ACTION_OPEN_CAR.equals(action)) {
            openDrawer(MODE_CAR);
        } else if (ACTION_OPEN_CAR_AP.equals(action)) {
            carTab = 2;
            openDrawer(MODE_CAR);
            Intent qw = new Intent(this, WirelessAaService.class);
            qw.setAction(WirelessAaService.ACTION_QUERY_STATE);
            startService(qw);
        } else if (ACTION_REFRESH_DOCK.equals(action)) {
            updateDockAppearance();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacksAndMessages(null);
        try { unregisterReceiver(stateReceiver); } catch (Throwable ignored) {}
        closeDrawer();
        removeAllPillWindows();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void requestAllLiveStates() {
        sendBroadcast(new Intent(DspContract.ACTION_GET_AMP));
        sendBroadcast(new Intent(DspContract.ACTION_GET_V4A));
        sendBroadcast(new Intent(DspContract.ACTION_GET_CLIMATE));
        sendBroadcast(new Intent(DspContract.ACTION_GET_VEHICLE));
        sendBroadcast(new Intent(DspContract.ACTION_GET_CAMERA));
        Intent qh = new Intent(DspContract.ACTION_WAA_QUERY_HOOK);
        qh.setPackage(DspContract.TARGET_AA_PACKAGE);
        sendBroadcast(qh);
        if (WirelessAaService.isRunning()) {
            Intent qw = new Intent(this, WirelessAaService.class);
            qw.setAction(WirelessAaService.ACTION_QUERY_STATE);
            startService(qw);
        }
    }

    // =========================================================================
    // PREFERENCE HELPERS (LOCK, FULLSCREEN, PER-MENU AUTO-CLOSE TIMERS)
    // =========================================================================
    private boolean isDockLocked() {
        return uiPrefs.getBoolean("dock_locked", false);
    }

    private void setDockLocked(boolean locked) {
        uiPrefs.edit().putBoolean("dock_locked", locked).apply();
        updateDockAppearance();
        updateHeaderButtons();
    }

    private boolean isFullScreen() {
        return uiPrefs.getBoolean("full_screen", true);
    }

    private void setFullScreen(boolean fs) {
        uiPrefs.edit().putBoolean("full_screen", fs).apply();
        if (activeMode != MODE_NONE) {
            applyDrawerWindowLayout();
            updateHeaderButtons();
        }
    }

    private boolean isTimeoutEnabled(int mode) {
        if (mode == MODE_AC) return uiPrefs.getBoolean("ac_timeout_en", true);
        if (mode == MODE_DSP) return uiPrefs.getBoolean("dsp_timeout_en", false);
        return uiPrefs.getBoolean("car_timeout_en", true);
    }

    private void setTimeoutEnabled(int mode, boolean en) {
        String key = (mode == MODE_AC) ? "ac_timeout_en" : (mode == MODE_DSP ? "dsp_timeout_en" : "car_timeout_en");
        uiPrefs.edit().putBoolean(key, en).apply();
        if (activeMode == mode) resetInactivityTimer();
    }

    private int getTimeoutSeconds(int mode) {
        if (mode == MODE_AC) return uiPrefs.getInt("ac_timeout_sec", 15);
        if (mode == MODE_DSP) return uiPrefs.getInt("dsp_timeout_sec", 30);
        return uiPrefs.getInt("car_timeout_sec", 30);
    }

    private void setTimeoutSeconds(int mode, int sec) {
        String key = (mode == MODE_AC) ? "ac_timeout_sec" : (mode == MODE_DSP ? "dsp_timeout_sec" : "car_timeout_sec");
        uiPrefs.edit().putInt(key, sec).apply();
        if (activeMode == mode) resetInactivityTimer();
    }

    private void resetInactivityTimer() {
        handler.removeCallbacks(countdownTick);
        if (activeMode == MODE_NONE) return;
        if (isTimeoutEnabled(activeMode)) {
            countdownRemaining = Math.max(5, getTimeoutSeconds(activeMode));
            updateCountdownBadge();
            handler.postDelayed(countdownTick, 1000);
        } else {
            countdownRemaining = 0;
            updateCountdownBadge();
        }
    }

    // =========================================================================
    // CUSTOMIZABLE MAGNETIC / PROXIMITY-FUSED PILL GROUPS (A/C, DSP, CAR)
    // =========================================================================
    private boolean isPillSnapEnabled(int mode) {
        return uiPrefs.getBoolean("pill_snap_" + mode, true);
    }

    private void setPillSnapEnabled(int mode, boolean enabled) {
        uiPrefs.edit().putBoolean("pill_snap_" + mode, enabled).apply();
        updateDockAppearance();
    }

    private boolean groupHasSnapEnabled(int gIdx) {
        if (gIdx < 0 || gIdx >= pillGroups.size()) return false;
        for (Integer m : pillGroups.get(gIdx)) {
            if (isPillSnapEnabled(m.intValue())) return true;
        }
        return false;
    }

    private static String pillName(int mode) {
        if (mode == MODE_AC) return "A/C";
        if (mode == MODE_DSP) return "DSP";
        return "CAR";
    }

    private static int pillColor(int mode) {
        if (mode == MODE_AC) return Color.argb(235, 14, 116, 144);
        if (mode == MODE_DSP) return Color.argb(235, 31, 111, 235);
        return Color.argb(235, 154, 103, 0);
    }

    private static String formatGroupLabel(List<Integer> grp) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < grp.size(); i++) {
            if (i > 0) sb.append(" | ");
            sb.append(pillName(grp.get(i).intValue()));
        }
        sb.append("]");
        return sb.toString();
    }

    private String formatAllGroupsLabel() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pillGroups.size(); i++) {
            if (i > 0) sb.append("  ");
            sb.append(formatGroupLabel(pillGroups.get(i)));
        }
        return sb.toString();
    }

    private void loadPillGroups() {
        pillGroups.clear();
        String raw = uiPrefs.getString("pill_groups", "0,1,2");
        boolean[] seen = new boolean[3];
        if (raw != null && raw.trim().length() > 0) {
            String[] groups = raw.split("\\|");
            for (String gStr : groups) {
                List<Integer> members = new ArrayList<Integer>();
                String[] items = gStr.split(",");
                for (String it : items) {
                    int m = parseInt(it.trim(), -1);
                    if (m >= 0 && m <= 2 && !seen[m]) {
                        seen[m] = true;
                        members.add(Integer.valueOf(m));
                    }
                }
                if (!members.isEmpty()) {
                    pillGroups.add(members);
                }
            }
        }
        for (int m = 0; m <= 2; m++) {
            if (!seen[m]) {
                List<Integer> solo = new ArrayList<Integer>();
                solo.add(Integer.valueOf(m));
                pillGroups.add(solo);
            }
        }
        if (pillGroups.isEmpty()) {
            List<Integer> all = new ArrayList<Integer>();
            all.add(MODE_AC);
            all.add(MODE_DSP);
            all.add(MODE_CAR);
            pillGroups.add(all);
        }
    }

    private void savePillGroups() {
        StringBuilder sb = new StringBuilder();
        for (int g = 0; g < pillGroups.size(); g++) {
            if (g > 0) sb.append("|");
            List<Integer> grp = pillGroups.get(g);
            for (int i = 0; i < grp.size(); i++) {
                if (i > 0) sb.append(",");
                sb.append(grp.get(i).intValue());
            }
        }
        uiPrefs.edit().putString("pill_groups", sb.toString()).apply();
    }

    private void saveGroupPosition(List<Integer> grp, int x, int y) {
        SharedPreferences.Editor ed = uiPrefs.edit();
        for (Integer m : grp) {
            ed.putInt("pill_x_" + m.intValue(), x);
            ed.putInt("pill_y_" + m.intValue(), y);
        }
        if (!grp.isEmpty() && grp.get(0).intValue() == MODE_AC) {
            ed.putInt("dock_x", x);
            ed.putInt("dock_y", y);
        }
        ed.apply();
    }

    private int getSavedPillX(int anchorMode, int defaultX) {
        if (uiPrefs.contains("pill_x_" + anchorMode)) {
            return uiPrefs.getInt("pill_x_" + anchorMode, defaultX);
        }
        if (anchorMode == MODE_AC && uiPrefs.contains("dock_x")) {
            return uiPrefs.getInt("dock_x", defaultX);
        }
        return defaultX;
    }

    private int getSavedPillY(int anchorMode, int defaultY) {
        if (uiPrefs.contains("pill_y_" + anchorMode)) {
            return Math.max(STATUS_BAR_PX, uiPrefs.getInt("pill_y_" + anchorMode, defaultY));
        }
        if (anchorMode == MODE_AC && uiPrefs.contains("dock_y")) {
            return Math.max(STATUS_BAR_PX, uiPrefs.getInt("dock_y", defaultY));
        }
        return Math.max(STATUS_BAR_PX, defaultY);
    }

    private void removeAllPillWindows() {
        for (LinearLayout v : groupViews) {
            if (v != null) {
                try { wm.removeView(v); } catch (Throwable ignored) {}
            }
        }
        groupViews.clear();
        groupParams.clear();
        groupLockBadges.clear();
        dockAcBtn = null;
        dockDspBtn = null;
        dockCarBtn = null;
        snapDragGroupIdx = -1;
        snapTargetGroupIdx = -1;
    }

    private void rebuildAllPillWindows() {
        removeAllPillWindows();
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int baseY = Math.max(STATUS_BAR_PX, dm.heightPixels - dp(46));

        for (int gIdx = 0; gIdx < pillGroups.size(); gIdx++) {
            List<Integer> grp = pillGroups.get(gIdx);
            int anchor = grp.get(0).intValue();
            int fallbackX = Math.max(0, dm.widthPixels - dp(192) - (pillGroups.size() - 1 - gIdx) * dp(74));
            int gx = clamp(getSavedPillX(anchor, fallbackX), 0, Math.max(0, dm.widthPixels - dp(60)));
            int gy = clamp(getSavedPillY(anchor, baseY), STATUS_BAR_PX, Math.max(STATUS_BAR_PX, dm.heightPixels - dp(38)));

            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.HORIZONTAL);
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.setBackgroundColor(Color.argb(230, 17, 20, 24));
            box.setPadding(dp(2), dp(2), dp(2), dp(2));

            LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            segLp.leftMargin = dp(1);
            segLp.rightMargin = dp(1);

            for (Integer mObj : grp) {
                int m = mObj.intValue();
                TextView seg = makePillSegment(pillName(m), pillColor(m), m, gIdx);
                if (m == MODE_AC) dockAcBtn = seg;
                else if (m == MODE_DSP) dockDspBtn = seg;
                else if (m == MODE_CAR) dockCarBtn = seg;
                box.addView(seg, segLp);
            }

            TextView badge = new TextView(this);
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            badge.setTextColor(Color.parseColor("#E3B341"));
            badge.setPadding(dp(3), 0, dp(3), 0);
            box.addView(badge);

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_SYSTEM_ERROR,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.x = gx;
            lp.y = gy;

            groupViews.add(box);
            groupParams.add(lp);
            groupLockBadges.add(badge);
            wm.addView(box, lp);
        }
        updateDockAppearance();
    }

    private TextView makePillSegment(String label, int bgColor, final int targetMode, final int groupIndex) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackgroundColor(bgColor);
        tv.setPadding(dp(11), dp(7), dp(11), dp(7));

        tv.setOnTouchListener(new View.OnTouchListener() {
            private int startX, startY;
            private float touchX, touchY;
            private boolean dragged;
            private boolean longPressHandled;
            private final Runnable longPressAction = new Runnable() {
                @Override
                public void run() {
                    if (dragged || isDockLocked()) return;
                    if (groupIndex < 0 || groupIndex >= pillGroups.size()) return;
                    longPressHandled = true;
                    List<Integer> grp = pillGroups.get(groupIndex);
                    if (grp.size() > 1) {
                        detachPill(targetMode);
                    } else {
                        boolean nv = !isPillSnapEnabled(targetMode);
                        setPillSnapEnabled(targetMode, nv);
                        Toast.makeText(DspOverlayService.this,
                                pillName(targetMode) + " Snap-To: " + (nv ? "ON" : "OFF"),
                                Toast.LENGTH_SHORT).show();
                        if (activeMode == MODE_CAR && carTab == 4) renderContent();
                    }
                }
            };

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (groupIndex < 0 || groupIndex >= groupParams.size()) return false;
                final WindowManager.LayoutParams lp = groupParams.get(groupIndex);
                final LinearLayout box = groupViews.get(groupIndex);

                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = lp.x;
                        startY = lp.y;
                        touchX = e.getRawX();
                        touchY = e.getRawY();
                        dragged = false;
                        longPressHandled = false;
                        handler.removeCallbacks(longPressAction);
                        if (!isDockLocked()) {
                            handler.postDelayed(longPressAction, LONG_PRESS_DETACH_MS);
                        }
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (isDockLocked() || longPressHandled) return true;
                        int dx = Math.round(e.getRawX() - touchX);
                        int dy = Math.round(e.getRawY() - touchY);
                        if (Math.abs(dx) > 12 || Math.abs(dy) > 12) {
                            dragged = true;
                            handler.removeCallbacks(longPressAction);
                            DisplayMetrics dm = getResources().getDisplayMetrics();
                            int maxX = Math.max(0, dm.widthPixels - Math.max(dp(40), box.getWidth()));
                            int maxY = Math.max(STATUS_BAR_PX, dm.heightPixels - Math.max(dp(30), box.getHeight()));
                            lp.x = clamp(startX + dx, 0, maxX);
                            lp.y = clamp(startY + dy, STATUS_BAR_PX, maxY);
                            try { wm.updateViewLayout(box, lp); } catch (Throwable ignored) {}

                            int hit = findSnapTargetGroup(groupIndex);
                            if (hit != snapTargetGroupIdx || groupIndex != snapDragGroupIdx) {
                                snapDragGroupIdx = (hit >= 0) ? groupIndex : -1;
                                snapTargetGroupIdx = hit;
                                updateSnapHighlights();
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        handler.removeCallbacks(longPressAction);
                        if (longPressHandled) {
                            return true;
                        }
                        if (dragged) {
                            final int hit = findSnapTargetGroup(groupIndex);
                            snapDragGroupIdx = -1;
                            snapTargetGroupIdx = -1;
                            updateSnapHighlights();
                            if (hit >= 0) {
                                handler.post(new Runnable() {
                                    @Override public void run() { fuseGroups(groupIndex, hit); }
                                });
                            } else {
                                saveGroupPosition(pillGroups.get(groupIndex), lp.x, lp.y);
                            }
                        } else if (e.getAction() == MotionEvent.ACTION_UP) {
                            if (activeMode == targetMode) closeDrawer();
                            else openDrawer(targetMode);
                        }
                        return true;
                }
                return false;
            }
        });
        return tv;
    }

    private int findSnapTargetGroup(int srcIdx) {
        if (srcIdx < 0 || srcIdx >= groupParams.size() || groupViews.size() < 2) return -1;
        WindowManager.LayoutParams sp = groupParams.get(srcIdx);
        View sv = groupViews.get(srcIdx);
        int sw = Math.max(dp(48), sv.getWidth());
        int sh = Math.max(dp(32), sv.getHeight());
        int prox = dp(24);
        boolean srcSnap = groupHasSnapEnabled(srcIdx);

        int bestIdx = -1;
        long bestDistSq = Long.MAX_VALUE;
        int scx = sp.x + sw / 2;
        int scy = sp.y + sh / 2;

        for (int i = 0; i < groupParams.size(); i++) {
            if (i == srcIdx) continue;
            // Fuse allowed whenever Snap-To is enabled in at least one of the two pills/groups
            if (!srcSnap && !groupHasSnapEnabled(i)) continue;

            WindowManager.LayoutParams dpLp = groupParams.get(i);
            View dv = groupViews.get(i);
            int dw = Math.max(dp(48), dv.getWidth());
            int dh = Math.max(dp(32), dv.getHeight());

            boolean nearX = (sp.x + sw + prox >= dpLp.x) && (sp.x - prox <= dpLp.x + dw);
            boolean nearY = (sp.y + sh + prox >= dpLp.y) && (sp.y - prox <= dpLp.y + dh);
            if (nearX && nearY) {
                int dcx = dpLp.x + dw / 2;
                int dcy = dpLp.y + dh / 2;
                long dx = scx - dcx;
                long dy = scy - dcy;
                long d2 = dx * dx + dy * dy;
                if (d2 < bestDistSq) {
                    bestDistSq = d2;
                    bestIdx = i;
                }
            }
        }
        return bestIdx;
    }

    private void updateSnapHighlights() {
        for (int i = 0; i < groupViews.size(); i++) {
            LinearLayout box = groupViews.get(i);
            if (box == null) continue;
            boolean lit = (i == snapDragGroupIdx || i == snapTargetGroupIdx);
            box.setBackgroundColor(lit ? Color.argb(245, 56, 139, 253) : Color.argb(230, 17, 20, 24));
        }
    }

    private void fuseGroups(int srcIdx, int dstIdx) {
        if (srcIdx < 0 || dstIdx < 0 || srcIdx == dstIdx
                || srcIdx >= pillGroups.size() || dstIdx >= pillGroups.size()) {
            return;
        }
        WindowManager.LayoutParams sp = groupParams.get(srcIdx);
        WindowManager.LayoutParams dpLp = groupParams.get(dstIdx);
        int sw = Math.max(dp(48), groupViews.get(srcIdx).getWidth());
        int dw = Math.max(dp(48), groupViews.get(dstIdx).getWidth());
        boolean insertLeft = (sp.x + sw / 2) < (dpLp.x + dw / 2);

        List<Integer> src = pillGroups.get(srcIdx);
        List<Integer> dst = pillGroups.get(dstIdx);
        List<Integer> merged = new ArrayList<Integer>();
        if (insertLeft) {
            merged.addAll(src);
            merged.addAll(dst);
        } else {
            merged.addAll(dst);
            merged.addAll(src);
        }

        DisplayMetrics dm = getResources().getDisplayMetrics();
        int targetX = clamp(Math.min(sp.x, dpLp.x), 0, Math.max(0, dm.widthPixels - (sw + dw)));
        int targetY = clamp(dpLp.y, STATUS_BAR_PX, Math.max(STATUS_BAR_PX, dm.heightPixels - dp(38)));

        pillGroups.set(dstIdx, merged);
        pillGroups.remove(srcIdx);
        savePillGroups();
        saveGroupPosition(merged, targetX, targetY);
        rebuildAllPillWindows();
        Toast.makeText(this, "Fused " + formatGroupLabel(merged), Toast.LENGTH_SHORT).show();
        if (activeMode == MODE_CAR && carTab == 4) renderContent();
    }

    private void detachPill(int mode) {
        int foundG = -1;
        for (int g = 0; g < pillGroups.size(); g++) {
            if (pillGroups.get(g).contains(Integer.valueOf(mode))) {
                foundG = g;
                break;
            }
        }
        if (foundG < 0 || pillGroups.get(foundG).size() <= 1) return;

        WindowManager.LayoutParams origLp = groupParams.get(foundG);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int newX = clamp(origLp.x + dp(12), 0, Math.max(0, dm.widthPixels - dp(76)));
        int newY = origLp.y - dp(48);
        if (newY < STATUS_BAR_PX) {
            newY = clamp(origLp.y + dp(48), STATUS_BAR_PX, Math.max(STATUS_BAR_PX, dm.heightPixels - dp(38)));
        }

        pillGroups.get(foundG).remove(Integer.valueOf(mode));
        List<Integer> solo = new ArrayList<Integer>();
        solo.add(Integer.valueOf(mode));
        pillGroups.add(solo);

        savePillGroups();
        saveGroupPosition(pillGroups.get(foundG), origLp.x, origLp.y);
        saveGroupPosition(solo, newX, newY);
        rebuildAllPillWindows();
        Toast.makeText(this, "Detached " + pillName(mode) + " pill (drag near another to fuse)", Toast.LENGTH_SHORT).show();
        if (activeMode == MODE_CAR && carTab == 4) renderContent();
    }

    private void splitAllPills() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int y = Math.max(STATUS_BAR_PX, dm.heightPixels - dp(46));
        pillGroups.clear();
        int[] xs = new int[]{
                Math.max(0, dm.widthPixels - dp(255)),
                Math.max(0, dm.widthPixels - dp(165)),
                Math.max(0, dm.widthPixels - dp(80))
        };
        for (int m = 0; m <= 2; m++) {
            List<Integer> solo = new ArrayList<Integer>();
            solo.add(Integer.valueOf(m));
            pillGroups.add(solo);
            saveGroupPosition(solo, xs[m], y);
        }
        savePillGroups();
        rebuildAllPillWindows();
        Toast.makeText(this, "Split into 3 independent pills (drag together to fuse)", Toast.LENGTH_SHORT).show();
        if (activeMode == MODE_CAR && carTab == 4) renderContent();
    }

    private void fuseAllPills() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int x = Math.max(0, dm.widthPixels - dp(192));
        int y = Math.max(STATUS_BAR_PX, dm.heightPixels - dp(46));
        pillGroups.clear();
        List<Integer> all = new ArrayList<Integer>();
        all.add(MODE_AC);
        all.add(MODE_DSP);
        all.add(MODE_CAR);
        pillGroups.add(all);
        savePillGroups();
        saveGroupPosition(all, x, y);
        rebuildAllPillWindows();
        Toast.makeText(this, "Fused [A/C | DSP | CAR]", Toast.LENGTH_SHORT).show();
        if (activeMode == MODE_CAR && carTab == 4) renderContent();
    }

    private void resetPillPositions() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int y = Math.max(STATUS_BAR_PX, dm.heightPixels - dp(46));
        int spacing = dp(90);
        for (int g = 0; g < pillGroups.size(); g++) {
            int x = Math.max(0, dm.widthPixels - dp(192) - (pillGroups.size() - 1 - g) * spacing);
            saveGroupPosition(pillGroups.get(g), x, y);
        }
        rebuildAllPillWindows();
        Toast.makeText(this, "Pill positions reset", Toast.LENGTH_SHORT).show();
    }

    private void updateDockAppearance() {
        if (dockAcBtn != null) {
            String acLbl = "A/C";
            if (climConnected) {
                String t = formatTempShort(climDrTemp, climDrMaxCool, climDrMaxHot);
                if (t.length() > 0) acLbl = "A/C " + t;
            }
            dockAcBtn.setText(acLbl);
        }
        boolean locked = isDockLocked();
        for (TextView badge : groupLockBadges) {
            if (badge != null) {
                badge.setText(locked ? "L" : "");
                badge.setVisibility(locked ? View.VISIBLE : View.GONE);
            }
        }
        updateSnapHighlights();
    }

    // =========================================================================
    // FULL-SCREEN / BELOW-BAR OVERLAY DRAWER (A/C, DSP, CAR)
    // =========================================================================
    private void openDrawer(int mode) {
        if (activeMode == mode && drawerView != null) {
            resetInactivityTimer();
            return;
        }
        if (drawerView != null) {
            closeDrawer();
        }

        activeMode = mode;
        pendingConfirmAction = null;
        Intent qHook = new Intent(DspContract.ACTION_WAA_QUERY_HOOK);
        qHook.setPackage(DspContract.TARGET_AA_PACKAGE);
        sendBroadcast(qHook);
        if (WirelessAaService.isRunning()) {
            Intent qSvc = new Intent(this, WirelessAaService.class);
            qSvc.setAction(WirelessAaService.ACTION_QUERY_STATE);
            startService(qSvc);
        }
        if (mode == MODE_AC) {
            sendBroadcast(new Intent(DspContract.ACTION_GET_CLIMATE));
        } else if (mode == MODE_DSP) {
            sendBroadcast(new Intent(DspContract.ACTION_GET_AMP));
            sendBroadcast(new Intent(DspContract.ACTION_GET_V4A));
        } else if (mode == MODE_CAR) {
            sendBroadcast(new Intent(DspContract.ACTION_GET_CAMERA));
            sendBroadcast(new Intent(DspContract.ACTION_GET_VEHICLE));
            sendBroadcast(new Intent(DspContract.ACTION_GET_CLIMATE));
            Intent qw = new Intent(this, WirelessAaService.class);
            qw.setAction(WirelessAaService.ACTION_QUERY_STATE);
            startService(qw);
        }

        LinearLayout root = new LinearLayout(this) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                if (ev.getAction() == MotionEvent.ACTION_DOWN || ev.getAction() == MotionEvent.ACTION_UP) {
                    resetInactivityTimer();
                }
                return super.dispatchTouchEvent(ev);
            }
        };
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.argb(248, 13, 17, 23));
        root.setPadding(dp(10), dp(8), dp(10), dp(8));

        // ---- HEADER BAR (CLOSE BUTTON ON FAR TOP-LEFT!) ----
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        Button btnClose = makeHeaderBtn("X Close", "#DA3633");
        btnClose.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeDrawer(); }
        });
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        closeLp.rightMargin = dp(8);
        header.addView(btnClose, closeLp);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        headerTitle = new TextView(this);
        headerTitle.setTextColor(Color.WHITE);
        headerTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        headerTitle.setTypeface(Typeface.DEFAULT_BOLD);
        titleCol.addView(headerTitle);

        headerSummary = new TextView(this);
        headerSummary.setTextColor(Color.parseColor("#8B949E"));
        headerSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        titleCol.addView(headerSummary);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        headerCountdown = new TextView(this);
        headerCountdown.setTextColor(Color.parseColor("#E3B341"));
        headerCountdown.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        headerCountdown.setTypeface(Typeface.DEFAULT_BOLD);
        headerCountdown.setPadding(dp(4), 0, dp(6), 0);
        header.addView(headerCountdown);

        // Quick jump to active Wireless AA + switch pills in header
        btnLaunchAaHeader = makeHeaderBtn("AA", "#238636");
        btnLaunchAaHeader.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { launchWirelessAndroidAutoUi(); }
        });
        LinearLayout.LayoutParams aaLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aaLp.leftMargin = dp(4);
        header.addView(btnLaunchAaHeader, aaLp);

        addHeaderSwitch(header, "A/C", MODE_AC, "#0E7490");
        addHeaderSwitch(header, "DSP", MODE_DSP, "#1F6FEB");
        addHeaderSwitch(header, "CAR", MODE_CAR, "#9A6700");

        btnFullToggle = makeHeaderBtn("Full", "#30363D");
        btnFullToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setFullScreen(!isFullScreen()); }
        });
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mLp.leftMargin = dp(4);
        header.addView(btnFullToggle, mLp);

        btnLockToggle = makeHeaderBtn("Lock", "#30363D");
        btnLockToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setDockLocked(!isDockLocked()); }
        });
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lLp.leftMargin = dp(4);
        header.addView(btnLockToggle, lLp);

        root.addView(header);

        // Tabs row (used by DSP and CAR modes)
        tabsRow = new LinearLayout(this);
        tabsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trLp.topMargin = dp(6);
        trLp.bottomMargin = dp(6);
        root.addView(tabsRow, trLp);

        // Scrollable content area
        ScrollView scroll = new ScrollView(this);
        tabContainer = new LinearLayout(this);
        tabContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(tabContainer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        drawerParams = buildDrawerLayoutParams();
        drawerView = root;
        wm.addView(drawerView, drawerParams);

        updateHeaderButtons();
        updateHeaderSummary();
        rebuildTabsRow();
        renderContent();
        resetInactivityTimer();
    }

    private WindowManager.LayoutParams buildDrawerLayoutParams() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        boolean fs = isFullScreen();
        int y = fs ? 0 : STATUS_BAR_PX;
        int w = dm.widthPixels;
        int h = fs ? dm.heightPixels : Math.max(200, dm.heightPixels - STATUS_BAR_PX);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                w, h,
                WindowManager.LayoutParams.TYPE_SYSTEM_ERROR,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.x = 0;
        lp.y = y;
        return lp;
    }

    private void applyDrawerWindowLayout() {
        if (drawerView == null) return;
        drawerParams = buildDrawerLayoutParams();
        try { wm.updateViewLayout(drawerView, drawerParams); } catch (Throwable ignored) {}
    }

    private void addHeaderSwitch(LinearLayout header, String label, final int targetMode, String colorHex) {
        if (targetMode == activeMode) return;
        Button b = makeHeaderBtn(label, colorHex);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openDrawer(targetMode); }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(4);
        header.addView(b, lp);
    }

    private void closeDrawer() {
        handler.removeCallbacks(countdownTick);
        activeMode = MODE_NONE;
        btnLaunchAaHeader = null;
        if (drawerView != null) {
            try { wm.removeView(drawerView); } catch (Throwable ignored) {}
            drawerView = null;
        }
    }

    private boolean isWirelessAaLaunchable() {
        return waaWirelessActive
                || WirelessAaService.STATE_BRIDGING.equals(waaSvcState)
                || "AUTHENTICATED".equals(waaAaState);
    }

    private void launchWirelessAndroidAutoUi() {
        closeDrawer();
        Intent req = new Intent(DspContract.ACTION_WAA_LAUNCH_UI);
        req.setPackage(DspContract.TARGET_AA_PACKAGE);
        sendBroadcast(req);
        if (!waaLaunchUiSupported) {
            // Immediate pre-reboot fallback: launch Honda AA MainActivity directly via LASTFUNC intent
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
    }

    private void updateHeaderButtons() {
        if (btnLaunchAaHeader != null) {
            btnLaunchAaHeader.setVisibility(isWirelessAaLaunchable() ? View.VISIBLE : View.GONE);
        }
        if (btnFullToggle != null) {
            boolean fs = isFullScreen();
            btnFullToggle.setText(fs ? "Full" : "BelowBar");
            btnFullToggle.setBackgroundColor(Color.parseColor(fs ? "#238636" : "#30363D"));
        }
        if (btnLockToggle != null) {
            boolean locked = isDockLocked();
            btnLockToggle.setText(locked ? "Locked" : "Unlock");
            btnLockToggle.setBackgroundColor(Color.parseColor(locked ? "#D29922" : "#30363D"));
        }
    }

    private void updateCountdownBadge() {
        if (headerCountdown == null) return;
        if (activeMode != MODE_NONE && isTimeoutEnabled(activeMode) && countdownRemaining > 0) {
            headerCountdown.setText(countdownRemaining + "s");
            headerCountdown.setVisibility(View.VISIBLE);
        } else {
            headerCountdown.setText("");
            headerCountdown.setVisibility(View.GONE);
        }
    }

    private void updateHeaderSummary() {
        if (headerTitle == null || headerSummary == null) return;
        if (activeMode == MODE_AC) {
            headerTitle.setText("Climate Control (Touring Dual-Zone)");
            headerSummary.setText(String.format(Locale.US,
                    "Dr: %s | Pass: %s | Fan: %d | %s | %s",
                    formatTemp(climDrTemp, climDrMaxCool, climDrMaxHot),
                    formatTemp(climAsTemp, climAsMaxCool, climAsMaxHot),
                    climFan,
                    modeName(climDrMode),
                    climConnected ? "B-CAN LIVE" : "B-CAN WAIT"));
        } else if (activeMode == MODE_DSP) {
            headerTitle.setText("Honda DSP Studio");
            headerSummary.setText(String.format(Locale.US,
                    "Amp: B%+d M%+d T%+d Sub%+d F%+d | V4A: %s (EQ %s)",
                    ampBass, ampMid, ampTreble, ampWoofer, ampFader,
                    v4aEnable ? "ON" : "OFF", v4aEqEnable ? "ON" : "OFF"));
        } else if (activeMode == MODE_CAR) {
            headerTitle.setText("Civic Touring Car Control");
            headerSummary.setText(String.format(Locale.US,
                    "Disp: %s (B%d) | LWC:%s | ECU Items: %d | Cam:%s Veh:%s",
                    dispModeName(dispMode), backlightLevel,
                    lwcTurnLink != 0 ? "ON" : "OFF",
                    customItems.size(),
                    camBridgeOk ? "OK" : "..",
                    vehBridgeOk ? "OK" : ".."));
        }
    }

    private void rebuildTabsRow() {
        if (tabsRow == null) return;
        tabsRow.removeAllViews();
        if (activeMode == MODE_AC) {
            tabsRow.setVisibility(View.GONE);
            return;
        }
        tabsRow.setVisibility(View.VISIBLE);
        if (activeMode == MODE_DSP) {
            String[] names = new String[]{"AMP (RS485)", "V4A EQ", "V4A FX", "AA AUDIO"};
            for (int i = 0; i < names.length; i++) {
                final int idx = i;
                Button tb = makeSmallBtn(names[i], dspTab == idx ? "#1F6FEB" : "#21262D");
                tb.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        dspTab = idx;
                        rebuildTabsRow();
                        renderContent();
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lp.leftMargin = (i == 0) ? 0 : dp(3);
                lp.rightMargin = (i == names.length - 1) ? 0 : dp(3);
                tabsRow.addView(tb, lp);
            }
        } else if (activeMode == MODE_CAR) {
            String[] names = new String[]{"DISP/CAM", "CAR ECU", "5G AP", "TELEM", "DOCK"};
            for (int i = 0; i < names.length; i++) {
                final int idx = i;
                Button tb = makeSmallBtn(names[i], carTab == idx ? "#9A6700" : "#21262D");
                tb.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        carTab = idx;
                        if (idx == 1) sendBroadcast(new Intent(DspContract.ACTION_GET_VEHICLE));
                        else if (idx == 2) {
                            Intent qh = new Intent(DspOverlayService.this, WirelessAaService.class);
                            qh.setAction(WirelessAaService.ACTION_QUERY_STATE);
                            startService(qh);
                        } else if (idx == 3) {
                            sendBroadcast(new Intent(DspContract.ACTION_GET_VEHICLE));
                            sendBroadcast(new Intent(DspContract.ACTION_GET_CLIMATE));
                        }
                        rebuildTabsRow();
                        renderContent();
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lp.leftMargin = (i == 0) ? 0 : dp(2);
                lp.rightMargin = (i == names.length - 1) ? 0 : dp(2);
                tabsRow.addView(tb, lp);
            }
        }
    }

    private void renderContent() {
        if (tabContainer == null || activeMode == MODE_NONE) return;
        syncingUi = true;
        tabContainer.removeAllViews();
        if (activeMode == MODE_AC) {
            buildClimatePanel(tabContainer);
        } else if (activeMode == MODE_DSP) {
            if (dspTab == 0) buildAmpTab(tabContainer);
            else if (dspTab == 1) buildV4aEqTab(tabContainer);
            else if (dspTab == 2) buildV4aFxTab(tabContainer);
            else buildRoutingTab(tabContainer);
        } else if (activeMode == MODE_CAR) {
            if (carTab == 0) buildDisplayCamTab(tabContainer);
            else if (carTab == 1) buildCarSettingsTab(tabContainer);
            else if (carTab == 2) buildWirelessApTab(tabContainer);
            else if (carTab == 3) buildTelemetryTab(tabContainer);
            else buildDockTimersTab(tabContainer);
        }
        syncingUi = false;
    }

    // =========================================================================
    // OVERLAY 1: CLIMATE CONTROL (B-CAN TOURING DUAL-ZONE °F)
    // =========================================================================
    private void buildClimatePanel(LinearLayout p) {
        // Live Dual-Zone Status Card
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setBackgroundColor(Color.parseColor("#161B22"));
        card.setPadding(dp(10), dp(8), dp(10), dp(8));

        TextView drBox = new TextView(this);
        drBox.setText("DRIVER\n" + formatTemp(climDrTemp, climDrMaxCool, climDrMaxHot));
        drBox.setTextColor(Color.parseColor("#58A6FF"));
        drBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        drBox.setTypeface(Typeface.DEFAULT_BOLD);
        drBox.setGravity(Gravity.CENTER);
        card.addView(drBox, weightLp(1f));

        TextView midBox = new TextView(this);
        midBox.setText(String.format(Locale.US,
                "SYS: %s   A/C: %s   AUTO: %s\nFAN: %d/7   MODE: %s\nSYNC: %s   AIR: %s   DEF F:%s R:%s",
                climActive != 0 ? "ON" : "OFF",
                acStatusName(climAcOn),
                climFullAuto != 0 ? "FULL" : (climFanAuto != 0 ? "FAN" : "MAN"),
                climFan,
                modeName(climDrMode),
                climSync != 0 ? "ON" : "DUAL",
                climRecfre != 0 ? "RECIRC" : "FRESH",
                climFrDef != 0 ? "ON" : "OFF",
                climRrDef != 0 ? "ON" : "OFF"));
        midBox.setTextColor(Color.parseColor("#E6EDF3"));
        midBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        midBox.setGravity(Gravity.CENTER);
        card.addView(midBox, weightLp(2.2f));

        TextView asBox = new TextView(this);
        asBox.setText("PASSENGER\n" + formatTemp(climAsTemp, climAsMaxCool, climAsMaxHot));
        asBox.setTextColor(Color.parseColor("#79C0FF"));
        asBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        asBox.setTypeface(Typeface.DEFAULT_BOLD);
        asBox.setGravity(Gravity.CENTER);
        card.addView(asBox, weightLp(1f));
        p.addView(card, blockLp(dp(6)));

        // Row 1: Fan Speed 1-7 (Guaranteed OEM AIR_TOUCH_FAN_1..7)
        addSectionLabel(p, "Fan Speed (OEM Touch B-CAN)");
        LinearLayout fanRow = makeRow();
        for (int s = 1; s <= 7; s++) {
            final int touchCmd = s - 1; // AIR_TOUCH_FAN_1..7 = 0..6
            Button b = makeSmallBtn(String.valueOf(s), climFan == s ? "#0E7490" : "#21262D");
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { sendClimateTouch(touchCmd); }
            });
            fanRow.addView(b, marginWeightLp(1f, dp(2)));
        }
        p.addView(fanRow, blockLp(dp(4)));

        // Row 2: Vent Mode + A/C ON/OFF (Guaranteed OEM AIR_TOUCH_*)
        // OEM AirconClimateScreen.setModelDisplay: 5=Face(VENT), 4=Face+Floor(BL), 3=Floor(HEAT), 2=Floor+Def(HD)
        // OEM AirconClimateScreen.setAcOnAndOffDisplay: 2=ON, 1=OFF, 0=AUTO/unselected
        addSectionLabel(p, "Vent Mode & A/C Compressor (OEM Touch B-CAN)");
        LinearLayout modeRow = makeRow();
        addClimTouchBtn(modeRow, "Face", DspContract.AIR_TOUCH_MODE_VENT, climDrMode == 5 ? "#0E7490" : "#21262D");
        addClimTouchBtn(modeRow, "Face+Floor", DspContract.AIR_TOUCH_MODE_BL, climDrMode == 4 ? "#0E7490" : "#21262D");
        addClimTouchBtn(modeRow, "Floor", DspContract.AIR_TOUCH_MODE_HEAT, climDrMode == 3 ? "#0E7490" : "#21262D");
        addClimTouchBtn(modeRow, "Floor+Def", DspContract.AIR_TOUCH_MODE_HD, climDrMode == 2 ? "#0E7490" : "#21262D");
        addClimTouchBtn(modeRow, "A/C ON", DspContract.AIR_TOUCH_AC_ON, climAcOn == 2 ? "#238636" : "#21262D");
        addClimTouchBtn(modeRow, "A/C OFF", DspContract.AIR_TOUCH_AC_OFF, climAcOn == 1 ? "#DA3633" : "#21262D");
        p.addView(modeRow, blockLp(dp(4)));

        // Row 3: Driver Temp °F + Quick Temps (OEM Voice/Control B-CAN)
        addSectionLabel(p, "Driver Temperature °F (B-CAN Control)");
        LinearLayout tempRow = makeRow();
        addClimCmdBtn(tempRow, "-1°F", DspContract.AIR_CMD_TEMP_DOWN, "#1F6FEB");
        addClimCmdBtn(tempRow, "+1°F", DspContract.AIR_CMD_TEMP_UP, "#DA3633");
        addClimCmdBtn(tempRow, "MAX COOL", DspContract.AIR_CMD_MAX_COOL, "#0E7490");
        addClimCmdBtn(tempRow, "66°", DspContract.AIR_CMD_TEMP_F_BASE + (66 - 57), "#21262D");
        addClimCmdBtn(tempRow, "68°", DspContract.AIR_CMD_TEMP_F_BASE + (68 - 57), "#21262D");
        addClimCmdBtn(tempRow, "70°", DspContract.AIR_CMD_TEMP_F_BASE + (70 - 57), "#21262D");
        addClimCmdBtn(tempRow, "72°", DspContract.AIR_CMD_TEMP_F_BASE + (72 - 57), "#21262D");
        addClimCmdBtn(tempRow, "75°", DspContract.AIR_CMD_TEMP_F_BASE + (75 - 57), "#21262D");
        addClimCmdBtn(tempRow, "MAX HEAT", DspContract.AIR_CMD_MAX_HEAT, "#9A3412");
        p.addView(tempRow, blockLp(dp(4)));

        // Row 4: System Power, AUTO, Front Defrost
        addSectionLabel(p, "System Power, Auto & Defrost (B-CAN Control)");
        LinearLayout sysRow = makeRow();
        addClimCmdBtn(sysRow, "AUTO", DspContract.AIR_CMD_AUTO, climFullAuto != 0 ? "#238636" : "#21262D");
        addClimCmdBtn(sysRow, "FULL AUTO", DspContract.AIR_CMD_FULL_AUTO, "#21262D");
        addClimCmdBtn(sysRow, "ON / OFF", DspContract.AIR_CMD_ONOFF, "#30363D");
        addClimCmdBtn(sysRow, "SYS OFF", DspContract.AIR_CMD_OFF, "#DA3633");
        addClimCmdBtn(sysRow, "FR DEF ON", DspContract.AIR_CMD_DEFROST_ON, climFrDef != 0 ? "#D29922" : "#21262D");
        addClimCmdBtn(sysRow, "FR DEF OFF", DspContract.AIR_CMD_DEFROST_OFF, "#21262D");
        p.addView(sysRow, blockLp(dp(4)));

        // Diagnostic status + inline A/C auto-close timer bar
        TextView diag = new TextView(this);
        diag.setText(String.format(Locale.US,
                "B-CAN raw: drT=%d asT=%d step05=%d maxC=%d maxH=%d | lastCmd=%s | NoResp(V=%d,P=%d)",
                climDrTemp, climAsTemp, climStep05, climDrMaxCool, climDrMaxHot,
                lastClimCmdRes == Integer.MIN_VALUE ? "-" : String.valueOf(lastClimCmdRes),
                climNoRespVoice, climNoRespPanel));
        diag.setTextColor(Color.parseColor("#8B949E"));
        diag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        p.addView(diag, blockLp(dp(4)));

        addInlineTimerRow(p, MODE_AC, "A/C Auto-Close");
    }

    private void addClimTouchBtn(LinearLayout row, String label, final int cmd, String color) {
        Button b = makeSmallBtn(label, color);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { sendClimateTouch(cmd); }
        });
        row.addView(b, marginWeightLp(1f, dp(2)));
    }

    private void addClimCmdBtn(LinearLayout row, String label, final int cmd, String color) {
        Button b = makeSmallBtn(label, color);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { sendClimateCmd(cmd); }
        });
        row.addView(b, marginWeightLp(1f, dp(2)));
    }

    private void sendClimateTouch(int cmd) {
        Intent i = new Intent(DspContract.ACTION_CLIMATE_TOUCH);
        i.putExtra(DspContract.EXTRA_CMD, cmd);
        sendBroadcast(i);
    }

    private void sendClimateCmd(int cmd) {
        Intent i = new Intent(DspContract.ACTION_CLIMATE_CMD);
        i.putExtra(DspContract.EXTRA_CMD, cmd);
        sendBroadcast(i);
    }

    // =========================================================================
    // OVERLAY 2: DSP STUDIO (EXISTING 4 TABS + PERSONAL PRESETS + TIMER ROW)
    // =========================================================================
    private void buildAmpTab(LinearLayout p) {
        LinearLayout presets = makeRow();
        addPresetBtn(presets, "Flat (0)", new Runnable() {
            @Override public void run() { applyAmpPreset(0, 0, 0, 0, 0, 0); }
        });
        addPresetBtn(presets, "Balanced+", new Runnable() {
            @Override public void run() { applyAmpPreset(4, -1, -1, -1, 4, 0); }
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

        LinearLayout row = makeRow();
        Button bLoud = makeToggleBtn("Loudness: " + (ampLoudness != 0 ? "ON" : "OFF"), ampLoudness != 0);
        bLoud.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                ampLoudness = (ampLoudness == 0) ? 1 : 0;
                sendAmpSingle(DspContract.EXTRA_LOUDNESS, ampLoudness);
                renderContent();
            }
        });
        row.addView(bLoud, marginWeightLp(1f, dp(3)));

        final String[] svcNames = new String[]{"OFF", "LOW", "MID", "HIGH"};
        Button bSvc = makeSmallBtn("SVC: " + svcNames[Math.max(0, Math.min(3, ampSvc))], "#30363D");
        bSvc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                ampSvc = (ampSvc + 1) % 4;
                sendAmpSingle(DspContract.EXTRA_SVC, ampSvc);
                renderContent();
            }
        });
        row.addView(bSvc, marginWeightLp(1f, dp(3)));

        Button bMute = makeToggleBtn(ampMute ? "MUTED" : "Mute", ampMute);
        bMute.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                ampMute = !ampMute;
                Intent i = new Intent(DspContract.ACTION_SET_AMP);
                i.putExtra(DspContract.EXTRA_MUTE, ampMute);
                sendBroadcast(i);
                renderContent();
            }
        });
        row.addView(bMute, marginWeightLp(1f, dp(3)));
        p.addView(row, blockLp(dp(6)));

        // Default Startup Volume Guard (prevents loud stereo on cold boot / LP0 wake)
        LinearLayout svRow = makeRow();
        Button bSvToggle = makeToggleBtn(
                "Startup Vol: " + (startupVolEnabled ? ("ON (" + startupVolLevel + ")") : "OFF"),
                startupVolEnabled);
        bSvToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startupVolEnabled = !startupVolEnabled;
                sendStartupVolUpdate(false);
                renderContent();
            }
        });
        svRow.addView(bSvToggle, marginWeightLp(1.3f, dp(3)));

        Button bSvApply = makeSmallBtn("Apply Vol " + startupVolLevel + " Now", "#0E7490");
        bSvApply.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sendStartupVolUpdate(true);
            }
        });
        svRow.addView(bSvApply, marginWeightLp(1f, dp(3)));
        p.addView(svRow, blockLp(dp(8)));

        addIntSlider(p, "Default Startup Vol (0–40)", DspContract.MIN_VOLUME, DspContract.MAX_VOLUME,
                startupVolLevel, new IntCallback() {
                    @Override public void onValue(int v) {
                        startupVolLevel = DspContract.clampVolume(v);
                        queueStartupVolUpdate();
                    }
                });
    }

    private void sendStartupVolUpdate(boolean applyNow) {
        DspContract.writeStartupVolConfig(this, startupVolEnabled, startupVolLevel);
        Intent i = new Intent(DspContract.ACTION_SET_STARTUP_VOL);
        i.putExtra(DspContract.EXTRA_STARTUP_VOL_ENABLED, startupVolEnabled);
        i.putExtra(DspContract.EXTRA_STARTUP_VOL_LEVEL, startupVolLevel);
        i.putExtra(DspContract.EXTRA_APPLY_NOW, applyNow);
        sendBroadcast(i);
    }

    private void queueStartupVolUpdate() {
        if (syncingUi) return;
        if (pendingStartupVolSend != null) handler.removeCallbacks(pendingStartupVolSend);
        pendingStartupVolSend = new Runnable() {
            @Override public void run() { sendStartupVolUpdate(false); }
        };
        handler.postDelayed(pendingStartupVolSend, 150);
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
        renderContent();
    }

    private void sendAmpSingle(String key, int val) {
        Intent i = new Intent(DspContract.ACTION_SET_AMP);
        i.putExtra(key, val);
        sendBroadcast(i);
        updateHeaderSummary();
    }

    private void queueAmpUpdate(final String key, final int val) {
        if (syncingUi) return;
        updateHeaderSummary();
        if (pendingAmpSend != null) handler.removeCallbacks(pendingAmpSend);
        pendingAmpSend = new Runnable() {
            @Override public void run() { sendAmpSingle(key, val); }
        };
        handler.postDelayed(pendingAmpSend, 110);
    }

    private void buildV4aEqTab(LinearLayout p) {
        LinearLayout top = makeRow();
        Button bMaster = makeToggleBtn("ViPER Master: " + (v4aEnable ? "ON" : "OFF"), v4aEnable);
        bMaster.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                v4aEnable = !v4aEnable;
                sendV4aBool(DspContract.V4A_ENABLE, v4aEnable);
                renderContent();
            }
        });
        top.addView(bMaster, marginWeightLp(1f, dp(3)));

        Button bEq = makeToggleBtn("10-Band FIR EQ: " + (v4aEqEnable ? "ON" : "OFF"), v4aEqEnable);
        bEq.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                v4aEqEnable = !v4aEqEnable;
                sendV4aBool(DspContract.V4A_EQ_ENABLE, v4aEqEnable);
                renderContent();
            }
        });
        top.addView(bEq, marginWeightLp(1f, dp(3)));
        p.addView(top);

        LinearLayout presets = makeRow();
        addPresetBtn(presets, "My Curve", new Runnable() {
            @Override public void run() { applyEqPreset(new float[]{-0.4f, -1.0f, -3.5f, 2.0f, 2.0f, 0.0f, -5.9f, -4.0f, 0.0f, 1.0f}); }
        });
        addPresetBtn(presets, "Flat", new Runnable() {
            @Override public void run() { applyEqPreset(new float[]{0, 0, 0, 0, 0, 0, 0, 0, 0, 0}); }
        });
        addPresetBtn(presets, "Civic Punch", new Runnable() {
            @Override public void run() { applyEqPreset(new float[]{3.5f, 2.5f, 0.5f, -1.0f, 0.0f, 1.0f, 0.5f, 2.0f, 3.0f, 2.5f}); }
        });
        addPresetBtn(presets, "Vocal/Gemini", new Runnable() {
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
        i.putExtra(DspContract.V4A_EQ_PRESET, "custom");
        i.putExtra(DspContract.V4A_EQ_CUSTOM, buildEqString());
        sendBroadcast(i);
        updateHeaderSummary();
        renderContent();
    }

    private void queueEqUpdate() {
        if (syncingUi) return;
        if (pendingEqSend != null) handler.removeCallbacks(pendingEqSend);
        pendingEqSend = new Runnable() {
            @Override public void run() {
                Intent i = new Intent(DspContract.ACTION_SET_V4A);
                i.putExtra(DspContract.V4A_EQ_ENABLE, true);
                i.putExtra(DspContract.V4A_EQ_PRESET, "custom");
                i.putExtra(DspContract.V4A_EQ_CUSTOM, buildEqString());
                sendBroadcast(i);
            }
        };
        handler.postDelayed(pendingEqSend, 140);
    }

    private void buildV4aFxTab(LinearLayout p) {
        LinearLayout r1 = makeRow();
        Button bTube = makeToggleBtn("Tube Sim: " + (v4aTube ? "ON" : "OFF"), v4aTube);
        bTube.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                v4aTube = !v4aTube; sendV4aBool(DspContract.V4A_TUBE_ENABLE, v4aTube); renderContent();
            }
        });
        r1.addView(bTube, marginWeightLp(1f, dp(3)));

        final String[] axModes = new String[]{"Slight", "Moderate", "Extreme"};
        Button bAx = makeToggleBtn("AnalogX: " + (v4aAnalogX ? axModes[clamp(v4aAnalogXMode, 0, 2)] : "OFF"), v4aAnalogX);
        bAx.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!v4aAnalogX) { v4aAnalogX = true; v4aAnalogXMode = 0; }
                else if (v4aAnalogXMode < 2) { v4aAnalogXMode++; }
                else { v4aAnalogX = false; }
                Intent i = new Intent(DspContract.ACTION_SET_V4A);
                i.putExtra(DspContract.V4A_ANALOGX_ENABLE, v4aAnalogX);
                i.putExtra(DspContract.V4A_ANALOGX_MODE, String.valueOf(v4aAnalogXMode));
                sendBroadcast(i);
                renderContent();
            }
        });
        r1.addView(bAx, marginWeightLp(1f, dp(3)));
        p.addView(r1, blockLp(dp(4)));

        LinearLayout r2 = makeRow();
        final String[] cureModes = new String[]{"Slight", "Moderate", "Extreme"};
        Button bCure = makeToggleBtn("Cure+: " + (v4aCure ? cureModes[clamp(v4aCureLevel, 0, 2)] : "OFF"), v4aCure);
        bCure.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!v4aCure) { v4aCure = true; v4aCureLevel = 0; }
                else if (v4aCureLevel < 2) { v4aCureLevel++; }
                else { v4aCure = false; }
                Intent i = new Intent(DspContract.ACTION_SET_V4A);
                i.putExtra(DspContract.V4A_CURE_ENABLE, v4aCure);
                i.putExtra(DspContract.V4A_CURE_CROSSFEED, String.valueOf(v4aCureLevel));
                sendBroadcast(i);
                renderContent();
            }
        });
        r2.addView(bCure, marginWeightLp(1f, dp(3)));

        Button bBass = makeToggleBtn("ViPER Bass: " + (v4aBass ? "ON" : "OFF"), v4aBass);
        bBass.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                v4aBass = !v4aBass; sendV4aBool(DspContract.V4A_BASS_ENABLE, v4aBass); renderContent();
            }
        });
        r2.addView(bBass, marginWeightLp(1f, dp(3)));
        p.addView(r2, blockLp(dp(4)));

        if (v4aBass) {
            addIntSlider(p, "Bass Boost (0=3.5dB..6=17dB)", 0, 6, clamp(v4aBassGain / 50, 0, 6), new IntCallback() {
                @Override public void onValue(int v) {
                    v4aBassGain = v * 50;
                    sendV4aStr(DspContract.V4A_BASS_GAIN, String.valueOf(v4aBassGain));
                }
            });
            addIntSlider(p, "Bass Freq (Hz)", 40, 100, clamp(v4aBassFreq, 40, 100), new IntCallback() {
                @Override public void onValue(int v) {
                    v4aBassFreq = v;
                    sendV4aStr(DspContract.V4A_BASS_FREQ, String.valueOf(v));
                }
            });
        }

        LinearLayout r3 = makeRow();
        Button bClarity = makeToggleBtn("Clarity: " + (v4aClarity ? "ON" : "OFF"), v4aClarity);
        bClarity.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                v4aClarity = !v4aClarity; sendV4aBool(DspContract.V4A_CLARITY_ENABLE, v4aClarity); renderContent();
            }
        });
        r3.addView(bClarity, marginWeightLp(1f, dp(3)));

        Button bRev = makeToggleBtn("Reverb: " + (v4aReverb ? "ON" : "OFF"), v4aReverb);
        bRev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                v4aReverb = !v4aReverb; sendV4aBool(DspContract.V4A_REVERB_ENABLE, v4aReverb); renderContent();
            }
        });
        r3.addView(bRev, marginWeightLp(1f, dp(3)));
        p.addView(r3, blockLp(dp(4)));

        if (v4aReverb) {
            addIntSlider(p, "Reverb Wet (%)", 0, 100, clamp(v4aRevWet, 0, 100), new IntCallback() {
                @Override public void onValue(int v) {
                    v4aRevWet = v; sendV4aStr(DspContract.V4A_REVERB_WET, String.valueOf(v));
                }
            });
            addIntSlider(p, "Reverb Dry (%)", 0, 100, clamp(v4aRevDry, 0, 100), new IntCallback() {
                @Override public void onValue(int v) {
                    v4aRevDry = v; sendV4aStr(DspContract.V4A_REVERB_DRY, String.valueOf(v));
                }
            });
        }

        addIntSlider(p, "Master Out Gain (%)", 40, 150, clamp(v4aOutVol, 40, 150), new IntCallback() {
            @Override public void onValue(int v) {
                v4aOutVol = v; sendV4aStr(DspContract.V4A_OUTVOL, String.valueOf(v));
            }
        });
        addIntSlider(p, "Output Limiter (%)", 30, 100, clamp(v4aLimiter, 30, 100), new IntCallback() {
            @Override public void onValue(int v) {
                v4aLimiter = v; sendV4aStr(DspContract.V4A_LIMITER, String.valueOf(v));
            }
        });
    }

    private void buildRoutingTab(LinearLayout p) {
        final File flag = new File(getFilesDir(), "disabled");
        boolean aaEnabled = !flag.exists();

        Button bAa = makeBigBtn("AA Stereo Guidance (All Speakers 0–40 + V4A): " + (aaEnabled ? "ON" : "OFF"),
                aaEnabled ? "#238636" : "#DA3633");
        bAa.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    if (flag.exists()) {
                        flag.delete();
                        Toast.makeText(DspOverlayService.this, "AA Stereo Guidance ON", Toast.LENGTH_SHORT).show();
                    } else {
                        File dir = getFilesDir();
                        if (!dir.exists()) dir.mkdirs();
                        dir.setReadable(true, false);
                        dir.setExecutable(true, false);
                        FileOutputStream fos = new FileOutputStream(flag);
                        fos.write('1');
                        fos.close();
                        flag.setReadable(true, false);
                        Toast.makeText(DspOverlayService.this, "AA Stereo Guidance OFF (stock)", Toast.LENGTH_SHORT).show();
                    }
                } catch (Exception ignored) {}
                renderContent();
            }
        });
        p.addView(bAa, blockLp(dp(6)));

        Button bKick = makeBigBtn("Force Refresh ViPER4Android EQ Now", "#1F6FEB");
        bKick.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sendBroadcast(new Intent(DspContract.ACTION_KICK_V4A));
                Toast.makeText(DspOverlayService.this, "ViPER4Android EQ refreshed", Toast.LENGTH_SHORT).show();
            }
        });
        p.addView(bKick, blockLp(dp(6)));

        addInlineTimerRow(p, MODE_DSP, "DSP Auto-Close");
    }

    // ---- CAR TAB 2: UNIFIED 5 GHZ AP (waa_ap0_ctl) & NATIVE WIRELESS AA ----
    private void buildWirelessApTab(LinearLayout p) {
        addSectionLabel(p, "Unified 5 GHz WL18xxQ AP (ap0 / waa_ap0_ctl — Zero Phone App)");
        final SharedPreferences waaPrefs = getSharedPreferences(DspContract.PREF_WAA, MODE_PRIVATE);
        boolean prefHuAp = waaPrefs.getBoolean(DspContract.PREF_WAA_HU_AP_MODE, true);
        boolean prefCpIe = waaPrefs.getBoolean(DspContract.PREF_WAA_AP_CARPLAY_IE, waaApCarPlayIe);
        int curCh = waaPrefs.getInt(DspContract.PREF_WAA_AP_CHANNEL, waaApChannel);

        boolean bridging = WirelessAaService.STATE_BRIDGING.equals(waaSvcState)
                || WirelessAaService.STATE_CONNECTING.equals(waaSvcState)
                || WirelessAaService.STATE_HANDOFF.equals(waaSvcState);
        String traffic = (waaRxBytes > 0 || waaTxBytes > 0)
                ? String.format(Locale.US, "\nTraffic   : RX %d KB  |  TX %d KB", waaRxBytes / 1024, waaTxBytes / 1024) : "";

        TextView waaInfo = new TextView(this);
        waaInfo.setBackgroundColor(Color.parseColor("#161B22"));
        waaInfo.setPadding(dp(10), dp(8), dp(10), dp(8));
        waaInfo.setTypeface(Typeface.MONOSPACE);
        waaInfo.setText("5G AP     : " + waaApStatus + (waaApActive ? (" | Clients: " + waaApClients) : "")
                + "\nEndpoint  : ap0 " + HeadUnit5gApManager.AP_IP + ":" + DspContract.DEFAULT_WAA_SERVER_PORT
                + "  (" + waaApSsid + " Ch " + curCh + ")"
                + "\nBSSID/LAN : " + (waaApBssid.length() > 0 ? waaApBssid : "--")
                + "  |  wlan0: " + (waaLocalIp.length() > 0 ? waaLocalIp : "--")
                + "\nBT RFCOMM : " + waaBtState
                + "\nAA Bridge : " + waaSvcState + "  |  Hook: " + (waaHookAlive ? ("READY (" + waaAaState + ")") : "WAITING")
                + "\nStatus    : " + waaDetail + traffic);
        waaInfo.setTextColor(Color.parseColor("#E6EDF3"));
        waaInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        p.addView(waaInfo, blockLp(dp(6)));

        // Row 1: Primary 5 GHz AP, AA UI Re-Entry & BT Controls
        LinearLayout row1 = makeRow();
        Button bHuAp = makeBigBtn("5G AP: " + (prefHuAp ? "ON" : "OFF"),
                prefHuAp ? (waaApActive ? "#238636" : "#9A6700") : "#30363D");
        bHuAp.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean nv = !waaPrefs.getBoolean(DspContract.PREF_WAA_HU_AP_MODE, true);
                waaPrefs.edit().putBoolean(DspContract.PREF_WAA_HU_AP_MODE, nv).apply();
                Intent i = new Intent(DspOverlayService.this, WirelessAaService.class);
                i.setAction(WirelessAaService.ACTION_SYNC_CONFIG);
                startService(i);
                renderContent();
            }
        });
        row1.addView(bHuAp, marginWeightLp(0.95f, dp(3)));

        boolean aaReady = isWirelessAaLaunchable();
        Button bOpenAa = makeBigBtn("Open AA", aaReady ? "#238636" : "#30363D");
        bOpenAa.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                launchWirelessAndroidAutoUi();
            }
        });
        row1.addView(bOpenAa, marginWeightLp(0.85f, dp(3)));

        Button bKickBt = makeBigBtn("Kick BT", "#1F6FEB");
        bKickBt.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(DspOverlayService.this, WirelessAaService.class);
                i.setAction(WirelessAaService.ACTION_KICK_BT);
                startService(i);
                Toast.makeText(DspOverlayService.this, "Kicked native AA Wireless BT handshake", Toast.LENGTH_SHORT).show();
            }
        });
        row1.addView(bKickBt, marginWeightLp(0.8f, dp(3)));

        Button bConn = makeBigBtn(bridging ? "Disconnect AA" : "Connect ap0",
                bridging ? "#DA3633" : "#0E7490");
        bConn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(DspOverlayService.this, WirelessAaService.class);
                boolean active = WirelessAaService.STATE_BRIDGING.equals(waaSvcState)
                        || WirelessAaService.STATE_CONNECTING.equals(waaSvcState)
                        || WirelessAaService.STATE_HANDOFF.equals(waaSvcState);
                i.setAction(active ? WirelessAaService.ACTION_DISCONNECT_NOW : WirelessAaService.ACTION_CONNECT_NOW);
                startService(i);
            }
        });
        row1.addView(bConn, marginWeightLp(1.05f, dp(3)));
        p.addView(row1, blockLp(dp(6)));

        // Row 2: Tap-Only 5 GHz AP Configuration (No Keyboard Required)
        addSectionLabel(p, "5 GHz AP Configuration (Auto-Pushed to Phone via BT RFCOMM)");
        LinearLayout row2 = makeRow();

        Button bCh = makeSmallBtn("Ch: " + curCh, "#1F6FEB");
        bCh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(DspOverlayService.this, WirelessAaService.class);
                i.setAction(WirelessAaService.ACTION_CYCLE_CHANNEL);
                startService(i);
            }
        });
        row2.addView(bCh, marginWeightLp(0.9f, dp(2)));

        Button bCpIe = makeSmallBtn("CarPlay IE: " + (prefCpIe ? "ON" : "OFF"),
                prefCpIe ? "#238636" : "#30363D");
        bCpIe.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(DspOverlayService.this, WirelessAaService.class);
                i.setAction(WirelessAaService.ACTION_TOGGLE_CARPLAY_IE);
                startService(i);
            }
        });
        row2.addView(bCpIe, marginWeightLp(1.25f, dp(2)));

        Button bRestart = makeSmallBtn("Restart AP", "#9A6700");
        bRestart.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(DspOverlayService.this, WirelessAaService.class);
                i.setAction(WirelessAaService.ACTION_RESTART_AP);
                startService(i);
                Toast.makeText(DspOverlayService.this, "Restarting 5 GHz ap0 via waa_ap0_ctl...", Toast.LENGTH_SHORT).show();
            }
        });
        row2.addView(bRestart, marginWeightLp(1.0f, dp(2)));

        Button bNewKey = makeSmallBtn("New Key", "#8957E5");
        bNewKey.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(DspOverlayService.this, WirelessAaService.class);
                i.setAction(WirelessAaService.ACTION_ROTATE_KEY);
                startService(i);
                Toast.makeText(DspOverlayService.this, "Rotated WPA2 key & restarting ap0...", Toast.LENGTH_SHORT).show();
            }
        });
        row2.addView(bNewKey, marginWeightLp(0.85f, dp(2)));

        Button bResetSsid = makeSmallBtn("Reset SSID", "#DA3633");
        bResetSsid.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(DspOverlayService.this, WirelessAaService.class);
                i.setAction(WirelessAaService.ACTION_RESET_SSID);
                startService(i);
                Toast.makeText(DspOverlayService.this, "Rotated SSID + WPA2 key & restarting ap0...", Toast.LENGTH_SHORT).show();
            }
        });
        row2.addView(bResetSsid, marginWeightLp(0.95f, dp(2)));
        p.addView(row2, blockLp(dp(6)));

        TextView note = new TextView(this);
        note.setText("Keep phone paired to Honda Bluetooth (HFP ON) and NEVER manually join ap0 in Android Wi-Fi settings "
                + "(Android Auto joins ephemerally via BT RFCOMM so 4G/5G cellular stays active for Spotify/Maps).");
        note.setTextColor(Color.parseColor("#8B949E"));
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        note.setPadding(dp(2), dp(2), dp(2), dp(4));
        p.addView(note);
    }

    // =========================================================================
    // OVERLAY 3: CAR CONTROL (DISPLAY/CAM, VEHICLE SETTINGS, TELEMETRY, TIMERS)
    // =========================================================================
    private void buildDisplayCamTab(LinearLayout p) {
        addSectionLabel(p, "Display Mode & Backlight (CameraAPService)");
        LinearLayout dRow = makeRow();
        addDispModeBtn(dRow, "DAY", 1);
        addDispModeBtn(dRow, "NIGHT", 2);
        addDispModeBtn(dRow, "SCREEN OFF", 0);
        addDispModeBtn(dRow, "SCREEN ON", 3);
        p.addView(dRow, blockLp(dp(6)));

        addIntSlider(p, "Display Backlight Brightness (0-10)", 0, 10, clamp(backlightLevel, 0, 10), new IntCallback() {
            @Override public void onValue(int v) {
                backlightLevel = v;
                queueBacklightUpdate(v);
            }
        });

        addSectionLabel(p, "Touring LaneWatch Settings (OEM CameraAPService)");
        LinearLayout lwRow = makeRow();
        Button bLwTurn = makeToggleBtn("Show w/ Turn Signal: " + (lwcTurnLink != 0 ? "ON" : "OFF"), lwcTurnLink != 0);
        bLwTurn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                lwcTurnLink = (lwcTurnLink == 0) ? 1 : 0;
                sendCamExtra(DspContract.EXTRA_LWC_TURN, lwcTurnLink);
                renderContent();
            }
        });
        lwRow.addView(bLwTurn, marginWeightLp(1f, dp(3)));

        Button bLwGuide = makeToggleBtn("Reference Line: " + (lwcGuide != 0 ? "ON" : "OFF"), lwcGuide != 0);
        bLwGuide.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                lwcGuide = (lwcGuide == 0) ? 1 : 0;
                sendCamExtra(DspContract.EXTRA_LWC_GUIDE, lwcGuide);
                renderContent();
            }
        });
        lwRow.addView(bLwGuide, marginWeightLp(1f, dp(3)));

        Button bLwWait = makeSmallBtn("After Turn Off: " + (lwcOffWait == 0 ? "0s" : "2s"), "#30363D");
        bLwWait.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                lwcOffWait = (lwcOffWait == 0) ? 1 : 0;
                sendCamExtra(DspContract.EXTRA_LWC_OFF_WAIT, lwcOffWait);
                renderContent();
            }
        });
        lwRow.addView(bLwWait, marginWeightLp(0.75f, dp(3)));
        p.addView(lwRow, blockLp(dp(6)));

        addSectionLabel(p, "Rearview Multi-Angle Camera Settings");
        LinearLayout rwcRow1 = makeRow();
        addCamChoiceBtn(rwcRow1, "Guidelines: Dynamic", DspContract.EXTRA_RWC_GUIDE, 1, rwcGuide == 1);
        addCamChoiceBtn(rwcRow1, "Guidelines: Fixed", DspContract.EXTRA_RWC_GUIDE, 0, rwcGuide == 0);
        addCamChoiceBtn(rwcRow1, "Guidelines: OFF", DspContract.EXTRA_RWC_GUIDE, 2, rwcGuide == 2);
        p.addView(rwcRow1, blockLp(dp(4)));

        LinearLayout rwcRow2 = makeRow();
        addCamChoiceBtn(rwcRow2, "View: Wide", DspContract.EXTRA_RWC_VIEW, 1, rwcView == 1);
        addCamChoiceBtn(rwcRow2, "View: Normal", DspContract.EXTRA_RWC_VIEW, 0, rwcView == 0);
        addCamChoiceBtn(rwcRow2, "View: Top-Down", DspContract.EXTRA_RWC_VIEW, 2, rwcView == 2);
        p.addView(rwcRow2, blockLp(dp(6)));
    }

    private void addDispModeBtn(LinearLayout row, String label, final int mode) {
        Button b = makeSmallBtn(label, dispMode == mode ? "#238636" : "#21262D");
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dispMode = mode;
                sendCamExtra(DspContract.EXTRA_DISP_MODE, mode);
                renderContent();
            }
        });
        row.addView(b, marginWeightLp(1f, dp(2)));
    }

    private void addCamChoiceBtn(LinearLayout row, String label, final String extra, final int val, boolean active) {
        Button b = makeSmallBtn(label, active ? "#1F6FEB" : "#21262D");
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (DspContract.EXTRA_RWC_GUIDE.equals(extra)) rwcGuide = val;
                else if (DspContract.EXTRA_RWC_VIEW.equals(extra)) rwcView = val;
                sendCamExtra(extra, val);
                renderContent();
            }
        });
        row.addView(b, marginWeightLp(1f, dp(2)));
    }

    private void sendCamExtra(String key, int val) {
        Intent i = new Intent(DspContract.ACTION_SET_CAMERA);
        i.putExtra(key, val);
        sendBroadcast(i);
        updateHeaderSummary();
    }

    private void queueBacklightUpdate(final int val) {
        if (syncingUi) return;
        updateHeaderSummary();
        if (pendingBacklightSend != null) handler.removeCallbacks(pendingBacklightSend);
        pendingBacklightSend = new Runnable() {
            @Override public void run() {
                Intent i = new Intent(DspContract.ACTION_SET_CAMERA);
                i.putExtra(DspContract.EXTRA_BACKLIGHT, val);
                i.putExtra(DspContract.EXTRA_BACKLIGHT_MODE, backlightMode);
                sendBroadcast(i);
            }
        };
        handler.postDelayed(pendingBacklightSend, 120);
    }

    // ---- CAR TAB 1: DYNAMIC VEHICLE CUSTOMIZATION (VehicleInfoManager) ----
    private void buildCarSettingsTab(LinearLayout p) {
        // Category filter + ECU query buttons
        LinearLayout catRow = makeRow();
        int[] cats = new int[]{0, 0x02, 0x05, 0x06, 0x07, 0x08, 0x03};
        String[] cNames = new String[]{"ALL", "SENSING", "KEYLESS", "LIGHTS", "DOORS", "WIPERS", "METER"};
        for (int i = 0; i < cats.length; i++) {
            final int c = cats[i];
            Button b = makeSmallBtn(cNames[i], carCatFilter == c ? "#9A6700" : "#21262D");
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    carCatFilter = c;
                    if (c > 0) {
                        Intent q = new Intent(DspContract.ACTION_GET_CUSTOMIZE_CAT);
                        q.putExtra(DspContract.EXTRA_VEH_CAT, c);
                        sendBroadcast(q);
                    } else {
                        sendBroadcast(new Intent(DspContract.ACTION_GET_VEHICLE));
                    }
                    renderContent();
                }
            });
            catRow.addView(b, marginWeightLp(1f, dp(2)));
        }
        p.addView(catRow, blockLp(dp(6)));

        LinearLayout actionRow = makeRow();
        Button bScan = makeSmallBtn("Query All Touring ECUs Now", "#1F6FEB");
        bScan.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sendBroadcast(new Intent(DspContract.ACTION_GET_VEHICLE));
                int[] allCats = new int[]{0x02, 0x03, 0x05, 0x06, 0x07, 0x08};
                for (int idx = 0; idx < allCats.length; idx++) {
                    final int c = allCats[idx];
                    handler.postDelayed(new Runnable() {
                        @Override public void run() {
                            Intent q = new Intent(DspContract.ACTION_GET_CUSTOMIZE_CAT);
                            q.putExtra(DspContract.EXTRA_VEH_CAT, c);
                            sendBroadcast(q);
                        }
                    }, idx * 250);
                }
                Toast.makeText(DspOverlayService.this, "Querying B-CAN/F-CAN ECUs...", Toast.LENGTH_SHORT).show();
            }
        });
        actionRow.addView(bScan, marginWeightLp(1f, dp(2)));
        p.addView(actionRow, blockLp(dp(4)));

        if (vehStatusMsg.length() > 0) {
            TextView st = new TextView(this);
            st.setText("ECU: " + vehStatusMsg);
            st.setTextColor(Color.parseColor("#58A6FF"));
            st.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            p.addView(st, blockLp(dp(4)));
        }

        int shown = 0;
        for (final CustomItem item : customItems) {
            if (carCatFilter != 0 && item.cat != carCatFilter) continue;
            // Never expose factory-reset ('Default') or TPMS calibration as 1-tap buttons here
            if (CustomizeCatalog.isProtected(item.cat, item.id)) continue;
            shown++;
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackgroundColor(Color.parseColor("#161B22"));
            card.setPadding(dp(8), dp(6), dp(8), dp(6));

            String curLbl = CustomizeCatalog.optionLabel(item.cat, item.id, item.val);
            String curDisp = (curLbl != null) ? curLbl : ("raw=" + item.val);
            TextView lbl = new TextView(this);
            lbl.setText(String.format(Locale.US, "%s  —  %s  [0x%02X:0x%02X]",
                    CustomizeCatalog.itemName(item.cat, item.id), curDisp, item.cat, item.id));
            lbl.setTextColor(Color.WHITE);
            lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            lbl.setTypeface(Typeface.DEFAULT_BOLD);
            card.addView(lbl);

            if (!CustomizeCatalog.hasVerifiedOptions(item.cat, item.id)) {
                TextView ro = new TextView(this);
                ro.setText("Read-only (no verified OEM option table for this ECU item)");
                ro.setTextColor(Color.parseColor("#8B949E"));
                ro.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                card.addView(ro);
                p.addView(card, blockLp(dp(4)));
                continue;
            }

            int[] opts = resolveVerifiedOptions(item.cat, item.id, item.range);
            int maxLen = 0;
            for (int vOpt : opts) {
                String ol = CustomizeCatalog.optionLabel(item.cat, item.id, vOpt);
                if (ol != null && ol.length() > maxLen) maxLen = ol.length();
            }
            int perRow = (maxLen > 18) ? 2 : (maxLen > 10 ? 3 : 6);
            LinearLayout optRow = null;
            for (int k = 0; k < opts.length; k++) {
                if (k % perRow == 0) {
                    optRow = makeRow();
                    card.addView(optRow, blockLp(dp(3)));
                }
                final int vOpt = opts[k];
                String ol = CustomizeCatalog.optionLabel(item.cat, item.id, vOpt);
                if (ol == null) ol = String.valueOf(vOpt);
                Button ob = makeSmallBtn(ol, item.val == vOpt ? "#238636" : "#21262D");
                ob.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        Intent set = new Intent(DspContract.ACTION_SET_CUSTOMIZE);
                        set.putExtra(DspContract.EXTRA_VEH_CAT, item.cat);
                        set.putExtra(DspContract.EXTRA_VEH_ID, item.id);
                        set.putExtra(DspContract.EXTRA_VEH_VAL, vOpt);
                        sendBroadcast(set);
                    }
                });
                optRow.addView(ob, marginWeightLp(1f, dp(2)));
            }
            p.addView(card, blockLp(dp(4)));
        }

        if (shown == 0) {
            TextView empty = new TextView(this);
            empty.setText("No ECU customization items loaded yet for this filter.\n"
                    + "Make sure ignition is ON (ACC/RUN, in Park) and tap 'Query All Touring ECUs Now' above.");
            empty.setTextColor(Color.parseColor("#8B949E"));
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            empty.setPadding(dp(4), dp(8), dp(4), dp(8));
            p.addView(empty);
        }
    }

    // ---- CAR TAB 2: LIVE TELEMETRY & PARK-GATED SERVICE ACTIONS ----
    private void buildTelemetryTab(LinearLayout p) {
        TextView card = new TextView(this);
        card.setBackgroundColor(Color.parseColor("#161B22"));
        card.setPadding(dp(10), dp(8), dp(10), dp(8));
        card.setTextColor(Color.parseColor("#E6EDF3"));
        card.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        card.setTypeface(Typeface.MONOSPACE);

        String coolantStr;
        if (engCoolant >= 0 && engCoolant <= 250) {
            int c = engCoolant - 40;
            int f = (int) Math.round(c * 9.0 / 5.0 + 32.0);
            coolantStr = f + "°F (" + c + "°C)";
        } else {
            coolantStr = "N/A";
        }
        String voltStr = (vehIgVolt > 0) ? String.format(Locale.US, "%.1f V (raw=%d)", vehIgVolt / 10.0, vehIgVolt) : "N/A";
        String mpgStr = (tripMpg >= 0) ? String.format(Locale.US, "%.1f (raw=%d)", tripMpg / 10.0, tripMpg) : "N/A";
        String turnStr = (vehTurnL != 0 && vehTurnR != 0) ? "HAZARD"
                : (vehTurnL != 0 ? "LEFT" : (vehTurnR != 0 ? "RIGHT" : "OFF"));
        card.setText(String.format(Locale.US,
                "B-CAN Climate Link : %s\n"
                        + "VehicleInfo Bridge : %s   | Camera Bridge: %s\n"
                        + "Gear / Shift       : %s   | Trans: %s\n"
                        + "Parking Brake      : %s   | Foot Brake: %s\n"
                        + "Driving Lockout    : %s   | Turn Signals: %s\n"
                        + "Engine Coolant     : %s   | Oil Lamp: %s\n"
                        + "IG / Battery Volt  : %s\n"
                        + "Avg Fuel (raw)     : %s   | Trip A (raw): %d\n"
                        + "ECU Settings Found : %d",
                climConnected ? "CONNECTED" : "WAITING",
                vehBridgeOk ? "CONNECTED" : "WAITING",
                camBridgeOk ? "CONNECTED" : "WAITING",
                gearName(vehGear, vehShift), transName(vehTrans),
                onOffUnknown(vehParkBrake), onOffUnknown(vehBrake),
                vehDriving == 0 ? "STOPPED" : (vehDriving == 1 ? "DRIVING" : "N/A"), turnStr,
                coolantStr, engOilLamp == 0 ? "OK" : "WARNING",
                voltStr,
                mpgStr, tripA,
                customItems.size()));
        p.addView(card, blockLp(dp(8)));

        addSectionLabel(p, "Park-Only Service Actions (Two-Tap Confirmation)");
        LinearLayout sRow = makeRow();
        addConfirmVehicleBtn(sRow, "tpms", "TPMS Calibrate", "#9A6700");
        addConfirmVehicleBtn(sRow, "maint_reset", "Maintenance Reset", "#8957E5");
        addConfirmVehicleBtn(sRow, "custom_reset", "Reset Car Settings", "#DA3633");
        p.addView(sRow, blockLp(dp(6)));

        Button bRef = makeBigBtn("Refresh Telemetry Now", "#1F6FEB");
        bRef.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { requestAllLiveStates(); }
        });
        p.addView(bRef, blockLp(dp(6)));
    }

    private void addConfirmVehicleBtn(LinearLayout row, final String action, String label, String color) {
        final boolean armed = action.equals(pendingConfirmAction);
        Button b = makeSmallBtn(armed ? "CONFIRM " + label + "?" : label, armed ? "#DA3633" : color);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (armed) {
                    pendingConfirmAction = null;
                    Intent i = new Intent(DspContract.ACTION_VEHICLE_ACTION);
                    i.putExtra(DspContract.EXTRA_VEH_ACTION, action);
                    sendBroadcast(i);
                    Toast.makeText(DspOverlayService.this, "Sent: " + action, Toast.LENGTH_SHORT).show();
                } else {
                    pendingConfirmAction = action;
                }
                renderContent();
            }
        });
        row.addView(b, marginWeightLp(1f, dp(3)));
    }

    // ---- CAR TAB 4: MAGNETIC PILL GROUPS, LOCK, FULL-SCREEN & AUTO-CLOSE TIMERS ----
    private void buildDockTimersTab(LinearLayout p) {
        addSectionLabel(p, "Floating Pill Groups & Proximity Snap-To (Drag Together to Fuse)");
        TextView grpInfo = new TextView(this);
        grpInfo.setText("Active Groups: " + formatAllGroupsLabel()
                + "\nTip: Drag any two pills/groups near each other when Snap-To is ON in at least one to fuse them. "
                + "Long-press a pill inside a fused group (when unlocked) to detach it.");
        grpInfo.setTextColor(Color.parseColor("#C9D1D9"));
        grpInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        grpInfo.setPadding(dp(2), dp(2), dp(2), dp(4));
        p.addView(grpInfo, blockLp(dp(4)));

        // Per-pill Snap-To mode toggles
        LinearLayout snapRow = makeRow();
        for (int m = 0; m <= 2; m++) {
            final int mode = m;
            boolean sn = isPillSnapEnabled(mode);
            Button sb = makeToggleBtn(pillName(mode) + " Snap-To: " + (sn ? "ON" : "OFF"), sn);
            sb.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    setPillSnapEnabled(mode, !isPillSnapEnabled(mode));
                    renderContent();
                }
            });
            snapRow.addView(sb, marginWeightLp(1f, dp(3)));
        }
        p.addView(snapRow, blockLp(dp(5)));

        // Quick group layout buttons
        LinearLayout grpRow = makeRow();
        Button bSplit = makeSmallBtn("Split All Pills", "#0E7490");
        bSplit.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { splitAllPills(); }
        });
        grpRow.addView(bSplit, marginWeightLp(1f, dp(3)));

        Button bFuse = makeSmallBtn("Fuse All [A/C|DSP|CAR]", "#1F6FEB");
        bFuse.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { fuseAllPills(); }
        });
        grpRow.addView(bFuse, marginWeightLp(1.2f, dp(3)));

        Button bRst = makeSmallBtn("Reset Pos", "#30363D");
        bRst.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { resetPillPositions(); }
        });
        grpRow.addView(bRst, marginWeightLp(0.8f, dp(3)));
        p.addView(grpRow, blockLp(dp(5)));

        // Individual detach buttons for any pill currently inside a fused group
        List<Integer> detachable = new ArrayList<Integer>();
        for (List<Integer> grp : pillGroups) {
            if (grp.size() > 1) {
                detachable.addAll(grp);
            }
        }
        if (!detachable.isEmpty()) {
            LinearLayout detRow = makeRow();
            for (final Integer mObj : detachable) {
                Button db = makeSmallBtn("Detach " + pillName(mObj.intValue()), "#9A6700");
                db.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { detachPill(mObj.intValue()); }
                });
                detRow.addView(db, marginWeightLp(1f, dp(3)));
            }
            p.addView(detRow, blockLp(dp(6)));
        }

        addSectionLabel(p, "Overlay Window & Lock Controls");
        LinearLayout r = makeRow();
        Button bFs = makeToggleBtn("Window Size: " + (isFullScreen() ? "Full Screen (800x480)" : "Below Bar (800x417)"), isFullScreen());
        bFs.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setFullScreen(!isFullScreen()); renderContent(); }
        });
        r.addView(bFs, marginWeightLp(1f, dp(3)));

        Button bLk = makeToggleBtn("Pill Position: " + (isDockLocked() ? "LOCKED" : "UNLOCKED"), isDockLocked());
        bLk.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setDockLocked(!isDockLocked()); renderContent(); }
        });
        r.addView(bLk, marginWeightLp(1f, dp(3)));
        p.addView(r, blockLp(dp(8)));

        addSectionLabel(p, "Auto-Close Inactivity Timeouts (Resets on Every Touch)");
        addInlineTimerRow(p, MODE_AC, "A/C Overlay");
        addInlineTimerRow(p, MODE_DSP, "DSP Overlay");
        addInlineTimerRow(p, MODE_CAR, "CAR Overlay");
    }

    private void addInlineTimerRow(LinearLayout p, final int mode, String title) {
        boolean en = isTimeoutEnabled(mode);
        int curSec = getTimeoutSeconds(mode);
        LinearLayout row = makeRow();
        row.setGravity(Gravity.CENTER_VERTICAL);

        Button bToggle = makeToggleBtn(title + ": " + (en ? "ON (" + curSec + "s)" : "OFF"), en);
        bToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                setTimeoutEnabled(mode, !isTimeoutEnabled(mode));
                renderContent();
            }
        });
        row.addView(bToggle, marginWeightLp(1.6f, dp(2)));

        int[] presets = new int[]{10, 15, 30, 60, 120};
        for (final int sec : presets) {
            Button pb = makeSmallBtn(sec + "s", (en && curSec == sec) ? "#1F6FEB" : "#21262D");
            pb.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    setTimeoutSeconds(mode, sec);
                    setTimeoutEnabled(mode, true);
                    renderContent();
                }
            });
            row.addView(pb, marginWeightLp(0.65f, dp(2)));
        }
        p.addView(row, blockLp(dp(5)));
    }

    // =========================================================================
    // V4A HELPERS
    // =========================================================================
    private void sendV4aBool(String key, boolean val) {
        Intent i = new Intent(DspContract.ACTION_SET_V4A);
        i.putExtra(key, val);
        sendBroadcast(i);
        updateHeaderSummary();
    }

    private void sendV4aStr(String key, String val) {
        Intent i = new Intent(DspContract.ACTION_SET_V4A);
        i.putExtra(key, val);
        sendBroadcast(i);
    }

    private void parseEqString(String s) {
        if (s == null || s.length() == 0) return;
        String[] parts = s.split(";");
        for (int i = 0; i < 10 && i < parts.length; i++) {
            try { eqBands[i] = Float.parseFloat(parts[i].trim()); } catch (Exception ignored) {}
        }
    }

    private String buildEqString() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            sb.append(String.format(Locale.US, "%.1f;", eqBands[i]));
        }
        return sb.toString();
    }

    // =========================================================================
    // FORMATTERS & UI HELPERS
    // =========================================================================
    /**
     * Exact OEM Honda MY16ADA B-CAN temperature decoding
     * (from VehicleCoordinationAirData.getTemperatureString):
     *   raw == 1             -> HI
     *   raw == 2             -> LO
     *   step05 == 1, 31..63  -> (raw / 2.0) °C
     *   step05 == 0, 16..31  -> raw °C
     *   step05 == 0, 32..60  -> (raw + 26) °F (58°F..86°F)
     */
    private String formatTemp(int raw, int maxCool, int maxHot) {
        if (maxHot != 0 || raw == 1) return "HI";
        if (maxCool != 0 || raw == 2) return "LO";
        if (raw <= 0 || raw == 255) return "--°F";
        if (climStep05 == 1) {
            if (raw >= 31 && raw <= 63) {
                return String.format(Locale.US, "%.1f°C", raw / 2.0);
            }
        } else {
            if (raw >= 32 && raw <= 60) {
                return (raw + 26) + "°F";
            }
            if (raw >= 16 && raw <= 31) {
                return raw + "°C";
            }
        }
        return raw + "°";
    }

    private String formatTempShort(int raw, int maxCool, int maxHot) {
        if (maxHot != 0 || raw == 1) return "HI";
        if (maxCool != 0 || raw == 2) return "LO";
        if (climStep05 == 1 && raw >= 31 && raw <= 63) {
            return String.format(Locale.US, "%.1f°", raw / 2.0);
        }
        if (climStep05 == 0 && raw >= 32 && raw <= 60) {
            return (raw + 26) + "°";
        }
        if (climStep05 == 0 && raw >= 16 && raw <= 31) {
            return raw + "°";
        }
        return "";
    }

    /**
     * Exact OEM AirconClimateScreen.setAcOnAndOffDisplay(mAcStateFracAc):
     *   2 = ON (mBtnOn selected), 1 = OFF (mBtnOff selected), 0/3 = AUTO/unselected
     */
    private String acStatusName(int st) {
        switch (st) {
            case 2: return "ON";
            case 1: return "OFF";
            default: return "AUTO";
        }
    }

    /**
     * Exact OEM AirconClimateScreen.setModelDisplay(mAcStateDrModeAc)
     * verified against onClickBtnListener AIR_TOUCH_DRIVER_MODE_*:
     *   5 = Face (VENT), 4 = Face+Floor (BL), 3 = Floor (HEAT), 2 = Floor+Defrost (HD), 6 = Defrost
     */
    private String modeName(int m) {
        switch (m) {
            case 5: return "Face";
            case 4: return "Face+Flr";
            case 3: return "Floor";
            case 2: return "Flr+Def";
            case 6: return "Defrost";
            case 0:
            case 1:
            case 7: return "Auto/Off";
            default: return "Mode " + m;
        }
    }

    private String gearName(int gear, int shift) {
        switch (gear) {
            case 1: return "P (Park)";
            case 2: return "R (Reverse)";
            case 4: return "N (Neutral)";
            case 8: return "D (Drive)";
        }
        switch (shift) {
            case 0: return "P (Park)";
            case 1: return "R (Reverse)";
            case 2: return "N (Neutral)";
            case 3: return "D/S/L";
        }
        return "N/A";
    }

    private String transName(int t) {
        switch (t) {
            case 0: return "MT";
            case 1: return "AMT";
            case 2: return "AT";
            case 3: return "CVT";
            case 4: return "DCT";
            case 5: return "5AT";
            case 6: return "6AT";
            case 7: return "7AT";
            default: return "N/A";
        }
    }

    private String onOffUnknown(int v) {
        if (v == 1) return "ON";
        if (v == 0) return "OFF";
        return "N/A";
    }

    private int[] resolveVerifiedOptions(int cat, int id, int[] rawRange) {
        int count = CustomizeCatalog.optionCount(cat, id);
        if (rawRange != null && rawRange.length > 0) {
            int[] expanded = expandRange(rawRange);
            // Filter strictly to valid 1..count indices that have verified OEM labels
            List<Integer> valid = new ArrayList<Integer>();
            for (int v : expanded) {
                if (v >= 1 && v <= count && CustomizeCatalog.optionLabel(cat, id, v) != null) {
                    valid.add(v);
                }
            }
            if (!valid.isEmpty()) {
                int[] out = new int[valid.size()];
                for (int i = 0; i < valid.size(); i++) out[i] = valid.get(i);
                return out;
            }
        }
        int[] out = new int[count];
        for (int i = 0; i < count; i++) out[i] = i + 1;
        return out;
    }

    private String dispModeName(int m) {
        switch (m) {
            case 0: return "OFF";
            case 1: return "DAY";
            case 2: return "NIGHT";
            case 3: return "ON";
            default: return String.valueOf(m);
        }
    }

    private interface IntCallback { void onValue(int v); }
    private interface FloatCallback { void onValue(float v); }

    private void addSectionLabel(LinearLayout p, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#8B949E"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(2);
        p.addView(tv, lp);
    }

    private void addIntSlider(LinearLayout p, final String label, final int min, int max, int current, final IntCallback cb) {
        LinearLayout row = makeRow();
        row.setGravity(Gravity.CENTER_VERTICAL);
        final TextView tv = new TextView(this);
        tv.setText(String.format(Locale.US, "%s: %d", label, current));
        tv.setTextColor(Color.parseColor("#E6EDF3"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setMinWidth(dp(165));
        row.addView(tv);

        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        sb.setProgress(clamp(current - min, 0, max - min));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int val = min + progress;
                tv.setText(String.format(Locale.US, "%s: %d", label, val));
                if (fromUser) cb.onValue(val);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { resetInactivityTimer(); }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { resetInactivityTimer(); }
        });
        row.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        p.addView(row, blockLp(dp(3)));
    }

    private void addEqSlider(LinearLayout p, final String label, float currentDb, final FloatCallback cb) {
        LinearLayout row = makeRow();
        row.setGravity(Gravity.CENTER_VERTICAL);
        final TextView tv = new TextView(this);
        tv.setText(String.format(Locale.US, "%-5s %+5.1f dB", label, currentDb));
        tv.setTextColor(Color.parseColor("#E6EDF3"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setMinWidth(dp(120));
        row.addView(tv);

        SeekBar sb = new SeekBar(this);
        sb.setMax(240); // -12.0 .. +12.0 dB in 0.1 dB steps
        sb.setProgress(clamp(Math.round((currentDb + 12.0f) * 10.0f), 0, 240));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                float db = (progress - 120) / 10.0f;
                tv.setText(String.format(Locale.US, "%-5s %+5.1f dB", label, db));
                if (fromUser) cb.onValue(db);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { resetInactivityTimer(); }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { resetInactivityTimer(); }
        });
        row.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        p.addView(row, blockLp(dp(1)));
    }

    private void addPresetBtn(LinearLayout row, String name, final Runnable action) {
        Button b = makeSmallBtn(name, "#30363D");
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { action.run(); }
        });
        row.addView(b, marginWeightLp(1f, dp(2)));
    }

    private LinearLayout makeRow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        return r;
    }

    private Button makeHeaderBtn(String label, String hexBg) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor(hexBg));
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setPadding(dp(10), dp(7), dp(10), dp(7));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        return b;
    }

    private Button makeSmallBtn(String label, String hexBg) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor(hexBg));
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setPadding(dp(6), dp(8), dp(6), dp(8));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        return b;
    }

    private Button makeToggleBtn(String label, boolean on) {
        return makeSmallBtn(label, on ? "#238636" : "#30363D");
    }

    private Button makeBigBtn(String label, String hexBg) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor(hexBg));
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setPadding(dp(10), dp(12), dp(10), dp(12));
        return b;
    }

    private LinearLayout.LayoutParams blockLp(int bottomMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = bottomMargin;
        return lp;
    }

    private LinearLayout.LayoutParams weightLp(float w) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
    }

    private LinearLayout.LayoutParams marginWeightLp(float w, int m) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
        lp.leftMargin = m;
        lp.rightMargin = m;
        return lp;
    }

    private int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private int[] expandRange(int[] range) {
        if (range == null || range.length == 0) return new int[]{1, 2, 3};
        if (range.length == 2 && range[1] >= range[0] && (range[1] - range[0]) <= 20) {
            int len = range[1] - range[0] + 1;
            int[] out = new int[len];
            for (int i = 0; i < len; i++) out[i] = range[0] + i;
            return out;
        }
        return range;
    }

    private int[] parseIntCsv(String csv) {
        if (csv == null || csv.trim().length() == 0) return new int[0];
        String[] parts = csv.split(",");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            out[i] = parseInt(parts[i], i);
        }
        return out;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
