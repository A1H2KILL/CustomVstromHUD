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
            runSessionWithRetry(appCtx, adapter, targetMac, targetName)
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
        return try {
            val s = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
            s.connect()
            s
        } catch (_: Exception) {
            val s2 = device.createRfcommSocketToServiceRecord(SPP_UUID)
            s2.connect()
            s2
        }
    }

    private fun runSessionWithRetry(context: Context, adapter: BluetoothAdapter, mac: String, displayName: String) {
        var attempt = 0
        while (running.get() && attempt < 4) {
            attempt++
            val hadLiveFrames = runSingleSession(context, adapter, mac, displayName)
            if (!running.get()) break
            if (hadLiveFrames) attempt = 1
            _state.value = Obd2State.Connecting(displayName + " #" + attempt)
            try { Thread.sleep(1200L) } catch (_: Exception) { break }
        }
        if (running.get()) {
            running.set(false)
            _state.value = Obd2State.Error("OBD DROPPED")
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

            // Standard ELM327 init (avoids ATAT2/ATST19 which crash v2.1 clone firmware)
            sendCmd(output, input, "ATZ", 1400L)
            Thread.sleep(150L)
            sendCmd(output, input, "ATE0", 500L)
            sendCmd(output, input, "ATL0", 500L)
            sendCmd(output, input, "ATS0", 500L)
            sendCmd(output, input, "ATH0", 500L)
            sendCmd(output, input, "ATSP6", 600L)
            val probe = sendCmd(output, input, "0100", 2000L)
            if (!probe.contains("4100", ignoreCase = true) && !probe.contains("41 00", ignoreCase = true)) {
                sendCmd(output, input, "ATSP0", 600L)
                sendCmd(output, input, "0100", 2500L)
            }

            _state.value = Obd2State.Connected(displayName)
            var cycle = 0
            var rateWindowStart = System.currentTimeMillis()
            var rateSamples = 0
            var emptyCycles = 0

            while (running.get()) {
                if (pendingReadDtcs.compareAndSet(true, false)) {
                    val rawDtc = sendCmd(output, input, "03", 1800L)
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
                    sendCmd(output, input, "04", 1600L)
                    lastDtcs = emptyList()
                    dtcScanStatus = "DTC Clear (Mode 04) sent. Re-scan to confirm."
                }

                var gotSomethingThisCycle = false

                // 1. RPM (every cycle)
                val rpmResp = sendCmd(output, input, "010C1", 400L)
                parsePidBytes(rpmResp, "0C", 2)?.let { b ->
                    liveRpm = (((b[0] shl 8) or b[1]) / 4).coerceIn(0, 12500)
                    isLive = true
                    receivedAnyData = true
                    gotSomethingThisCycle = true
                    lastFrameMs = System.currentTimeMillis()
                }
                Thread.sleep(25L)

                // 2. Speed (every cycle)
                val spdResp = sendCmd(output, input, "010D1", 400L)
                parsePidBytes(spdResp, "0D", 1)?.let { b ->
                    liveSpeedKmh = b[0].coerceIn(0, 220)
                    isLive = true
                    receivedAnyData = true
                    gotSomethingThisCycle = true
                    lastFrameMs = System.currentTimeMillis()
                }
                Thread.sleep(25L)

                // 3. One rotating secondary PID per cycle (keeps clone UART buffer completely clear)
                when (cycle % 8) {
                    0, 4 -> {
                        val tpsResp = sendCmd(output, input, "01111", 400L)
                        parsePidBytes(tpsResp, "11", 1)?.let { b ->
                            liveTpsPct = ((b[0] * 100f) / 255f).roundToInt().coerceIn(0, 100)
                            gotSomethingThisCycle = true
                        }
                    }
                    1 -> {
                        val tempResp = sendCmd(output, input, "01051", 400L)
                        parsePidBytes(tempResp, "05", 1)?.let { b ->
                            liveTempC = (b[0] - 40).coerceIn(-20, 160)
                            gotSomethingThisCycle = true
                        }
                    }
                    2 -> {
                        val vResp = sendCmd(output, input, "01421", 400L)
                        val vBytes = parsePidBytes(vResp, "42", 2)
                        val v = if (vBytes != null) {
                            ((vBytes[0] shl 8) or vBytes[1]) / 1000f
                        } else {
                            val atr = sendCmd(output, input, "ATRV", 400L)
                            voltRegex.find(atr)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
                        }
                        if (v in 8.0f..17.5f) {
                            liveVoltage = v
                            gotSomethingThisCycle = true
                            ThermalAlertManager.checkVoltage(context, v, liveRpm)
                        }
                    }
                    3 -> {
                        val loadResp = sendCmd(output, input, "01041", 400L)
                        parsePidBytes(loadResp, "04", 1)?.let { b ->
                            liveLoadPct = ((b[0] * 100f) / 255f).roundToInt().coerceIn(0, 100)
                            gotSomethingThisCycle = true
                        }
                    }
                    5 -> {
                        val stftResp = sendCmd(output, input, "01061", 400L)
                        parsePidBytes(stftResp, "06", 1)?.let { b ->
                            liveStftPct = ((b[0] - 128) * 100f / 128f)
                            gotSomethingThisCycle = true
                        }
                    }
                    6 -> {
                        val ltftResp = sendCmd(output, input, "01071", 400L)
                        parsePidBytes(ltftResp, "07", 1)?.let { b ->
                            liveLtftPct = ((b[0] - 128) * 100f / 128f)
                            gotSomethingThisCycle = true
                        }
                    }
                    7 -> {
                        val ignResp = sendCmd(output, input, "010E1", 400L)
                        parsePidBytes(ignResp, "0E", 1)?.let { b ->
                            liveTimingDeg = (b[0] / 2f) - 64f
                            gotSomethingThisCycle = true
                        }
                    }
                }

                if (gotSomethingThisCycle) {
                    emptyCycles = 0
                } else {
                    emptyCycles++
                    if (emptyCycles > 20) {
                        throw IOException("ELM327 stopped responding")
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
                    TouringSettings.POWER_ULTRA_ECO -> 120L
                    TouringSettings.POWER_PERFORMANCE -> 45L
                    else -> 70L
                }
                Thread.sleep(sleepMs)
            }
        } catch (e: Exception) {
            Log.e(TAG, "OBD2 session interrupted/closed: " + e.message)
        } finally {
            isLive = false
            pollHz = 0f
            try { connectedSocket?.close() } catch (_: Exception) {}
            activeSocket = null
        }
        return receivedAnyData
    }

    private fun sendCmd(output: OutputStream, input: InputStream, cmd: String, timeoutMs: Long): String {
        while (input.available() > 0) {
            if (input.read() == -1) throw IOException("Socket EOF")
        }
        output.write((cmd + "\r").toByteArray(Charsets.US_ASCII))
        output.flush()

        val sb = StringBuilder(64)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && running.get()) {
            if (input.available() > 0) {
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