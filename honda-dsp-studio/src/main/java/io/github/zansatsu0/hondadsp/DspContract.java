package io.github.zansatsu0.hondadsp;

public final class DspContract {
    private DspContract() {}

    // =========================================================================
    // 1. Gateway Amp (AvApService -> CpuCom -> RS-485)
    // =========================================================================
    public static final String ACTION_GET_AMP = "io.github.zansatsu0.hondadsp.GET_AMP_STATE";
    public static final String ACTION_SET_AMP = "io.github.zansatsu0.hondadsp.SET_AMP_STATE";
    public static final String ACTION_AMP_STATE = "io.github.zansatsu0.hondadsp.AMP_STATE";
    public static final String ACTION_SET_AA_MIC = "io.github.zansatsu0.hondadsp.SET_AA_MIC";
    public static final String ACTION_SET_STARTUP_VOL = "io.github.zansatsu0.hondadsp.SET_STARTUP_VOL";

    public static final String EXTRA_AA_MIC_OPEN = "aa_mic_open";
    public static final String EXTRA_BASS = "bass";
    public static final String EXTRA_MID = "middle";
    public static final String EXTRA_TREBLE = "treble";
    public static final String EXTRA_WOOFER = "woofer";
    public static final String EXTRA_FADER = "fader";
    public static final String EXTRA_BALANCE = "balance";
    public static final String EXTRA_LOUDNESS = "loudness";
    public static final String EXTRA_SVC = "svc";
    public static final String EXTRA_VOLUME = "volume";
    public static final String EXTRA_MUTE = "mute";
    public static final String EXTRA_STARTUP_VOL_ENABLED = "startup_vol_enabled";
    public static final String EXTRA_STARTUP_VOL_LEVEL = "startup_vol_level";
    public static final String EXTRA_APPLY_NOW = "apply_now";

    public static final boolean DEFAULT_STARTUP_VOL_ENABLED = true;
    public static final int DEFAULT_STARTUP_VOL_LEVEL = 15;
    public static final int MIN_VOLUME = 0;
    public static final int MAX_VOLUME = 40;
    public static final String STARTUP_VOL_CFG_NAME = "startup_vol.cfg";
    public static final String STARTUP_VOL_CFG_PATH = "/data/data/cn.autohack.coolui/files/startup_vol.cfg";
    public static final String PREF_STARTUP_VOL_ENABLED = "startup_vol_enabled";
    public static final String PREF_STARTUP_VOL_LEVEL = "startup_vol_level";

    // =========================================================================
    // 2. ViPER4Android (libv4a_fx_ics.so Session 0)
    // =========================================================================
    public static final String ACTION_GET_V4A = "io.github.zansatsu0.hondadsp.GET_V4A_STATE";
    public static final String ACTION_SET_V4A = "io.github.zansatsu0.hondadsp.SET_V4A_STATE";
    public static final String ACTION_KICK_V4A = "io.github.zansatsu0.hondadsp.KICK_V4A";
    public static final String ACTION_V4A_STATE = "io.github.zansatsu0.hondadsp.V4A_STATE";

