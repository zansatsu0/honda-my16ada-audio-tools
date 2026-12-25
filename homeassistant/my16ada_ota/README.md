# Home Assistant 24/7 Driveway OTA (`homeassistant/my16ada_ota/`)

Optional Home Assistant package and Python pusher that automatically installs newly staged head-unit APKs whenever your Honda MY16ADA wakes up on driveway Wi-Fi.

---

## Components

- **`my16ada_ota_sync.py`:**
  - **Primary transport:** Queries `GET http://<MY16ADA_IP>:8088/api/ota/status`, compares installed `versionCode` against `staged/manifest.json`, and pushes newer APKs in safe order (`headunit-diag` -> `carplay-wireless-receiver` -> `honda-dsp-studio` last) via `POST /api/ota/install` with `X-OTA-Token` and SHA-256 verification.
  - **One-time bootstrap fallback:** If `:headunit-diag` is on an older pre-OTA version (HTTP `404` on `/api/ota/status`) and a trusted `.adbkey` is provisioned (`chmod 600`), uses an embedded pure-Python Android 4.2.2 TCP `:5555` ADB client to install `headunit-diag.apk` once, waits for `:8088/api/ota/status` to come up, and finishes remaining APKs over signed HTTP.
  - **Zero-noise probe mode (`--probe`):** Lightweight TCP `:8088` reachability probe returning `ON`/`OFF` for Home Assistant's `command_line` binary sensor.
- **`my16ada_ota_package.yaml`:**
  - Home Assistant YAML package wiring `input_boolean.my16ada_ota_auto_push`, `binary_sensor.my16ada_head_unit_online`, `script.my16ada_ota_push_now`, and `automation.my16ada_ota_auto_push_when_online` with mobile + persistent notifications only when APKs are actually updated or an error occurs.

---

## Setup

1. Copy `my16ada_ota_sync.py` and `my16ada_ota_package.yaml` into `/config/my16ada_ota/` on your Home Assistant instance and enable packages in `configuration.yaml`:
   ```yaml
   homeassistant:
     packages: !include_dir_named my16ada_ota
   ```
2. Edit `my16ada_ota_package.yaml`:
   - Replace `192.0.2.10` with your head unit's static DHCP IPv4 address on driveway Wi-Fi.
   - Replace `notify.mobile_app_your_phone` with your Home Assistant mobile app notification service (or remove that action).
3. Build your signed head-unit APKs with the same keystore and a shared `MY16ADA_OTA_TOKEN` (>= 16 chars), store the same token in `/config/my16ada_ota/.ota_token` (`chmod 600`), and stage APKs using `tools/publish_my16ada_ota.sh`.
4. Reload Home Assistant YAML configuration (take a native Home Assistant backup first via `ha backups new`).
