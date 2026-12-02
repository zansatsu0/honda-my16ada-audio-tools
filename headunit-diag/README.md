# HeadUnit Wireless Audio Diagnostics (`:headunit-diag`)

A lightweight diagnostic utility (`minSdk 17` / `targetSdk 33`) for Android head units (including Android 4.2.2 MY16ADA) and modern Android devices.

## Features

- **One-tap Root Wireless ADB Toggle:** Sets `service.adb.tcp.port 5555` and restarts `adbd` via `su`.
- **Read-Only Wi-Fi Web Console (`:8088`):** View live audio/AudioFlinger snapshots and download full reports from any browser on the same Wi-Fi/hotspot.
- **Live Audio Snapshot & Full Report:** Captures `dumpsys audio`, `dumpsys media.audio_flinger`, ALSA PCM devices, Bluetooth state, and audio policy files.
- **Workstation Capture Script (`scripts/live_aa_capture.sh`):** Streams filtered audio/Android Auto logcat and polls `AudioFlinger` every 1 second over ADB.

## Workstation Capture Usage

```bash
./headunit-diag/scripts/live_aa_capture.sh <headunit-ip>:5555 ./capture
```

Press `Ctrl-C` to stop. Logs are written to `./capture/live_aa_logcat.txt` and `./capture/live_aa_flinger.txt`.

> **Security Note:** Only enable Wireless ADB (`:5555`) or the Wi-Fi Web Console (`:8088`) on a trusted private Wi-Fi network or personal phone hotspot, and disable Wireless ADB when finished.