    public static final String V4A_ENABLE = "viper4android.headphonefx.enable";
    public static final String V4A_EQ_ENABLE = "viper4android.headphonefx.fireq.enable";
    public static final String V4A_EQ_PRESET = "viper4android.headphonefx.fireq";
    public static final String V4A_EQ_CUSTOM = "viper4android.headphonefx.fireq.custom";
    public static final String V4A_TUBE_ENABLE = "viper4android.headphonefx.tube.enable";
    public static final String V4A_ANALOGX_ENABLE = "viper4android.headphonefx.analogx.enable";
    public static final String V4A_ANALOGX_MODE = "viper4android.headphonefx.analogx.mode";
    public static final String V4A_CURE_ENABLE = "viper4android.headphonefx.cure.enable";
    public static final String V4A_CURE_CROSSFEED = "viper4android.headphonefx.cure.crossfeed";
    public static final String V4A_BASS_ENABLE = "viper4android.headphonefx.fidelity.bass.enable";
    public static final String V4A_BASS_MODE = "viper4android.headphonefx.fidelity.bass.mode";
    public static final String V4A_BASS_FREQ = "viper4android.headphonefx.fidelity.bass.freq";
    public static final String V4A_BASS_GAIN = "viper4android.headphonefx.fidelity.bass.gain";
    public static final String V4A_CLARITY_ENABLE = "viper4android.headphonefx.fidelity.clarity.enable";
    public static final String V4A_CLARITY_MODE = "viper4android.headphonefx.fidelity.clarity.mode";
    public static final String V4A_CLARITY_GAIN = "viper4android.headphonefx.fidelity.clarity.gain";
    public static final String V4A_REVERB_ENABLE = "viper4android.headphonefx.reverb.enable";
    public static final String V4A_REVERB_ROOMSIZE = "viper4android.headphonefx.reverb.roomsize";
    public static final String V4A_REVERB_WET = "viper4android.headphonefx.reverb.wet";
    public static final String V4A_REVERB_DRY = "viper4android.headphonefx.reverb.dry";
    public static final String V4A_OUTVOL = "viper4android.headphonefx.outvol";
    public static final String V4A_LIMITER = "viper4android.headphonefx.limiter";

    // =========================================================================
    // 3. Climate / HVAC + Engine/Trip Telemetry (VehicleCoordinationService)
    // =========================================================================
    public static final String ACTION_GET_CLIMATE = "io.github.zansatsu0.hondadsp.car.GET_CLIMATE";
    public static final String ACTION_CLIMATE_TOUCH = "io.github.zansatsu0.hondadsp.car.CLIMATE_TOUCH";
    public static final String ACTION_CLIMATE_CMD = "io.github.zansatsu0.hondadsp.car.CLIMATE_CMD";
    public static final String ACTION_CLIMATE_STATE = "io.github.zansatsu0.hondadsp.car.CLIMATE_STATE";

    public static final String EXTRA_CMD = "cmd";
    public static final String EXTRA_CMD_RESULT = "cmd_result";
    public static final String EXTRA_CLIM_CONN = "clim_conn";
    public static final String EXTRA_CLIM_ACTIVE = "clim_active";
    public static final String EXTRA_CLIM_AC_ON = "clim_ac_on";
    public static final String EXTRA_CLIM_FULL_AUTO = "clim_full_auto";
    public static final String EXTRA_CLIM_FAN_AUTO = "clim_fan_auto";
    public static final String EXTRA_CLIM_FAN = "clim_fan";
    public static final String EXTRA_CLIM_DR_MODE = "clim_dr_mode";
    public static final String EXTRA_CLIM_AS_MODE = "clim_as_mode";
    public static final String EXTRA_CLIM_DR_TEMP = "clim_dr_temp";
    public static final String EXTRA_CLIM_AS_TEMP = "clim_as_temp";
    public static final String EXTRA_CLIM_DR_MAX_COOL = "clim_dr_max_cool";
    public static final String EXTRA_CLIM_DR_MAX_HOT = "clim_dr_max_hot";
    public static final String EXTRA_CLIM_AS_MAX_COOL = "clim_as_max_cool";
    public static final String EXTRA_CLIM_AS_MAX_HOT = "clim_as_max_hot";
    public static final String EXTRA_CLIM_FR_DEF = "clim_fr_def";
    public static final String EXTRA_CLIM_RR_DEF = "clim_rr_def";
    public static final String EXTRA_CLIM_RECFRE = "clim_recfre";
    public static final String EXTRA_CLIM_SYNC = "clim_sync";
    public static final String EXTRA_CLIM_STEP05 = "clim_step05";
    public static final String EXTRA_CLIM_VARIATION = "clim_variation";
    public static final String EXTRA_CLIM_NO_RESP_VOICE = "clim_no_resp_voice";
    public static final String EXTRA_CLIM_NO_RESP_PANEL = "clim_no_resp_panel";
    public static final String EXTRA_ENG_COOLANT = "eng_coolant";
    public static final String EXTRA_ENG_OIL_LAMP = "eng_oil_lamp";
    public static final String EXTRA_TRIP_MPG = "trip_mpg";
    public static final String EXTRA_TRIP_A = "trip_a";

