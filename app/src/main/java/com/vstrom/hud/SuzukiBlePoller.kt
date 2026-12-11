package com.vstrom.hud

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

sealed class ClusterBleState {
    object Idle : ClusterBleState()
    object Scanning : ClusterBleState()
    data class Available(val device: BluetoothDevice, val name: String, val rssi: Int) : ClusterBleState()
    data class Connecting(val name: String) : ClusterBleState()
    data class Connected(val name: String) : ClusterBleState()
    data class Error(val message: String) : ClusterBleState()
}

@SuppressLint("MissingPermission")
object SuzukiBlePoller {

    private const val TAG = "SuzukiBlePoller"
    private const val PREFS_NAME = "zuki_cluster_prefs"
    private const val KEY_SAVED_MAC = "saved_cluster_mac"
    private const val KEY_SAVED_NAME = "saved_cluster_name"

    val SERVICE_UUID: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
    val CHAR_WRITE_UUID: UUID = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
    val CHAR_NOTIFY_UUID: UUID = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private val FRAME_HANDSHAKE_A536 = byteArrayOf(
        0xA5.toByte(), 0x36, 0x00, 0x08, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xDF.toByte()
    )
    private val FRAME_HEARTBEAT_A533 = byteArrayOf(
        0xA5.toByte(), 0x33, 0x00, 0x04, 0x01, 0x00, 0x00, 0xDD.toByte()
    )

    private val _state = MutableStateFlow<ClusterBleState>(ClusterBleState.Idle)
    val state: StateFlow<ClusterBleState> = _state.asStateFlow()

    val isConnected: Boolean
        get() = _state.value is ClusterBleState.Connected

    private val mainHandler = Handler(Looper.getMainLooper())
    private var bluetoothGatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var activeScanCallback: ScanCallback? = null
    private var discoveredDevice: BluetoothDevice? = null
    private var appContext: Context? = null
    private var packetsVerified = false

    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            sendFrame(FRAME_HEARTBEAT_A533)
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private val handshakeWatchdog = object : Runnable {
        override fun run() {
            if (!packetsVerified && bluetoothGatt != null) {
                sendFrame(FRAME_HANDSHAKE_A536)
            }
        }
    }

