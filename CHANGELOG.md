# Changelog

All notable changes to this project will be documented in this file.

## [2.0.0] - 2026-12-25

Major clean-room feature, reliability, safety, and tooling release expanding the suite to five Android apps plus host and Home Assistant automation tools:

- **Honda Control Studio (`:honda-dsp-studio`, app v3.2.13, `vc=20`):**
  - **Native 5 GHz Wireless Android Auto Bridge (`ap0`):** Dedicated non-DFS 5 GHz WPA2-PSK AP (`192.168.49.1/24`) managed by a freestanding clean-room ARMv7a netlink/ioctl helper (`src/main/jni/waa_ap0_ctl.c`, compiled from source at Gradle build time via `tools/build_armv7_static.py`), concurrent with `wlan0` STA Wi-Fi, with direct Bluetooth RFCOMM Wireless Projection Protocol bootstrap (`AaWirelessBtBootstrap`) and TCP `:5288` bridge (`WirelessAaService`) — zero phone helper app or Shizuku required.
  - **Incoming-Call Hands-Free Audio Routing Fixes:** Added settle + double-check guards on `BluetoothConnectionManager.onChangeCallStateInCall()`, full telephony/HFT/ringtone/eCall `AvApService` source yielding (`isTelephonyOrHftSource`), and `BluetoothEndpoint.onPairingRequest` phone-address synchronization so incoming calls stay routed to car Hands-Free BT SCO instead of dropping to the handset earpiece.
  - **Adjustable Default Startup Volume:** Configurable `0–40` startup volume cap (default `15`) applied on cold boot and Tegra LP0 wake (`ACC-ON`) with cross-process persistence (`startup_vol.cfg`) and live UI controls.
  - **Fused Floating A/C + DSP + CAR Overlays:** Added B-CAN Climate (`VehicleCoordinationService`), Vehicle Customization (`VehicleInfoManagerApService` + `CustomizeCatalog`), LaneWatch & Display Backlight (`CameraAPService`), and steering-wheel / Honda Hack coordination hooks alongside Gateway Amp and ViPER4Android controls.
  - **Shared 5 GHz AP Signature IPC:** Exposes signature-protected `SharedApRequestReceiver` so sibling head-unit modules (`:headunit-diag`, `:carplay-wireless-receiver`) share the single canonical `ap0` interface cleanly.
- **HeadUnit Wireless Diagnostics (`:headunit-diag`, app v2.3.2, `vc=10`):**
  - **Continuous Flight Recorder (`WaaFlightRecorderService`) & Storage (`DiagStorage`):** Persistent bounded `timeline.jsonl`, `latest_status.json`, focused/session logcat, and LP0 suspend/resume lifecycle capture (`DiagBootReceiver`).
  - **Order-of-Operations Profiler (`OrderOfOperationsProfiler`):** Measures exact boot/LP0 wake sequencing across `wlan0`, `ap0`, Bluetooth/WPP, `AndroidAuto` hook readiness, and `AvApService` RS-485 audio state.
  - **Pure-Java HTTP Inspector (`DiagInspector` / `DiagHttpServer` `:8088`):** Structured JSON endpoints (`/latest.json`, `/api/timeline`, `/api/packages`, `/api/waa-files` with `wpa_passphrase` redaction, `/run-probe`, `/logcat.txt`).
  - **Authenticated + Certificate-Verified OTA v2 Installer (`OtaInstaller`):** Constant-time `X-OTA-Token` check supporting either build-time `MY16ADA_OTA_TOKEN` or an on-device generated `0600` local token (shown once on the head unit screen; disabled by default until configured), strict package allowlist, streaming SHA-256 verification, and RSA signing-certificate parity check against `headunit-diag` before detached `pm install -r`.
  - **Live Zero-ADB Terminal Monitor:** Added `headunit-diag/scripts/watch_headunit_http.sh`.
- **MY16ADA Car Companion (`:my16ada-companion`, NEW app v1.0.2, `vc=3`):**
  - Non-root Android 9+/13 phone companion APK implementing:
    1. Manual enable/disable toggle for automated 4 MiB rolling log collection (**opt-out by default**: enabled until manually disabled).
    2. Comms-over-logs priority gating with paced 4 KB chunked transfers and immediate abort on active calls or comms degradation.
    3. **Exempt redundant phone-carried OTA** (`OtaRelayEngine`) that stages pending head-unit APKs from Home Assistant on home Wi-Fi, pushes only needed updates to the car over `ap0`, verifies `versionCode`, and deletes cached APKs once verified back on home Wi-Fi.
    4. Hands-Free BT SCO & Android Auto comms health monitoring + auto-heal (`CommsHealthManager`).
    5. Adjustable car 5 GHz AP connection grace period (`0–120 s`, default `30 s`).
  - First-launch runtime permission prompt (`READ_PHONE_STATE`, `BLUETOOTH_CONNECT`, `POST_NOTIFICATIONS`), in-app Relay/OTA/LAN settings card persisted privately (`0600`) to `files/relay_secrets.json`, loopback JSON IPC (`127.0.0.1:8767`) for optional local automation clients, and Avahi/NSD `_my16ada-log._tcp` auto-discovery.
- **Wireless CarPlay Lab (`:carplay-wireless-receiver`, NEW experimental app v0.2.0, `vc=2`):**
  - Clean-room Phase 1 hardware gate verifier for MY16ADA's Apple MFi 2.0C I2C coprocessor (`/dev/i2c-2 @ 0x10`, via freestanding `src/main/jni/mfi_i2c_helper.c`), shared 5 GHz `ap0` Apple OUI `00:A0:40` IE probe, iAP2 BT bootstrap check, and Tegra H.264/audio media pipeline probe.
- **Host, Build & Home Assistant Tools (`tools/`, `homeassistant/my16ada_ota/`):**
  - Added `tools/build_armv7_static.py`, `tools/my16ada_log_receiver.py`, `tools/my16ada_drain_haos.sh`, `tools/publish_my16ada_ota.sh`, and sanitized Home Assistant 24/7 driveway OTA sync scripts (`my16ada_ota_sync.py` + `my16ada_ota_package.yaml`).
  - Updated GitHub Actions CI to verify `clang`, lint all Bash/Python tools, and build/publish all five APKs.

## [1.0.0] - 2026-12-01

Initial public release of the three clean-room Honda MY16ADA audio routing & DSP tools:

- **Honda DSP Studio (`:honda-dsp-studio`, app v2.0.0):**
  - Android Auto Stereo Guidance routing (`IO2` / `STREAM_MUSIC`, 0–40 volume, ViPER4Android) while preserving car mic and stock radio interrupts.
  - Floating draggable `DSP` pill + 4-tab drawer over Android Auto for live Honda Gateway Amp (RS-485) and ViPER4Android 10-band FIR EQ / FX control.
  - Automatic ViPER4Android re-apply on Tegra LP0 suspend-to-RAM wake (`ACC-ON`) and cold boot.
- **Car BT Stereo Router (`:car-bt-stereo-router`, app v1.0.1):**
  - Non-root Android 12+ Shizuku companion app to keep plain Bluetooth assistant/media audio on stereo A2DP while automatically re-enabling HFP for cellular calls.
  - Cooldown and safety circuit breaker to prevent rapid Bluetooth profile toggling.
- **HeadUnit Wireless Audio Diagnostics (`:headunit-diag`, app v1.0.0):**
  - Root Wireless ADB toggle (`:5555`), read-only Wi-Fi web console (`:8088`), live audio/AudioFlinger snapshot capture, and full diagnostic report exporter.
  - Companion workstation capture script (`headunit-diag/scripts/live_aa_capture.sh`).
