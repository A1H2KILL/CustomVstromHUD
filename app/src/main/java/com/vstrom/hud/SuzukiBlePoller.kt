package com.vstrom.hud

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs

sealed class ClusterBleState {
    object Idle : ClusterBleState()
    object Scanning : ClusterBleState()
    data class Available(val device: BluetoothDevice, val name: String, val rssi: Int) : ClusterBleState()
    data class Connecting(val stage: String) : ClusterBleState()
    data class Connected(val name: String) : ClusterBleState()
    data class Error(val message: String) : ClusterBleState()
}

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
object SuzukiBlePoller {

    private const val TAG = "SuzukiBlePoller"
    private const val PREFS_NAME = "zuki_cluster_prefs"
    private const val KEY_SAVED_MAC = "saved_cluster_mac"
    private const val KEY_SAVED_NAME = "saved_cluster_name"

    private const val FRAME_SIZE = 30
    private const val START_BYTE: Byte = 0xA5.toByte()
    private const val END_BYTE: Byte = 0x7F
    private const val FF_BYTE: Byte = 0xFF.toByte()
    private const val MAX_REJECTED = 60

    val SERVICE_UUID: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
    val CHAR_WRITE_UUID: UUID = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
    val CHAR_NOTIFY_UUID: UUID = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    @Volatile var hasLiveData: Boolean = false
    @Volatile var liveSpeedKmh: Int = 0
    @Volatile var liveOdoKm: Int = 0
    @Volatile var liveTripAKm: Double = 0.0
    @Volatile var liveTripBKm: Double = 0.0
    @Volatile var liveFuelBars: Int = -1
    @Volatile var liveEngineTempC: Int = -1
    @Volatile var rxPacketCount: Int = 0

    @Volatile var liveGpsSpeedKmh: Float = -1f
    @Volatile var lastGpsFixMs: Long = 0L
    @Volatile var gpsTrendKmhPerSec: Float = 0f
    @Volatile var lastBleSpeedMs: Long = 0L
    @Volatile var bleSlopeKmhPerSec: Float = 0f

    val gpsEnabled: Boolean
        get() = TouringSettings.gpsEnabled

    private val bleLogs = ConcurrentLinkedQueue<String>()
    private var gpsStarted = false
    private var locationManager: LocationManager? = null
    private var lastNavSentKey = ""
    private var lastNavSentMs = 0L

    private val _state = MutableStateFlow<ClusterBleState>(ClusterBleState.Idle)
    val state: StateFlow<ClusterBleState> = _state.asStateFlow()

    val isConnected: Boolean
        get() = _state.value is ClusterBleState.Connected

    val isBusyLinking: Boolean
        get() = _state.value is ClusterBleState.Connecting || _state.value is ClusterBleState.Scanning

    private val mainHandler = Handler(Looper.getMainLooper())
    private val writeQueue = ConcurrentLinkedQueue<ByteArray>()
    private var currentFrame: ByteArray? = null
    private var writeInFlight = false
    private var rejectedCount = 0
    private var bluetoothGatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var activeScanCallback: ScanCallback? = null
    private var discoveredDevice: BluetoothDevice? = null
    private var appContext: Context? = null
    private var packetsVerified = false
    private var discoveryStarted = false
    private var handshakeStarted = false
    private var invertedChecksum = false
    @Volatile private var scanFoundLock = false
    @Volatile private var userDisconnected = false

    private fun logBle(msg: String) {
        bleLogs.offer(msg)
        while (bleLogs.size > 6) bleLogs.poll()
    }

    fun getDebugLog(): String =
        if (bleLogs.isEmpty()) "No BLE events yet" else bleLogs.joinToString(" -> ")

    fun refreshGpsConfig(context: Context) {
        TouringSettings.load(context)
        stopGps()
        if (TouringSettings.gpsEnabled) {
            startGpsIfAllowed(context.applicationContext)
        } else {
            liveGpsSpeedKmh = -1f
            gpsTrendKmhPerSec = 0f
        }
    }

    fun pauseSensors() {
        stopGps()
        appContext?.let { stopScan(it) }
    }

