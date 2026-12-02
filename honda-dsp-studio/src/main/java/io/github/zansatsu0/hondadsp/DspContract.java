package io.github.zansatsu0.hondadsp;

public final class DspContract {
    private DspContract() {}

    // Gateway Amp (AvApService -> CpuCom -> RS-485)
    public static final String ACTION_GET_AMP = "io.github.zansatsu0.hondadsp.GET_AMP_STATE";
    public static final String ACTION_SET_AMP = "io.github.zansatsu0.hondadsp.SET_AMP_STATE";
    public static final String ACTION_AMP_STATE = "io.github.zansatsu0.hondadsp.AMP_STATE";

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

    // ViPER4Android (libv4a_fx_ics.so Session 0)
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

    public static final String DISABLED_FLAG = "/data/data/cn.autohack.coolui/files/disabled";
}
