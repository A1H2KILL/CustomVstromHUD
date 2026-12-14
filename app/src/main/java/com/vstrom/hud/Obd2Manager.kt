package com.vstrom.hud

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

sealed class Obd2State {
    object Idle : Obd2State()
    data class Connecting(val name: String) : Obd2State()
    data class Connected(val name: String) : Obd2State()
    data class Error(val message: String) : Obd2State()
}

@SuppressLint("MissingPermission")
object Obd2Manager {

    private const val TAG = "Obd2Manager"
    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    private val _state = MutableStateFlow<Obd2State>(Obd2State.Idle)
    val state: StateFlow<Obd2State> = _state.asStateFlow()

    @Volatile var isLive: Boolean = false
    @Volatile var liveRpm: Int = 0
    @Volatile var liveSpeedKmh: Int = 0
    @Volatile var liveTpsPct: Int = 0
    @Volatile var liveLoadPct: Int = 0
    @Volatile var liveTempC: Int = -1
    @Volatile var liveIatC: Int = -99
    @Volatile var liveVoltage: Float = 0f
    @Volatile var liveTimingDeg: Float = Float.NaN
    @Volatile var liveStftPct: Float = Float.NaN
    @Volatile var liveLtftPct: Float = Float.NaN
    @Volatile var pollHz: Float = 0f
    @Volatile var lastFrameMs: Long = 0L

    @Volatile var dtcScanStatus: String = "Tap SCAN FAULT CODES to check ECU."
    @Volatile var lastDtcs: List<String> = emptyList()

    private val running = AtomicBoolean(false)
    private val pendingReadDtcs = AtomicBoolean(false)
    private val pendingClearDtcs = AtomicBoolean(false)
    private var workerThread: Thread? = null
    @Volatile private var activeSocket: BluetoothSocket? = null
    private var appContext: Context? = null

    private val voltRegex = Regex("""(\d{1,2}\.\d)""")

    private val dtcDescriptions = mapOf(
        "P0105" to "MAP Sensor Circuit",
        "P0107" to "MAP Sensor Low Input",
        "P0108" to "MAP Sensor High Input",
        "P0110" to "Intake Air Temp (IAT) Circuit",
        "P0112" to "IAT Sensor Low Input",
        "P0113" to "IAT Sensor High Input",
        "P0115" to "Engine Oil/Coolant Temp Circuit",
        "P0117" to "Engine Temp Sensor Low",
        "P0118" to "Engine Temp Sensor High",
        "P0120" to "Throttle Position Sensor (TPS)",
        "P0122" to "TPS Low Input",
        "P0123" to "TPS High Input",
        "P0130" to "O2 Sensor Circuit (Bank 1)",
        "P0131" to "O2 Sensor Low Voltage (Lean)",
        "P0132" to "O2 Sensor High Voltage (Rich)",
        "P0134" to "O2 Sensor No Activity",
        "P0135" to "O2 Sensor Heater Circuit",
        "P0171" to "System Too Lean",
        "P0172" to "System Too Rich",
        "P0201" to "Fuel Injector Circuit",
        "P0335" to "Crankshaft Position Sensor (CKP)",
        "P0351" to "Ignition Coil Primary/Secondary",
        "P0420" to "Catalyst Efficiency Below Threshold",
        "P0500" to "Vehicle Speed Sensor (VSS)",
        "P0505" to "Idle Air Control (ISC) System",
        "P0560" to "System Voltage Malfunction",
        "P0562" to "System Voltage Low",
        "P0563" to "System Voltage High"
    )