    // OEM Touchscreen commands (sendAirConditionerInputCommand, 0..12)
    public static final int AIR_TOUCH_FAN_1 = 0;
    public static final int AIR_TOUCH_FAN_2 = 1;
    public static final int AIR_TOUCH_FAN_3 = 2;
    public static final int AIR_TOUCH_FAN_4 = 3;
    public static final int AIR_TOUCH_FAN_5 = 4;
    public static final int AIR_TOUCH_FAN_6 = 5;
    public static final int AIR_TOUCH_FAN_7 = 6;
    public static final int AIR_TOUCH_MODE_HD = 7;     // Floor + Defrost
    public static final int AIR_TOUCH_MODE_HEAT = 8;   // Floor
    public static final int AIR_TOUCH_MODE_BL = 9;     // Bi-Level (Face + Floor)
    public static final int AIR_TOUCH_MODE_VENT = 10;  // Face
    public static final int AIR_TOUCH_AC_OFF = 11;
    public static final int AIR_TOUCH_AC_ON = 12;

    // OEM Voice/Full-Control commands (sendControlCommand, 0..92)
    public static final int AIR_CMD_OFF = 0;
    public static final int AIR_CMD_AUTO = 1;
    public static final int AIR_CMD_ONOFF = 2;
    public static final int AIR_CMD_MAX_COOL = 3;
    public static final int AIR_CMD_MAX_HEAT = 4;
    public static final int AIR_CMD_FULL_AUTO = 5;
    public static final int AIR_CMD_AC_OFF = 6;
    public static final int AIR_CMD_AC_ON = 7;
    public static final int AIR_CMD_AC_TOGGLE = 8;
    public static final int AIR_CMD_MODE_VENT = 9;
    public static final int AIR_CMD_MODE_BL = 10;
    public static final int AIR_CMD_MODE_HEAT = 11;
    public static final int AIR_CMD_MODE_HD = 12;
    public static final int AIR_CMD_FAN_UP = 13;
    public static final int AIR_CMD_FAN_DOWN = 14;
    public static final int AIR_CMD_TEMP_UP = 22;
    public static final int AIR_CMD_TEMP_DOWN = 23;
    public static final int AIR_CMD_TEMP_F_BASE = 59; // 59 = 57F .. 89 = 87F
    public static final int AIR_CMD_DEFROST_OFF = 90;
    public static final int AIR_CMD_DEFROST_ON = 91;
    public static final int AIR_CMD_DEFROST_TOGGLE = 92;

    // =========================================================================
    // 4. Vehicle Customization & Telemetry (VehicleInfoManagerApService)
    // =========================================================================
    public static final String ACTION_GET_VEHICLE = "io.github.zansatsu0.hondadsp.car.GET_VEHICLE";
    public static final String ACTION_GET_CUSTOMIZE_CAT = "io.github.zansatsu0.hondadsp.car.GET_CUSTOMIZE_CAT";
    public static final String ACTION_SET_CUSTOMIZE = "io.github.zansatsu0.hondadsp.car.SET_CUSTOMIZE";
    public static final String ACTION_VEHICLE_ACTION = "io.github.zansatsu0.hondadsp.car.VEHICLE_ACTION";
    public static final String ACTION_VEHICLE_STATE = "io.github.zansatsu0.hondadsp.car.VEHICLE_STATE";

