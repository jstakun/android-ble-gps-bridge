package net.gmsworld.m5speedo

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Immutable UI snapshot published by [SpeedoBleService] for [MainActivity]. */
data class BridgeSnapshot(
    val running: Boolean = false,
    val bleConnected: Boolean = false,
    val bleStatus: String = "Disconnected",
    val gpsStatus: String = "Idle",
    val lastSpeedKmh: Float? = null,
    val packetsSent: Long = 0L,
    val deviceName: String = DevicePrefs.DEFAULT_DEVICE_NAME,
)

/** Process-wide state holder bridging the Foreground Service and Activity UI. */
object BridgeStateStore {
    private val _state = MutableStateFlow(BridgeSnapshot())
    val state: StateFlow<BridgeSnapshot> = _state.asStateFlow()

    fun update(transform: (BridgeSnapshot) -> BridgeSnapshot) {
        _state.update(transform)
    }
}

/** Persistent user preferences (BLE target device name and black/white theme). */
object DevicePrefs {
    const val DEFAULT_DEVICE_NAME = "M5-Speedo"
    private const val PREFS_NAME = "m5_speedo_prefs"
    private const val KEY_DEVICE_NAME = "ble_device_name"
    private const val KEY_DARK_BG = "dark_background"

    fun loadDeviceName(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_DEVICE_NAME, DEFAULT_DEVICE_NAME)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_DEVICE_NAME
    }

    fun saveDeviceName(context: Context, name: String): String {
        val clean = name.trim().take(18).ifEmpty { DEFAULT_DEVICE_NAME }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DEVICE_NAME, clean)
            .apply()
        return clean
    }

    /** Return true for OLED black background (default), false for white background. */
    fun loadDarkBackground(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_DARK_BG, true)
    }

    fun saveDarkBackground(context: Context, isDark: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DARK_BG, isDark)
            .apply()
    }
}
