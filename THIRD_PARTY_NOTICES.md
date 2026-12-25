# Third-Party Notices

This repository includes or depends on the following open-source projects:

1. **Shizuku API & Provider** (`dev.rikka.shizuku:api:13.1.5`, `dev.rikka.shizuku:provider:13.1.5`)
   - Used by `:car-bt-stereo-router` only
   - Copyright (c) RikkaW
   - License: Apache License, Version 2.0
   - Source: https://github.com/RikkaApps/Shizuku-API

2. **AndroidHiddenApiBypass** (`org.lsposed.hiddenapibypass:hiddenapibypass:4.3`)
   - Used by `:car-bt-stereo-router` only
   - Copyright (c) LSPosed
   - License: Apache License, Version 2.0
   - Source: https://github.com/LSPosed/AndroidHiddenApiBypass

3. **Xposed Bridge API Stubs** (`xposed-stubs/`, compile-only stubs for Xposed API v54)
   - Used at compile time by `:honda-dsp-studio` only
   - Based on the Xposed Framework API by rovo89
   - License: Apache License, Version 2.0
   - Source: https://github.com/rovo89/XposedBridge

4. **Pure Zero-Dependency Modules**
   - `:headunit-diag`, `:my16ada-companion`, `:carplay-wireless-receiver`, `tools/`, and `homeassistant/` have zero third-party runtime library dependencies (Android framework SDK / Python standard library / freestanding Linux syscalls only; `my16ada_ota_sync.py`'s optional one-time ADB bootstrap uses Python `cryptography` when present, and `my16ada_log_receiver.py` optionally uses `dbus` for Avahi mDNS).

All third-party libraries pulled by Gradle are fetched directly from Maven Central at build time and are not redistributed as binary blobs in this repository.