    public static final String EXTRA_VEH_CAT = "veh_cat";
    public static final String EXTRA_VEH_ID = "veh_id";
    public static final String EXTRA_VEH_VAL = "veh_val";
    public static final String EXTRA_VEH_ACTION = "veh_action";
    public static final String EXTRA_VEH_MSG = "veh_msg";
    public static final String EXTRA_VEH_GEAR = "veh_gear";
    public static final String EXTRA_VEH_SHIFT = "veh_shift";
    public static final String EXTRA_VEH_TRANS = "veh_trans";
    public static final String EXTRA_VEH_PARK_BRAKE = "veh_park_brake";
    public static final String EXTRA_VEH_BRAKE = "veh_brake";
    public static final String EXTRA_VEH_DRIVING = "veh_driving";
    public static final String EXTRA_VEH_IG_VOLT = "veh_ig_volt";
    public static final String EXTRA_VEH_TURN_L = "veh_turn_l";
    public static final String EXTRA_VEH_TURN_R = "veh_turn_r";
    public static final String EXTRA_VEH_ITEMS = "veh_items";       // ArrayList<String>: "cat|id|val|func|rangeCsv"
    public static final String EXTRA_VEH_BRIDGE_OK = "veh_bridge_ok";

    // =========================================================================
    // 5. Camera / LaneWatch & Display Backlight (CameraAPService)
    // =========================================================================
    public static final String ACTION_GET_CAMERA = "io.github.zansatsu0.hondadsp.car.GET_CAMERA";
    public static final String ACTION_SET_CAMERA = "io.github.zansatsu0.hondadsp.car.SET_CAMERA";
    public static final String ACTION_CAMERA_STATE = "io.github.zansatsu0.hondadsp.car.CAMERA_STATE";

    public static final String EXTRA_CAM_BRIDGE_OK = "cam_bridge_ok";
    public static final String EXTRA_DISP_MODE = "disp_mode";       // 0=OFF, 1=DAY, 2=NIGHT, 3=ON
    public static final String EXTRA_BACKLIGHT = "backlight";
    public static final String EXTRA_BACKLIGHT_MODE = "backlight_mode";
    public static final String EXTRA_BACKLIGHT_TYPE = "backlight_type";
    public static final String EXTRA_LWC_TURN = "lwc_turn";         // 0/1
    public static final String EXTRA_LWC_GUIDE = "lwc_guide";       // 0/1
    public static final String EXTRA_LWC_OFF_WAIT = "lwc_off_wait"; // 0/1
    public static final String EXTRA_RWC_GUIDE = "rwc_guide";       // 0=Fixed, 1=Dynamic, 2=Off
    public static final String EXTRA_RWC_VIEW = "rwc_view";         // 0=Normal, 1=Wide, 2=Top-Down
    public static final String EXTRA_STEER_ANGLE = "steer_angle";

    // =========================================================================
    // 6. AA Stereo Guidance kill-switch flag
    // =========================================================================
    public static final String DISABLED_FLAG = "/data/data/cn.autohack.coolui/files/disabled";

    // =========================================================================
    // 7. Native 5 GHz Wireless AA Bridge & Unified ap0 (waa_ap0_ctl) Contract
    // =========================================================================
    public static final String TARGET_AA_PACKAGE = "com.mitsubishielectric.ada.app.androidauto";
    public static final String PERM_SHARED_AP_STATE = "io.github.zansatsu0.hondadsp.permission.SHARED_AP_STATE";

