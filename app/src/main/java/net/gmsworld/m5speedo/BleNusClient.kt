package net.gmsworld.m5speedo

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Power-conscious BLE Nordic UART Service (NUS) GATT client.
 *
 * Uses hardware [ScanFilter]s so nearby unrelated BLE beacons do not wake the
 * phone CPU, starts with a short 20 s fast scan for instant reconnect, and then
 * drops into a low-power duty-cycled scan (8 s on / 12 s off) while waiting.
 */
@SuppressLint("MissingPermission")
class BleNusClient(
    private val context: Context,
    private val onStatusChanged: (connected: Boolean, statusText: String) -> Unit,
) {
    companion object {
        val NUS_SERVICE_UUID: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
        val NUS_RX_UUID: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
        private const val REQUESTED_MTU = 256
        private const val RECONNECT_DELAY_MS = 3000L
        private const val FAST_SCAN_WINDOW_MS = 20_000L
        private const val LOW_POWER_SCAN_ON_MS = 8_000L
        private const val LOW_POWER_SCAN_OFF_MS = 12_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private val bluetoothAdapter: BluetoothAdapter?
        get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    private var active = false
    private var targetName: String = DevicePrefs.DEFAULT_DEVICE_NAME
    private var scanning = false
    private var lowPowerScanMode = false
    private var gatt: BluetoothGatt? = null
    private var rxCharacteristic: BluetoothGattCharacteristic? = null

    private val reconnectRunnable = Runnable {
        if (active && gatt == null) {
            startScan()
        }
    }

    private val scanWindowEndRunnable = Runnable {
        if (active && scanning && gatt == null) {
            // Transition from initial fast scan to duty-cycled low-power scanning.
            lowPowerScanMode = true
            stopScan()
            onStatusChanged(false, "Waiting for $targetName (low power)...")
            handler.postDelayed(reconnectRunnable, LOW_POWER_SCAN_OFF_MS)
        }
    }

    /** Begin scanning for [deviceName] and maintain a BLE NUS connection. */
    fun start(deviceName: String) {
        stop()
        targetName = deviceName
        active = true
        lowPowerScanMode = false
        startScan()
    }

    /** Stop scanning, disconnect GATT, and cancel all pending retries. */
    fun stop() {
        active = false
        lowPowerScanMode = false
        handler.removeCallbacks(reconnectRunnable)
        handler.removeCallbacks(scanWindowEndRunnable)
        stopScan()
        closeGatt()
        onStatusChanged(false, "Disconnected")
    }

    /** Return true when the NUS RX characteristic is ready for writes. */
    fun isReady(): Boolean = gatt != null && rxCharacteristic != null

    /** Write an ASCII/UTF-8 line (NMEA sentence or command) to the BLE device. */
    fun sendLine(text: String): Boolean {
        val activeGatt = gatt ?: return false
        val rxChar = rxCharacteristic ?: return false
        val payload = text.toByteArray(StandardCharsets.UTF_8)

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val writeType = selectWriteType(rxChar)
                val status = activeGatt.writeCharacteristic(rxChar, payload, writeType)
                status == android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                rxChar.writeType = selectWriteType(rxChar)
                @Suppress("DEPRECATION")
                rxChar.value = payload
                @Suppress("DEPRECATION")
                activeGatt.writeCharacteristic(rxChar)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun selectWriteType(characteristic: BluetoothGattCharacteristic): Int {
        val props = characteristic.properties
        return if ((props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
    }

    private fun buildHardwareScanFilters(): List<ScanFilter> = listOf(
        ScanFilter.Builder().setDeviceName(targetName).build(),
        ScanFilter.Builder().setServiceUuid(ParcelUuid(NUS_SERVICE_UUID)).build(),
    )

    private fun startScan() {
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            onStatusChanged(false, "Bluetooth is OFF")
            scheduleReconnect(LOW_POWER_SCAN_OFF_MS)
            return
        }
        val scanner: BluetoothLeScanner = adapter.bluetoothLeScanner ?: run {
            onStatusChanged(false, "BLE scanner unavailable")
            scheduleReconnect(LOW_POWER_SCAN_OFF_MS)
            return
        }

        val scanMode = if (lowPowerScanMode) {
            ScanSettings.SCAN_MODE_LOW_POWER
        } else {
            ScanSettings.SCAN_MODE_LOW_LATENCY
        }
        val windowMs = if (lowPowerScanMode) LOW_POWER_SCAN_ON_MS else FAST_SCAN_WINDOW_MS
        val settings = ScanSettings.Builder()
            .setScanMode(scanMode)
            .build()

        try {
            scanning = true
            val statusMsg = if (lowPowerScanMode) {
                "Scanning for $targetName (low power)..."
            } else {
                "Scanning for $targetName..."
            }
            onStatusChanged(false, statusMsg)
            scanner.startScan(buildHardwareScanFilters(), settings, scanCallback)
            handler.removeCallbacks(scanWindowEndRunnable)
            handler.postDelayed(scanWindowEndRunnable, windowMs)
        } catch (exc: Exception) {
            scanning = false
            onStatusChanged(false, "Scan error: ${exc.message}")
            scheduleReconnect(RECONNECT_DELAY_MS)
        }
    }

    private fun stopScan() {
        handler.removeCallbacks(scanWindowEndRunnable)
        if (!scanning) return
        scanning = false
        try {
            bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
    }

    private fun connectToDevice(device: BluetoothDevice) {
        stopScan()
        closeGatt()
        lowPowerScanMode = false
        onStatusChanged(false, "Connecting to ${device.name ?: targetName}...")
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private fun closeGatt() {
        rxCharacteristic = null
        val current = gatt
        gatt = null
        if (current != null) {
            try {
                current.disconnect()
            } catch (_: Exception) {
            }
            try {
                current.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun scheduleReconnect(delayMs: Long = RECONNECT_DELAY_MS) {
        if (!active) return
        handler.removeCallbacks(reconnectRunnable)
        handler.postDelayed(reconnectRunnable, delayMs)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!active || gatt != null) return
            val device = result.device ?: return
            val advName = result.scanRecord?.deviceName ?: device.name
            val hasNusUuid = result.scanRecord?.serviceUuids?.contains(ParcelUuid(NUS_SERVICE_UUID)) == true
            val nameMatches = advName != null && advName.equals(targetName, ignoreCase = true)

            if (nameMatches || (hasNusUuid && advName == null)) {
                connectToDevice(device)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            onStatusChanged(false, "Scan failed ($errorCode), retrying...")
            scheduleReconnect(RECONNECT_DELAY_MS)
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                if (gatt !== this@BleNusClient.gatt) {
                    try {
                        gatt.close()
                    } catch (_: Exception) {
                    }
                    return@post
                }
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    onStatusChanged(false, "Negotiating BLE MTU...")
                    if (!gatt.requestMtu(REQUESTED_MTU)) {
                        gatt.discoverServices()
                    }
                } else {
                    closeGatt()
                    if (active) {
                        onStatusChanged(false, "Reconnecting to $targetName...")
                        scheduleReconnect(RECONNECT_DELAY_MS)
                    } else {
                        onStatusChanged(false, "Disconnected")
                    }
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            handler.post {
                if (gatt === this@BleNusClient.gatt) {
                    gatt.discoverServices()
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            handler.post {
                if (gatt !== this@BleNusClient.gatt) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    closeGatt()
                    scheduleReconnect(RECONNECT_DELAY_MS)
                    return@post
                }
                val service = gatt.getService(NUS_SERVICE_UUID)
                val rxChar = service?.getCharacteristic(NUS_RX_UUID)
                if (rxChar == null) {
                    onStatusChanged(false, "NUS service not found")
                    closeGatt()
                    scheduleReconnect(RECONNECT_DELAY_MS)
                    return@post
                }
                rxCharacteristic = rxChar
                val addr = gatt.device?.address
                val label = if (addr != null) "Connected ($targetName · $addr)" else "Connected ($targetName)"
                onStatusChanged(true, label)
            }
        }
    }
}
