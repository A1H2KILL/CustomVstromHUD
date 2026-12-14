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
import java.util.concurrent.ConcurrentLinkedQueue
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

    const val SOCK_SEC_CH1 = 0
    const val SOCK_INSEC_UUID = 1
    const val SOCK_INSEC_CH1 = 2
    const val SOCK_SEC_UUID = 3

    private val _state = MutableStateFlow<Obd2State>(Obd2State.Idle)
    val state: StateFlow<Obd2State> = _state.asStateFlow()

    @Volatile var isLive: Boolean = false
    @Volatile var socketMode: Int = SOCK_SEC_CH1
    @Volatile var cloneSafeMode: Boolean = true
    @Volatile var pollVoltageAtrv: Boolean = false
    @Volatile var pollExtraPids: Boolean = false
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
    @Volatile var lastDropReason: String = "None"

    @Volatile var dtcScanStatus: String = "Tap SCAN FAULT CODES to check ECU."
    @Volatile var lastDtcs: List<String> = emptyList()

    private val traceQueue = ConcurrentLinkedQueue<String>()
    private val running = AtomicBoolean(false)
    private val pendingReadDtcs = AtomicBoolean(false)
    private val pendingClearDtcs = AtomicBoolean(false)
    private var workerThread: Thread? = null
    @Volatile private var activeSocket: BluetoothSocket? = null
    private var appContext: Context? = null
    private var sessionStartMs: Long = 0L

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

    fun socketModeLabel(): String = when (socketMode % 4) {
        SOCK_INSEC_UUID -> "SOCK: INSEC"
        SOCK_INSEC_CH1 -> "SOCK: IN-CH1"
        SOCK_SEC_UUID -> "SOCK: SEC-UUID"
        else -> "SOCK: SEC-CH1"
    }

    fun cycleSocketMode() {
        socketMode = (socketMode + 1) % 4
    }

    private fun logTrace(msg: String) {
        val dt = if (sessionStartMs > 0L) (System.currentTimeMillis() - sessionStartMs) else 0L
        traceQueue.offer(msg + "(+" + dt + "ms)")
        while (traceQueue.size > 7) traceQueue.poll()
    }

    fun getTraceText(): String =
        if (traceQueue.isEmpty()) "No OBD2 traffic yet" else traceQueue.joinToString(" | ")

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
        traceQueue.clear()
        sessionStartMs = System.currentTimeMillis()
        running.set(true)
        _state.value = Obd2State.Connecting(targetName)

        try { SuzukiBlePoller.stopScan(appCtx) } catch (_: Exception) {}

        val t = Thread {
            runSingleSession(appCtx, adapter, targetMac, targetName)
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

    private fun openSingleSocket(device: BluetoothDevice): BluetoothSocket {
        return when (socketMode % 4) {
            SOCK_INSEC_UUID -> {
                logTrace("INSEC")
                val s = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
                s.connect()
                s
            }
            SOCK_INSEC_CH1 -> {
                logTrace("IN-CH1")
                val m = device.javaClass.getMethod("createInsecureRfcommSocket", Int::class.javaPrimitiveType)
                val s = m.invoke(device, 1) as BluetoothSocket
                s.connect()
                s
            }
            SOCK_SEC_UUID -> {
                logTrace("SEC-UUID")
                val s = device.createRfcommSocketToServiceRecord(SPP_UUID)
                s.connect()
                s
            }
            else -> {
                // SECURE RFCOMM Channel 1: bypasses broken clone SDP while keeping PIN-1234 encryption active
                logTrace("SEC-CH1")
                val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                val s = m.invoke(device, 1) as BluetoothSocket
                s.connect()
                s
            }
        }
    }

    private fun runSingleSession(context: Context, adapter: BluetoothAdapter, mac: String, displayName: String) {
        var connectedSocket: BluetoothSocket? = null
        var lastCmd = "CONNECT"
        try {
            try { adapter.cancelDiscovery() } catch (_: Exception) {}
            val device: BluetoothDevice = adapter.getRemoteDevice(mac)
            val sock = openSingleSocket(device)
            connectedSocket = sock
            activeSocket = sock
            sessionStartMs = System.currentTimeMillis()
            logTrace("OPEN")

            val input: InputStream = sock.inputStream
            val output: OutputStream = sock.outputStream

            Thread.sleep(350L)
            lastCmd = "ATI"
            val ati = sendCmdStrictPrompt(output, input, "ATI", 2000L)
            logTrace("ATI:" + cleanLog(ati, 10))
            Thread.sleep(200L)

            lastCmd = "ATE0"
            sendCmdStrictPrompt(output, input, "ATE0", 2000L)
            Thread.sleep(200L)

            lastCmd = "ATL0"
            sendCmdStrictPrompt(output, input, "ATL0", 2000L)
            Thread.sleep(200L)

            lastCmd = "ATSP6"
            sendCmdStrictPrompt(output, input, "ATSP6", 2000L)
            Thread.sleep(200L)

            lastCmd = "0100"
            var probe = sendCmdStrictPrompt(output, input, "0100", 3500L)
            if (!probe.contains("41", ignoreCase = true)) {
                lastCmd = "ATSP0"
                sendCmdStrictPrompt(output, input, "ATSP0", 2000L)
                Thread.sleep(200L)
                lastCmd = "0100"
                probe = sendCmdStrictPrompt(output, input, "0100", 4500L)
            }
            logTrace("0100:" + cleanLog(probe, 12))
            Thread.sleep(250L)

            _state.value = Obd2State.Connected(displayName)
            var cycle = 0
            var rateWindowStart = System.currentTimeMillis()
            var rateSamples = 0

            while (running.get()) {
                val gapMs = if (cloneSafeMode) 350L else 100L

                if (pendingReadDtcs.compareAndSet(true, false)) {
                    lastCmd = "03"
                    val rawDtc = sendCmdStrictPrompt(output, input, "03", 4000L)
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
                    Thread.sleep(gapMs)
                }

                if (pendingClearDtcs.compareAndSet(true, false)) {
                    lastCmd = "04"
                    sendCmdStrictPrompt(output, input, "04", 3500L)
                    lastDtcs = emptyList()
                    dtcScanStatus = "DTC Clear (Mode 04) sent. Re-scan to confirm."
                    Thread.sleep(gapMs)
                }

                lastCmd = "010C"
                val rpmResp = sendCmdStrictPrompt(output, input, "010C", 3000L)
                if (cycle < 1) logTrace("0C:" + cleanLog(rpmResp, 10))
                parsePidBytes(rpmResp, "0C", 2)?.let { b ->
                    liveRpm = (((b[0] shl 8) or b[1]) / 4).coerceIn(0, 12500)
                    isLive = true
                    lastFrameMs = System.currentTimeMillis()
                }
                Thread.sleep(gapMs)

                lastCmd = "010D"
                val spdResp = sendCmdStrictPrompt(output, input, "010D", 3000L)
                if (cycle < 1) logTrace("0D:" + cleanLog(spdResp, 8))
                parsePidBytes(spdResp, "0D", 1)?.let { b ->
                    liveSpeedKmh = b[0].coerceIn(0, 220)
                    isLive = true
                    lastFrameMs = System.currentTimeMillis()
                }
                Thread.sleep(gapMs)

                when (cycle % 3) {
                    0 -> {
                        lastCmd = "0111"
                        val tpsResp = sendCmdStrictPrompt(output, input, "0111", 3000L)
                        if (cycle == 0) logTrace("11:" + cleanLog(tpsResp, 8))
                        parsePidBytes(tpsResp, "11", 1)?.let { b ->
                            liveTpsPct = ((b[0] * 100f) / 255f).roundToInt().coerceIn(0, 100)
                        }
                    }
                    1 -> {
                        lastCmd = "0105"
                        val tempResp = sendCmdStrictPrompt(output, input, "0105", 3000L)
                        parsePidBytes(tempResp, "05", 1)?.let { b ->
                            liveTempC = (b[0] - 40).coerceIn(-20, 160)
                        }
                    }
                    2 -> {
                        if (pollVoltageAtrv) {
                            lastCmd = "ATRV"
                            val atr = sendCmdStrictPrompt(output, input, "ATRV", 2000L)
                            val v = voltRegex.find(atr)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
                            if (v in 8.0f..17.5f) {
                                liveVoltage = v
                                ThermalAlertManager.checkVoltage(context, v, liveRpm)
                            }
                        } else if (pollExtraPids) {
                            lastCmd = "0104"
                            val loadResp = sendCmdStrictPrompt(output, input, "0104", 3000L)
                            parsePidBytes(loadResp, "04", 1)?.let { b ->
                                liveLoadPct = ((b[0] * 100f) / 255f).roundToInt().coerceIn(0, 100)
                            }
                        }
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
                Thread.sleep(gapMs)
            }
        } catch (e: Exception) {
            val reason = lastCmd + ": " + (e.message ?: e.javaClass.simpleName)
            lastDropReason = reason
            logTrace("ERR " + reason)
            Log.w(TAG, "OBD2 drop -> " + reason)
            _state.value = Obd2State.Error("OBD DROP")
        } finally {
            isLive = false
            pollHz = 0f
            running.set(false)
            try { connectedSocket?.close() } catch (_: Exception) {}
            activeSocket = null
            if (_state.value is Obd2State.Connected || _state.value is Obd2State.Connecting) {
                _state.value = Obd2State.Idle
            }
        }
    }

    private fun cleanLog(raw: String, maxLen: Int): String =
        raw.replace("\r", "").replace("\n", "").replace(" ", "").take(maxLen)

    private fun sendCmdStrictPrompt(output: OutputStream, input: InputStream, cmd: String, maxWaitMs: Long): String {
        val drainBuf = ByteArray(128)
        while (input.available() > 0) {
            if (input.read(drainBuf) == -1) throw IOException("EOF before TX")
        }
        output.write((cmd + "\r").toByteArray(Charsets.US_ASCII))
        output.flush()

        val sb = StringBuilder(64)
        val readBuf = ByteArray(64)
        val deadline = System.currentTimeMillis() + maxWaitMs
        var sawPrompt = false
        while (System.currentTimeMillis() < deadline && running.get()) {
            val avail = input.available()
            if (avail > 0) {
                val n = input.read(readBuf, 0, minOf(avail, readBuf.size))
                if (n == -1) throw IOException("ELM327 closed SPP")
                for (i in 0 until n) {
                    val c = readBuf[i].toInt().toChar()
                    if (c == '>') {
                        sawPrompt = true
                        break
                    }
                    sb.append(c)
                }
                if (sawPrompt) break
            } else {
                Thread.sleep(15L)
            }
        }

        if (!sawPrompt && running.get()) {
            logTrace(cmd + " slow")
            Thread.sleep(400L)
            while (input.available() > 0) {
                if (input.read(drainBuf) == -1) throw IOException("EOF on resync")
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