    fun resumeSensors(context: Context) {
        appContext = context.applicationContext
        TouringSettings.load(context)
        if (TouringSettings.gpsEnabled) {
            startGpsIfAllowed(context.applicationContext)
        }
        if (!userDisconnected && _state.value is ClusterBleState.Idle) {
            startScan(context.applicationContext, autoConnectIfSaved = true)
        }
    }

    fun enterUsbSleepMode() {
        stopGps()
        appContext?.let { stopScan(it) }
        disconnect()
    }

    fun exitUsbSleepMode(context: Context) {
        userDisconnected = false
        appContext = context.applicationContext
        TouringSettings.load(context)
        if (TouringSettings.gpsEnabled) {
            startGpsIfAllowed(context.applicationContext)
        }
        startScan(context.applicationContext, autoConnectIfSaved = true)
    }

    fun getPredictedBikeSpeedKmh(): Float {
        if (!hasLiveData) return 0f
        val base = liveSpeedKmh.toFloat()
        if (base <= 0f && (!TouringSettings.gpsEnabled || liveGpsSpeedKmh < 2.5f)) return 0f
        val now = System.currentTimeMillis()
        val elapsedSec = ((now - lastBleSpeedMs).coerceAtLeast(0L).toFloat() / 1000f).coerceAtMost(5.2f)

        val gpsFresh = TouringSettings.gpsEnabled && liveGpsSpeedKmh >= 0f && (now - lastGpsFixMs) < 5000L
        var slope = bleSlopeKmhPerSec * 0.65f

        if (gpsFresh) {
            if (gpsTrendKmhPerSec < -2.5f && slope > 0f) {
                slope = gpsTrendKmhPerSec * 0.55f
            } else if (gpsTrendKmhPerSec > 2.5f && slope < 0f) {
                slope = gpsTrendKmhPerSec * 0.55f
            } else if (abs(gpsTrendKmhPerSec) < 1.2f) {
                slope *= 0.25f
            }
        }

        val delta = (slope * elapsedSec).coerceIn(-14f, 14f)
        return (base + delta).coerceIn(0f, 220f)
    }

    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val now = System.currentTimeMillis()
            val kmh = if (location.hasSpeed()) {
                val rawKmh = location.speed * 3.6f
                if (rawKmh < 1.8f) 0f else rawKmh
            } else {
                0f
            }
            if (location.hasSpeed()) {
                if (liveGpsSpeedKmh >= 0f && lastGpsFixMs > 0L) {
                    val dt = ((now - lastGpsFixMs).toFloat() / 1000f).coerceIn(0.4f, 6.0f)
                    val instRate = ((kmh - liveGpsSpeedKmh) / dt).coerceIn(-18f, 18f)
                    gpsTrendKmhPerSec += (instRate - gpsTrendKmhPerSec) * 0.45f
                }
                liveGpsSpeedKmh = kmh
                lastGpsFixMs = now
            }
            MaintenanceAndTripManager.onGpsFix(location.latitude, location.longitude, kmh)
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private fun startGpsIfAllowed(context: Context) {
        if (!TouringSettings.gpsEnabled || gpsStarted || !hasRequiredPermissions(context)) return
        try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
            locationManager = lm
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                val (minTime, minDist) = when (TouringSettings.powerProfile) {
                    TouringSettings.POWER_PERFORMANCE -> 1000L to 1f
                    TouringSettings.POWER_ULTRA_ECO -> 4000L to 5f
                    else -> 2500L to 3f
                }
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, minTime, minDist, gpsListener, Looper.getMainLooper())
                gpsStarted = true
            }
        } catch (_: Exception) {}
    }

    private fun stopGps() {
        if (!gpsStarted) return
        try {
            locationManager?.removeUpdates(gpsListener)
        } catch (_: Exception) {}
        gpsStarted = false
    }

    private fun computeChecksum(frame: ByteArray, inverted: Boolean): Byte {
        var sum = 0
        for (i in 1..27) {
            sum += frame[i].toInt() and 0xFF
        }
        sum = sum and 0xFF
        return (if (inverted) 255 - sum else sum).toByte()
    }

    private fun sealFrame(frame: ByteArray): ByteArray {
        frame[28] = computeChecksum(frame, invertedChecksum)
        frame[29] = END_BYTE
        return frame
    }

    private fun buildHelloFrame(riderName: String, firstPairing: Boolean): ByteArray {
        val f = ByteArray(FRAME_SIZE)
        f[0] = START_BYTE
        f[1] = '6'.code.toByte()
        val clean = riderName.take(20)
        for (i in clean.indices) {
            f[2 + i] = clean[i].code.toByte()
        }
        for (i in 22..26) {
            f[i] = FF_BYTE
        }
        f[27] = (if (firstPairing) 'F' else 'R').code.toByte()
        return sealFrame(f)
    }

    private fun buildStatusFrame(): ByteArray {
        val f = ByteArray(FRAME_SIZE)
        f[0] = START_BYTE
        f[1] = '3'.code.toByte()
        f[2] = '1'.code.toByte()
        f[3] = 'N'.code.toByte()

        val alertKmh = TouringSettings.clusterSpeedAlertKmh
        if (alertKmh in 1..999) {
            val s = String.format(Locale.US, "%03d", alertKmh)
            f[4] = s[0].code.toByte()
            f[5] = s[1].code.toByte()
            f[6] = s[2].code.toByte()
        } else {
            f[4] = FF_BYTE
            f[5] = FF_BYTE
            f[6] = FF_BYTE
        }

        f[7] = '3'.code.toByte()

        val cal = Calendar.getInstance()
        val h24 = cal.get(Calendar.HOUR_OF_DAY)
        val h12 = if (h24 % 12 == 0) 12 else h24 % 12
        val min = cal.get(Calendar.MINUTE)
        val sec = cal.get(Calendar.SECOND)
        val clockStr = String.format(Locale.US, "%02d%02d%02d", h12, min, sec)
        for (i in 0 until 6) {
            f[8 + i] = clockStr[i].code.toByte()
        }

        f[14] = 'N'.code.toByte()
        f[15] = 'N'.code.toByte()
        for (i in 16..20) {
            f[i] = FF_BYTE
        }
        f[21] = 0
        f[22] = 0
        f[23] = 1
        for (i in 24..27) {
            f[i] = FF_BYTE
        }
        return sealFrame(f)
    }

    fun pushRiderProfileToDash() {
        if (bluetoothGatt == null || writeChar == null) return
        mainHandler.post {
            enqueueFrame(buildHelloFrame(TouringSettings.riderName, false))
            enqueueFrame(buildStatusFrame())
        }
    }

    fun sendDashTextPing(top4: String = "0050", mid6: String = "VSTROM", bot4: String = "LIVE") {
        if (bluetoothGatt == null || writeChar == null) return
        val f = ByteArray(FRAME_SIZE)
        f[0] = START_BYTE
        f[1] = '1'.code.toByte()
        f[2] = 8.toByte()
        f[3] = FF_BYTE
        val t4 = top4.uppercase(Locale.US).take(4).padEnd(4, ' ')
        val m6 = mid6.uppercase(Locale.US).take(6).padEnd(6, ' ')
        val b4 = bot4.uppercase(Locale.US).take(4).padEnd(4, ' ')
        for (i in 0 until 4) f[4 + i] = t4[i].code.toByte()
        f[8] = 'M'.code.toByte()
        for (i in 0 until 6) f[9 + i] = m6[i].code.toByte()
        f[15] = FF_BYTE; f[16] = FF_BYTE; f[17] = FF_BYTE
        for (i in 0 until 4) f[18 + i] = b4[i].code.toByte()
        f[22] = 'M'.code.toByte()
        f[23] = '1'.code.toByte()
        f[24] = '1'.code.toByte()
        f[25] = FF_BYTE; f[26] = FF_BYTE; f[27] = FF_BYTE
        val frame = sealFrame(f)
        mainHandler.post {
            enqueueFrame(frame)
            mainHandler.postDelayed({
                sendNavigationFrame(8, "0000", 'M', "000000", "0000", 'M', active = false)
            }, 4000L)
        }
    }

    fun sendNavigationFrame(
        iconId: Int,
        toTurnDigits: String,
        toTurnUnit: Char,
        eta6: String,
        remDigits: String,
        remUnit: Char,
        active: Boolean
    ) {
        if (bluetoothGatt == null || writeChar == null) return
        val key = "$iconId|$toTurnDigits$toTurnUnit|$eta6|$remDigits$remUnit|$active"
        val now = System.currentTimeMillis()
        if (active && key == lastNavSentKey && (now - lastNavSentMs) < 1500L) return
        lastNavSentKey = key
        lastNavSentMs = now

        val dTurn = toTurnDigits.take(4).padStart(4, '0')
        val dEta = eta6.take(6).padStart(6, '0')
        val dRem = remDigits.take(4).padStart(4, '0')

        val f = ByteArray(FRAME_SIZE)
        f[0] = START_BYTE
        f[1] = '1'.code.toByte()
        f[2] = iconId.coerceIn(1, 52).toByte()
        f[3] = FF_BYTE
        for (i in 0 until 4) f[4 + i] = dTurn[i].code.toByte()
        f[8] = toTurnUnit.code.toByte()
        for (i in 0 until 6) f[9 + i] = dEta[i].code.toByte()
        f[15] = FF_BYTE
        f[16] = FF_BYTE
        f[17] = FF_BYTE
        for (i in 0 until 4) f[18 + i] = dRem[i].code.toByte()
        f[22] = remUnit.code.toByte()
        f[23] = '1'.code.toByte()
        f[24] = (if (active) '1' else '0').code.toByte()
        f[25] = FF_BYTE
        f[26] = FF_BYTE
        f[27] = FF_BYTE
        val frame = sealFrame(f)

        mainHandler.post {
            val iter = writeQueue.iterator()
            while (iter.hasNext()) {
                val q = iter.next()
                if (q.size >= 2 && q[1] == '1'.code.toByte()) iter.remove()
            }
            enqueueFrame(frame)
        }
    }

    private val statusTickerRunnable = object : Runnable {
        override fun run() {
            if (bluetoothGatt != null && writeChar != null) {
                enqueueFrame(buildStatusFrame())
                mainHandler.postDelayed(this, 2000L)
            }
        }
    }

    private val discoveryFallbackRunnable = Runnable {
        val gatt = bluetoothGatt ?: return@Runnable
        if (!discoveryStarted) {
            discoveryStarted = true
            logBle("MTU->SVC(fb)")
            _state.value = ClusterBleState.Connecting("SVC")
            try { gatt.discoverServices() } catch (_: Exception) {}
        }
    }

    private val handshakeFallbackRunnable = Runnable {
        val gatt = bluetoothGatt ?: return@Runnable
        if (!handshakeStarted && writeChar != null) {
            logBle("CCCD->HI(fb)")
            startZukiHandshake(gatt)
        }
    }

    private val connectWatchdogRunnable = Runnable {
        if (!packetsVerified && bluetoothGatt != null) {
            logBle("16s timeout->reset")
            cleanupAfterDisconnect()
            _state.value = ClusterBleState.Idle
            if (!userDisconnected) {
                appContext?.let { mainHandler.postDelayed({ startScan(it, true) }, 1800L) }
            }
        }
    }

    private val writeTimeoutRunnable = Runnable {
        if (writeInFlight) {
            writeInFlight = false
            currentFrame = null
            drainWriteQueue()
        }
    }

    private val retryWriteRunnable = Runnable {
        val frame = currentFrame ?: return@Runnable
        if (bluetoothGatt != null && writeChar != null) {
            attemptWrite(frame)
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
        stopGps()
        disconnect()
    }

    fun stop(context: Context) {
        stopScan(context)
        stopGps()
        disconnect()
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        TouringSettings.load(context)
        MaintenanceAndTripManager.loadBestTimes(context)
        ThermalAlertManager.init(context.applicationContext)
        if (!hasRequiredPermissions(context)) {
            _state.value = ClusterBleState.Error("GRANT BT PERM")
            return
        }
        startGpsIfAllowed(context.applicationContext)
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
        val appCtx = context.applicationContext
        appContext = appCtx
        userDisconnected = false
        TouringSettings.load(appCtx)
        if (!hasRequiredPermissions(appCtx)) {
            _state.value = ClusterBleState.Error("GRANT BT PERM")
            return
        }
        startGpsIfAllowed(appCtx)

        mainHandler.post {
            try {
                val manager = appCtx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                val adapter = manager?.adapter
                if (adapter == null || !adapter.isEnabled) {
                    _state.value = ClusterBleState.Error("BT OFF")
                    return@post
                }

                if (_state.value is ClusterBleState.Connected || _state.value is ClusterBleState.Connecting) return@post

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
                    return@post
                }

                val scanner = adapter.bluetoothLeScanner ?: run {
                    _state.value = ClusterBleState.Error("NO BLE")
                    return@post
                }

                stopScan(appCtx)
                scanFoundLock = false

                val settings = ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .setReportDelay(0L)
                    .build()

                val callback = object : ScanCallback() {
                    override fun onScanResult(callbackType: Int, result: ScanResult) {
                        if (scanFoundLock) return
                        val device = result.device ?: return
                        val advName = try {
                            result.scanRecord?.deviceName ?: device.name
                        } catch (_: SecurityException) {
                            result.scanRecord?.deviceName
                        } ?: return

                        if (advName.startsWith("SBM01", ignoreCase = true) ||
                            advName.startsWith("SUZUKI", ignoreCase = true)
                        ) {
                            scanFoundLock = true
                            discoveredDevice = device
                            stopScan(appCtx)
                            logBle("Found " + advName)

                            mainHandler.postDelayed({
                                val savedMac = getSavedClusterMac(appCtx)
                                if (autoConnectIfSaved && (savedMac == null || savedMac == device.address)) {
                                    connectToDevice(appCtx, device, advName)
                                } else {
                                    _state.value = ClusterBleState.Available(device, advName, result.rssi)
                                }
                            }, 350L)
                        }
                    }

                    override fun onScanFailed(errorCode: Int) {
                        activeScanCallback = null
                        logBle("ScanErr " + errorCode)
                        _state.value = ClusterBleState.Error("SCAN ERR " + errorCode)
                    }
                }

                activeScanCallback = callback
                _state.value = ClusterBleState.Scanning
                logBle("Scanning")
                scanner.startScan(null, settings, callback)
            } catch (_: SecurityException) {
                _state.value = ClusterBleState.Error("GRANT BT PERM")
            } catch (e: Exception) {
                _state.value = ClusterBleState.Error("BLE ERR")
                Log.e(TAG, "startScan error: " + e.message)
            }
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
            is ClusterBleState.Connecting -> {
                disconnect()
                mainHandler.postDelayed({ startScan(context, autoConnectIfSaved = true) }, 600L)
            }
            is ClusterBleState.Scanning -> {
                discoveredDevice?.let { connectToDevice(context, it, it.name ?: "SBM010025770") }
                    ?: startScan(context, autoConnectIfSaved = true)
            }
            else -> startScan(context, autoConnectIfSaved = true)
        }
    }

    fun connectToDevice(context: Context, device: BluetoothDevice, displayName: String = "SBM010025770") {
        val appCtx = context.applicationContext
        appContext = appCtx
        userDisconnected = false
        if (!hasRequiredPermissions(appCtx)) {
            _state.value = ClusterBleState.Error("GRANT BT PERM")
            return
        }
        mainHandler.post {
            if ((_state.value is ClusterBleState.Connected || _state.value is ClusterBleState.Connecting) && bluetoothGatt != null) {
                return@post
            }
            startGpsIfAllowed(appCtx)
            stopScan(appCtx)
            closeGatt()
            packetsVerified = false
            hasLiveData = false
            rxPacketCount = 0
            lastBleSpeedMs = 0L
            bleSlopeKmhPerSec = 0f
            discoveryStarted = false
            handshakeStarted = false
            invertedChecksum = displayName.length >= 2 && displayName[1].uppercaseChar() == 'A'

            _state.value = ClusterBleState.Connecting("GATT")
            logBle("connectGatt")
            mainHandler.removeCallbacks(connectWatchdogRunnable)
            mainHandler.postDelayed(connectWatchdogRunnable, 16000L)

            try {
                bluetoothGatt = if (Build.VERSION.SDK_INT >= 23) {
                    device.connectGatt(appCtx, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
                } else {
                    device.connectGatt(appCtx, false, gattCallback)
                }
                if (bluetoothGatt == null) {
                    logBle("connectGatt NULL")
                    _state.value = ClusterBleState.Error("GATT NULL")
                }
            } catch (_: SecurityException) {
                _state.value = ClusterBleState.Error("GRANT BT PERM")
            }
        }
    }

    private fun isStandardService(uuid: UUID): Boolean {
        val s = uuid.toString().lowercase(Locale.US)
        return s.endsWith("-0000-1000-8000-00805f9b34fb") &&
            (s.startsWith("00001800") || s.startsWith("00001801") || s.startsWith("0000180a"))
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            mainHandler.post {
                val name = try { gatt.device.name ?: "SBM010025770" } catch (_: Exception) { "SBM010025770" }
                logBle("st=" + status + " ns=" + newState)

                if (status != BluetoothGatt.GATT_SUCCESS && newState != BluetoothProfile.STATE_CONNECTED) {
                    cleanupAfterDisconnect()
                    _state.value = ClusterBleState.Error("GATT " + status)
                    if (!userDisconnected) {
                        appContext?.let { mainHandler.postDelayed({ startScan(it, true) }, 2200L) }
                    }
                    return@post
                }

                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    _state.value = ClusterBleState.Connecting("MTU")
                    appContext?.let { saveCluster(it, gatt.device, name) }
                    discoveryStarted = false
                    try { gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) } catch (_: Exception) {}
                    val mtuOk = try { gatt.requestMtu(250) } catch (_: Exception) { false }
                    if (!mtuOk) {
                        discoveryStarted = true
                        _state.value = ClusterBleState.Connecting("SVC")
                        try { gatt.discoverServices() } catch (_: Exception) {}
                    } else {
                        mainHandler.postDelayed(discoveryFallbackRunnable, 1200L)
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    cleanupAfterDisconnect()
                    _state.value = ClusterBleState.Idle
                    if (!userDisconnected) {
                        appContext?.let { mainHandler.postDelayed({ startScan(it, true) }, 2000L) }
                    }
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            mainHandler.post {
                mainHandler.removeCallbacks(discoveryFallbackRunnable)
                logBle("MTU " + mtu)
                if (!discoveryStarted) {
                    discoveryStarted = true
                    _state.value = ClusterBleState.Connecting("SVC")
                    try { gatt.discoverServices() } catch (_: Exception) {}
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            mainHandler.post {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    logBle("SVC err " + status)
                    _state.value = ClusterBleState.Error("SVC ERR " + status)
                    return@post
                }

                val vendorService = gatt.getService(SERVICE_UUID) ?: gatt.services.firstOrNull { s ->
                    !isStandardService(s.uuid) && s.characteristics.size >= 2
                } ?: run {
                    logBle("No 0xFFF0")
                    _state.value = ClusterBleState.Error("NO 0xFFF0")
                    return@post
                }

                writeChar = vendorService.getCharacteristic(CHAR_WRITE_UUID) ?: vendorService.characteristics[0]
                notifyChar = vendorService.getCharacteristic(CHAR_NOTIFY_UUID) ?: vendorService.characteristics[1]

                val nChar = notifyChar ?: return@post
                try { gatt.setCharacteristicNotification(nChar, true) } catch (_: Exception) {}

                val cccd = nChar.getDescriptor(CCCD_UUID)
                if (cccd != null) {
                    _state.value = ClusterBleState.Connecting("CCCD")
                    val props = nChar.properties
                    val value = if ((props and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
                        BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    } else {
                        BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    }
                    val ok = if (Build.VERSION.SDK_INT >= 33) {
                        try { gatt.writeDescriptor(cccd, value) == BluetoothGatt.GATT_SUCCESS } catch (_: Exception) { false }
                    } else {
                        try {
                            cccd.value = value
                            gatt.writeDescriptor(cccd)
                        } catch (_: Exception) {
                            false
                        }
                    }
                    if (!ok) {
                        startZukiHandshake(gatt)
                    } else {
                        mainHandler.removeCallbacks(handshakeFallbackRunnable)
                        mainHandler.postDelayed(handshakeFallbackRunnable, 900L)
                    }
                } else {
                    startZukiHandshake(gatt)
                }
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            mainHandler.post {
                if (descriptor.uuid == CCCD_UUID) {
                    mainHandler.removeCallbacks(handshakeFallbackRunnable)
                    logBle("CCCD(" + status + ")")
                    startZukiHandshake(gatt)
                }
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            mainHandler.post {
                mainHandler.removeCallbacks(writeTimeoutRunnable)
                writeInFlight = false
                currentFrame = null
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    if (!packetsVerified) {
                        val name = try { gatt.device.name ?: "SBM010025770" } catch (_: Exception) { "SBM010025770" }
                        _state.value = ClusterBleState.Connected(name)
                        logBle("TX ok->LIVE")
                    }
                } else {
                    logBle("W-ERR " + status)
                    _state.value = ClusterBleState.Connecting("W-ERR " + status)
                }
                drainWriteQueue()
            }
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (characteristic.uuid == CHAR_NOTIFY_UUID || characteristic.uuid == notifyChar?.uuid) {
                val packet = characteristic.value ?: return
                handleIncomingPacket(gatt, packet)
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (characteristic.uuid == CHAR_NOTIFY_UUID || characteristic.uuid == notifyChar?.uuid) {
                handleIncomingPacket(gatt, value)
            }
        }
    }

    private fun startZukiHandshake(gatt: BluetoothGatt) {
        if (handshakeStarted) return
        handshakeStarted = true
        _state.value = ClusterBleState.Connecting("HELLO")
        logBle("TX ?6F+?6R+?3")

        writeQueue.clear()
        writeInFlight = false
        currentFrame = null
        rejectedCount = 0

        val rider = TouringSettings.riderName
        enqueueFrame(buildHelloFrame(rider, true))
        enqueueFrame(buildHelloFrame(rider, false))
        enqueueFrame(buildStatusFrame())

        mainHandler.removeCallbacks(statusTickerRunnable)
        mainHandler.postDelayed(statusTickerRunnable, 2000L)
    }

    private fun enqueueFrame(frame: ByteArray) {
        if (writeQueue.size > 10) writeQueue.clear()
        writeQueue.offer(frame)
        drainWriteQueue()
    }

    private fun drainWriteQueue() {
        if (writeInFlight || currentFrame != null) return
        val next = writeQueue.poll() ?: return
        currentFrame = next
        rejectedCount = 0
        attemptWrite(next)
    }

    private fun attemptWrite(frame: ByteArray) {
        val gatt = bluetoothGatt ?: return
        val wChar = writeChar ?: return

        val props = wChar.properties
        val writeType = if ((props and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }

        val ok = if (Build.VERSION.SDK_INT >= 33) {
            try { gatt.writeCharacteristic(wChar, frame, writeType) == BluetoothGatt.GATT_SUCCESS } catch (_: Exception) { false }
        } else {
            try {
                wChar.writeType = writeType
                wChar.value = frame
                gatt.writeCharacteristic(wChar)
            } catch (_: Exception) {
                false
            }
        }

        if (ok) {
            rejectedCount = 0
            writeInFlight = true
            mainHandler.removeCallbacks(writeTimeoutRunnable)
            mainHandler.postDelayed(writeTimeoutRunnable, 1000L)
        } else if (rejectedCount < MAX_REJECTED) {
            rejectedCount++
            mainHandler.postDelayed(retryWriteRunnable, 50L)
        } else {
            rejectedCount = 0
            currentFrame = null
            drainWriteQueue()
        }
    }

    private fun handleIncomingPacket(gatt: BluetoothGatt, packet: ByteArray) {
        mainHandler.removeCallbacks(connectWatchdogRunnable)
        rxPacketCount++
        val name = try { gatt.device.name ?: "SBM010025770" } catch (_: Exception) { "SBM010025770" }
        if (!packetsVerified) {
            packetsVerified = true
            logBle("RX ?7 #1"); appContext?.let { ctx -> mainHandler.postDelayed({ Obd2Manager.autoConnectIfEnabled(ctx) }, 1200L) }
        }
        _state.value = ClusterBleState.Connected(name + " #" + rxPacketCount)
        parseBikeDataFrame(packet)
    }

    private fun parseAsciiDigits(frame: ByteArray, offset: Int, len: Int): Int? {
        var value = 0
        for (i in offset until offset + len) {
            val d = (frame[i].toInt() and 0xFF) - '0'.code
            if (d !in 0..9) return null
            value = value * 10 + d
        }
        return value
    }

    private fun parseBikeDataFrame(frame: ByteArray) {
        if (frame.size != FRAME_SIZE) return
        if (frame[0] != START_BYTE || frame[1] != '7'.code.toByte() || frame[29] != END_BYTE) return

        val c = frame[28]
        if (c != computeChecksum(frame, false) && c != computeChecksum(frame, true)) return

        val speedKmh = parseAsciiDigits(frame, 2, 3) ?: return
        val odoKm = parseAsciiDigits(frame, 5, 6) ?: return
        val tripATenths = parseAsciiDigits(frame, 11, 6) ?: 0
        val tripBTenths = parseAsciiDigits(frame, 17, 6) ?: 0

        val fuelRaw = frame[24].toInt() and 0xFF
        val fuelBars = when {
            fuelRaw in '0'.code..('0'.code + 6) -> fuelRaw - '0'.code
            fuelRaw in 0..6 -> fuelRaw
            else -> -1
        }

        val tempRaw = frame[25].toInt() and 0xFF
        val engineTempC = if (tempRaw != 0xFF) tempRaw else -1

        val nowMs = System.currentTimeMillis()
        if (hasLiveData && lastBleSpeedMs > 0L) {
            val dtSec = ((nowMs - lastBleSpeedMs).toFloat() / 1000f).coerceIn(1.0f, 10.0f)
            val rawSlope = ((speedKmh - liveSpeedKmh).toFloat() / dtSec).coerceIn(-16f, 16f)
            bleSlopeKmhPerSec = if (speedKmh == 0) 0f else rawSlope
        } else {
            bleSlopeKmhPerSec = 0f
        }
        lastBleSpeedMs = nowMs

        liveSpeedKmh = speedKmh
        liveOdoKm = odoKm
        liveTripAKm = tripATenths / 10.0
        liveTripBKm = tripBTenths / 10.0
        liveFuelBars = fuelBars
        liveEngineTempC = engineTempC
        hasLiveData = true

        MaintenanceAndTripManager.onClusterData(appContext, odoKm, liveTripAKm, speedKmh, engineTempC)
        ThermalAlertManager.checkTelemetry(appContext, engineTempC, fuelBars)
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
        try {
            scanner.stopScan(pendingIntent)
        } catch (_: Exception) {
        }
    }

    fun disconnect() {
        userDisconnected = true
        mainHandler.post {
            cleanupAfterDisconnect()
            _state.value = ClusterBleState.Idle
        }
    }

    private fun cleanupAfterDisconnect() {
        mainHandler.removeCallbacks(statusTickerRunnable)
        mainHandler.removeCallbacks(discoveryFallbackRunnable)
        mainHandler.removeCallbacks(handshakeFallbackRunnable)
        mainHandler.removeCallbacks(connectWatchdogRunnable)
        mainHandler.removeCallbacks(writeTimeoutRunnable)
        mainHandler.removeCallbacks(retryWriteRunnable)
        writeQueue.clear()
        writeInFlight = false
        currentFrame = null
        rejectedCount = 0
        packetsVerified = false
        hasLiveData = false
        rxPacketCount = 0
        lastBleSpeedMs = 0L
        bleSlopeKmhPerSec = 0f
        discoveryStarted = false
        handshakeStarted = false
        scanFoundLock = false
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