    public static final String ACTION_WAA_CONNECT = "io.github.zansatsu0.hondadsp.waa.CONNECT";
    public static final String ACTION_WAA_DISCONNECT = "io.github.zansatsu0.hondadsp.waa.DISCONNECT";
    public static final String ACTION_WAA_LAUNCH_UI = "io.github.zansatsu0.hondadsp.waa.LAUNCH_UI";
    public static final String ACTION_WAA_ENSURE_BT_ON = "io.github.zansatsu0.hondadsp.waa.ENSURE_BT_ON";
    public static final String ACTION_WAA_STEERING_SW = "io.github.zansatsu0.hondadsp.waa.STEERING_SW";
    public static final String ACTION_WAA_MEDIA_KEY = "io.github.zansatsu0.hondadsp.waa.MEDIA_KEY";
    public static final String ACTION_WAA_HH_MAP_SYNC = "io.github.zansatsu0.hondadsp.waa.HH_MAP_SYNC";
    public static final String ACTION_WAA_QUERY_HOOK = "io.github.zansatsu0.hondadsp.waa.QUERY_HOOK";
    public static final String ACTION_WAA_HOOK_STATE = "io.github.zansatsu0.hondadsp.waa.HOOK_STATE";
    public static final String ACTION_WAA_SERVICE_STATE = "io.github.zansatsu0.hondadsp.waa.SERVICE_STATE";
    public static final String ACTION_WAA_QUERY_AP = "io.github.zansatsu0.hondadsp.waa.QUERY_AP";
    public static final String ACTION_WAA_AP_STATE = "io.github.zansatsu0.hondadsp.waa.AP_STATE";

    public static final String EXTRA_WAA_SOCKET = "waa_socket";
    public static final String EXTRA_WAA_FORCE = "waa_force";
    public static final String EXTRA_WAA_SW_TYPE = "waa_sw_type";
    public static final String EXTRA_WAA_KEYCODE = "waa_keycode";
    public static final String EXTRA_WAA_HH_KEY5_SHORT = "waa_hh_key5_short";
    public static final String EXTRA_WAA_HH_KEY6_SHORT = "waa_hh_key6_short";
    public static final String EXTRA_WAA_HOOK_ALIVE = "waa_hook_alive";
    public static final String EXTRA_WAA_AA_STATE = "waa_aa_state";
    public static final String EXTRA_WAA_WIRELESS_ACTIVE = "waa_wireless_active";
    public static final String EXTRA_WAA_LAUNCH_UI_SUPPORTED = "launch_ui_supported";
    public static final String EXTRA_WAA_HOOK_MSG = "waa_hook_msg";

    public static final String EXTRA_WAA_SVC_STATE = "waa_svc_state";
    public static final String EXTRA_WAA_SVC_DETAIL = "waa_svc_detail";
    public static final String EXTRA_WAA_LOCAL_IP = "waa_local_ip";
    public static final String EXTRA_WAA_PEER = "waa_peer";
    public static final String EXTRA_WAA_LISTENING = "waa_listening";
    public static final String EXTRA_WAA_RX_BYTES = "waa_rx_bytes";
    public static final String EXTRA_WAA_TX_BYTES = "waa_tx_bytes";

    public static final String EXTRA_WAA_ENSURE_AP = "waa_ensure_ap";
    public static final String EXTRA_WAA_AP_ACTIVE = "waa_ap_active";
    public static final String EXTRA_WAA_AP_STATUS = "waa_ap_status";
    public static final String EXTRA_WAA_AP_IFACE = "waa_ap_iface";
    public static final String EXTRA_WAA_AP_IP = "waa_ap_ip";
    public static final String EXTRA_WAA_AP_SSID = "waa_ap_ssid";
    public static final String EXTRA_WAA_AP_PSK = "waa_ap_psk";
    public static final String EXTRA_WAA_AP_BSSID = "waa_ap_bssid";
    public static final String EXTRA_WAA_AP_CHANNEL = "waa_ap_channel";
    public static final String EXTRA_WAA_AP_CLIENTS = "waa_ap_clients";
    public static final String EXTRA_WAA_AP_CARPLAY_IE = "waa_ap_carplay_ie";
    public static final String EXTRA_WAA_AP_VENDOR_IE_HEX = "waa_ap_vendor_ie_hex";
    public static final String EXTRA_WAA_BT_STATE = "waa_bt_state";

