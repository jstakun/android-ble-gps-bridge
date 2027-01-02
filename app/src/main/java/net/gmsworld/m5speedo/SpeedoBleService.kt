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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import java.util.Locale

/**
 * Power-optimized Android Foreground Service (``location|connectedDevice``)
 * that streams GPS ``$GNRMC`` sentences over BLE NUS with screen off.
 *
 * Battery optimizations:
 *  - GPS hardware and WakeLock run ONLY while BLE is actually connected.
 *  - GPS polling relaxes from 1 s to 3 s after 20 s stationary, resuming 1 s
 *    immediately on movement.
 *  - Notification updates are throttled to max once per 3 s during streaming.
 *  - Automatically stops the service after 10 minutes disconnected so it never
 *    drains the phone overnight if forgotten.
 */
class SpeedoBleService : Service(), LocationListener {
    companion object {
        const val ACTION_START = "net.gmsworld.m5speedo.ACTION_START"
        const val ACTION_STOP = "net.gmsworld.m5speedo.ACTION_STOP"
        const val EXTRA_DEVICE_NAME = "device_name"

        private const val CHANNEL_ID = "ble_gps_bridge_channel"
        private const val NOTIFICATION_ID = 1001
        private const val MAX_ACCURACY_METERS = 50f
        private const val WAKELOCK_SAFETY_TIMEOUT_MS = 4 * 60 * 60 * 1000L // 4 hours
    }

    private val handler = Handler(Looper.getMainLooper())
    private val powerPolicy = BridgePowerPolicy()

    private var bleClient: BleNusClient? = null
    private var locationManager: LocationManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var isStreaming = false
    private var gpsActive = false

    private val disconnectAutoStopRunnable = Runnable {
        if (isStreaming && bleClient?.isReady() != true) {
            stopStreaming("Auto-stopped after 10 min disconnected")
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        locationManager = getSystemService(LocationManager::class.java)
        bleClient = BleNusClient(this) { connected, statusText ->
            onBleConnectionChanged(connected, statusText)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopStreaming("Disconnected")
                return START_NOT_STICKY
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
        releaseResources("Disconnected")
        super.onDestroy()
    }

    private fun onBleConnectionChanged(connected: Boolean, statusText: String) {
        if (!isStreaming) return

        if (connected) {
            cancelDisconnectAutoStop()
            powerPolicy.reset()
            acquireWakeLock()
            startGpsUpdates(powerPolicy.activeGpsIntervalMs())
            BridgeStateStore.update {
                it.copy(
                    bleConnected = true,
                    bleStatus = statusText,
                    gpsStatus = if (gpsActive) "Waiting for GPS lock..." else it.gpsStatus,
                )
            }
        } else {
            // Pause GNSS & release WakeLock immediately while BLE is disconnected.
            stopGpsUpdates()
            releaseWakeLock()
            scheduleDisconnectAutoStop()
            BridgeStateStore.update {
                it.copy(
                    bleConnected = false,
                    bleStatus = statusText,
                    gpsStatus = "Paused (waiting for BLE)",
                )
            }
        }
        refreshNotification(force = true)
    }

    private fun startStreaming(deviceName: String) {
        if (isStreaming) {
            refreshNotification(force = true)
            return
        }
        isStreaming = true
        powerPolicy.reset()
        BridgeStateStore.update {
            BridgeSnapshot(
                running = true,
                bleConnected = false,
                bleStatus = "Starting BLE...",
                gpsStatus = "Paused (waiting for BLE)",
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

        scheduleDisconnectAutoStop()
        bleClient?.start(deviceName)
    }

    private fun stopStreaming(finalBleStatus: String) {
        releaseResources(finalBleStatus)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun releaseResources(finalBleStatus: String) {
        isStreaming = false
        cancelDisconnectAutoStop()
        stopGpsUpdates()
        bleClient?.stop()
        releaseWakeLock()
        BridgeStateStore.update {
            it.copy(
                running = false,
                bleConnected = false,
                bleStatus = finalBleStatus,
                gpsStatus = "Idle",
                lastSpeedKmh = null,
            )
        }
    }

    private fun scheduleDisconnectAutoStop() {
        cancelDisconnectAutoStop()
        handler.postDelayed(disconnectAutoStopRunnable, powerPolicy.disconnectAutoStopDelayMs())
    }

    private fun cancelDisconnectAutoStop() {
        handler.removeCallbacks(disconnectAutoStopRunnable)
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
    private fun startGpsUpdates(intervalMs: Long) {
        val mgr = locationManager ?: return
        stopGpsUpdates()
        try {
            if (!mgr.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                BridgeStateStore.update { it.copy(gpsStatus = "Phone GPS is OFF") }
                refreshNotification(force = true)
                return
            }
            mgr.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                intervalMs,
                0f,
                this,
                Looper.getMainLooper(),
            )
            gpsActive = true
        } catch (_: SecurityException) {
            BridgeStateStore.update { it.copy(gpsStatus = "Location permission missing") }
            refreshNotification(force = true)
        }
    }

    private fun stopGpsUpdates() {
        if (!gpsActive) return
        gpsActive = false
        try {
            locationManager?.removeUpdates(this)
        } catch (_: Exception) {
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        if (wakeLock?.isHeld == true) return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BleGpsBridge::StreamWakeLock")
            .apply { acquire(WAKELOCK_SAFETY_TIMEOUT_MS) }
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
        if (!isStreaming || bleClient?.isReady() != true) return
        if (location.hasAccuracy() && location.accuracy > MAX_ACCURACY_METERS) {
            BridgeStateStore.update {
                it.copy(gpsStatus = String.format(Locale.US, "Weak GPS (±%.0fm)", location.accuracy))
            }
            return
        }

        val nowElapsedMs = SystemClock.elapsedRealtime()
        val speedMps = if (location.hasSpeed()) location.speed else 0f
        val newInterval = powerPolicy.evaluateGpsInterval(speedMps, nowElapsedMs)
        if (newInterval != null) {
            startGpsUpdates(newInterval)
        }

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
        val cadenceTag = if (powerPolicy.activeGpsIntervalMs() > 1000L) " · 3s eco" else ""
        BridgeStateStore.update { prev ->
            prev.copy(
                gpsStatus = String.format(
                    Locale.US,
                    "%.1f km/h (±%.0fm)%s",
                    speedKmh,
                    if (location.hasAccuracy()) location.accuracy else 0f,
                    cadenceTag,
                ),
                lastSpeedKmh = speedKmh,
                packetsSent = if (sent) prev.packetsSent + 1L else prev.packetsSent,
            )
        }
        refreshNotification(force = false)
    }

    override fun onProviderDisabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) {
            BridgeStateStore.update { it.copy(gpsStatus = "Phone GPS is OFF") }
            refreshNotification(force = true)
        }
    }

    override fun onProviderEnabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER && isStreaming && bleClient?.isReady() == true) {
            startGpsUpdates(powerPolicy.activeGpsIntervalMs())
            BridgeStateStore.update { it.copy(gpsStatus = "Waiting for GPS lock...") }
            refreshNotification(force = true)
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

    private fun refreshNotification(force: Boolean) {
        if (!isStreaming) return
        val nowMs = SystemClock.elapsedRealtime()
        if (!powerPolicy.shouldRefreshNotification(nowMs, force)) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification())
    }
}
