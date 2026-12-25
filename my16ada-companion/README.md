# MY16ADA Car Companion (`:my16ada-companion`)

A zero-dependency, non-root Android 9+ / 13 companion phone app (`io.github.zansatsu0.my16adacompanion`, v1.0.2) that monitors and heals head-unit <-> phone communications health, acts as an audio-safe automated 4 MiB diagnostic log relay, and provides redundant phone-carried OTA updates when the car is away from home driveway Wi-Fi.

---

## Core Capabilities & Design Guarantees

1. **Opt-Out-by-Default Automated Log Collection (Manual Switch):**
   - Automated head-unit diagnostic log capture (`<= 4 MiB` rolling FIFO ring buffer) is enabled by default so post-drive and call-triggered captures work automatically, with a single top-level manual switch in the dashboard to turn it OFF immediately if you suspect background pulls affect audio on your handset.
   - Manual **Pull Logs Now** and **Push to Laptop** buttons remain available on demand.
2. **Head-Unit <-> Phone Communications Priority Over Logs:**
   - `CommsHealthManager` gates all automated log collection: pulls are deferred whenever a cellular call is active (`RINGING` / `OFFHOOK`), Wi-Fi RSSI or head-unit RTT degrades, or the car connection grace period is active.
   - During pulls, `LogRelayEngine` reads in paced 4 KB chunks with inter-chunk yields and aborts mid-transfer if a phone call starts.
3. **Exempt Redundant Phone-Carried OTA (`OtaRelayEngine`):**
   - Explicitly **exempt** from the log opt-out toggle, car grace period, and log throttling so head-unit fixes can always be delivered safely.
   - **On Home Wi-Fi:** Flushes car-verified install ACKs back to Home Assistant, downloads only pending APKs that the car still needs, or **automatically deletes all cached APKs** once the car is already up to date.
   - **On Car 5 GHz AP (`192.168.49.1:8088`):** Queries live `GET /api/ota/status`, pushes only packages not yet updated since leaving home (SHA-256 + `X-OTA-Token` + matching RSA signing cert verified by `:headunit-diag`), verifies installed `versionCode`, and records an ACK for home cleanup.
4. **Hands-Free BT SCO & Android Auto Comms Health + Auto-Heal:**
   - Monitors Bluetooth HFP (`HandsFreeLink`) & A2DP state, Telecom/AudioManager active communication device (`BT_SCO` vs earpiece), Wi-Fi RSSI, and head-unit `/latest.json` RTT.
   - Auto-heals stuck post-call `BT_SCO` reservations so stereo media resumes cleanly, flags unexpected earpiece call drops in telemetry, and supports optional HFP profile reconnect (leaving Android 13 `MODE_IN_CALL` routing safely under Telecom/head-unit v3.2.13 control by default).
5. **Adjustable Car Connection Grace Period (Default `30 s`, Range `0–120 s`):**
   - Starts a configurable countdown whenever the phone joins MY16ADA's 5 GHz AP (`192.168.49.x`), deferring background log/health polling until Wireless Android Auto and Bluetooth finish settling.

---

## Class Map

| Class | Responsibility |
| :--- | :--- |
| `CompanionConfig.java` | Persistent user preferences + private `relay_secrets.json` loader (safe empty defaults—zero personal IPs, MACs, or tokens compiled in). |
| `CommsHealthManager.java` | Real-time BT HFP/A2DP, AudioManager SCO, call-state, Wi-Fi RSSI, grace-period, and head-unit RTT health monitor + log gate + auto-heal engine. |
| `LogRelayEngine.java` | Paced 4 MiB FIFO ZIP log ring buffer (`pullFromHeadUnit`, `pushUnsyncedBundles`, key-event triage excerpt extractor). |
| `OtaRelayEngine.java` | Exempt redundant phone OTA cache, Home Assistant sync/cleanup, and verified head-unit push engine. |
| `CompanionService.java` | Persistent foreground service owning network callbacks, NSD mDNS discovery (`_my16ada-log._tcp`), scheduled tasks, and loopback JSON IPC (`127.0.0.1:8767`). |
| `CompanionReceiver.java` | Boot/update auto-start and headless ADB/intent command receiver. |
| `MainActivity.java` | Clean dark-mode dashboard exposing runtime permission prompts, toggles, grace-period SeekBar + `±5s` buttons, live health/log/OTA status cards, manual trigger buttons, and in-app Relay/OTA/LAN Settings (`0600`). |

---

## Configuration (`relay_secrets.json`)

The app ships with **no hardcoded personal LAN IPs, MAC addresses, or tokens**.
- **Head unit 5 GHz AP** defaults to `192.168.49.1:8088` (standard MY16ADA `ap0`).
- **HandsFreeLink Bluetooth matching** automatically matches any bonded device whose name contains `HandsFree` unless `handsfree_mac` is specified.
- **Workstation log receiver** is discovered automatically over home Wi-Fi via mDNS (`_my16ada-log._tcp`) when `tools/my16ada_log_receiver.py` is running.

To configure Bearer authentication and optional static LAN endpoints, open **Card 5: Relay, OTA & LAN Settings** inside the app (saved privately with `0600` permissions to `files/relay_secrets.json`), or provision `files/relay_secrets.json` directly:

```json
{
  "token": "<shared-relay-bearer-token>",
  "ota_token": "<shared-my16ada-ota-token>",
  "laptop_host": "192.0.2.20",
  "laptop_port": 8766,
  "haos_host": "192.0.2.30",
  "haos_port": 8765,
  "headunit_ap_host": "192.168.49.1",
  "headunit_lan_host": "192.0.2.10",
  "headunit_port": 8088,
  "handsfree_mac": "",
  "max_store_bytes": 4194304,
  "periodic_pull_sec": 240
}
```

- Leave `laptop_host`, `haos_host`, `headunit_lan_host`, or `handsfree_mac` empty (`""`) to rely on automatic mDNS / `HandsFree` name matching or disable unused optional endpoints.

---

## Loopback Automation IPC (`127.0.0.1:8767`)

When running, `CompanionService` binds strictly to `127.0.0.1:8767` (loopback only) so on-device automation scripts or local bridges can inspect or trigger actions:
- `GET /status`, `GET /health`, `GET /config`, `POST /config`
- `POST /health/probe`, `POST /health/test-sco`, `POST /health/clear-comm-device`
- `GET /logs/status`, `POST /logs/pull`, `POST /logs/push`, `POST /logs/excerpt`
- `GET /ota/status`, `POST /ota/sync-home`, `POST /ota/push-car`

---

## Required Phone Permissions

The app automatically prompts for required runtime permissions on launch (and displays an amber banner until granted):
- **Nearby Devices (`BLUETOOTH_CONNECT`)** & **Phone (`READ_PHONE_STATE`)**: Detect `HandsFreeLink` HFP/A2DP state and active calls so logs immediately yield to call audio.
- **Notifications (`POST_NOTIFICATIONS`)**: Foreground service status badge on Android 13+.
- **Unrestricted Battery (recommended)**: Prevents Android Doze from suspending the companion during short driveway/car transitions.
