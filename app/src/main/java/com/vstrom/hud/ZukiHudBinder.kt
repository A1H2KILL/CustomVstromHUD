package com.vstrom.hud

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed class ZukiUiState {
    object Scanning : ZukiUiState()
    data class Available(val device: BluetoothDevice, val name: String) : ZukiUiState()
    data class Connecting(val name: String) : ZukiUiState()
    data class Live(val name: String) : ZukiUiState()
}

@SuppressLint("MissingPermission")
object ZukiBleBridge {
    private val _state = MutableStateFlow<ZukiUiState>(ZukiUiState.Scanning)
    val state: StateFlow<ZukiUiState> = _state.asStateFlow()

    private var lastDevice: BluetoothDevice? = null
    private var lastName: String = "SBM010025770"
    private var hasReceivedPackets = false

    fun onScanResult(result: ScanResult) {
        val dev = result.device ?: return
        val advName = result.scanRecord?.deviceName ?: dev.name ?: return
        if (advName.startsWith("SBM01", ignoreCase = true) || advName.startsWith("SUZUKI", ignoreCase = true)) {
            lastDevice = dev
            lastName = advName
            if (_state.value is ZukiUiState.Scanning) {
                _state.value = ZukiUiState.Available(dev, advName)
            }
        }
    }

    fun prepareAndConnect(device: BluetoothDevice): BluetoothDevice {
        lastDevice = device
        val name = device.name ?: lastName
        lastName = name
        hasReceivedPackets = false
        if (device.bondState != BluetoothDevice.BOND_BONDED) {
            _state.value = ZukiUiState.Connecting("PAIRING " + name)
            try { device.createBond() } catch (_: Exception) {}
        } else {
            _state.value = ZukiUiState.Connecting(name)
        }
        return device
    }

    fun onPacketReceived() {
        if (!hasReceivedPackets) {
            hasReceivedPackets = true
            _state.value = ZukiUiState.Live(lastName)
        }
    }

    fun onIgnitionDetected(device: BluetoothDevice, name: String) {
        lastDevice = device
        lastName = name
        _state.value = ZukiUiState.Connecting(name)
    }

    fun onPillTapped(activity: Activity) {
        val dev = lastDevice
        if (dev != null && dev.bondState != BluetoothDevice.BOND_BONDED) {
            _state.value = ZukiUiState.Connecting("PAIRING " + lastName)
            try { dev.createBond() } catch (_: Exception) {}
        } else {
            hasReceivedPackets = false
            _state.value = ZukiUiState.Scanning
        }

        // Trigger start() whether SuzukiBlePoller is an object or a field on MainActivity
        try {
            val pollerCls = Class.forName("com.vstrom.hud.SuzukiBlePoller")
            var targetObj: Any? = null
            try {
                targetObj = pollerCls.getDeclaredField("INSTANCE").get(null)
            } catch (_: Exception) {
                for (f in activity.javaClass.declaredFields) {
                    if (pollerCls.isAssignableFrom(f.type)) {
                        f.isAccessible = true
                        targetObj = f.get(activity)
                        break
                    }
                }
            }
            if (targetObj != null) {
                val startMethod = pollerCls.methods.firstOrNull { m ->
                    m.name == "start" && m.parameterTypes.size == 1 && Context::class.java.isAssignableFrom(m.parameterTypes[0])
                }
                startMethod?.invoke(targetObj, activity)
            }
        } catch (_: Exception) {}
    }

    fun registerIgnitionScan(context: Context) {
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
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build()
        val filters = listOf(ScanFilter.Builder().setDeviceName("SBM010025770").build())
        try { scanner.startScan(filters, settings, pendingIntent) } catch (_: Exception) {}
    }
}

object ZukiHudBinder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun bind(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 27) {
            activity.setShowWhenLocked(true)
            activity.setTurnScreenOn(true)
        }
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ZukiBleBridge.registerIgnitionScan(activity.applicationContext)

        val root = activity.window.decorView
        root.post {
            val pill = findZukiTextView(root) ?: createOverlayPill(activity)
            pill.setOnClickListener { ZukiBleBridge.onPillTapped(activity) }

            scope.launch {
                ZukiBleBridge.state.collect { ui ->
                    pill.setOnClickListener { ZukiBleBridge.onPillTapped(activity) }
                    when (ui) {
                        is ZukiUiState.Scanning -> {
                            pill.text = "ZUKI SCAN..."
                            pill.setTextColor(0xFF38BDF8.toInt())
                        }
                        is ZukiUiState.Available -> {
                            pill.text = ui.name + " - TAP"
                            pill.setTextColor(0xFFF59E0B.toInt())
                        }
                        is ZukiUiState.Connecting -> {
                            pill.text = ui.name + "..."
                            pill.setTextColor(0xFFF59E0B.toInt())
                        }
                        is ZukiUiState.Live -> {
                            pill.text = "ZUKI LIVE - " + ui.name
                            pill.setTextColor(0xFF10B981.toInt())
                        }
                    }
                }
            }
        }
    }

    private fun findZukiTextView(view: View): TextView? {
        if (view is TextView && view.text.toString().contains("ZUKI", ignoreCase = true)) {
            return view
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findZukiTextView(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun createOverlayPill(activity: Activity): TextView {
        val tv = TextView(activity).apply {
            text = "ZUKI SCAN..."
            textSize = 12f
            setTextColor(0xFF38BDF8.toInt())
            setPadding(28, 12, 28, 12)
            background = GradientDrawable().apply {
                setColor(0xCC0F172A.toInt())
                cornerRadius = 40f
                setStroke(2, 0xFF334155.toInt())
            }
        }
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        ).apply {
            topMargin = 24
            marginEnd = 24
        }
        content?.addView(tv, lp)
        return tv
    }
}