    fun hasBtConnectPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 31) {
            return ContextCompat.checkSelfPermission(
                context,
                "android.permission.BLUETOOTH_CONNECT"
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    private fun getAdapter(context: Context): BluetoothAdapter? {
        val mgr = context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return mgr?.adapter
    }

    fun getPairedDevices(context: Context): List<Pair<String, String>> {
        if (!hasBtConnectPermission(context)) return emptyList()
        val adapter = getAdapter(context) ?: return emptyList()
        return try {
            adapter.bondedDevices
                ?.map { (it.name ?: "Unknown BT") to it.address }
                ?.sortedByDescending { looksLikeObd(it.first) }
                ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun looksLikeObd(name: String): Boolean {
        val u = name.uppercase(Locale.US)
        return u.contains("OBD") || u.contains("ELM") || u.contains("V-LINK") ||
            u.contains("VGATE") || u.contains("KONNWEI") || u.contains("CARISTA") || u.contains("VEEPEAK")
    }

    fun autoConnectIfEnabled(context: Context) {
        TouringSettings.load(context)
        if (!TouringSettings.obdAutoConnect || running.get()) return
        if (!hasBtConnectPermission(context)) return
        val adapter = getAdapter(context) ?: return
        if (!adapter.isEnabled) return

        val savedMac = TouringSettings.obdMacAddress
        val paired = getPairedDevices(context)
        val target = if (savedMac.isNotBlank()) {
            paired.firstOrNull { it.second.equals(savedMac, ignoreCase = true) }
        } else {
            paired.firstOrNull { looksLikeObd(it.first) }
        }
        if (target != null) {
            connect(context, target.second, target.first)
        }
    }

    fun connect(context: Context, mac: String? = null, name: String? = null) {
        val appCtx = context.applicationContext
        appContext = appCtx
        TouringSettings.load(appCtx)

        if (!hasBtConnectPermission(appCtx)) {
            _state.value = Obd2State.Error("GRANT BT PERM")
            return
        }
        val adapter = getAdapter(appCtx)
        if (adapter == null || !adapter.isEnabled) {
            _state.value = Obd2State.Error("BT OFF")
            return
        }

        val targetMac = mac?.takeIf { it.isNotBlank() }
            ?: TouringSettings.obdMacAddress.takeIf { it.isNotBlank() }
            ?: getPairedDevices(appCtx).firstOrNull { looksLikeObd(it.first) }?.second

        if (targetMac.isNullOrBlank()) {
            _state.value = Obd2State.Error("PAIR ELM327")
            return
        }

        val targetName = name?.takeIf { it.isNotBlank() }
            ?: TouringSettings.obdDeviceName.takeIf { it.isNotBlank() }
            ?: "ELM327"
        TouringSettings.setObdDevice(appCtx, targetMac, targetName)

        disconnect()
        running.set(true)
        _state.value = Obd2State.Connecting(targetName)

        val t = Thread {
            runSessionForever(appCtx, adapter, targetMac, targetName)
        }
        t.name = "VStromObd2Poller"
        t.isDaemon = true
        workerThread = t
        t.start()
    }

    fun disconnect() {
        running.set(false)
        isLive = false
        pollHz = 0f
        try { activeSocket?.close() } catch (_: Exception) {}
        activeSocket = null
        try { workerThread?.interrupt() } catch (_: Exception) {}
        workerThread = null
        if (_state.value !is Obd2State.Error) {
            _state.value = Obd2State.Idle
        }
    }

    fun requestReadDtcs() {
        if (!running.get()) {
            dtcScanStatus = "Connect ELM327 first to scan ECU fault codes."
            return
        }
        dtcScanStatus = "Scanning ECU Mode 03..."
        pendingReadDtcs.set(true)
    }

    fun requestClearDtcs() {
        if (!running.get()) {
            dtcScanStatus = "Connect ELM327 first to clear fault codes."
            return
        }
        dtcScanStatus = "Clearing DTCs & Check Engine Light..."
        pendingClearDtcs.set(true)
    }

    private fun openBluetoothSocket(device: BluetoothDevice): BluetoothSocket {
        // 1. Standard insecure SPP
        try {
            val s = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
            s.connect()
            return s
        } catch (_: Exception) {}

        // 2. Secure SPP
        try {
            val s2 = device.createRfcommSocketToServiceRecord(SPP_UUID)
            s2.connect()
            return s2
        } catch (_: Exception) {}

        // 3. Direct RFCOMM Channel 1 reflection (fixes Xiaomi/Redmi SPP drops)
        val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
        val s3 = m.invoke(device, 1) as BluetoothSocket
        s3.connect()
        return s3
    }

    private fun runSessionForever(context: Context, adapter: BluetoothAdapter, mac: String, displayName: String) {
        var failCount = 0
        while (running.get()) {
            val hadData = runSingleSession(context, adapter, mac, displayName)
            if (!running.get()) break
            if (hadData) {
                failCount = 0
            } else {
                failCount++
            }
            if (failCount >= 8) {
                running.set(false)
                _state.value = Obd2State.Error("OBD OFFLINE")
                return
            }
            _state.value = Obd2State.Connecting(displayName)
            try {
                Thread.sleep(if (hadData) 1500L else 2500L)
            } catch (_: Exception) {
                break
            }
        }
    }

    private fun runSingleSession(context: Context, adapter: BluetoothAdapter, mac: String, displayName: String): Boolean {
        var connectedSocket: BluetoothSocket? = null
        var receivedAnyData = false
        try {
            val device: BluetoothDevice = adapter.getRemoteDevice(mac)
            try { adapter.cancelDiscovery() } catch (_: Exception) {}

            val sock = openBluetoothSocket(device)
            connectedSocket = sock
            activeSocket = sock

            val input: InputStream = sock.inputStream
            val output: OutputStream = sock.outputStream

            // Clean ELM327 v2.1 clone initialization — always wait for '>' prompt
            sendCmdWaitPrompt(output, input, "ATZ", 1800L)
            Thread.sleep(150L)
            sendCmdWaitPrompt(output, input, "ATE0", 800L)
            sendCmdWaitPrompt(output, input, "ATL0", 800L)
            sendCmdWaitPrompt(output, input, "ATS0", 800L)
            sendCmdWaitPrompt(output, input, "ATH0", 800L)
            sendCmdWaitPrompt(output, input, "ATSP6", 800L)

            var probe = sendCmdWaitPrompt(output, input, "0100", 2500L)
            if (!probe.contains("4100", ignoreCase = true)) {
                sendCmdWaitPrompt(output, input, "ATSP0", 800L)
                probe = sendCmdWaitPrompt(output, input, "0100", 3000L)
            }

            // Decode 32-bit supported PID mask from 0100 so we NEVER poll unsupported PIDs
            val mask01to20 = parsePidMask(probe, "00")
            fun supports01(pidNum: Int): Boolean {
                if (mask01to20 == 0L) {
                    // Fallback safe core PIDs on V-Strom SX 250
                    return pidNum in intArrayOf(0x04, 0x05, 0x0C, 0x0D, 0x0E, 0x0F, 0x11)
                }
                val bitIndex = 32 - pidNum
                return ((mask01to20 ushr bitIndex) and 1L) == 1L
            }

            _state.value = Obd2State.Connected(displayName)
            var cycle = 0
            var rateWindowStart = System.currentTimeMillis()
            var rateSamples = 0
            var consecutiveEmpty = 0

            while (running.get()) {
                if (pendingReadDtcs.compareAndSet(true, false)) {
                    val rawDtc = sendCmdWaitPrompt(output, input, "03", 2200L)
                    val codes = parseDtcResponse(rawDtc)
                    lastDtcs = codes
                    dtcScanStatus = if (codes.isEmpty()) {
                        "No Fault Codes stored (ECU Clean)"
                    } else {
                        "Found " + codes.size + " code(s): " + codes.joinToString("\n") { code ->
                            val desc = dtcDescriptions[code]
                            if (desc != null) "$code — $desc" else code
                        }
                    }
                }

                if (pendingClearDtcs.compareAndSet(true, false)) {
                    sendCmdWaitPrompt(output, input, "04", 2000L)
                    lastDtcs = emptyList()
                    dtcScanStatus = "DTC Clear (Mode 04) sent. Re-scan to confirm."
                }

                var gotFrame = false

                // 1. Crank RPM (010C)
                val rpmResp = sendCmdWaitPrompt(output, input, "010C", 1000L)
                parsePidBytes(rpmResp, "0C", 2)?.let { b ->
                    liveRpm = (((b[0] shl 8) or b[1]) / 4).coerceIn(0, 12500)
                    isLive = true
                    receivedAnyData = true
                    gotFrame = true
                    lastFrameMs = System.currentTimeMillis()
                }
                Thread.sleep(30L)

                // 2. ECU Speed (010D)
                val spdResp = sendCmdWaitPrompt(output, input, "010D", 1000L)
                parsePidBytes(spdResp, "0D", 1)?.let { b ->
                    liveSpeedKmh = b[0].coerceIn(0, 220)
                    isLive = true
                    receivedAnyData = true
                    gotFrame = true
                    lastFrameMs = System.currentTimeMillis()
                }
                Thread.sleep(30L)

                // 3. One rotating auxiliary PID per cycle (only supported PIDs + local ATRV)
                when (cycle % 6) {
                    0, 3 -> {
                        if (supports01(0x11)) {
                            val tpsResp = sendCmdWaitPrompt(output, input, "0111", 1000L)
                            parsePidBytes(tpsResp, "11", 1)?.let { b ->
                                liveTpsPct = ((b[0] * 100f) / 255f).roundToInt().coerceIn(0, 100)
                                gotFrame = true
                            }
                        }
                    }
                    1 -> {
                        if (supports01(0x05)) {
                            val tempResp = sendCmdWaitPrompt(output, input, "0105", 1000L)
                            parsePidBytes(tempResp, "05", 1)?.let { b ->
                                liveTempC = (b[0] - 40).coerceIn(-20, 160)
                                gotFrame = true
                            }
                        }
                    }
                    2 -> {
                        // ATRV reads ELM327 internal ADC directly with zero CAN traffic
                        val atr = sendCmdWaitPrompt(output, input, "ATRV", 800L)
                        val v = voltRegex.find(atr)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
                        if (v in 8.0f..17.5f) {
                            liveVoltage = v
                            gotFrame = true
                            ThermalAlertManager.checkVoltage(context, v, liveRpm)
                        }
                    }
                    4 -> {
                        if (supports01(0x04)) {
                            val loadResp = sendCmdWaitPrompt(output, input, "0104", 1000L)
                            parsePidBytes(loadResp, "04", 1)?.let { b ->
                                liveLoadPct = ((b[0] * 100f) / 255f).roundToInt().coerceIn(0, 100)
                                gotFrame = true
                            }
                        }
                    }
                    5 -> {
                        if (supports01(0x06)) {
                            val stftResp = sendCmdWaitPrompt(output, input, "0106", 1000L)
                            parsePidBytes(stftResp, "06", 1)?.let { b ->
                                liveStftPct = ((b[0] - 128) * 100f / 128f)
                                gotFrame = true
                            }
                        } else if (supports01(0x0E)) {
                            val ignResp = sendCmdWaitPrompt(output, input, "010E", 1000L)
                            parsePidBytes(ignResp, "0E", 1)?.let { b ->
                                liveTimingDeg = (b[0] / 2f) - 64f
                                gotFrame = true
                            }
                        }
                    }
                }

                if (gotFrame) {
                    consecutiveEmpty = 0
                } else {
                    consecutiveEmpty++
                    if (consecutiveEmpty >= 15) {
                        throw IOException("ELM327 unresponsive, resetting socket")
                    }
                }

                cycle++
                rateSamples++
                val now = System.currentTimeMillis()
                val elapsed = now - rateWindowStart
                if (elapsed >= 2000L) {
                    pollHz = (rateSamples * 1000f) / elapsed.toFloat()
                    rateSamples = 0
                    rateWindowStart = now
                }

                val sleepMs = when (TouringSettings.powerProfile) {
                    TouringSettings.POWER_ULTRA_ECO -> 140L
                    TouringSettings.POWER_PERFORMANCE -> 55L
                    else -> 85L
                }
                Thread.sleep(sleepMs)
            }
        } catch (e: Exception) {
            Log.w(TAG, "OBD2 session cycle ended: " + e.message)
        } finally {
            isLive = false
            pollHz = 0f
            try { connectedSocket?.close() } catch (_: Exception) {}
            activeSocket = null
        }
        return receivedAnyData
    }

    private fun sendCmdWaitPrompt(output: OutputStream, input: InputStream, cmd: String, maxWaitMs: Long): String {
        while (input.available() > 0) {
            if (input.read() == -1) throw IOException("Socket EOF")
        }
        output.write((cmd + "\r").toByteArray(Charsets.US_ASCII))
        output.flush()

        val sb = StringBuilder(64)
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline && running.get()) {
            val avail = input.available()
            if (avail > 0) {
                val ch = input.read()
                if (ch == -1) throw IOException("Socket closed by ELM327")
                val c = ch.toChar()
                if (c == '>') break
                sb.append(c)
            } else {
                Thread.sleep(6L)
            }
        }
        return sb.toString()
    }

    private fun parsePidMask(raw: String, pidHex: String): Long {
        val bytes = parsePidBytes(raw, pidHex, 4) ?: return 0L
        return ((bytes[0].toLong() and 0xFF) shl 24) or
            ((bytes[1].toLong() and 0xFF) shl 16) or
            ((bytes[2].toLong() and 0xFF) shl 8) or
            (bytes[3].toLong() and 0xFF)
    }

    private fun parsePidBytes(raw: String, pidHex: String, count: Int): IntArray? {
        if (raw.isBlank()) return null
        val clean = buildString {
            for (c in raw.uppercase(Locale.US)) {
                if (c in '0'..'9' || c in 'A'..'F') append(c)
            }
        }
        val marker = "41" + pidHex.uppercase(Locale.US)
        val idx = clean.indexOf(marker)
        if (idx < 0) return null
        val start = idx + marker.length
        if (clean.length < start + count * 2) return null

        val out = IntArray(count)
        for (i in 0 until count) {
            val hex = clean.substring(start + i * 2, start + i * 2 + 2)
            out[i] = hex.toIntOrNull(16) ?: return null
        }
        return out
    }

    private fun parseDtcResponse(raw: String): List<String> {
        if (raw.isBlank() || raw.contains("NODATA", ignoreCase = true) || raw.contains("NO DATA", ignoreCase = true)) {
            return emptyList()
        }
        val clean = buildString {
            for (c in raw.uppercase(Locale.US)) {
                if (c in '0'..'9' || c in 'A'..'F') append(c)
            }
        }
        val idx = clean.indexOf("43")
        if (idx < 0) return emptyList()
        var payload = clean.substring(idx + 2)

        if (payload.length >= 2 && payload.length % 4 == 2) {
            payload = payload.substring(2)
        }

        val prefixes = charArrayOf('P', 'C', 'B', 'U')
        val out = ArrayList<String>()
        var i = 0
        while (i + 4 <= payload.length) {
            val chunk = payload.substring(i, i + 4)
            i += 4
            if (chunk == "0000") continue
            val firstByte = chunk.substring(0, 2).toIntOrNull(16) ?: continue
            val letter = prefixes[(firstByte shr 6) and 0x03]
            val secondDigit = (firstByte shr 4) and 0x03
            val rest = chunk.substring(1, 4)
            val code = "$letter$secondDigit${rest.substring(0, 1)}${chunk.substring(2, 4)}"
            if (!out.contains(code)) out.add(code)
        }
        return out
    }
}