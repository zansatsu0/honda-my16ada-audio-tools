# Honda Control Studio (`:honda-dsp-studio`)

An Xposed v54 module, native 5 GHz Wireless Android Auto bridge, and fused floating **A/C + DSP + CAR** control overlay for **Honda MY16ADA** Display Audio head units (Android 4.2.2, NVIDIA Tegra `vcm30t30`, TI WiLink 8 `WL18xxQ`, rooted with Honda Hack).

---

## Features (v3.2.13)

### 1. Android Auto Stereo Guidance & Hands-Free Call Safety
- **Stereo Guidance Routing:** Hooks `com.mitsubishielectric.ada.app.androidauto` so `MediaAudioPlayer` guidance/voice audio routes onto `mDaMusicAudioTrack` (`IO2` / `pcmC0D1p` — all cabin speakers, `0–40` volume scale, ViPER4Android active) instead of the narrow `IO3` / `0–11` front interrupt channel.
- **Incoming-Call Hands-Free Routing Guard:**
  - Guards `BluetoothConnectionManager.onChangeCallStateInCall()` with a `1500 ms` settle wait plus `400 ms` re-check before permitting a single-shot `transferCall()`, eliminating premature HFP/SCO teardowns that dropped answered calls to the phone earpiece.
  - Yields unconditionally in `shouldRouteAaStereo()`, `ensureAaMusicSourceActive()`, ceiling-mic control, and `getCurrentVolumeType()` whenever any Honda `AvApService` telephony/HFT/ringtone/eCall interrupt source (`4, 13, 32, 33, 34, 41, 53, 64, 65, 68, 71, 73, 76`) is active.
  - Synchronizes the connected phone's Bluetooth address in `BluetoothEndpoint.onPairingRequest`.
- **Ceiling Mic & Stock Radio Preservation:** Leaves car microphone capture (`SourceType 52`, `MIC_MODE_OPEN=18` / `MIC_MODE_CLOSE=17`) and stock radio interrupts intact.

### 2. Adjustable Default Startup Volume (`0–40`, Default `15`)
- Automatically sets a safe startup volume on cold boot and Tegra LP0 wake (`ACC-ON`) via `AvApService` so the head unit does not start blasting at high volume.
- Adjustable live in the overlay (`DSP -> ROUTING` tab) or launcher activity, persisted both in `SharedPreferences` and world-readable `/data/data/cn.autohack.coolui/files/startup_vol.cfg` for immediate cross-process read by the `AvApService` hook.

### 3. Native 5 GHz Wireless Android Auto Bridge (`ap0` + `waa_ap0_ctl`)
- **Zero Phone Helper App / Zero Shizuku:** Uses a clean-room freestanding ARMv7a netlink/ioctl helper (`src/main/jni/waa_ap0_ctl.c`, compiled automatically from source by Gradle via `tools/build_armv7_static.py`) to create a dedicated `ap0` 5 GHz WPA2-PSK AP (`192.168.49.1/24`, default non-DFS Ch 149 / 5745 MHz) using `phy0`'s spare virtual MAC, leaving `wlan0` home/driveway STA Wi-Fi untouched.
- **Bluetooth RFCOMM Wireless Projection Bootstrap (`AaWirelessBtBootstrap`):** Answers standard Android Auto Wireless Projection Protocol (`4de17a00-52cb-11e6-bdf4-0800200c9a66`) directly from the head unit, advertising the `ap0` SSID/PSK and TCP `:5288` endpoint.
- **Bidirectional TCP <-> Stock AA Bridge (`WirelessAaService`):** Accepts phone TCP connections on `:5288` and bridges framed projection traffic straight into Honda's stock `AndroidAuto` process over a hooked Unix domain socket, surviving Tegra LP0 sleep/wake transitions cleanly.
- **Shared 5 GHz AP Signature IPC (`SharedApRequestReceiver`):** Allows sibling signed head-unit apps (`:headunit-diag`, `:carplay-wireless-receiver`) to query `ap0` state and optionally include the Apple OUI `00:A0:40` beacon vendor IE without spawning competing `hostapd` instances.

### 4. Fused Floating Overlays (`A/C`, `DSP`, `CAR`)
Draggable floating dock pills accessible directly over Android Auto without leaving navigation:
- **A/C Overlay (`VehicleCoordinationService`):** Live B-CAN climate telemetry (driver/passenger temp, fan speed, vent mode, Auto/Sync/Defrost, coolant/trip readouts) plus touchscreen and full climate control commands.
- **DSP Studio Overlay:**
  - **AMP (RS-485):** Direct `AudioSettingControl` sliders (Bass, Mid, Treble, Subwoofer, Fader, Balance), Loudness, SVC, Mute, and quick tone presets (`Flat (0)`, `Balanced+`, `Warm Bass`, `Vocal Clear`).
  - **V4A EQ & FX:** Live in-process bridge to `com.audlabs.viperfx` (10-band FIR EQ, Tube, AnalogX, Cure+, ViPER Bass, Clarity, Reverb, Output Gain / Limiter) plus automatic `updateSystem(true)` re-commit after Tegra LP0 wake and cold boot.
  - **ROUTING:** AA Stereo Guidance toggle, Default Startup Volume enable/slider/apply, and bridge status.
