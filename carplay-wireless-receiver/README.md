# Wireless CarPlay Lab — Phase 1 Hardware Gates (`:carplay-wireless-receiver`)

> **Experimental Research / Hardware Gate Verifier (v0.2.0):**
> This module is a clean-room **Phase 1 hardware & bootstrap verification tool** for Honda MY16ADA head units (`minSdk 17` / `targetSdk 22`, root required for MFi I2C probe). It verifies hardware prerequisites for Wireless CarPlay research without bundling any Apple proprietary software, keys, or CarPlay session receiver.

---

## What It Verifies

1. **Gate 1 — Soldered Apple MFi 2.0C I2C Auth Coprocessor (`MfiAuthBridge` + `mfi_i2c_helper.c`):**
   - Compiles a freestanding clean-room ARMv7a Linux C utility (`src/main/jni/mfi_i2c_helper.c`, built from source at Gradle build time via `tools/build_armv7_static.py`) that talks directly to `/dev/i2c-2` slave `0x10` via Linux `I2C_SLAVE` ioctls.
   - Reads coprocessor device/protocol version registers, reads the factory X.509 certificate chain, issues a random 20-byte test challenge to the hardware coprocessor, and verifies the returned RSA signature against the coprocessor's own public key in pure Java.
   - Wraps `su` invocation in a bounded watchdog timeout so an un-approved SuperSU prompt never stalls the UI or service.
2. **Gate 2 — Shared 5 GHz AP (`ap0`) & Apple OUI `00:A0:40` Vendor IE (`CarPlayApConfig`):**
   - Queries `:honda-dsp-studio` over signature-protected IPC (`io.github.zansatsu0.hondadsp.permission.SHARED_AP_STATE`) so Wireless CarPlay research shares the single canonical `ap0` 5 GHz interface (`192.168.49.1/24`) without spawning a competing `hostapd`.
   - Verifies TI WiLink 8 `phy0` virtual MACs, `/system/bin/hostapd`, concurrent `wlan0` STA coexistence, and builds/validates the IEEE 802.11 Vendor-Specific IE (`0xDD`, Apple OUI `00:A0:40`).
3. **Gate 3 — Bluetooth iAP2 RFCOMM Bootstrap (`CarPlayBtBootstrap`):**
   - Verifies local Bluetooth adapter availability and tests binding a clean-room RFCOMM server socket for iAP2 discovery/bootstrap probing.
4. **Gate 4 — Tegra H.264 MediaCodec & Audio Pipeline (`MediaPipelineProbe`):**
   - Enumerates hardware `video/avc` decoders (`OMX.Nvidia.h264.decode`) and AudioTrack/AudioRecord low-latency capabilities on Android 4.2.2 Tegra `vcm30t30`.

---

## Class Map

| Class / Source | Responsibility |
| :--- | :--- |
| `MfiAuthBridge.java` | Stages `mfi_i2c_helper`, executes bounded root I2C probe, parses X.509 certificate, and verifies RSA challenge signature. |
| `CarPlayApConfig.java` | Shared 5 GHz `ap0` IPC consumer (`:honda-dsp-studio`) and IEEE 802.11 Apple OUI `00:A0:40` IE builder/verifier. |
| `CarPlayBtBootstrap.java` | Bluetooth adapter & iAP2 RFCOMM socket probe. |
| `MediaPipelineProbe.java` | Hardware H.264 MediaCodec and audio pipeline probe. |
| `CarPlayGateService.java` | Background gate runner broadcasting live status snapshots. |
| `GateCommandReceiver.java` | Headless ADB broadcast entrypoint (`ACTION_RUN_PROBES`, `ACTION_PROBE_MFI`, `ACTION_BT_SERVER`). |
| `MainActivity.java` | Interactive on-screen Phase 1 hardware gate console. |
| `src/main/jni/mfi_i2c_helper.c` | Freestanding ARMv7a Linux C utility (zero libc) for `/dev/i2c-2 @ 0x10` register reads and challenge signing. |

---

## Headless ADB Trigger

```bash
adb -s <headunit-ip>:5555 shell am broadcast -a io.github.zansatsu0.carplay.ACTION_RUN_PROBES
```

> **Note on Shared 5 GHz AP Signature IPC:** To share `ap0` state with `:honda-dsp-studio`, sign both `:honda-dsp-studio` and `:carplay-wireless-receiver` with the same keystore.
