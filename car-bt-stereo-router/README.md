# Car BT Stereo Router (`:car-bt-stereo-router`)

A companion Android 12+ app (no root required) that keeps plain-Bluetooth voice/assistant audio routed over **A2DP Stereo** (all cabin speakers, full 0–40 volume range) instead of narrowband mono HFP/SCO, while automatically restoring HFP during real phone calls.

## How It Works

1. Uses **[Shizuku](https://shizuku.rikka.app/)** (`BLUETOOTH_PRIVILEGED` via `UID 2000` / `com.android.shell`) and **AndroidHiddenApiBypass** to invoke Android's `IBluetoothHeadset` binder service.
2. When connected to your selected car head unit (e.g. `HandsFreeLink`), it sets the `HEADSET` (HFP) connection policy to `FORBIDDEN (0)` and disconnects HFP while keeping **A2DP Stereo** connected.
3. Monitors cellular call state (`RINGING` / `OFFHOOK`): automatically restores HFP (`ALLOWED`) for real phone calls, then returns to A2DP-only stereo mode 1.5 seconds after the call ends (`IDLE`).
4. Includes a **5-second cooldown** and a **3-attempts-per-30s safety circuit breaker** to guarantee it can never enter a Bluetooth connect/disconnect loop.

## Prerequisites

- Android 12+ (`minSdk 31`, `targetSdk 33`)
- [Shizuku](https://shizuku.rikka.app/) installed and started (via Wireless Debugging or ADB)

## Setup

1. Install and start **Shizuku** on your phone.
2. Install `car-bt-stereo-router` (`io.github.zansatsu0.carbtrouter`).
3. Open **Car BT Stereo Router**:
   - Grant **Bluetooth**, **Phone State**, and **Notification** permissions.
   - Tap **Grant Shizuku Permission**.
   - Tap **Select Car Bluetooth Device** and choose your head unit (e.g., `HandsFreeLink`).
   - Tap **Start Router Service**.

## Uninstall / Restore Default Bluetooth Behavior

- Tap **Restore HFP** inside the app (or stop the service) to immediately re-enable HFP (`ALLOWED`), or uninstall the app and toggle Bluetooth off/on.