- **CAR Overlay:**
  - **Vehicle Settings (`VehicleInfoManagerApService` + `CustomizeCatalog`):** Live telemetry (gear, shift, ignition voltage, turn signals, parking brake) and OEM vehicle customization categories.
  - **5G AP & Wireless AA:** Live `ap0` status, channel cycling across non-DFS 5 GHz channels, WPA2 key rotation, Apple IE toggle, Bluetooth kick, and bridge diagnostics.
  - **Camera / Display (`CameraAPService`):** Display mode (Off/Day/Night/On), backlight, LaneWatch turn/guide/off-wait settings, and Rear-View Camera guidelines/view mode.

---

## Class Map

| Class / Source | Responsibility |
| :--- | :--- |
| `AaStereoGuidanceHook.java` | Xposed v54 hooks across `AndroidAuto`, `AvApService`, `ViPER4Android`, `VehicleCoordinationService`, `VehicleInfoManagerApService`, `CameraAPService`, `PhoneCoordination`, and Honda Hack steering-wheel coordination. |
| `DspContract.java` | Shared IPC broadcast actions, extras, volume clamping, and cross-process `startup_vol.cfg` persistence. |
| `DspOverlayService.java` | Persistent floating `A/C`, `DSP`, and `CAR` overlay dock and multi-tab control drawers. |
| `HeadUnit5gApManager.java` | Canonical owner of `ap0` 5 GHz WPA2-PSK AP lifecycle (`waa_ap0_ctl`, `hostapd`, `dnsmasq`, channel selection, optional Apple CarPlay OUI IE). |
| `AaWirelessBtBootstrap.java` | Head-unit Bluetooth RFCOMM Wireless Projection Protocol bootstrap responder. |
| `WirelessAaService.java` | Background TCP `:5288` server, socket handoff bridge, LP0 sleep/wake handler, and BT/AP health watchdog. |
| `SharedApRequestReceiver.java` | Signature-protected broadcast receiver sharing `ap0` snapshots with sibling modules. |
| `CustomizeCatalog.java` | Clean-room label/value metadata catalog for MY16ADA vehicle customization items. |
| `BootReceiver.java` | Starts overlay & Wireless AA services on `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, and `ADA_STARTED`. |
| `MainActivity.java` | Launcher dashboard for kill-switch, Default Startup Volume, overlay launch, and sibling CarPlay Lab shortcut. |
| `src/main/jni/waa_ap0_ctl.c` | Freestanding ARMv7a Linux C utility (zero libc) using raw `nl80211` netlink & socket `ioctl`s to create/configure/remove `ap0` cleanly. |

---

## Important Note About `applicationId = "cn.autohack.coolui"`

This module intentionally uses `applicationId = "cn.autohack.coolui"` so it loads automatically through **Honda Hack's built-in Xposed v54 module slot** with **zero `/system` or `/vendor` modifications**.

- **Conflict warning:** Do not install this APK if you actively use the CoolUI app on your head unit, as both share the `cn.autohack.coolui` package ID.
- Java classes and internal IPC broadcasts use the clean-room `io.github.zansatsu0.hondadsp` namespace.

---

## Install & Verify

```bash
# 1. Connect to the head unit over ADB (USB or Wireless ADB)
adb connect <headunit-ip>:5555

# 2. Install the APK
adb -s <headunit-ip>:5555 install -r honda-dsp-studio-release.apk

# 3. Reboot the head unit so Xposed loads all hooks
adb -s <headunit-ip>:5555 reboot
```

Verify hooks and 5 GHz AP startup after reboot:
```bash
adb -s <headunit-ip>:5555 logcat -d | grep -E "AA-Stereo|WAA-Bridge|WAA-5G-AP|DspOverlay"
```

---

## Disable or Uninstall (Rollback)

- **Instant AA Stereo Guidance kill-switch (no uninstall required):** Open **Honda Control Studio** and toggle AA Stereo Guidance OFF, or create the flag file via ADB:
  ```bash
  adb -s <headunit-ip>:5555 shell "su -c 'touch /data/data/cn.autohack.coolui/files/disabled && chmod 644 /data/data/cn.autohack.coolui/files/disabled'"
  ```
- **Complete uninstall:**
  ```bash
  adb -s <headunit-ip>:5555 uninstall cn.autohack.coolui
  adb -s <headunit-ip>:5555 reboot
  ```
