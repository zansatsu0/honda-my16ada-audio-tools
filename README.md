# Honda MY16ADA Audio & Connectivity Tools

Clean-room Android applications, freestanding ARMv7a Linux helpers, and host/Home Assistant automation tools built for **Honda MY16ADA Display Audio** head units (Android 4.2.2, NVIDIA Tegra `vcm30t30`, TI WiLink 8 `WL18xxQ` dual-band Wi-Fi/BT) and companion Android phones.

> **Disclaimer & Driving Safety**
> - This project is **not affiliated with, endorsed by, or supported by** Honda Motor Co., Mitsubishi Electric, Google, Apple, NVIDIA, Texas Instruments, Honda Hack, or ViPER4Android.
> - **100% Clean-Room Repository:** Zero proprietary OEM APKs, `.odex`/`.dex` dumps, disassembled firmware, private keys, tokens, or prebuilt native binary blobs are included. All code is original clean-room source (plus compile-only Xposed v54 API stubs), and the two small freestanding ARMv7a root helpers (`waa_ap0_ctl`, `mfi_i2c_helper`) are compiled deterministically from C source at Gradle build time.
> - Use entirely at your own risk. Modifying or hooking head-unit processes can cause unexpected behavior if your firmware differs from MY16ADA.
> - **Never adjust DSP, EQ, vehicle customization, or diagnostic settings while driving.** Make adjustments only while parked or via a passenger.

---

## System Architecture

```mermaid
flowchart LR
    subgraph HU["Honda MY16ADA Head Unit (Android 4.2.2, Tegra 3)"]
        DSP["Honda Control Studio\n(:honda-dsp-studio v3.2.13)\nXposed Hooks + Fused A/C/DSP/CAR\n5 GHz ap0 Bridge + waa_ap0_ctl"]
        DIAG["HeadUnit Wireless Diag\n(:headunit-diag v2.3.2)\nHTTP :8088 + Flight Recorder\nOrder Profiler + Signed OTA v2"]
        CP["Wireless CarPlay Lab\n(:carplay-wireless-receiver v0.2.0)\nPhase 1 Gate + mfi_i2c_helper"]
        DSP <-->|"Shared 5 GHz ap0\nSignature IPC"| CP
        DSP <-->|"Live State & Hook\nBroadcast IPC"| DIAG
    end

    subgraph PHONE["Android Phone (Non-Root)"]
        COMP["MY16ADA Companion\n(:my16ada-companion v1.0.2)\nComms Health + 30s Grace\nOpt-Out 4 MB Log Relay\nExempt Redundant OTA"]
        BTR["Car BT Stereo Router\n(:car-bt-stereo-router v1.0.1)\nOptional Shizuku A2DP Router"]
    end

    subgraph HOME["Home LAN (Optional)"]
        LAP["Workstation Log Receiver\n(tools/my16ada_log_receiver.py)\nHTTP :8766 + Avahi mDNS"]
        HA["Home Assistant 24/7 OTA & Fallback\n(homeassistant/my16ada_ota/)"]
    end

    HU <-->|"5 GHz ap0 (192.168.49.1)\nWAA :5288 + Diag/OTA :8088\n+ Bluetooth HFP/RFCOMM"| PHONE
    PHONE -->|"Home Wi-Fi mDNS / Bearer Auth\n4 MB Rolling Log Push"| LAP
    PHONE <-->|"Home Wi-Fi\nPending OTA Pull / Ack + Log Fallback"| HA
    HA <-->|"Driveway Wi-Fi\nSigned HTTP :8088 OTA"| DIAG
    HA -->|"tools/my16ada_drain_haos.sh"| LAP
```

---

## Included Modules & Tools

### Android Applications (Built by Gradle)

