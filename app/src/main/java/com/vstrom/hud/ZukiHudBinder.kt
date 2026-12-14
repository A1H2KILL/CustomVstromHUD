package com.vstrom.hud

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object ZukiHudBinder {
    private const val PREFS_NAME = "vstrom_cockpit_prefs"
    private const val KEY_BRT_MODE = "brightness_mode"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private fun applyBrightness(activity: Activity, mode: Int): String {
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
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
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

            val topBar = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(12, 10, 12, 6)
            }

            val zukiPill = makePill(activity, "ZUKI SCAN...", 0xFF38BDF8.toInt())
            val themePill = makePill(activity, cockpitView.currentTheme.label, 0xFFE2E8F0.toInt())
            val gpsOnInit = SuzukiBlePoller.isGpsEnabled(activity)
            val gpsPill = makePill(
                activity,
                if (gpsOnInit) "GPS: ON" else "GPS: OFF",
                if (gpsOnInit) 0xFF10B981.toInt() else 0xFF94A3B8.toInt()
            )
            val brtPill = makePill(activity, initialBrtLabel, 0xFFF59E0B.toInt())
            val demoPill = makePill(activity, "DEMO", 0xFF94A3B8.toInt())
            val otaPill = makePill(activity, "OTA", 0xFF94A3B8.toInt())

            topBar.addView(zukiPill)
            topBar.addView(themePill)
            topBar.addView(gpsPill)
            topBar.addView(brtPill)
            topBar.addView(demoPill)
            topBar.addView(otaPill)

            val barLp = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            )
            content.addView(topBar, barLp)

            zukiPill.setOnClickListener {
                if (!SuzukiBlePoller.hasRequiredPermissions(activity)) {
                    requestMissingPermissions(activity)
                } else {
                    SuzukiBlePoller.onHudPillTapped(activity)
                }
            }
            zukiPill.setOnLongClickListener {
                OtaUpdater.checkForUpdates(activity, manual = true)
                true
            }

            themePill.setOnClickListener {
                val next = cockpitView.cycleTheme()
                themePill.text = next.label
            }

            gpsPill.setOnClickListener {
                val nextGps = !SuzukiBlePoller.isGpsEnabled(activity)
                SuzukiBlePoller.setGpsEnabled(activity, nextGps)
                gpsPill.text = if (nextGps) "GPS: ON" else "GPS: OFF"
                gpsPill.setTextColor(if (nextGps) 0xFF10B981.toInt() else 0xFF94A3B8.toInt())
            }

            brtPill.setOnClickListener {
                brtMode = (brtMode + 1) % 3
                prefs.edit().putInt(KEY_BRT_MODE, brtMode).apply()
                brtPill.text = applyBrightness(activity, brtMode)
            }

            demoPill.setOnClickListener {
                val nextDemo = !cockpitView.demoMode
                cockpitView.demoMode = nextDemo
                demoPill.setTextColor(if (nextDemo) 0xFF10B981.toInt() else 0xFF94A3B8.toInt())
            }

            otaPill.setOnClickListener {
                OtaUpdater.checkForUpdates(activity, manual = true)
            }

            // Pause rendering, accelerometer, and GPS automatically whenever app leaves foreground
            val lifecycleCb = object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(a: Activity) {
                    if (a === activity) {
                        cockpitView.setRenderPaused(false)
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