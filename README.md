# android-ble-gps-bridge

Lightweight Android app (**BLE GPS Bridge**) for Android 8–16+ that streams 1 Hz GPS `$GNRMC` sentences over **BLE Nordic UART Service (NUS)** to any compatible BLE UART device—**even with the phone screen turned off and Wireless Android Auto active**.

## Key Features

- **Explicit ON / OFF control:** Tap **START STREAMING** when needed and **STOP STREAMING** (inside the app **or** directly from the persistent notification) when finished—0% background battery drain when stopped.
- **Black / White Background Switch (OLED Power Saving):** Defaults to pure OLED black (`#000000`) and toggles to pure white (`#FFFFFF`) anytime with one tap (`White BG` / `Black BG`, persisted across launches).
- **Power-Saving Background Streaming:**
  - **GPS on demand:** GNSS radio and partial WakeLock activate **only** while connected to the BLE device and pause immediately on disconnect.
  - **Hardware BLE scan filtering + duty cycling:** Filters by device name / NUS UUID in hardware, scans fast for 20 s on connect, then switches to low-power duty-cycled scanning (`8 s on / 12 s off`).
  - **Stationary GPS eco mode:** Streams at `1 s` while driving and relaxes to `3 s` after `20 s` stationary, returning to `1 s` immediately on movement.
  - **Auto-stop after 10 min disconnected:** Stops the foreground service automatically if left disconnected so it never drains the phone overnight.
  - **Throttled notifications:** Refreshes the foreground notification at most once every 3 s while streaming.
- **Live BLE Connection Status:** Displays real-time color-coded BLE device status (`Disconnected`, `Scanning`, `Connected (name · MAC)`, or Bluetooth errors).
- **Zero external cloud / Google Play Services dependency:** Uses native Android `LocationManager.GPS_PROVIDER` and standard `android.bluetooth.le`.

## Building the APK Locally (No Android Studio Needed)

Run the containerized Podman build script (uses `ghcr.io/cirruslabs/android-sdk:35` and caches Gradle in a Podman volume for fast rebuilds):

```bash
./build-apk.sh
```

The installable APK is written to:

```text
dist/android-ble-gps-bridge.apk
```

Transfer `dist/android-ble-gps-bridge.apk` to your Android phone and tap it to install (allow "Install unknown apps" once if prompted).

## First-Time Setup on Android

1. Open **BLE GPS Bridge** and tap **START STREAMING**.
2. Grant **Location**, **Nearby devices**, and **Notifications** when prompted.
3. When prompted to **Allow GPS with Screen Off**, choose **Allow all the time** so Android keeps sending GPS fixes while the display is locked.
4. Tap **Allow Unrestricted Battery** once so Doze mode does not throttle the service.
5. Turn the service **OFF** anytime via **STOP STREAMING** in the app or **Stop** in the notification shade.