| Module | Package / App ID | Version | Target Device | Min / Target SDK | What It Does |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **[`honda-dsp-studio/`](honda-dsp-studio/README.md)** | `io.github.zansatsu0.hondadsp` (`applicationId`: `cn.autohack.coolui`) | `3.2.13` (`vc=20`) | MY16ADA Head Unit (Root + Honda Hack Xposed v54) | API 17 / 22 | **Honda Control Studio:** Native 5 GHz `ap0` Wireless Android Auto bridge (zero phone helper app / zero Shizuku), AA Stereo Guidance (`IO2` / `0–40` vol / V4A), Incoming-Call Hands-Free audio routing safety fixes, adjustable Default Startup Volume (`15`), ViPER4Android LP0 wake refresh, and fused floating **A/C + DSP + CAR** overlays (RS-485 Gateway Amp, V4A 10-band FIR EQ/FX, B-CAN Climate, Vehicle Customization, LaneWatch & Display). |
| **[`headunit-diag/`](headunit-diag/README.md)** | `io.github.zansatsu0.headunitdiag` | `2.3.2` (`vc=10`) | MY16ADA Head Unit (optional root) | API 17 / 33 | **HeadUnit Wireless Diagnostics:** Pure-Java Wi-Fi HTTP console (`:8088`) with structured JSON telemetry (`/latest.json`, `/api/*`), continuous Wireless AA flight recorder (`timeline.jsonl` + filtered session logcat), startup/wake **Order-of-Operations Profiler**, one-tap Wireless ADB (`:5555`), and authenticated + signing-certificate-verified **OTA v2** installer (`/api/ota/install`, with on-device local OTA token generator or build-time token injection). |
| **[`my16ada-companion/`](my16ada-companion/README.md)** | `io.github.zansatsu0.my16adacompanion` | `1.0.2` (`vc=3`) | Android Phone (Non-Root) | API 28 / 33 | **MY16ADA Car Companion:** Monitors and auto-heals head-unit <-> phone Hands-Free BT SCO & Android Auto comms, prompts for runtime permissions on launch, enforces an adjustable **30 s car 5 GHz AP grace period** (`0–120 s`), prioritizes audio/comms health over background logs, performs **opt-out-by-default** paced 4 MiB FIFO log relay with in-app Relay/OTA/LAN settings, and carries **exempt redundant phone-to-car OTA** updates that self-clean once verified back on home Wi-Fi. |
| **[`car-bt-stereo-router/`](car-bt-stereo-router/README.md)** | `io.github.zansatsu0.carbtrouter` | `1.0.1` (`vc=2`) | Android Phone (Non-Root + Shizuku) | API 31 / 33 | **Car BT Stereo Router:** Keeps plain-Bluetooth voice/assistant audio on stereo A2DP (`0–40` vol, all speakers) by temporarily forbidding HFP outside phone calls while restoring HFP automatically during cellular calls (`RINGING`/`OFFHOOK`). |
| **[`carplay-wireless-receiver/`](carplay-wireless-receiver/README.md)** | `io.github.zansatsu0.carplay` | `0.2.0` (`vc=2`) | MY16ADA Head Unit (Root, Experimental) | API 17 / 22 | **Wireless CarPlay Lab (Phase 1 Hardware Gates):** Read-only/diagnostic verifier for MY16ADA's soldered MFi 2.0C I2C coprocessor (`/dev/i2c-2 @ 0x10` via clean-room `mfi_i2c_helper.c`), shared 5 GHz `ap0` Apple OUI `00:A0:40` vendor IE integration, Bluetooth iAP2 RFCOMM listener, and Tegra H.264 MediaCodec/audio pipeline probe. |

### Host, Build & Home Assistant Tools

