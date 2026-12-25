package io.github.zansatsu0.headunitdiag;

/**
 * Shared broadcast actions, extras, storage paths, and tag filters matching
 * {@code honda-dsp-studio}'s {@code DspContract.java} and {@code WirelessAaService.java}
 * 100% (API 17 / Android 4.2.2 compatible).
 */
public final class DiagContract {
    private DiagContract() {}

    public static final String LOG_TAG = "WAA-Diag";
    public static final String VERSION_NAME = "2.3.1";

    // Common quick-access directory & artifacts
    public static final String PUBLIC_DIAG_DIR = "/sdcard/waa-diag";
    public static final String FILE_TIMELINE = "timeline.jsonl";
    public static final String FILE_LATEST_STATUS = "latest_status.json";
    public static final String FILE_ORDER_REPORT = "order_of_operations.json";
    public static final String FILE_FOCUSED_LOGCAT = "focused_logcat.log";
    public static final String FILE_SESSION_LOGCAT = "session_logcat.log";
    public static final long TIMELINE_MAX_BYTES = 2L * 1024L * 1024L;
    public static final long TIMELINE_KEEP_BYTES = 1536L * 1024L;
    public static final long SESSION_LOGCAT_MAX_BYTES = 1536L * 1024L;
    public static final long SESSION_LOGCAT_KEEP_BYTES = 1024L * 1024L;

    // Headless control & UI update intents for io.github.zansatsu0.headunitdiag
    public static final String ACTION_RUN_PROBE = "io.github.zansatsu0.headunitdiag.ACTION_RUN_PROBE";
    public static final String ACTION_DIAG_UPDATED = "io.github.zansatsu0.headunitdiag.ACTION_DIAG_UPDATED";
    public static final String EXTRA_PROBE_REASON = "reason";
    public static final String EXTRA_ALLOW_MIC_ROUNDTRIP = "mic_roundtrip";

    // Matching DspContract.java (honda-dsp-studio / cn.autohack.coolui)
    public static final String TARGET_AA_PACKAGE = "com.mitsubishielectric.ada.app.androidauto";
    public static final String WAA_PACKAGE = "cn.autohack.coolui";
    public static final String WAA_SERVICE_CLASS = "io.github.zansatsu0.hondadsp.WirelessAaService";
    public static final String WAA_FILES_DIR = "/data/data/cn.autohack.coolui/files";
    public static final String PERM_SHARED_AP_STATE = "io.github.zansatsu0.hondadsp.permission.SHARED_AP_STATE";

    public static final String ACTION_WAA_QUERY_HOOK = "io.github.zansatsu0.hondadsp.waa.QUERY_HOOK";
    public static final String ACTION_WAA_STEERING_SW = "io.github.zansatsu0.hondadsp.waa.STEERING_SW";
    public static final String ACTION_WAA_MEDIA_KEY = "io.github.zansatsu0.hondadsp.waa.MEDIA_KEY";
    public static final String ACTION_WAA_HOOK_STATE = "io.github.zansatsu0.hondadsp.waa.HOOK_STATE";
    public static final String ACTION_WAA_SERVICE_STATE = "io.github.zansatsu0.hondadsp.waa.SERVICE_STATE";
    public static final String ACTION_WAA_QUERY_AP = "io.github.zansatsu0.hondadsp.waa.QUERY_AP";
    public static final String ACTION_WAA_AP_STATE = "io.github.zansatsu0.hondadsp.waa.AP_STATE";
    public static final String ACTION_WAA_SVC_QUERY_STATE = "io.github.zansatsu0.hondadsp.waa.SVC_QUERY_STATE";

    public static final String EXTRA_WAA_SW_TYPE = "waa_sw_type";
    public static final String EXTRA_WAA_KEYCODE = "waa_keycode";
    public static final String EXTRA_WAA_HOOK_ALIVE = "waa_hook_alive";
    public static final String EXTRA_WAA_AA_STATE = "waa_aa_state";
    public static final String EXTRA_WAA_WIRELESS_ACTIVE = "waa_wireless_active";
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
    public static final String EXTRA_WAA_AP_BSSID = "waa_ap_bssid";
    public static final String EXTRA_WAA_AP_CHANNEL = "waa_ap_channel";
    public static final String EXTRA_WAA_AP_CLIENTS = "waa_ap_clients";
    public static final String EXTRA_WAA_AP_CARPLAY_IE = "waa_ap_carplay_ie";
    public static final String EXTRA_WAA_BT_STATE = "waa_bt_state";