    public static final String PREF_WAA = "waa_bridge_prefs";
    public static final String PREF_WAA_HU_AP_MODE = "waa_hu_ap_5g";          // default true (WL18xxQ 5 GHz ap0 + BT RFCOMM)
    public static final String PREF_WAA_AUTO_ENABLE_BT = "waa_auto_enable_bt"; // default true (keep HandsFreeLink/BlueZ ON)
    public static final String PREF_WAA_AP_SSID = "waa_ap_ssid";
    public static final String PREF_WAA_AP_PSK = "waa_ap_psk";
    public static final String PREF_WAA_AP_CHANNEL = "waa_ap_ch";             // default 149 (5745 MHz UNII-3 non-DFS)
    public static final String PREF_WAA_AP_CARPLAY_IE = "waa_ap_carplay_ie";  // default true (Apple 00:A0:40 beacon IE)

    public static final int DEFAULT_WAA_CLIENT_PORT = 5277;
    public static final int DEFAULT_WAA_SERVER_PORT = 5288;

    public static int clampVolume(int vol) {
        if (vol < MIN_VOLUME) return MIN_VOLUME;
        if (vol > MAX_VOLUME) return MAX_VOLUME;
        return vol;
    }

    /**
     * Reads [enabled(0|1), level(0..40)] from the world-readable cross-process config file
     * so AvApService can apply the default startup volume immediately on cold boot / LP0 wake.
     */
    public static int[] readStartupVolConfig() {
        int enabled = DEFAULT_STARTUP_VOL_ENABLED ? 1 : 0;
        int level = DEFAULT_STARTUP_VOL_LEVEL;
        java.io.BufferedReader br = null;
        try {
            java.io.File f = new java.io.File(STARTUP_VOL_CFG_PATH);
            if (!f.exists() || !f.canRead()) {
                return new int[]{enabled, level};
            }
            br = new java.io.BufferedReader(new java.io.FileReader(f));
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("enabled=")) {
                    enabled = "0".equals(line.substring(8).trim()) ? 0 : 1;
                } else if (line.startsWith("level=")) {
                    level = clampVolume(Integer.parseInt(line.substring(6).trim()));
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (br != null) {
                try { br.close(); } catch (Throwable ignored) {}
            }
        }
        return new int[]{enabled, level};
    }

    /**
     * Persists startup volume settings to both SharedPreferences and world-readable startup_vol.cfg.
     */
    public static void writeStartupVolConfig(android.content.Context ctx, boolean enabled, int level) {
        int clamped = clampVolume(level);
        if (ctx != null) {
            try {
                ctx.getSharedPreferences("dsp_overlay_prefs", android.content.Context.MODE_PRIVATE)
                        .edit()
                        .putBoolean(PREF_STARTUP_VOL_ENABLED, enabled)
                        .putInt(PREF_STARTUP_VOL_LEVEL, clamped)
                        .apply();
            } catch (Throwable ignored) {}
            java.io.FileOutputStream fos = null;
            try {
                java.io.File filesDir = ctx.getFilesDir();
                if (!filesDir.exists()) filesDir.mkdirs();
                filesDir.setReadable(true, false);
                filesDir.setExecutable(true, false);
                java.io.File parent = filesDir.getParentFile();
                if (parent != null) parent.setExecutable(true, false);
                java.io.File cfg = new java.io.File(filesDir, STARTUP_VOL_CFG_NAME);
                String body = "enabled=" + (enabled ? 1 : 0) + "\nlevel=" + clamped + "\n";
                fos = new java.io.FileOutputStream(cfg, false);
                fos.write(body.getBytes("UTF-8"));
                fos.flush();
                cfg.setReadable(true, false);
            } catch (Throwable ignored) {
            } finally {
                if (fos != null) {
                    try { fos.close(); } catch (Throwable ignored) {}
                }
            }
        }
    }
}
