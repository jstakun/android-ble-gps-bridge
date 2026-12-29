package net.gmsworld.m5speedo

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import java.util.Locale

/**
 * Android Foreground Service (``location|connectedDevice``) that streams 1 Hz
 * GPS ``$GNRMC`` sentences over BLE NUS to the M5StickC Plus even when the
 * phone screen is turned off or Wireless Android Auto is active.
 *
 * Turning the service OFF via the app button or the notification Stop action
 * releases GPS, BLE, and WakeLock completely for zero background battery use.
 */
class SpeedoBleService : Service(), LocationListener {
    companion object {
        const val ACTION_START = "net.gmsworld.m5speedo.ACTION_START"
        const val ACTION_STOP = "net.gmsworld.m5speedo.ACTION_STOP"
        const val ACTION_RESET_TRIP = "net.gmsworld.m5speedo.ACTION_RESET_TRIP"
        const val EXTRA_DEVICE_NAME = "device_name"

        private const val CHANNEL_ID = "m5_speedo_bridge_channel"
        private const val NOTIFICATION_ID = 1001
        private const val GPS_INTERVAL_MS = 1000L
        private const val MAX_ACCURACY_METERS = 50f
    }

    private var bleClient: BleNusClient? = null
    private var locationManager: LocationManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var isStreaming = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        locationManager = getSystemService(LocationManager::class.java)
        bleClient = BleNusClient(this) { connected, statusText ->
            BridgeStateStore.update {
                it.copy(bleConnected = connected, bleStatus = statusText)
            }
            refreshNotification()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopStreaming()
                return START_NOT_STICKY
            }
            ACTION_RESET_TRIP -> {
                bleClient?.sendLine("RESET\n")
                return START_STICKY
            }
            ACTION_START, null -> {
                val deviceName = intent?.getStringExtra(EXTRA_DEVICE_NAME)
                    ?: DevicePrefs.loadDeviceName(this)
                startStreaming(deviceName)
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        releaseResources()
        super.onDestroy()
    }

    private fun startStreaming(deviceName: String) {
        if (isStreaming) {
            refreshNotification()
            return
        }
        isStreaming = true
        BridgeStateStore.update {
            BridgeSnapshot(
                running = true,
                bleConnected = false,
                bleStatus = "Starting BLE...",
                gpsStatus = "Waiting for GPS lock...",
                lastSpeedKmh = null,
                packetsSent = 0L,
                deviceName = deviceName,
            )
        }

        try {
            promoteToForeground()
        } catch (exc: SecurityException) {
            isStreaming = false
            BridgeStateStore.update {
                it.copy(running = false, bleStatus = "Permission required: ${exc.message}")
            }
            stopSelf()
            return
        }
        acquireWakeLock()
        startGpsUpdates()
        bleClient?.start(deviceName)
    }

    private fun stopStreaming() {
        releaseResources()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun releaseResources() {
        isStreaming = false
        stopGpsUpdates()
        bleClient?.stop()
        releaseWakeLock()
        BridgeStateStore.update {
            it.copy(
                running = false,
                bleConnected = false,
                bleStatus = "Disconnected",
                gpsStatus = "Idle",
                lastSpeedKmh = null,
            )
        }
    }

    private fun promoteToForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val serviceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            startForeground(NOTIFICATION_ID, notification, serviceType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startGpsUpdates() {
        val mgr = locationManager ?: return
        try {
            if (!mgr.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                BridgeStateStore.update { it.copy(gpsStatus = "Phone GPS is OFF") }
                refreshNotification()
                return
            }
            mgr.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                GPS_INTERVAL_MS,
                0f,
                this,
                Looper.getMainLooper(),
            )
        } catch (exc: SecurityException) {
            BridgeStateStore.update { it.copy(gpsStatus = "Location permission missing") }
            refreshNotification()
        }
    }

    private fun stopGpsUpdates() {
        try {
            locationManager?.removeUpdates(this)
        } catch (_: Exception) {
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        if (wakeLock?.isHeld == true) return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "M5Speedo::BridgeWakeLock")
            .apply { acquire() }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    override fun onLocationChanged(location: Location) {
        if (!isStreaming) return
        if (location.hasAccuracy() && location.accuracy > MAX_ACCURACY_METERS) {
            BridgeStateStore.update {
                it.copy(gpsStatus = String.format(Locale.US, "Weak GPS (±%.0fm)", location.accuracy))
            }
            return
        }

        val speedMps = if (location.hasSpeed()) location.speed else 0f
        val speedKmh = speedMps * 3.6f
        val bearing = if (location.hasBearing()) location.bearing else 0f
        val nmea = NmeaFormatter.formatGnrMc(
            latitude = location.latitude,
            longitude = location.longitude,
            speedMps = speedMps,
            bearingDeg = bearing,
            timestampMs = if (location.time > 0L) location.time else System.currentTimeMillis(),
        )

        val sent = bleClient?.sendLine(nmea) == true
        BridgeStateStore.update { prev ->
            prev.copy(
                gpsStatus = String.format(
                    Locale.US,
                    "%.1f km/h (±%.0fm)",
                    speedKmh,
                    if (location.hasAccuracy()) location.accuracy else 0f,
                ),
                lastSpeedKmh = speedKmh,
                packetsSent = if (sent) prev.packetsSent + 1L else prev.packetsSent,
            )
        }
        refreshNotification()
    }

    override fun onProviderDisabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) {
            BridgeStateStore.update { it.copy(gpsStatus = "Phone GPS is OFF") }
            refreshNotification()
        }
    }

    override fun onProviderEnabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER && isStreaming) {
            BridgeStateStore.update { it.copy(gpsStatus = "Waiting for GPS lock...") }
            refreshNotification()
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val snap = BridgeStateStore.state.value
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, SpeedoBleService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val contentText = if (snap.bleConnected) {
            "${snap.deviceName} · ${snap.gpsStatus}"
        } else {
            snap.bleStatus
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(contentText)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setSilent(true)
            .addAction(android.R.drawable.ic_media_pause, getString(R.string.notif_stop), stopIntent)
            .build()
    }

    private fun refreshNotification() {
        if (!isStreaming) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification())
    }
}