    // Gateway Amp (AvApService) & Ceiling Mic Mux (17=CLOSE, 18=OPEN)
    public static final String ACTION_GET_AMP = "io.github.zansatsu0.hondadsp.GET_AMP_STATE";
    public static final String ACTION_AMP_STATE = "io.github.zansatsu0.hondadsp.AMP_STATE";
    public static final String ACTION_SET_AA_MIC = "io.github.zansatsu0.hondadsp.SET_AA_MIC";
    public static final String EXTRA_AA_MIC_OPEN = "aa_mic_open";
    public static final String EXTRA_VOLUME = "volume";
    public static final String EXTRA_MUTE = "mute";
    public static final String EXTRA_BASS = "bass";
    public static final String EXTRA_MID = "middle";
    public static final String EXTRA_TREBLE = "treble";
    public static final String EXTRA_WOOFER = "woofer";
    public static final String EXTRA_LOUDNESS = "loudness";
    public static final String EXTRA_SVC = "svc";
    public static final String EXTRA_AVAP_LAST_SOURCE = "avap_last_source";
    public static final String EXTRA_AVAP_CURRENT_SOURCE = "avap_current_source";
    public static final String EXTRA_AVAP_AA45_STATUS = "avap_aa45_status";
    public static final String EXTRA_AVAP_MIC_MODE = "avap_mic_mode";
    public static final String EXTRA_AVAP_WIRELESS_AA = "avap_wireless_aa";

    // ViPER4Android
    public static final String ACTION_GET_V4A = "io.github.zansatsu0.hondadsp.GET_V4A_STATE";
    public static final String ACTION_V4A_STATE = "io.github.zansatsu0.hondadsp.V4A_STATE";
    public static final String V4A_ENABLE = "viper4android.headphonefx.enable";
    public static final String V4A_EQ_ENABLE = "viper4android.headphonefx.fireq.enable";
    public static final String V4A_EQ_PRESET = "viper4android.headphonefx.fireq";
    public static final String V4A_OUTVOL = "viper4android.headphonefx.outvol";

    // Honda MY16ADA LP0 Sleep/Wake & System Broadcasts
    public static final String ACTION_ADA_STARTED =
            "com.honda.displayaudio.system.action.ADA_STARTED";
    public static final String ACTION_HMI_SERVICE_PRE_STOP =
            "com.mitsubishielectric.ada.appservice.powermanager.ACTION_HMI_SERVICE_PRE_STOP";
    public static final String ACTION_HMI_SERVICE_STOP =
            "com.mitsubishielectric.ada.appservice.powermanager.ACTION_HMI_SERVICE_STOP";
    public static final String ACTION_HMI_SERVICE_STOP_I =
            "com.mitsubishielectric.ada.appservice.powermanager.ACTION_HMI_SERVICE_STOP_I";
    public static final String ACTION_HMI_SERVICE_START =
            "com.mitsubishielectric.ada.appservice.powermanager.ACTION_HMI_SERVICE_START";
    public static final String ACTION_HMI_SERVICE_RESTART =
            "com.mitsubishielectric.ada.appservice.powermanager.ACTION_HMI_SERVICE_RESTART";
    public static final String ACTION_OEM_NOTIFY_PHONE_STATE =
            "com.mitsubishielectric.ada.appservice.phonecoordination.ACTION_NOTIFY_PHONE_STATE";
    public static final String ACTION_HFT_BT_STATE =
            "com.mitsubishielectric.ada.appservice.hft.ACTION_HFT_BLUETOOTH_CONNECTION_STATE_CHANGED";

    public static final int WAA_TCP_PORT = 5288;
    public static final int MIC_MODE_CLOSE = 17;
    public static final int MIC_MODE_OPEN = 18;
    public static final int SOURCE_AA_MUSIC = 45;
    public static final int PLAY_STATUS_PLAYING = 0;

    // Strict project-scoped logcat tag filter (zero unrelated system noise)
    public static final String[] PROJECT_LOGCAT_TAGS = new String[]{
            "AA-Stereo",
            "WAA-Bridge",
            "WAA-BT",
            "WAA-5G-AP",
            "WAA-Diag",
            "AndroidAuto",
            "AvApService",
            "hostapd",
            "dnsmasq",
            "BluetoothA2dp",
            "HftApService",
            "AudioPlayer",
            "MediaAudioPlayer",
            "AudioFlinger",
            "DEBUG",
            "Watchdog"
    };

    public static final String PROJECT_LOGCAT_GREP_REGEX =
            "AA-Stereo|WAA-Bridge|WAA-BT|WAA-5G-AP|WAA-Diag|AndroidAuto|AvApService|hostapd|dnsmasq|BluetoothA2dp|HftApService|AudioPlayer|MediaAudioPlayer|AudioFlinger|DEBUG|Watchdog";
}
