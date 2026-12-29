# android-ble-gps-bridge

Lightweight Android companion app (*M5 Speedo Bridge*) for **Google Pixel 9** (Android 14 / 15 / 16+) that streams 1 Hz GPS `$GNRMC` sentences over **BLE Nordic UART Service (NUS)** to any compatible BLE UART peripheral (defaulting to the M5StickC Plus `M5-Speedo` speedmeter)—**even with the phone screen turned off and Wireless Android Auto active**.

## Key Features

- **Explicit ON / OFF control:** Tap **START STREAMING** when you want to use the speedometer and **STOP STREAMING** (inside the app **or** directly from the persistent notification) when you finish—0% background battery drain when stopped.
- **Screen-off background operation:** Runs a compliant Android Foreground Service (`foregroundServiceType="location|connectedDevice"`) with a partial WakeLock while active.
- **Auto-reconnect:** Automatically scans and reconnects to `M5-Speedo` over BLE if the M5StickC Plus restarts or goes out of range.
- **Remote Trip Reset:** One-tap **Reset Trip** button sends `RESET\n` over BLE NUS.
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

Transfer `dist/android-ble-gps-bridge.apk` to your Pixel 9 and tap it to install (allow "Install unknown apps" once if prompted).

## First-Time Setup on Pixel 9

1. Open **M5 Speedo Bridge** and tap **START STREAMING**.
2. Grant **Location**, **Nearby devices**, and **Notifications** when prompted.
3. When prompted to **Allow GPS with Screen Off**, choose **Allow all the time** so Android keeps sending GPS fixes while the display is locked.
4. Tap **Allow Unrestricted Battery** once so Doze mode does not throttle the service.
5. Turn the service **OFF** anytime via **STOP STREAMING** in the app or **Stop** in the notification shade.