    fun hasRequiredPermissions(context: Context): Boolean {
        val fineOk = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= 31) {
            val scanOk = ContextCompat.checkSelfPermission(
                context,
                "android.permission.BLUETOOTH_SCAN"
            ) == PackageManager.PERMISSION_GRANTED
            val connOk = ContextCompat.checkSelfPermission(
                context,
                "android.permission.BLUETOOTH_CONNECT"
            ) == PackageManager.PERMISSION_GRANTED
            return fineOk && scanOk && connOk
        }
        return fineOk
    }

    fun start(context: Context, vararg extra: Any?) {
        init(context)
        startScan(context, autoConnectIfSaved = true)
    }

    fun stop() {
        appContext?.let { stopScan(it) }
        disconnect()
    }

    fun stop(context: Context) {
        stopScan(context)
        disconnect()
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        if (!hasRequiredPermissions(context)) {
            _state.value = ClusterBleState.Error("GRANT BT PERM")
            return
        }
        registerIgnitionBackgroundScan(context.applicationContext)
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getSavedClusterMac(context: Context): String? =
        prefs(context).getString(KEY_SAVED_MAC, null)

    private fun saveCluster(context: Context, device: BluetoothDevice, name: String) {
        prefs(context).edit()
            .putString(KEY_SAVED_MAC, device.address)
            .putString(KEY_SAVED_NAME, name)
            .apply()
    }

    fun startScan(context: Context, autoConnectIfSaved: Boolean = true) {
        appContext = context.applicationContext
        if (!hasRequiredPermissions(context)) {
            _state.value = ClusterBleState.Error("GRANT BT PERM")
            return
        }

        try {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = manager?.adapter
            if (adapter == null || !adapter.isEnabled) {
                _state.value = ClusterBleState.Error("BT OFF")
                return
            }

            if (_state.value is ClusterBleState.Connected || _state.value is ClusterBleState.Connecting) return

            val systemBonded = try {
                adapter.bondedDevices?.firstOrNull {
                    val n = it.name ?: ""
                    n.startsWith("SBM01", ignoreCase = true) || n.startsWith("SUZUKI", ignoreCase = true)
                }
            } catch (_: SecurityException) {
                null
            }
            if (systemBonded != null) {
                _state.value = ClusterBleState.Error("UNPAIR IN BT")
                return
            }

            val scanner = adapter.bluetoothLeScanner ?: run {
                _state.value = ClusterBleState.Error("NO BLE")
                return
            }

            stopScan(context)

            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setReportDelay(0L)
                .build()

            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    val device = result.device ?: return
                    val advName = try {
                        result.scanRecord?.deviceName ?: device.name
                    } catch (_: SecurityException) {
                        result.scanRecord?.deviceName
                    } ?: return

                    if (advName.startsWith("SBM01", ignoreCase = true) ||
                        advName.startsWith("SUZUKI", ignoreCase = true)
                    ) {
                        discoveredDevice = device
                        stopScan(context)

                        val savedMac = getSavedClusterMac(context)
                        if (autoConnectIfSaved && savedMac != null && savedMac == device.address) {
                            connectToDevice(context, device, advName)
                        } else {
                            _state.value = ClusterBleState.Available(device, advName, result.rssi)
                        }
                    }
                }

                override fun onScanFailed(errorCode: Int) {
                    activeScanCallback = null
                    _state.value = ClusterBleState.Error("SCAN ERR " + errorCode)
                }
            }

            activeScanCallback = callback
            _state.value = ClusterBleState.Scanning
            scanner.startScan(null, settings, callback)
        } catch (_: SecurityException) {
            _state.value = ClusterBleState.Error("GRANT BT PERM")
        } catch (e: Exception) {
            _state.value = ClusterBleState.Error("BLE ERR")
            Log.e(TAG, "startScan error: " + e.message)
        }
    }

    fun stopScan(context: Context) {
        val cb = activeScanCallback ?: return
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        try { manager?.adapter?.bluetoothLeScanner?.stopScan(cb) } catch (_: Exception) {}
        activeScanCallback = null
    }

    fun onHudPillTapped(context: Context) {
        when (val current = _state.value) {
            is ClusterBleState.Available -> connectToDevice(context, current.device, current.name)
            is ClusterBleState.Connected -> disconnect()
            is ClusterBleState.Scanning -> {
                discoveredDevice?.let { connectToDevice(context, it, it.name ?: "SBM01") }
                    ?: startScan(context, autoConnectIfSaved = true)
            }
            else -> startScan(context, autoConnectIfSaved = true)
        }
    }

    fun connectToDevice(context: Context, device: BluetoothDevice, displayName: String = "SBM01") {
        appContext = context.applicationContext
        if (!hasRequiredPermissions(context)) {
            _state.value = ClusterBleState.Error("GRANT BT PERM")
            return
        }
        stopScan(context)
        closeGatt()
        packetsVerified = false

        _state.value = ClusterBleState.Connecting(displayName)
        try {
            bluetoothGatt = if (Build.VERSION.SDK_INT >= 23) {
                device.connectGatt(context.applicationContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            } else {
                device.connectGatt(context.applicationContext, false, gattCallback)
            }
        } catch (_: SecurityException) {
            _state.value = ClusterBleState.Error("GRANT BT PERM")
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val name = try { gatt.device.name ?: "SBM01" } catch (_: Exception) { "SBM01" }
            if (status != BluetoothGatt.GATT_SUCCESS && newState != BluetoothProfile.STATE_CONNECTED) {
                cleanupAfterDisconnect()
                appContext?.let { mainHandler.postDelayed({ startScan(it, true) }, 1500L) }
                return
            }

            if (newState == BluetoothProfile.STATE_CONNECTED) {
                appContext?.let { saveCluster(it, gatt.device, name) }
                mainHandler.postDelayed({
                    try { gatt.requestMtu(185) } catch (_: Exception) {}
                    try { gatt.discoverServices() } catch (_: Exception) {}
                }, 300L)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                cleanupAfterDisconnect()
                appContext?.let { mainHandler.postDelayed({ startScan(it, true) }, 1500L) }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _state.value = ClusterBleState.Error("SVC ERR " + status)
                return
            }
            val service = gatt.getService(SERVICE_UUID) ?: run {
                _state.value = ClusterBleState.Error("NO 0xFFF0")
                return
            }

            writeChar = service.getCharacteristic(CHAR_WRITE_UUID)
            notifyChar = service.getCharacteristic(CHAR_NOTIFY_UUID)

            val nChar = notifyChar ?: return
            try { gatt.setCharacteristicNotification(nChar, true) } catch (_: Exception) {}

            val cccd = nChar.getDescriptor(CCCD_UUID)
            if (cccd != null) {
                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                try { gatt.writeDescriptor(cccd) } catch (_: Exception) { startTelemetryHandshake(gatt) }
            } else {
                startTelemetryHandshake(gatt)
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid == CCCD_UUID) {
                startTelemetryHandshake(gatt)
            }
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (characteristic.uuid == CHAR_NOTIFY_UUID) {
                val packet = characteristic.value ?: return
                if (!packetsVerified) {
                    packetsVerified = true
                    val name = try { gatt.device.name ?: "SBM01" } catch (_: Exception) { "SBM01" }
                    _state.value = ClusterBleState.Connected(name)
                }
                parseTelemetryFrame(packet)
            }
        }
    }

    private fun startTelemetryHandshake(gatt: BluetoothGatt) {
        val name = try { gatt.device.name ?: "SBM01" } catch (_: Exception) { "SBM01" }
        _state.value = ClusterBleState.Connecting("AUTH " + name)
        sendFrame(FRAME_HANDSHAKE_A536)
        mainHandler.removeCallbacks(heartbeatRunnable)
        mainHandler.removeCallbacks(handshakeWatchdog)
        mainHandler.postDelayed(heartbeatRunnable, 500L)
        mainHandler.postDelayed(handshakeWatchdog, 4000L)
    }

    private fun sendFrame(frame: ByteArray) {
        val gatt = bluetoothGatt ?: return
        val wChar = writeChar ?: return
        try {
            wChar.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            wChar.value = frame
            gatt.writeCharacteristic(wChar)
        } catch (_: Exception) {}
    }

    private fun parseTelemetryFrame(data: ByteArray) {
        if (data.size < 14) return
        if (data[0] != 0xA5.toByte() || data[1] != 0x37.toByte()) return

        val speedKmh = data[4].toInt() and 0xFF
        val engineTempC = (data[6].toInt() and 0xFF) - 40
        val fuelBars = data[8].toInt() and 0x0F
        val odoKm = ((data[9].toInt() and 0xFF) shl 16) or
                    ((data[10].toInt() and 0xFF) shl 8) or
                    (data[11].toInt() and 0xFF)

        pushToHudData(speedKmh, engineTempC, fuelBars, odoKm)
    }

    private fun pushToHudData(speedKmh: Int, engineTempC: Int, fuelBars: Int, odometerKm: Int) {
        try {
            val cls = Class.forName("com.vstrom.hud.HudData")
            val instance = cls.declaredFields.firstOrNull { it.name == "INSTANCE" }
                ?.apply { isAccessible = true }?.get(null) ?: return

            fun setIntField(vararg names: String, value: Int) {
                for (n in names) {
                    val f = cls.declaredFields.firstOrNull { it.name.equals(n, ignoreCase = true) } ?: continue
                    f.isAccessible = true
                    val cur = f.get(instance)
                    if (cur is MutableStateFlow<*>) {
                        @Suppress("UNCHECKED_CAST")
                        (cur as? MutableStateFlow<Int>)?.tryEmit(value)
                    } else if (f.type == Int::class.javaPrimitiveType || f.type == Int::class.java) {
                        f.setInt(instance, value)
                    }
                }
            }

            setIntField("speed", "speedKmh", "clusterSpeed", value = speedKmh)
            setIntField("engineTemp", "engineTempC", "coolantTemp", "oilTemp", value = engineTempC)
            setIntField("fuel", "fuelBars", "fuelLevel", value = fuelBars)
            setIntField("odo", "odometer", "odometerKm", value = odometerKm)
        } catch (_: Exception) {
        }
    }

    fun registerIgnitionBackgroundScan(context: Context) {
        if (!hasRequiredPermissions(context)) return
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val scanner = manager?.adapter?.bluetoothLeScanner ?: return

        val intent = Intent(context, BleIgnitionReceiver::class.java).apply {
            action = BleIgnitionReceiver.ACTION_CLUSTER_FOUND
        }
        val flags = if (Build.VERSION.SDK_INT >= 31) {
            PendingIntent.FLAG_UPDATE_CURRENT or 33554432
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getBroadcast(context, 2501, intent, flags)

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
            .build()

        val filters = listOf(
            ScanFilter.Builder().setDeviceName("SBM010025770").build()
        )

        try {
            scanner.startScan(filters, settings, pendingIntent)
        } catch (e: Exception) {
            Log.e(TAG, "PendingIntent scan failed: " + e.message)
        }
    }

    fun disconnect() {
        cleanupAfterDisconnect()
        _state.value = ClusterBleState.Idle
    }

    private fun cleanupAfterDisconnect() {
        mainHandler.removeCallbacks(heartbeatRunnable)
        mainHandler.removeCallbacks(handshakeWatchdog)
        packetsVerified = false
        closeGatt()
    }

    private fun closeGatt() {
        try {
            bluetoothGatt?.disconnect()
            bluetoothGatt?.close()
        } catch (_: Exception) {
        } finally {
            bluetoothGatt = null
            writeChar = null
            notifyChar = null
        }
    }
}