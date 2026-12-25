# Host, Build & Relay Tools (`tools/`)

Workstation scripts supporting deterministic native helper builds, LAN diagnostic log ingestion, Home Assistant log draining, and atomic APK OTA staging.

---

## `build_armv7_static.py`

A pure-Python 3 + `clang` **freestanding ARMv7a ELF32 static linker** requiring **zero Android NDK** and **zero cross-binutils**:
- Invoked automatically by Gradle when building `:honda-dsp-studio` (`waa_ap0_ctl.c`) and `:carplay-wireless-receiver` (`mfi_i2c_helper.c`).
- Compiles a freestanding C file (`-ffreestanding -nostdlib --target=armv7a-linux-androideabi -marm -march=armv7-a -Oz`) to an `ET_REL` object, resolves ARM ELF32 relocations (`ABS32`, `REL32`, `CALL`, `JUMP24`, `MOVW_ABS_NC`, `MOVT_ABS`), and emits a compact standalone `ET_EXEC` Linux ARM EABI static binary.
- Auto-detects `ARMV7_CLANG` / `CC` or `clang-21`..`clang-16` / `clang` on `PATH`.

Manual usage:
```bash
python3 tools/build_armv7_static.py honda-dsp-studio/src/main/jni/waa_ap0_ctl.c /tmp/waa_ap0_ctl
```

---

## `my16ada_log_receiver.py`

Authenticated LAN HTTP ingest server (`:8766`) receiving compressed `.zip` / `.tar.gz` log bundles pushed by `:my16ada-companion` (or drained via `my16ada_drain_haos.sh`):
- Constant-time `Authorization: Bearer <token>` verification against `--token-file` (default `~/.config/my16ada-log-relay/relay.token`).
- SHA-256 deduplication (`index.json`), atomic `.tmp -> final` writes, safe extension-filtered unpacking of the newest bundle into `<dest-dir>/latest/` (path-traversal and zip-bomb capped at 16 MiB), and FIFO pruning under `<dest-dir>/bundles/` (default 64 MiB store cap).
- Advertises `_my16ada-log._tcp` automatically via Avahi D-Bus when `python3-dbus` and `avahi-daemon` are present so the phone discovers your workstation with zero static IP config.

Setup & run:
```bash
mkdir -p ~/.config/my16ada-log-relay
openssl rand -hex 32 > ~/.config/my16ada-log-relay/relay.token
chmod 600 ~/.config/my16ada-log-relay/relay.token

python3 tools/my16ada_log_receiver.py \
  --port 8766 \
  --dest-dir ~/.local/share/my16ada-logs \
  --token-file ~/.config/my16ada-log-relay/relay.token
```

Endpoints:
- `GET /health` — store stats JSON (no secrets)
- `GET /api/v1/my16ada-logs/list` — Bearer-authenticated bundle inventory
- `POST /api/v1/my16ada-logs/upload` — Bearer-authenticated bundle upload (`X-Bundle-Name`, `X-Bundle-Sha256`)

---

## `my16ada_drain_haos.sh`

Drains any head-unit log bundles buffered on a 24/7 Home Assistant host (`/share/my16ada-logs/bundles`) into your workstation's local `my16ada_log_receiver.py` instance over SSH + Bearer-authenticated HTTP, removing each remote bundle only after receiving HTTP `200`/`201`:

```bash
MY16ADA_HA_HOST=<ha-ssh-alias> ./tools/my16ada_drain_haos.sh
```

Environment variables:
- `MY16ADA_HA_HOST` *(required)*: SSH host or `~/.ssh/config` alias for Home Assistant
- `MY16ADA_HA_DIR`: Remote bundle directory (default `/share/my16ada-logs/bundles`)
- `MY16ADA_RECEIVER_URL`: Local receiver endpoint (default `http://127.0.0.1:8766/api/v1/my16ada-logs/upload`)
- `MY16ADA_TOKEN_FILE`: Shared relay bearer token file (default `~/.config/my16ada-log-relay/relay.token`)

---

## `publish_my16ada_ota.sh`

Stages locally built head-unit Gradle APKs (`headunit-diag`, `carplay-wireless-receiver`, and `honda-dsp-studio` last) plus an atomic `manifest.json` onto your Home Assistant host for 24/7 driveway OTA or `:my16ada-companion` redundant phone OTA:
- Verifies Android 4.2.2 Dalvik compatibility (`dex\n035\0` header inside `classes.dex`).
- Extracts `packageName`, `versionCode`, `versionName` via `aapt2`, computes SHA-256 checksums, uploads APKs atomically (`.tmp -> final`) before `manifest.json`, and silently provisions `.ota_token` (`chmod 600`) when present.

Usage:
```bash
./gradlew assembleRelease
MY16ADA_OTA_HA_HOST=<ha-ssh-alias> ./tools/publish_my16ada_ota.sh
```
Pass `--debug` to stage debug APKs or `--quiet-if-offline` to exit `0` gracefully when away from your home LAN.
