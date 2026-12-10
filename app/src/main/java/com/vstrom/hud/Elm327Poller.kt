package com.vstrom.hud

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.*
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

object Elm327Poller {
    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private var job: Job? = null
    @Volatile var pendingDtcScan = false
    @Volatile var pendingDtcClear = false

    @SuppressLint("MissingPermission")
    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    val adapter = BluetoothAdapter.getDefaultAdapter()
                    val device = adapter?.bondedDevices?.firstOrNull {
                        val n = it.name?.uppercase().orEmpty()
                        n.contains("OBD") || n.contains("ELM") || n.contains("V-LINK")
                    }
                    if (device != null) {
                        val socket: BluetoothSocket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                        socket.connect()
                        pollLoop(socket.inputStream, socket.outputStream)
                        socket.close()
                    }
                } catch (_: Exception) {
                    HudData.state.value = HudData.state.value.copy(obdConnected = false)
                }
                delay(4000)
            }
        }
    }

    private suspend fun pollLoop(input: InputStream, output: OutputStream) {
        sendCmd(input, output, "ATZ")
        sendCmd(input, output, "ATE0")
        sendCmd(input, output, "ATSP0")
        var slowTick = 0
        var lastThrottle: Int? = null
        var lastLoad: Int? = null
        var lastIntake: Int? = null

        while (currentCoroutineContext().isActive) {
            if (pendingDtcClear) {
                pendingDtcClear = false
                sendCmd(input, output, "04")
                HudData.updateDtc(emptyList(), "DTC CLEARED")
            }
            if (pendingDtcScan) {
                pendingDtcScan = false
                val dtcRaw = sendCmd(input, output, "03")
                val codes = parseDtcs(dtcRaw)
                HudData.updateDtc(codes, if (codes.isEmpty()) "0 FAULTS FOUND" else "${codes.size} FAULT(S)")
            }

            val rpm = parseTwoByte(sendCmd(input, output, "010C"), "410C")?.div(4)
            val temp = parseOneByte(sendCmd(input, output, "0105"), "4105")?.minus(40)
            val spd = parseOneByte(sendCmd(input, output, "010D"), "410D")
            val volts = sendCmd(input, output, "ATRV").replace("V", "", ignoreCase = true).trim().toDoubleOrNull() ?: 0.0

            if (slowTick % 4 == 0) {
                lastThrottle = parseOneByte(sendCmd(input, output, "0111"), "4111")?.let { (it * 100) / 255 }
                lastLoad = parseOneByte(sendCmd(input, output, "0104"), "4104")?.let { (it * 100) / 255 }
                lastIntake = parseOneByte(sendCmd(input, output, "010F"), "410F")?.minus(40)
            }
            slowTick++

            if (rpm != null) {
                HudData.updateObd(rpm, temp ?: 0, spd ?: 0, volts, lastThrottle, lastLoad, lastIntake)
            }
            delay(150)
        }
    }

    private fun sendCmd(input: InputStream, output: OutputStream, cmd: String): String {
        output.write("$cmd\r".toByteArray())
        output.flush()
        val sb = StringBuilder()
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < 500) {
            if (input.available() > 0) {
                val c = input.read().toChar()
                if (c == '>') break
                sb.append(c)
            }
        }
        return sb.toString().replace("\r", "").replace("\n", "").trim()
    }

    private fun parseOneByte(hex: String, header: String): Int? {
        val clean = hex.replace(" ", "")
        val idx = clean.indexOf(header)
        if (idx == -1 || clean.length < idx + 6) return null
        return clean.substring(idx + 4, idx + 6).toIntOrNull(16)
    }

    private fun parseTwoByte(hex: String, header: String): Int? {
        val clean = hex.replace(" ", "")
        val idx = clean.indexOf(header)
        if (idx == -1 || clean.length < idx + 8) return null
        val a = clean.substring(idx + 4, idx + 6).toIntOrNull(16) ?: return null
        val b = clean.substring(idx + 6, idx + 8).toIntOrNull(16) ?: return null
        return (a * 256) + b
    }

    private fun parseDtcs(hex: String): List<String> {
        val clean = hex.replace(" ", "")
        val idx = clean.indexOf("43")
        if (idx == -1) return emptyList()
        val body = clean.substring(idx + 2)
        val prefixes = charArrayOf('P', 'C', 'B', 'U')
        val out = mutableListOf<String>()
        var i = 0
        while (i + 3 < body.length) {
            val chunk = body.substring(i, i + 4)
            i += 4
            if (chunk == "0000") continue
            val firstNibble = chunk[0].digitToIntOrNull(16) ?: continue
            val letter = prefixes[(firstNibble shr 2) and 0x3]
            val secondDigit = firstNibble and 0x3
            out.add("$letter$secondDigit${chunk.substring(1)}")
        }
        return out
    }
}