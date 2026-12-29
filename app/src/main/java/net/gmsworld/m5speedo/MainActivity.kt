package net.gmsworld.m5speedo

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.launch

/**
 * Minimal single-screen controller to turn [SpeedoBleService] ON and OFF,
 * show live BLE device connection status, and grant required Android 12–15
 * background location and Bluetooth permissions.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var tvServiceState: TextView
    private lateinit var tvBleState: TextView
    private lateinit var tvGpsState: TextView
    private lateinit var tvPackets: TextView
    private lateinit var btnToggleService: MaterialButton
    private lateinit var btnBatteryOpt: MaterialButton
    private lateinit var etDeviceName: TextInputEditText

    private val requestCorePermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val allGranted = results.values.all { it }
        if (allGranted) {
            promptBackgroundLocationIfNeeded()
            startBridgeService()
        } else {
            Toast.makeText(
                this,
                "Location and Nearby Devices permissions are required to stream GPS over BLE.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private val requestBackgroundLocation = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* User may grant "Allow all the time" or keep "While using" */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        applySystemBarInsets()

        tvServiceState = findViewById(R.id.tvServiceState)
        tvBleState = findViewById(R.id.tvBleState)
        tvGpsState = findViewById(R.id.tvGpsState)
        tvPackets = findViewById(R.id.tvPackets)
        btnToggleService = findViewById(R.id.btnToggleService)
        btnBatteryOpt = findViewById(R.id.btnBatteryOpt)
        etDeviceName = findViewById(R.id.etDeviceName)

        etDeviceName.setText(DevicePrefs.loadDeviceName(this))

        btnToggleService.setOnClickListener { onToggleClicked() }
        btnBatteryOpt.setOnClickListener { openBatteryOptimizationPrompt() }

        observeServiceState()
    }

    override fun onResume() {
        super.onResume()
        updateBatteryOptButtonVisibility()
    }

    private fun applySystemBarInsets() {
        val root = findViewById<View>(R.id.rootScroll)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, windowInsets ->
            val bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            windowInsets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun observeServiceState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                BridgeStateStore.state.collect { snap ->
                    renderState(snap)
                }
            }
        }
    }

    private fun renderState(snap: BridgeSnapshot) {
        tvServiceState.text = if (snap.running) "Service: Running (Background OK)" else "Service: Stopped"
        tvBleState.text = "BLE Device: ${snap.bleStatus}"
        tvBleState.setTextColor(resolveBleStatusColor(snap))
        tvGpsState.text = "GPS: ${snap.gpsStatus}"
        tvPackets.text = "Sent: ${snap.packetsSent} fixes"

        btnToggleService.text = getString(
            if (snap.running) R.string.action_stop else R.string.action_start,
        )
        etDeviceName.isEnabled = !snap.running
    }

    private fun resolveBleStatusColor(snap: BridgeSnapshot): Int {
        if (snap.bleConnected) return Color.parseColor("#1B8A3D")
        if (!snap.running) return Color.parseColor("#757575")
        val lower = snap.bleStatus.lowercase()
        if ("off" in lower || "error" in lower || "failed" in lower || "missing" in lower) {
            return Color.parseColor("#C62828")
        }
        return Color.parseColor("#D47A00")
    }

    private fun onToggleClicked() {
        if (BridgeStateStore.state.value.running) {
            stopBridgeService()
            return
        }
        val missing = missingCorePermissions()
        if (missing.isNotEmpty()) {
            requestCorePermissions.launch(missing.toTypedArray())
            return
        }
        promptBackgroundLocationIfNeeded()
        startBridgeService()
    }

    private fun startBridgeService() {
        val deviceName = DevicePrefs.saveDeviceName(this, etDeviceName.text?.toString().orEmpty())
        etDeviceName.setText(deviceName)
        val intent = Intent(this, SpeedoBleService::class.java).apply {
            action = SpeedoBleService.ACTION_START
            putExtra(SpeedoBleService.EXTRA_DEVICE_NAME, deviceName)
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopBridgeService() {
        val intent = Intent(this, SpeedoBleService::class.java).apply {
            action = SpeedoBleService.ACTION_STOP
        }
        startService(intent)
    }

    private fun missingCorePermissions(): List<String> {
        val required = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            required += Manifest.permission.BLUETOOTH_SCAN
            required += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            required += Manifest.permission.POST_NOTIFICATIONS
        }
        return required.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
    }

    private fun promptBackgroundLocationIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) return

        AlertDialog.Builder(this)
            .setTitle("Allow GPS with Screen Off")
            .setMessage(
                "To keep sending GPS over BLE while your phone screen is locked, " +
                    "choose 'Allow all the time' on the next Location permission screen.",
            )
            .setPositiveButton("Allow") { _, _ ->
                requestBackgroundLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun updateBatteryOptButtonVisibility() {
        val pm = getSystemService(PowerManager::class.java)
        val ignoring = pm?.isIgnoringBatteryOptimizations(packageName) == true
        btnBatteryOpt.visibility = if (ignoring) View.GONE else View.VISIBLE
    }

    @SuppressLint("BatteryLife")
    private fun openBatteryOptimizationPrompt() {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}
