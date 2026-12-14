package com.vstrom.hud

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object ZukiHudBinder {
    private const val PREFS_NAME = "vstrom_cockpit_prefs"
    private const val KEY_BRT_MODE = "brightness_mode"
    private const val KEY_USB_IGN_SLEEP = "usb_ignition_sleep"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val uiHandler = Handler(Looper.getMainLooper())

    private fun applyBrightness(activity: Activity, mode: Int, ambientLux: Float? = null): String {
        val lp = activity.window.attributes
        val label = when (mode % 3) {
            1 -> {
                lp.screenBrightness = 0.55f
                "BRT: 55%"
            }
            2 -> {
                lp.screenBrightness = 1.0f
                "BRT: 100%"
            }
            else -> {
                if (ambientLux != null) {
                    lp.screenBrightness = when {
                        ambientLux > 3000f -> 1.0f
                        ambientLux > 400f -> 0.72f
                        ambientLux < 30f -> 0.25f
                        else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    }
                } else {
                    lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
                "BRT: AUTO"
            }
        }
        activity.window.attributes = lp
        return label
    }

    fun requestMissingPermissions(activity: Activity) {
        val perms = mutableListOf(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= 31) {
            perms.add("android.permission.BLUETOOTH_SCAN")
            perms.add("android.permission.BLUETOOTH_CONNECT")
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(activity, missing.toTypedArray(), 9001)
        } else {
            SuzukiBlePoller.init(activity)
            SuzukiBlePoller.startScan(activity, autoConnectIfSaved = true)
        }
    }

    @SuppressLint("InvalidWakeLockTag")
    fun bind(activity: Activity) {
        try {
            if (Build.VERSION.SDK_INT >= 27) {
                activity.setShowWhenLocked(true)
                activity.setTurnScreenOn(true)
            }
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } catch (_: Exception) {}

        val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        var brtMode = prefs.getInt(KEY_BRT_MODE, 0)
        val initialBrtLabel = applyBrightness(activity, brtMode)

        requestMissingPermissions(activity)
        ThermalAlertManager.init(activity)
        OtaUpdater.checkForUpdates(activity, manual = false)

        val root = activity.window.decorView
        root.post {
            val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return@post

            val cockpitView = RealDashCockpitView(activity)
            content.removeAllViews()
            content.addView(
                cockpitView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            cockpitView.requestFocus()

            val topBar = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(10, 8, 10, 4)
            }

            val zukiPill = makePill(activity, "ZUKI SCAN...", 0xFF38BDF8.toInt())
            val themePill = makePill(activity, cockpitView.currentTheme.label, 0xFFE2E8F0.toInt())
            val navPill = makePill(activity, "NAV", 0xFF94A3B8.toInt())
            val hubPill = makePill(activity, "HUB", 0xFF38BDF8.toInt())
            val brtPill = makePill(activity, initialBrtLabel, 0xFFF59E0B.toInt())
            val otaPill = makePill(activity, "OTA", 0xFF94A3B8.toInt())

            topBar.addView(zukiPill)
            topBar.addView(themePill)
            topBar.addView(navPill)
            topBar.addView(hubPill)
            topBar.addView(brtPill)
            topBar.addView(otaPill)

            val barLp = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            )
            content.addView(topBar, barLp)

            // USB Ignition Off sleep banner (hidden unless key-off triggers countdown)
            val sleepBanner = TextView(activity).apply {
                visibility = View.GONE
                textSize = 13f
                setTextColor(Color.WHITE)
                setPadding(28, 14, 28, 14)
                background = GradientDrawable().apply {
                    setColor(0xEE7F1D1D.toInt())
                    cornerRadius = 28f
                    setStroke(3, 0xFFEF4444.toInt())
                }
            }
            val sleepLp = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = 28 }
            content.addView(sleepBanner, sleepLp)

            fun refreshNavPill() {
                val perm = MapsNavState.isListenerEnabled(activity)
                val on = MapsNavState.isForwardingEnabled(activity)
                when {
                    !perm -> {
                        navPill.text = "NAV: GRANT"
                        navPill.setTextColor(0xFFF59E0B.toInt())
                    }
                    on -> {
                        navPill.text = "NAV: ON"
                        navPill.setTextColor(0xFF10B981.toInt())
                    }
                    else -> {
                        navPill.text = "NAV: OFF"
                        navPill.setTextColor(0xFF94A3B8.toInt())
                    }
                }
            }
            refreshNavPill()

            cockpitView.onThemeCycled = { t -> themePill.text = t.label }
            cockpitView.onAmbientLuxChanged = { lux ->
                if (brtMode % 3 == 0 && sleepBanner.visibility != View.VISIBLE) {
                    applyBrightness(activity, 0, lux)
                }
            }

            // USB Ignition Auto-Sleep countdown logic
            var sleepCountdown = 0
            var inUsbSleep = false

            val sleepTick = object : Runnable {
                override fun run() {
                    if (sleepCountdown > 0) {
                        sleepBanner.text = "IGNITION OFF  •  SLEEPING IN " + sleepCountdown + "s  (TAP TO CANCEL)"
                        sleepBanner.visibility = View.VISIBLE
                        sleepCountdown--
                        uiHandler.postDelayed(this, 1000L)
                    } else {
                        sleepBanner.visibility = View.GONE
                        inUsbSleep = true
                        cockpitView.setRenderPaused(true)
                        SuzukiBlePoller.enterUsbSleepMode()
                        try {
                            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            val lp = activity.window.attributes
                            lp.screenBrightness = 0.01f
                            activity.window.attributes = lp
                        } catch (_: Exception) {}
                    }
                }
            }

            fun cancelUsbSleep(resumeNow: Boolean) {
                uiHandler.removeCallbacks(sleepTick)
                sleepCountdown = 0
                sleepBanner.visibility = View.GONE
                if (inUsbSleep || resumeNow) {
                    inUsbSleep = false
                    try {
                        @Suppress("DEPRECATION")
                        val pm = activity.getSystemService(Context.POWER_SERVICE) as? PowerManager
                        @Suppress("DEPRECATION")
                        val wl = pm?.newWakeLock(
                            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                            "VStromHUD:IgnitionWake"
                        )
                        wl?.acquire(2500L)
                        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } catch (_: Exception) {}
                    applyBrightness(activity, brtMode)
                    cockpitView.setRenderPaused(false)
                    SuzukiBlePoller.exitUsbSleepMode(activity)
                }
            }

            sleepBanner.setOnClickListener { cancelUsbSleep(resumeNow = false) }

            val usbPowerReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val action = intent?.action ?: return
                    val usbEnabled = prefs.getBoolean(KEY_USB_IGN_SLEEP, true)
                    if (!usbEnabled) return

                    if (action == Intent.ACTION_POWER_DISCONNECTED) {
                        uiHandler.removeCallbacks(sleepTick)
                        sleepCountdown = 8
                        uiHandler.post(sleepTick)
                    } else if (action == Intent.ACTION_POWER_CONNECTED) {
                        cancelUsbSleep(resumeNow = true)
                    }
                }
            }

            val usbFilter = IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                activity.registerReceiver(usbPowerReceiver, usbFilter, Context.RECEIVER_EXPORTED)
            } else {
                activity.registerReceiver(usbPowerReceiver, usbFilter)
            }

            zukiPill.setOnClickListener {
                if (!SuzukiBlePoller.hasRequiredPermissions(activity)) {
                    requestMissingPermissions(activity)
                } else {
                    SuzukiBlePoller.onHudPillTapped(activity)
                }
            }

            themePill.setOnClickListener {
                val next = cockpitView.cycleTheme()
                themePill.text = next.label
            }

            navPill.setOnClickListener {
                if (!MapsNavState.isListenerEnabled(activity)) {
                    Toast.makeText(activity, "Enable VStrom HUD in Notification Access for Google Maps T-to-T", Toast.LENGTH_LONG).show()
                    MapsNavState.openListenerSettings(activity)
                } else {
                    val nextOn = !MapsNavState.isForwardingEnabled(activity)
                    MapsNavState.setForwardingEnabled(activity, nextOn)
                    refreshNavPill()
                }
            }

            hubPill.setOnClickListener {
                showTouringHubDialog(activity, prefs, cockpitView)
            }

            brtPill.setOnClickListener {
                brtMode = (brtMode + 1) % 3
                prefs.edit().putInt(KEY_BRT_MODE, brtMode).apply()
                brtPill.text = applyBrightness(activity, brtMode)
            }

            otaPill.setOnClickListener {
                OtaUpdater.checkForUpdates(activity, manual = true)
            }

            val lifecycleCb = object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(a: Activity) {
                    if (a === activity) {
                        refreshNavPill()
                        if (!inUsbSleep) {
                            cockpitView.setRenderPaused(false)
                            SuzukiBlePoller.resumeSensors(activity)
                        }
                    }
                }
                override fun onActivityPaused(a: Activity) {
                    if (a === activity) {
                        cockpitView.setRenderPaused(true)
                        SuzukiBlePoller.pauseSensors()
                    }
                }
                override fun onActivityDestroyed(a: Activity) {
                    if (a === activity) {
                        uiHandler.removeCallbacks(sleepTick)
                        try { activity.unregisterReceiver(usbPowerReceiver) } catch (_: Exception) {}
                        activity.application.unregisterActivityLifecycleCallbacks(this)
                    }
                }
                override fun onActivityCreated(a: Activity, savedInstanceState: Bundle?) {}
                override fun onActivityStarted(a: Activity) {}
                override fun onActivityStopped(a: Activity) {}
                override fun onActivitySaveInstanceState(a: Activity, outState: Bundle) {}
            }
            activity.application.registerActivityLifecycleCallbacks(lifecycleCb)

            scope.launch {
                SuzukiBlePoller.state.collect { bleState ->
                    when (bleState) {
                        is ClusterBleState.Idle -> {
                            zukiPill.text = "ZUKI IDLE"
                            zukiPill.setTextColor(0xFF94A3B8.toInt())
                        }
                        is ClusterBleState.Scanning -> {
                            zukiPill.text = "ZUKI SCAN..."
                            zukiPill.setTextColor(0xFF38BDF8.toInt())
                        }
                        is ClusterBleState.Available -> {
                            zukiPill.text = bleState.name + " - TAP"
                            zukiPill.setTextColor(0xFFF59E0B.toInt())
                        }
                        is ClusterBleState.Connecting -> {
                            zukiPill.text = "LINKING " + bleState.name
                            zukiPill.setTextColor(0xFFF59E0B.toInt())
                        }
                        is ClusterBleState.Connected -> {
                            zukiPill.text = "LIVE " + bleState.name
                            zukiPill.setTextColor(0xFF10B981.toInt())
                        }
                        is ClusterBleState.Error -> {
                            zukiPill.text = bleState.message
                            zukiPill.setTextColor(0xFFEF4444.toInt())
                        }
                    }
                }
            }
        }
    }

    private fun showTouringHubDialog(
        activity: Activity,
        prefs: android.content.SharedPreferences,
        cockpitView: RealDashCockpitView
    ) {
        val usbOn = prefs.getBoolean(KEY_USB_IGN_SLEEP, true)
        val gpsOn = SuzukiBlePoller.isGpsEnabled(activity)
        val audioOn = ThermalAlertManager.isEnabled(activity)
        val demoOn = cockpitView.demoMode

        val options = arrayOf(
            "Ride Tracker & Export GPX/CSV",
            "Maintenance Tracker (Reset Chain / Oil / Filter)",
            "USB Ignition Auto-Sleep: " + (if (usbOn) "ON" else "OFF"),
            "GPS Speed Assist: " + (if (gpsOn) "ON" else "OFF"),
            "Intercom Thermal/Fuel Alerts: " + (if (audioOn) "ON" else "OFF"),
            "Test Voice Telemetry Readout",
            "Demo Mode: " + (if (demoOn) "ON" else "OFF")
        )

        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("V-Strom Touring Hub")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showRideTrackerDialog(activity)
                    1 -> showMaintenanceDialog(activity)
                    2 -> {
                        val next = !usbOn
                        prefs.edit().putBoolean(KEY_USB_IGN_SLEEP, next).apply()
                        Toast.makeText(activity, "USB Ignition Sleep: " + (if (next) "ON" else "OFF"), Toast.LENGTH_SHORT).show()
                    }
                    3 -> {
                        val next = !gpsOn
                        SuzukiBlePoller.setGpsEnabled(activity, next)
                        Toast.makeText(activity, "GPS Speed Assist: " + (if (next) "ON" else "OFF"), Toast.LENGTH_SHORT).show()
                    }
                    4 -> {
                        val next = !audioOn
                        ThermalAlertManager.setEnabled(activity, next)
                        Toast.makeText(activity, "Audio Alerts: " + (if (next) "ON" else "OFF"), Toast.LENGTH_SHORT).show()
                    }
                    5 -> {
                        val snap = cockpitView.getDisplaySnapshot()
                        ThermalAlertManager.speakStatusSummary(activity, snap.first, snap.second, snap.third)
                    }
                    6 -> {
                        cockpitView.demoMode = !demoOn
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showRideTrackerDialog(activity: Activity) {
        val msg = "CURRENT RIDE:\n" + MaintenanceAndTripManager.getRideSummaryLine() +
            "\n\nRECENT RIDES:\n" + MaintenanceAndTripManager.getRideHistory(activity)

        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Ride Tracker")
            .setMessage(msg)
            .setPositiveButton("Export GPX/CSV") { _, _ ->
                val res = MaintenanceAndTripManager.exportRideLogs(activity)
                Toast.makeText(activity, res, Toast.LENGTH_LONG).show()
            }
            .setNeutralButton("Save & Reset") { _, _ ->
                MaintenanceAndTripManager.resetSession(activity, saveHistoryFirst = true)
                Toast.makeText(activity, "Ride saved & counter reset", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showMaintenanceDialog(activity: Activity) {
        val odo = if (SuzukiBlePoller.liveOdoKm > 0) SuzukiBlePoller.liveOdoKm else MaintenanceAndTripManager.lastKnownOdoKm
        val items = MaintenanceAndTripManager.getMaintenanceStatus(activity, odo)
        val labels = items.map { st ->
            val remTxt = if (st.remainingKm <= 0) "OVERDUE by " + (-st.remainingKm) + " km" else st.remainingKm.toString() + " km left"
            st.label + " (" + st.intervalKm + " km) — " + remTxt
        }.toTypedArray()

        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Maintenance (ODO: " + odo + " km)\nTap an item to mark serviced")
            .setItems(labels) { _, idx ->
                val chosen = items[idx]
                MaintenanceAndTripManager.markServiced(activity, chosen.key, odo)
                Toast.makeText(activity, chosen.label + " reset at " + odo + " km", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun makePill(activity: Activity, label: String, color: Int): TextView {
        return TextView(activity).apply {
            text = label
            textSize = 10.5f
            setTextColor(color)
            setPadding(16, 8, 16, 8)
            background = GradientDrawable().apply {
                setColor(0xDD080D18.toInt())
                cornerRadius = 32f
                setStroke(2, 0xFF334155.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = 10
            }
        }
    }
}