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
        while (currentCoroutineContext().isActive) {
            val rpmRaw = sendCmd(input, output, "010C")
            val tempRaw = sendCmd(input, output, "0105")
            val spdRaw = sendCmd(input, output, "010D")
            val voltRaw = sendCmd(input, output, "ATRV")

            val rpm = parseRpm(rpmRaw)
            val temp = parseTemp(tempRaw)
            val spd = parseSpeed(spdRaw)
            val volts = voltRaw.replace("V", "", ignoreCase = true).trim().toDoubleOrNull() ?: 0.0

            if (rpm != null) {
                HudData.updateObd(rpm, temp ?: 0, spd ?: 0, volts)
            }
            delay(180)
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

    private fun parseRpm(hex: String): Int? {
        val clean = hex.replace(" ", "")
        val idx = clean.indexOf("410C")
        if (idx == -1 || clean.length < idx + 8) return null
        val a = clean.substring(idx + 4, idx + 6).toIntOrNull(16) ?: return null
        val b = clean.substring(idx + 6, idx + 8).toIntOrNull(16) ?: return null
        return ((a * 256) + b) / 4
    }

    private fun parseTemp(hex: String): Int? {
        val clean = hex.replace(" ", "")
        val idx = clean.indexOf("4105")
        if (idx == -1 || clean.length < idx + 6) return null
        val a = clean.substring(idx + 4, idx + 6).toIntOrNull(16) ?: return null
        return a - 40
    }

    private fun parseSpeed(hex: String): Int? {
        val clean = hex.replace(" ", "")
        val idx = clean.indexOf("410D")
        if (idx == -1 || clean.length < idx + 6) return null
        return clean.substring(idx + 4, idx + 6).toIntOrNull(16)
    }
}