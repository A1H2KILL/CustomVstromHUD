package com.vstrom.hud

import android.annotation.SuppressLint
import android.app.Activity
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
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object ZukiHudBinder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val uiHandler = Handler(Looper.getMainLooper())
    private var stateCollectJob: Job? = null

    private fun applyBrightness(activity: Activity, mode: Int, ambientLux: Float? = null) {
        val lp = activity.window.attributes
        when (mode % 3) {
            1 -> lp.screenBrightness = 0.55f
            2 -> lp.screenBrightness = 1.0f
            else -> {
                lp.screenBrightness = if (ambientLux != null) {
                    when {
                        ambientLux > 3000f -> 1.0f
                        ambientLux > 400f -> 0.72f
                        ambientLux < 30f -> 0.25f
                        else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    }
                } else {
                    WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
            }
        }
        activity.window.attributes = lp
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
        TouringSettings.load(activity)
        MaintenanceAndTripManager.loadBestTimes(activity)

        try {
            if (Build.VERSION.SDK_INT >= 27) {
                activity.setShowWhenLocked(true)
                activity.setTurnScreenOn(true)
            }
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } catch (_: Exception) {}

        applyBrightness(activity, TouringSettings.brightnessMode)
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

            // Minimal 3-pill top HUD bar (uncluttered cockpit)
            val topBar = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(12, 8, 12, 4)
            }

            val zukiPill = makePill(activity, "ZUKI SCAN...", 0xFF38BDF8.toInt())
            val themePill = makePill(activity, cockpitView.currentTheme.label, 0xFFE2E8F0.toInt())
            val menuPill = makePill(activity, "MENU ☰", 0xFF00E5FF.toInt())

            topBar.addView(zukiPill)
            topBar.addView(themePill)
            topBar.addView(menuPill)

            val barLp = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            )
            content.addView(topBar, barLp)

            // 5-Tab Automotive Command Center Overlay
            val menuOverlay = TouringMenuOverlay(
                activity = activity,
                cockpitView = cockpitView,
                onBrightnessChanged = { mode -> applyBrightness(activity, mode) },
                onClosed = {
                    cockpitView.setRenderPaused(false)
                    cockpitView.requestFocus()
                }
            )
            content.addView(
                menuOverlay,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )

            // USB Ignition Off sleep countdown banner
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

            cockpitView.onThemeCycled = { t -> themePill.text = t.label }
            cockpitView.onAmbientLuxChanged = { lux ->
                if (TouringSettings.brightnessMode % 3 == 0 && sleepBanner.visibility != View.VISIBLE) {
                    applyBrightness(activity, 0, lux)
                }
            }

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
                        menuOverlay.visibility = View.GONE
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
                    applyBrightness(activity, TouringSettings.brightnessMode)
                    if (menuOverlay.visibility != View.VISIBLE) {
                        cockpitView.setRenderPaused(false)
                    }
                    SuzukiBlePoller.exitUsbSleepMode(activity)
                }
            }

            sleepBanner.setOnClickListener { cancelUsbSleep(resumeNow = false) }

            val usbPowerReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val action = intent?.action ?: return
                    if (!TouringSettings.usbSleepEnabled) return

                    if (action == Intent.ACTION_POWER_DISCONNECTED) {
                        uiHandler.removeCallbacks(sleepTick)
                        sleepCountdown = TouringSettings.usbSleepDelaySec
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

            menuPill.setOnClickListener {
                cockpitView.setRenderPaused(true)
                menuOverlay.showMenu()
            }

            val lifecycleCb = object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(a: Activity) {
                    if (a === activity && !inUsbSleep) {
                        if (menuOverlay.visibility != View.VISIBLE) {
                            cockpitView.setRenderPaused(false)
                        }
                        SuzukiBlePoller.resumeSensors(activity)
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
                        stateCollectJob?.cancel()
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

            stateCollectJob?.cancel()
            stateCollectJob = scope.launch {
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

    private fun makePill(activity: Activity, label: String, color: Int): TextView {
        return TextView(activity).apply {
            text = label
            textSize = 11f
            setTextColor(color)
            setPadding(18, 9, 18, 9)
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