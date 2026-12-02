# Honda DSP Studio (`:honda-dsp-studio`)

An Xposed v54 module and floating DSP control overlay for **Honda MY16ADA** Display Audio head units (Android 4.2.2, NVIDIA Tegra `vcm30t30`, rooted with Honda Hack).

## Features

1. **Android Auto Stereo Guidance Routing**
   - Hooks `com.mitsubishielectric.ada.app.androidauto`:
     - Routes `MediaAudioPlayer` Guidance (`STREAM_DAINT` / `IO3`) onto `mDaMusicAudioTrack` (`IO2` / `pcmC0D1p` — all cabin speakers, 0–40 volume, ViPER4Android active).
     - Suppresses `AudioController.start/stop(56/49)` (`openNaviPath` / `volumeType = 4`) while AA Music (`SourceType 45`) is active and the car microphone (`SourceType 52`) is closed.
     - Leaves stock radio interrupts and car microphone capture untouched.
2. **Floating DSP Studio Overlay Over Android Auto**
   - Draggable `DSP` floating pill + 4-tab drawer (`AMP (RS485)`, `V4A EQ`, `V4A FX`, `ROUTING`) accessible without leaving Android Auto.
   - Live in-process Xposed bridge to `com.mitsubishielectric.ada.appservice.avapservice` (`AudioSettingControl`) for direct RS-485 Gateway Amp adjustments (Bass, Mid, Treble, Subwoofer, Fader, Balance, Loudness, SVC, Mute).
   - Live in-process Xposed bridge to `com.audlabs.viperfx` for 10-band FIR EQ and FX toggles (Tube, AnalogX, Cure+, ViPER Bass, Clarity, Reverb, Output Gain / Limiter).
3. **ViPER4Android Automatic LP0 & Cold-Boot Refresh**
   - Hooks `ViPER4AndroidService` to automatically re-commit `updateSystem(true)` on Tegra LP0 wake (`ACTION_HMI_SERVICE_START`, `ACTION_HMI_SERVICE_RESTART`, `ADA_STARTED`, `SCREEN_ON`, `ACTION_HFT_BLUETOOTH_CONNECTION_STATE_CHANGED`) and 20 seconds after cold boot.

---

## Important Note About `applicationId = "cn.autohack.coolui"`

This module intentionally uses `applicationId = "cn.autohack.coolui"` so it loads automatically through **Honda Hack's built-in Xposed v54 module slot** with **zero `/system` or `/vendor` modifications**.

- **Conflict warning:** Do not install this APK if you actively use the CoolUI app on your head unit, as both share the `cn.autohack.coolui` package ID.
- Java classes and internal IPC broadcasts use the `io.github.zansatsu0.hondadsp` namespace.

---

## Install & Verify

```bash
# 1. Connect to the head unit over ADB (USB or Wireless ADB)
adb connect <headunit-ip>:5555

# 2. Install the APK
adb -s <headunit-ip>:5555 install -r honda-dsp-studio-release.apk

# 3. Reboot the head unit so Xposed loads all three bridges
adb -s <headunit-ip>:5555 reboot
```

After reboot, verify the hooks loaded:
```bash
adb -s <headunit-ip>:5555 logcat -d | grep -E "AA-Stereo|DspOverlay"
```

---

## Disable or Uninstall (Rollback)

- **Instant kill-switch (no uninstall required):** Open the **Honda DSP Studio** launcher app and tap **AA Stereo Guidance: ON (Tap to Disable)**, or create the flag file via ADB:
  ```bash
  adb -s <headunit-ip>:5555 shell "su -c 'touch /data/data/cn.autohack.coolui/files/disabled && chmod 644 /data/data/cn.autohack.coolui/files/disabled'"
  ```
- **Complete uninstall:**
  ```bash
  adb -s <headunit-ip>:5555 uninstall cn.autohack.coolui
  adb -s <headunit-ip>:5555 reboot
  ```
