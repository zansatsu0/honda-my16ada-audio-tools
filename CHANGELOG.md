# Changelog

All notable changes to this project will be documented in this file.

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
