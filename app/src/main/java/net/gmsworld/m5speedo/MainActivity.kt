package net.gmsworld.m5speedo

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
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
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.launch

/**
 * Minimal single-screen controller for [SpeedoBleService].
 *
 * Defaults to a pure OLED black (``#000000``) background for power savings and
 * supports one-tap switching between pure black and pure white backgrounds.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var rootScroll: View
    private lateinit var tvAppTitle: TextView
    private lateinit var tvAppSubtitle: TextView
    private lateinit var cardStatus: MaterialCardView
    private lateinit var tvServiceState: TextView
    private lateinit var tvBleState: TextView
    private lateinit var tvGpsState: TextView
    private lateinit var tvPackets: TextView
    private lateinit var tvHint: TextView
    private lateinit var btnToggleTheme: MaterialButton
    private lateinit var btnToggleService: MaterialButton
    private lateinit var btnBatteryOpt: MaterialButton
    private lateinit var tilDeviceName: TextInputLayout
    private lateinit var etDeviceName: TextInputEditText

    private var isDarkBackground: Boolean = true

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
        isDarkBackground = DevicePrefs.loadDarkBackground(this)
        AppCompatDelegate.setDefaultNightMode(
            if (isDarkBackground) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO,
        )
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        applySystemBarInsets()
        applyBackgroundTheme(isDarkBackground)

        etDeviceName.setText(DevicePrefs.loadDeviceName(this))

        btnToggleTheme.setOnClickListener { toggleBackgroundTheme() }
        btnToggleService.setOnClickListener { onToggleClicked() }
        btnBatteryOpt.setOnClickListener { openBatteryOptimizationPrompt() }

        observeServiceState()
    }

    override fun onResume() {
        super.onResume()
        updateBatteryOptButtonVisibility()
    }

    private fun bindViews() {
        rootScroll = findViewById(R.id.rootScroll)
        tvAppTitle = findViewById(R.id.tvAppTitle)
        tvAppSubtitle = findViewById(R.id.tvAppSubtitle)
        cardStatus = findViewById(R.id.cardStatus)
        tvServiceState = findViewById(R.id.tvServiceState)
        tvBleState = findViewById(R.id.tvBleState)
        tvGpsState = findViewById(R.id.tvGpsState)
        tvPackets = findViewById(R.id.tvPackets)
        tvHint = findViewById(R.id.tvHint)
        btnToggleTheme = findViewById(R.id.btnToggleTheme)
        btnToggleService = findViewById(R.id.btnToggleService)
        btnBatteryOpt = findViewById(R.id.btnBatteryOpt)
        tilDeviceName = findViewById(R.id.tilDeviceName)
        etDeviceName = findViewById(R.id.etDeviceName)
    }

    private fun applySystemBarInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootScroll) { view, windowInsets ->
            val bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            windowInsets
        }
        ViewCompat.requestApplyInsets(rootScroll)
    }

    private fun toggleBackgroundTheme() {
        isDarkBackground = !isDarkBackground
        DevicePrefs.saveDarkBackground(this, isDarkBackground)
        applyBackgroundTheme(isDarkBackground)
        AppCompatDelegate.setDefaultNightMode(
            if (isDarkBackground) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO,
        )
    }

    /** Apply pure OLED black (#000000) or pure white (#FFFFFF) palette and bar contrast. */
    private fun applyBackgroundTheme(dark: Boolean) {
        val bgColor = if (dark) Color.BLACK else Color.WHITE
        val cardColor = if (dark) Color.parseColor("#121212") else Color.parseColor("#F3F3F3")
        val cardStroke = if (dark) Color.parseColor("#2A2A2A") else Color.parseColor("#DDDDDD")
        val primaryText = if (dark) Color.WHITE else Color.parseColor("#111111")
        val secondaryText = if (dark) Color.parseColor("#B5B5B5") else Color.parseColor("#555555")

        window.decorView.setBackgroundColor(bgColor)
        @Suppress("DEPRECATION")
        window.statusBarColor = bgColor
        @Suppress("DEPRECATION")
        window.navigationBarColor = bgColor
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }

        rootScroll.setBackgroundColor(bgColor)
        cardStatus.setCardBackgroundColor(cardColor)
        cardStatus.strokeColor = cardStroke
        cardStatus.strokeWidth = 2

        tvAppTitle.setTextColor(primaryText)
        tvAppSubtitle.setTextColor(secondaryText)
        tvServiceState.setTextColor(primaryText)
        tvGpsState.setTextColor(primaryText)
        tvPackets.setTextColor(secondaryText)
        tvHint.setTextColor(secondaryText)

        etDeviceName.setTextColor(primaryText)
        tilDeviceName.defaultHintTextColor = ColorStateList.valueOf(secondaryText)
        tilDeviceName.boxStrokeColor = if (dark) Color.parseColor("#888888") else Color.parseColor("#555555")

        btnToggleTheme.text = getString(
            if (dark) R.string.action_theme_to_white else R.string.action_theme_to_black,
        )
        btnToggleTheme.setTextColor(primaryText)
        btnToggleTheme.strokeColor = ColorStateList.valueOf(cardStroke)

        renderState(BridgeStateStore.state.value)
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
        if (snap.bleConnected) {
            return Color.parseColor(if (isDarkBackground) "#4CD964" else "#1B8A3D")
        }
        if (!snap.running) {
            return Color.parseColor(if (isDarkBackground) "#9E9E9E" else "#757575")
        }
        val lower = snap.bleStatus.lowercase()
        if ("off" in lower || "error" in lower || "failed" in lower || "missing" in lower) {
            return Color.parseColor(if (isDarkBackground) "#FF5252" else "#C62828")
        }
        return Color.parseColor(if (isDarkBackground) "#FFB74D" else "#D47A00")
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
