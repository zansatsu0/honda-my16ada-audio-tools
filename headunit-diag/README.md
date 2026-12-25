# HeadUnit Wireless Diagnostics (`:headunit-diag`)

A lightweight, zero-dependency diagnostic, flight-recorder, profiler, and authenticated OTA daemon (`minSdk 17` / `targetSdk 33`, v2.3.2) built for **Honda MY16ADA** (Android 4.2.2) and compatible with modern Android devices.

---

## Features (v2.3.2)

1. **One-Tap Root Wireless ADB Toggle (`:5555`):** Sets `service.adb.tcp.port 5555` and restarts `adbd` via `su`.
2. **Pure-Java Wi-Fi HTTP Console & JSON API (`:8088`):** Inspect live audio, AudioFlinger, Bluetooth, `wlan0`, 5 GHz `ap0`, Wireless AA bridge, and Xposed hook state directly from any browser, workstation script, or phone companion app—no ADB connection required.
3. **Continuous Flight Recorder (`WaaFlightRecorderService`):**
   - Persists bounded rolling logs under `/sdcard/waa-diag/`: `timeline.jsonl` (capped at 2 MiB), `session_logcat.log` (1.5 MiB project-scoped filtered logcat), `focused_logcat.log`, `latest_status.json`, and `order_of_operations.json`.
   - Automatically wakes on `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, `ADA_STARTED`, and Honda PowerManager LP0 sleep/wake broadcasts (`DiagBootReceiver`), or on demand via `adb shell am broadcast -a io.github.zansatsu0.headunitdiag.ACTION_RUN_PROBE`.
4. **Order-of-Operations Profiler (`OrderOfOperationsProfiler`):** Records and validates the exact startup/wake sequence across `wlan0`, 5 GHz `ap0`, `hostapd`/`dnsmasq`, Bluetooth WPP, `AndroidAuto` Xposed hook readiness, and `AvApService` RS-485 audio state.
5. **Authenticated + Certificate-Verified HTTP OTA v2 Installer (`OtaInstaller`):**
   - Enforces five independent security checks before executing `pm install -r`:
     1. Constant-time `X-OTA-Token` header match against build-time `MY16ADA_OTA_TOKEN`, or—when built without an embedded token (such as public GitHub Release APKs)—an on-device `0600` local token generated via the **Generate Local OTA Token** button in the app UI (shown once on the head unit screen; disabled by default until generated).
     2. Strict package allowlist (`io.github.zansatsu0.headunitdiag`, `io.github.zansatsu0.carplay`, `cn.autohack.coolui`).
     3. Streaming SHA-256 verification against the required `sha256` query parameter.
     4. `PackageManager` archive verification confirming the APK's package name **and RSA signing certificate SHA-256** match `headunit-diag`'s own installed signing certificate.
     5. Detached background root install after HTTP `202 Accepted` flushes so self-updating `:headunit-diag` completes reliably without dropping the HTTP response.

---

## HTTP `:8088` Endpoints

| Endpoint | Method | Auth | Purpose |
| :--- | :--- | :--- | :--- |
| `/` | `GET` | None (LAN/AP) | HTML overview dashboard with live links |
| `/latest.json` | `GET` | None | Structured JSON snapshot (`wlan0`, `ap0_5ghz`, `waa_service`, `aa_hook`, `bluetooth`, `avap_amp`, `audio_manager`, `viper4android`) |
| `/api/timeline?tail=N` | `GET` | None | Recent JSONL flight-recorder events |
| `/api/order` | `GET` | None | Latest Order-of-Operations profiler report |
| `/api/packages?grep=...` | `GET` | None | Installed package versions (`versionCode` / `versionName`) |
| `/api/waa-files?name=...` | `GET` | None | Whitelisted WAA log/config reader (automatically redacts `wpa_passphrase=`) |
| `/logcat.txt` | `GET` | None | Project-scoped filtered logcat stream |
| `/session-logcat.txt` | `GET` | None | Persistent rolling session logcat |
| `/run-probe` | `GET` | None | Triggers an immediate live readiness probe & refreshes `/latest.json` |
| `/api/ota/status` | `GET` | None | Installed versions, self signing-cert SHA-256, lock state, and `last_ota.log` |
| `/api/ota/install?pkg=...&sha256=...` | `POST` | `X-OTA-Token` + Matching APK Signing Cert | Verified background APK installer (`202 Accepted`) |

---

## Class Map

| Class | Responsibility |
| :--- | :--- |
| `DiagContract.java` | Shared storage paths, broadcast actions, logcat tag filters, and cross-app contract constants. |
| `DiagHttpServer.java` | Lightweight multi-threaded pure-Java HTTP/1.1 server on `:8088`. |
| `DiagInspector.java` | Pure-Java telemetry query engine, `wpa_passphrase` redactor, package/file inspector, and incremental session logcat deduplicator. |
| `DiagCollector.java` | Deep snapshot collector (`dumpsys audio`, `AudioFlinger`, ALSA PCM, `ap0`/`hostapd`/`dnsmasq`, Bluetooth, audio policy). |
| `DiagStorage.java` | Atomic JSON/JSONL persistence and ring-buffer truncation under `/sdcard/waa-diag/`. |
| `OrderOfOperationsProfiler.java` | Boot & LP0 wake stage timing and ordering verifier. |
| `WaaFlightRecorderService.java` | Background flight recorder coordinating probes, broadcast listeners, and HTTP server lifecycle. |
| `OtaInstaller.java` | Authenticated, SHA-256 & RSA signing-certificate-verified OTA v2 installer. |
| `DiagBootReceiver.java` | Cold-boot, package-replace, `ADA_STARTED`, LP0, and headless probe receiver. |
| `ShellRunner.java` | Bounded-timeout `sh`/`su` command runner safe on stripped Android 4.2.2 shells. |
| `MainActivity.java` | On-screen controls for Wireless ADB, HTTP server, live probe, and diagnostic export. |

---

## Workstation Scripts

### 1. Live Zero-ADB HTTP Monitor (`scripts/watch_headunit_http.sh`)
Polls `:8088` cleanly in Python 3 (instant `q` or `Ctrl-C` exit even when the car is offline):
```bash
# Connected to head unit's 5 GHz AP (192.168.49.1 default):
./headunit-diag/scripts/watch_headunit_http.sh --probe

# Or over home/driveway Wi-Fi LAN:
./headunit-diag/scripts/watch_headunit_http.sh --host <headunit-lan-ip> --interval 2 --lines 10
```

### 2. Live ADB Audio & AudioFlinger Capture (`scripts/live_aa_capture.sh`)
```bash
./headunit-diag/scripts/live_aa_capture.sh <headunit-ip>:5555 ./capture
```
Press `Ctrl-C` to stop. Logs are written to `./capture/live_aa_logcat.txt` and `./capture/live_aa_flinger.txt`.

> **Security Note:** Only enable Wireless ADB (`:5555`) or the HTTP console (`:8088`) on a trusted private Wi-Fi network or the head unit's WPA2-PSK 5 GHz AP. HTTP OTA stays disabled by default until you either inject `MY16ADA_OTA_TOKEN` at build time or generate a local `0600` token on the head unit.
