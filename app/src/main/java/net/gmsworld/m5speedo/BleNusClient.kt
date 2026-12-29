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
 * Single-concern BLE Nordic UART Service (NUS) GATT client with automatic
 * scanning and reconnect for the M5StickC Plus speedmeter.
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
        private const val SCAN_RESTART_MS = 15000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private val bluetoothAdapter: BluetoothAdapter?
        get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    private var active = false
    private var targetName: String = DevicePrefs.DEFAULT_DEVICE_NAME
    private var scanning = false
    private var gatt: BluetoothGatt? = null
    private var rxCharacteristic: BluetoothGattCharacteristic? = null

    private val reconnectRunnable = Runnable {
        if (active && gatt == null) {
            startScan()
        }
    }

    private val scanRestartRunnable = Runnable {
        if (active && scanning && gatt == null) {
            stopScan()
            startScan()
        }
    }

    /** Begin scanning for [deviceName] and maintain a BLE NUS connection. */
    fun start(deviceName: String) {
        stop()
        targetName = deviceName
        active = true
        startScan()
    }

    /** Stop scanning, disconnect GATT, and cancel all pending retries. */
    fun stop() {
        active = false
        handler.removeCallbacks(reconnectRunnable)
        handler.removeCallbacks(scanRestartRunnable)
        stopScan()
        closeGatt()
        onStatusChanged(false, "Disconnected")
    }

    /** Return true when the NUS RX characteristic is ready for writes. */
    fun isReady(): Boolean = gatt != null && rxCharacteristic != null

    /** Write an ASCII/UTF-8 line (NMEA sentence or command) to the M5StickC Plus. */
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

    private fun startScan() {
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            onStatusChanged(false, "Bluetooth is OFF")
            scheduleReconnect()
            return
        }
        val scanner: BluetoothLeScanner = adapter.bluetoothLeScanner ?: run {
            onStatusChanged(false, "BLE scanner unavailable")
            scheduleReconnect()
            return
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        try {
            scanning = true
            onStatusChanged(false, "Scanning for $targetName...")
            scanner.startScan(null, settings, scanCallback)
            handler.removeCallbacks(scanRestartRunnable)
            handler.postDelayed(scanRestartRunnable, SCAN_RESTART_MS)
        } catch (exc: Exception) {
            scanning = false
            onStatusChanged(false, "Scan error: ${exc.message}")
            scheduleReconnect()
        }
    }

    private fun stopScan() {
        handler.removeCallbacks(scanRestartRunnable)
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

    private fun scheduleReconnect() {
        if (!active) return
        handler.removeCallbacks(reconnectRunnable)
        handler.postDelayed(reconnectRunnable, RECONNECT_DELAY_MS)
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
            scheduleReconnect()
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
                        scheduleReconnect()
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
                    scheduleReconnect()
                    return@post
                }
                val service = gatt.getService(NUS_SERVICE_UUID)
                val rxChar = service?.getCharacteristic(NUS_RX_UUID)
                if (rxChar == null) {
                    onStatusChanged(false, "NUS service not found")
                    closeGatt()
                    scheduleReconnect()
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
