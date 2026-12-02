# Honda MY16ADA Audio Tools

Three clean-room Android tools built to solve audio routing, voice-assistant volume limiting, and DSP control limitations on **Honda MY16ADA Display Audio** head units (Android 4.2.2, NVIDIA Tegra `vcm30t30`), along with a companion phone app for non-root Android 12+ phones.

> **Disclaimer & Driving Safety**
> - This project is **not affiliated with, endorsed by, or supported by** Honda Motor Co., Mitsubishi Electric, Google, Honda Hack, or ViPER4Android.
> - Use entirely at your own risk. Modifying or hooking head-unit processes can cause unexpected behavior if your firmware differs from MY16ADA.
> - **Never adjust DSP, EQ, or diagnostic settings while driving.** Make adjustments only while parked or via a passenger.

---

## Why These Tools Exist (Technical Background)

On Honda MY16ADA Display Audio head units, Android Auto and Bluetooth voice/assistant audio is split across two separate AudioFlinger outputs:

| Audio Path | Output / PCM | Android Stream | AvAp SourceType | Volume Scale | Speakers & DSP |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Media / Music** | `IO2` (`pcmC0D1p`) | `STREAM_MUSIC` | `45` (AA Music) | `0–40` | All cabin speakers + ViPER4Android |
| **Guidance / Voice** | `IO3` (`pcmC0D0p`) | `STREAM_DAINT` | `56` / `49` (`openNaviPath`) | `0–11` | Center/front interrupt channel only, bypasses ViPER4Android |

In addition, Honda MY16ADA uses Tegra LP0 suspend-to-RAM across `ACC-OFF` / `ACC-ON` cycles (without emitting `BOOT_COMPLETED`), which causes ViPER4Android 2.5.0.5 to lose its active effect session until manually opened.

---

## Included Apps

| Module | Target Device | Min / Target SDK | Prerequisites | What It Does |
| :--- | :--- | :--- | :--- | :--- |
| **[`honda-dsp-studio/`](honda-dsp-studio/README.md)** | Honda MY16ADA Head Unit | API 17 / 22 | Root + Honda Hack (Xposed v54); optional ViPER4Android 2.5.0.5 | Routes Android Auto guidance/voice to `IO2` (all speakers, 0–40 vol, V4A), auto-refreshes ViPER4Android after LP0 wake/boot, and adds a floating `DSP` overlay over Android Auto for live Gateway Amp (RS-485) & V4A control. |
| **[`car-bt-stereo-router/`](car-bt-stereo-router/README.md)** | Android Phone | API 31 / 33 | Non-root + [Shizuku](https://shizuku.rikka.app/) | Keeps plain Bluetooth voice/assistant audio on A2DP stereo (0–40 vol, all speakers) by temporarily forbidding HFP while automatically re-enabling HFP for cellular calls. |
| **[`headunit-diag/`](headunit-diag/README.md)** | Head Unit / Any Android | API 17 / 33 | Optional root (for Wireless ADB toggle & deep dumps) | One-tap root Wireless ADB (`:5555`), read-only Wi-Fi web console (`:8088`), live AudioFlinger/AudioFocus snapshots, full diagnostic export, plus workstation ADB capture script. |

---

## Building from Source

### Requirements
- **JDK 17, 21, or 25** (`JAVA_HOME` configured)
- **Android SDK** (`ANDROID_HOME` configured; Gradle will use `compileSdk 34` and `buildTools 36.0.0`)

### Build All APKs
```bash
./gradlew assembleDebug
```

Debug APKs are written to:
- `honda-dsp-studio/build/outputs/apk/debug/honda-dsp-studio-debug.apk`
- `car-bt-stereo-router/build/outputs/apk/debug/car-bt-stereo-router-debug.apk`
- `headunit-diag/build/outputs/apk/debug/headunit-diag-debug.apk`

### Signed Release Builds
Release signing credentials are **never** committed to git. To produce signed release APKs locally, export your keystore environment variables and run `assembleRelease`:

```bash
export SIGNING_KEYSTORE_PATH="/path/to/your-release.keystore"
export SIGNING_KEYSTORE_PASSWORD="..."
export SIGNING_KEY_ALIAS="..."
export SIGNING_KEY_PASSWORD="..."

./gradlew assembleRelease
```

### GitHub Actions CI & Automated Releases
- Every push and pull request to `main` builds all three modules (`assembleDebug` & `assembleRelease`), lints shell scripts with `shellcheck`, and uploads APK artifacts + `SHA256SUMS.txt`.
- Pushing a version tag (`git tag v1.0.0 && git push origin v1.0.0`) publishes a **GitHub Release** with the release APKs and checksums.
- To enable signed APKs in GitHub Releases, configure these repository secrets:
  - `SIGNING_KEYSTORE_BASE64` (`base64 -w0 release.keystore`)
  - `SIGNING_KEYSTORE_PASSWORD`
  - `SIGNING_KEY_ALIAS`
  - `SIGNING_KEY_PASSWORD`

---

## License & Third-Party Notices

- Source code in this repository is licensed under the **[MIT License](LICENSE)**.
- Third-party dependencies (Shizuku, LSPosed AndroidHiddenApiBypass, and Xposed API compile-only stubs) are documented in **[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)**.
- No proprietary Honda, Mitsubishi Electric, NVIDIA, Google, or ViPER4Android binaries are included in this repository.
