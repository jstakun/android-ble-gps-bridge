package net.gmsworld.m5speedo

/**
 * Pure power-management policy for [SpeedoBleService] and [BleNusClient].
 *
 * Encapsulates:
 *  - Stationary GPS cadence relaxation (1 s while moving, 3 s after 20 s parked).
 *  - Notification IPC update throttling (reduces binder wakeups when screen is off).
 *  - Auto-stop timeout when BLE remains disconnected (10 minutes default).
 */
class BridgePowerPolicy(
    private val movingIntervalMs: Long = MOVING_GPS_INTERVAL_MS,
    private val stationaryIntervalMs: Long = STATIONARY_GPS_INTERVAL_MS,
    private val stationaryHoldMs: Long = STATIONARY_HOLD_MS,
    private val disconnectAutoStopMs: Long = DISCONNECT_AUTO_STOP_MS,
    private val minNotificationGapMs: Long = MIN_NOTIFICATION_GAP_MS,
) {
    companion object {
        const val MOVING_GPS_INTERVAL_MS = 1000L
        const val STATIONARY_GPS_INTERVAL_MS = 3000L
        const val STATIONARY_HOLD_MS = 20_000L
        const val DISCONNECT_AUTO_STOP_MS = 10 * 60 * 1000L // 10 minutes
        const val MIN_NOTIFICATION_GAP_MS = 3000L
        const val MOVING_SPEED_MPS = 1.5f // ~5.4 km/h
        const val STATIONARY_SPEED_MPS = 1.0f // ~3.6 km/h
    }

    private var stationarySinceMs: Long? = null
    private var currentGpsIntervalMs: Long = movingIntervalMs
    private var lastNotificationMs: Long = 0L

    /** Reset stationary tracking (e.g. on fresh BLE connect or service start). */
    fun reset() {
        stationarySinceMs = null
        currentGpsIntervalMs = movingIntervalMs
        lastNotificationMs = 0L
    }

    /** Return the currently active GPS update interval in milliseconds. */
    fun activeGpsIntervalMs(): Long = currentGpsIntervalMs

    /**
     * Evaluate whether GPS polling interval should switch between 1 s (moving)
     * and 3 s (stationary). Returns the new interval in ms only when a change
     * is needed, or null if the current interval should stay unchanged.
     */
    fun evaluateGpsInterval(speedMps: Float, nowMs: Long): Long? {
        if (speedMps >= MOVING_SPEED_MPS) {
            stationarySinceMs = null
            if (currentGpsIntervalMs != movingIntervalMs) {
                currentGpsIntervalMs = movingIntervalMs
                return movingIntervalMs
            }
            return null
        }

        if (speedMps <= STATIONARY_SPEED_MPS) {
            val since = stationarySinceMs
            if (since == null) {
                stationarySinceMs = nowMs
                return null
            }
            if (nowMs - since >= stationaryHoldMs && currentGpsIntervalMs != stationaryIntervalMs) {
                currentGpsIntervalMs = stationaryIntervalMs
                return stationaryIntervalMs
            }
        }
        return null
    }

    /** Return true if a status notification update is due (or forced on state change). */
    fun shouldRefreshNotification(nowMs: Long, force: Boolean = false): Boolean {
        if (force || lastNotificationMs == 0L || nowMs - lastNotificationMs >= minNotificationGapMs) {
            lastNotificationMs = nowMs
            return true
        }
        return false
    }

    /** Return configured auto-stop delay while BLE stays disconnected. */
    fun disconnectAutoStopDelayMs(): Long = disconnectAutoStopMs
}
