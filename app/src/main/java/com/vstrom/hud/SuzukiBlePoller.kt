package com.vstrom.hud

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.os.Build
import kotlinx.coroutines.*
import java.util.UUID

object SuzukiBlePoller {
    private val SERVICE_UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
    private val WRITE_UUID   = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
    private val NOTIFY_UUID  = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
    private val CCCD_UUID    = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var heartbeatJob: Job? = null
    private var scanning = false

    @SuppressLint("MissingPermission")
    fun start(context: Context, scope: CoroutineScope) {
        if (gatt != null || scanning) return
        val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val adapter = mgr.adapter ?: return
        if (!adapter.isEnabled) return

        // Check already-bonded Suzuki cluster first
        val bonded = adapter.bondedDevices?.firstOrNull { dev ->
            val n = dev.name?.uppercase().orEmpty()
            n.contains("SUZUKI") || n.contains("VSTROM") || n.contains("RIDE") || n.contains("SX")
        }
        if (bonded != null) {
            connectDevice(context.applicationContext, bonded, scope)
            return
        }

        // Otherwise scan BLE for the Suzuki cluster
        val scanner = adapter.bluetoothLeScanner ?: return
        scanning = true
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val dev = result.device ?: return
                val name = (dev.name ?: result.scanRecord?.deviceName).orEmpty().uppercase()
                val hasService = result.scanRecord?.serviceUuids?.any { it.uuid == SERVICE_UUID } == true
                if (hasService || name.contains("SUZUKI") || name.contains("VSTROM") || name.contains("RIDE")) {
                    scanning = false
                    scanner.stopScan(this)
                    connectDevice(context.applicationContext, dev, scope)
                }
            }
        }
        scanner.startScan(callback)
        scope.launch {
            delay(15000)
            if (scanning) {
                scanning = false
                try { scanner.stopScan(callback) } catch (_: Exception) {}
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectDevice(context: Context, device: BluetoothDevice, scope: CoroutineScope) {
        gatt = device.connectGatt(context, true, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    g.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    heartbeatJob?.cancel()
                    writeChar = null
                    HudData.onBleDisconnected()
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) return
                val svc = g.getService(SERVICE_UUID) ?: return
                writeChar = svc.getCharacteristic(WRITE_UUID)
                val notify = svc.getCharacteristic(NOTIFY_UUID) ?: return
                g.setCharacteristicNotification(notify, true)
                val desc = notify.getDescriptor(CCCD_UUID)
                if (desc != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        g.writeDescriptor(desc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    } else {
                        @Suppress("DEPRECATION")
                        desc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        g.writeDescriptor(desc)
                    }
                }
            }

            override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                // Send 0xA536 Rider Identity handshake to wake cluster telemetry
                sendFrame(g, buildIdentityFrame("VSTROM HUD"))
                heartbeatJob?.cancel()
                heartbeatJob = scope.launch(Dispatchers.IO) {
                    while (isActive) {
                        delay(1000)
                        sendFrame(g, buildHeartbeatFrame())
                    }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION")
                val data = characteristic.value ?: return
                parseClusterPacket(data)
            }

            override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
                parseClusterPacket(value)
            }
        }, BluetoothDevice.TRANSPORT_LE)
    }

    @SuppressLint("MissingPermission")
    private fun sendFrame(g: BluetoothGatt, frame: ByteArray) {
        val ch = writeChar ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(ch, frame, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
        } else {
            @Suppress("DEPRECATION")
            ch.value = frame
            ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            @Suppress("DEPRECATION")
            g.writeCharacteristic(ch)
        }
    }

    private fun finalizeFrame(buf: ByteArray): ByteArray {
        var sum = 0
        for (i in 1..27) sum += (buf[i].toInt() and 0xFF)
        buf[28] = (sum and 0xFF).toByte()
        buf[29] = 0x7F.toByte()
        return buf
    }

    private fun buildIdentityFrame(riderName: String): ByteArray {
        val buf = ByteArray(30)
        buf[0] = 0xA5.toByte()
        buf[1] = 0x36.toByte()
        val bytes = riderName.toByteArray(Charsets.US_ASCII)
        for (i in bytes.indices.take(16)) buf[2 + i] = bytes[i]
        return finalizeFrame(buf)
    }

    private fun buildHeartbeatFrame(): ByteArray {
        val buf = ByteArray(30)
        buf[0] = 0xA5.toByte()
        buf[1] = 0x33.toByte()
        return finalizeFrame(buf)
    }

    private fun parseClusterPacket(data: ByteArray) {
        if (data.size < 20) return
        val header = data[0].toInt() and 0xFF
        val cmd = data[1].toInt() and 0xFF
        if (header == 0xA5 && cmd == 0x37) {
            val speedKmh = data[3].toInt() and 0xFF
            val fuelBars = (data[4].toInt() and 0x0F).coerceIn(0, 6)
            val rawTemp = data[5].toInt() and 0xFF
            val engineTempC = if (rawTemp > 40) rawTemp - 40 else rawTemp
            val odoKm = (((data[6].toInt() and 0xFF) shl 16) or
                         ((data[7].toInt() and 0xFF) shl 8) or
                         (data[8].toInt() and 0xFF)).toLong()
            HudData.updateClusterBle(speedKmh, engineTempC, fuelBars, odoKm)
        }
    }
}