| Path | Language | What It Does |
| :--- | :--- | :--- |
| **[`tools/build_armv7_static.py`](tools/README.md#build_armv7_staticpy)** | Python 3 + `clang` | Deterministic freestanding ARMv7a ELF32 static linker (zero Android NDK required). Compiles `waa_ap0_ctl.c` and `mfi_i2c_helper.c` automatically during Gradle builds. |
| **[`tools/my16ada_log_receiver.py`](tools/README.md#my16ada_log_receiverpy)** | Python 3 | Authenticated LAN HTTP ingest daemon (`:8766`) with Avahi mDNS (`_my16ada-log._tcp`), SHA-256 deduplication, safe atomic ZIP unpacking to `latest/`, and bounded FIFO ring-buffer pruning. |
| **[`tools/my16ada_drain_haos.sh`](tools/README.md#my16ada_drain_haossh)** | GNU Bash 5 | Drains buffered head-unit log bundles from a 24/7 Home Assistant fallback server into your workstation's local log receiver over SSH + Bearer-authenticated HTTP. |
| **[`tools/publish_my16ada_ota.sh`](tools/README.md#publish_my16ada_otash)** | GNU Bash 5 | Validates Dalvik `dex\n035\0` compatibility, hashes built head-unit APKs, builds an atomic `manifest.json`, and stages them on Home Assistant for 24/7 driveway or companion-phone OTA delivery. |
| **[`headunit-diag/scripts/`](headunit-diag/README.md#workstation-scripts)** | Bash + Python 3 | `watch_headunit_http.sh` (live zero-ADB HTTP `:8088` terminal dashboard with instant `q`/`Ctrl-C` abort) and `live_aa_capture.sh` (filtered ADB logcat + 1 Hz AudioFlinger poller). |
| **[`homeassistant/my16ada_ota/`](homeassistant/my16ada_ota/README.md)** | Python 3 + HA YAML | 24/7 Home Assistant driveway OTA pusher (`my16ada_ota_sync.py`) + package YAML (`my16ada_ota_package.yaml`) supporting signed HTTP `:8088` installs and one-time ADB `:5555` bootstrap. |

---

## Key Technical Highlights

### 1. Audio Routing, Hands-Free Call Safety & Default Startup Volume
On stock Honda MY16ADA firmware, Android Auto splits media (`IO2` / `STREAM_MUSIC`, `0–40` scale, all speakers + ViPER4Android) from guidance/voice (`IO3` / `STREAM_DAINT`, `0–11` scale, front interrupt only, bypassing ViPER4Android). `honda-dsp-studio` unifies AA guidance onto `IO2` while adding two major safety features in v3.2.13:
- **Incoming-Call Hands-Free Audio Routing Fix:** Resolves an edge case where answering an incoming cellular call while paired with Android Auto dropped Bluetooth SCO back to the phone earpiece within ~1 second. The hook now:
  1. Guards `BluetoothConnectionManager.onChangeCallStateInCall()` with a `1500 ms` settle + `400 ms` double-check before allowing a single-shot `transferCall()` (preventing premature HFP/SCO teardown during call setup).
  2. Yields immediately in `shouldRouteAaStereo()`, `ensureAaMusicSourceActive()`, ceiling-mic control, and `getCurrentVolumeType()` whenever any of Honda `AvApService`'s 13 telephony/HFT/ringtone/eCall interrupt sources (`4, 13, 32, 33, 34, 41, 53, 64, 65, 68, 71, 73, 76`) owns the amplifier.
  3. Synchronizes the active phone Bluetooth MAC inside `BluetoothEndpoint.onPairingRequest` so HFT call transfers always target the connected handset.
- **Adjustable Default Startup Volume (Default `15`, Range `0–40`):** Automatically applies a comfortable startup volume cap on cold boot and Tegra LP0 wake (`ACC-ON`) so the stereo never blasts at previous highway volume. Configurable live in the DSP overlay (`ROUTING` tab) or launcher app and persisted cross-process via `startup_vol.cfg`.

### 2. Zero-Phone-App Native 5 GHz Wireless Android Auto (`ap0` + `waa_ap0_ctl`)
MY16ADA's TI WiLink 8 (`WL18xxQ`) radio exposes multiple virtual MACs on `phy0`, allowing a concurrent 5 GHz WPA2-PSK AP (`ap0` on non-DFS UNII-3 channels such as Ch 149 / 5745 MHz, `192.168.49.1/24`) without disrupting `wlan0` home/driveway STA Wi-Fi. `honda-dsp-studio` builds and stages a tiny freestanding ARMv7a netlink/ioctl helper (`waa_ap0_ctl`), runs `hostapd` + `dnsmasq`, answers Android Auto's Bluetooth RFCOMM Wireless Projection Protocol (`4de17a00-...`) directly on the head unit, and proxies TCP `:5288` into Honda's stock `AndroidAuto` process via a hooked Unix domain socket—requiring **no Shizuku and no proxy app on the phone** for Wireless AA itself.

### 3. Audio-First Phone Companion, 30 s Grace Period & Redundant Phone OTA
Because a parked car rarely stays connected to home driveway Wi-Fi long enough for large diagnostic pulls or delayed OTA pushes, `:my16ada-companion` turns an ordinary non-root Android phone into a polite, audio-first intermediary:
- **Opt-out-by-default automated log collection** (4 MiB rolling FIFO ring buffer), with a single top-level manual toggle so users can instantly disable background log pulls if desired.
- **Comms-over-logs priority gating:** Defers all automated log traffic during active phone calls, active audio playback degradation, or weak/high-RTT links, and uses paced 4 KB reads with mid-transfer abort on incoming calls.
- **Adjustable Car Connection Grace Period:** Defaults to **30 seconds** (`0–120 s` slider) from initial detection of the head unit's 5 GHz AP before automated log/health background traffic starts, ensuring smooth initial Android Auto & Bluetooth negotiation.
- **Exempt Redundant Phone OTA:** Phone-carried head-unit APK updates bypass the log opt-out toggle and grace throttling—pulling pending APKs from Home Assistant on home Wi-Fi, checking live `/api/ota/status` on the car, pushing only packages not yet updated since leaving home, verifying installed `versionCode`, and automatically deleting cached APKs once acknowledged back on home Wi-Fi.

---

## Building from Source

### Requirements
- **JDK 17, 21, or 25** (`JAVA_HOME` configured)
- **Android SDK** (`ANDROID_HOME` configured; Gradle uses `compileSdk 34` and `buildTools 36.0.0`)
- **Python 3** + **`clang`** (any recent `clang` with ARMv7 target support, e.g. `sudo apt install clang`; no Android NDK needed)

### Build All 5 APKs
```bash
./gradlew assembleDebug
```

Debug APKs are written to:
- `honda-dsp-studio/build/outputs/apk/debug/honda-dsp-studio-debug.apk`
- `headunit-diag/build/outputs/apk/debug/headunit-diag-debug.apk`
- `my16ada-companion/build/outputs/apk/debug/my16ada-companion-debug.apk`
- `car-bt-stereo-router/build/outputs/apk/debug/car-bt-stereo-router-debug.apk`
- `carplay-wireless-receiver/build/outputs/apk/debug/carplay-wireless-receiver-debug.apk`

### Signed Release Builds & Optional OTA Token Injection
Signing credentials and OTA tokens are **never** committed to git. To produce signed release APKs locally (with optional HTTP OTA enabled in `:headunit-diag`):

```bash
export SIGNING_KEYSTORE_PATH="/path/to/your-release.keystore"
export SIGNING_KEYSTORE_PASSWORD="..."
export SIGNING_KEY_ALIAS="..."
export SIGNING_KEY_PASSWORD="..."

# Optional: >=16-char shared secret to enable POST /api/ota/install in :headunit-diag.
# Leave unset to keep the HTTP OTA install endpoint disabled by default.
export MY16ADA_OTA_TOKEN="$(openssl rand -hex 32)"

./gradlew assembleRelease
```

> **Important:** `headunit-diag`'s OTA installer verifies that every uploaded APK is signed with the **exact same RSA certificate** as `headunit-diag` itself. Always sign all head-unit APKs (`honda-dsp-studio`, `headunit-diag`, `carplay-wireless-receiver`) with the same keystore if you plan to use OTA updates.

### GitHub Actions CI & Automated Releases
- Every push and pull request to `main` verifies `clang`, lints all Bash scripts with `shellcheck`, syntax-checks all Python tools, builds all five modules (`assembleDebug` & `assembleRelease`, including compiling both freestanding ARMv7a helpers from C source), and uploads APK artifacts + `SHA256SUMS.txt`.
- Pushing a version tag (`git tag v2.0.0 && git push origin v2.0.0`) publishes a **GitHub Release** with all five release APKs and checksums.
- Configure these optional GitHub repository secrets to sign tagged releases automatically:
  - `SIGNING_KEYSTORE_BASE64` (`base64 -w0 release.keystore`)
  - `SIGNING_KEYSTORE_PASSWORD`
  - `SIGNING_KEY_ALIAS`
  - `SIGNING_KEY_PASSWORD`

---

## License & Third-Party Notices

- Original source code in this repository is licensed under the **[MIT License](LICENSE)**.
- Third-party dependencies (Shizuku, LSPosed AndroidHiddenApiBypass, and compile-only Xposed v54 API stubs) are documented in **[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)**.
- No proprietary Honda, Mitsubishi Electric, NVIDIA, Apple, Google, or ViPER4Android binaries or decompiled code are included in this repository.
