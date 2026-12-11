package com.vstrom.hud

import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Build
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
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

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
                setPadding(18, 12, 18, 8)
            }

            val zukiPill = makePill(activity, "ZUKI SCAN...", 0xFF38BDF8.toInt())
            val themePill = makePill(activity, "THEME: " + cockpitView.currentTheme.label, 0xFFE2E8F0.toInt())
            val demoPill = makePill(activity, "DEMO: OFF", 0xFF94A3B8.toInt())
            val otaPill = makePill(activity, "OTA", 0xFF94A3B8.toInt())

            topBar.addView(zukiPill)
            topBar.addView(themePill)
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
                themePill.text = "THEME: " + next.label
            }

            demoPill.setOnClickListener {
                val nextDemo = !cockpitView.demoMode
                cockpitView.demoMode = nextDemo
                demoPill.text = if (nextDemo) "DEMO: ON" else "DEMO: OFF"
                demoPill.setTextColor(if (nextDemo) 0xFF10B981.toInt() else 0xFF94A3B8.toInt())
            }

            otaPill.setOnClickListener {
                OtaUpdater.checkForUpdates(activity, manual = true)
            }

            scope.launch {
                SuzukiBlePoller.state.collect { bleState ->
                    when (bleState) {
                        is ClusterBleState.Idle -> {
                            zukiPill.text = "ZUKI IDLE - TAP"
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
                            zukiPill.text = "LINKING " + bleState.name + "..."
                            zukiPill.setTextColor(0xFFF59E0B.toInt())
                        }
                        is ClusterBleState.Connected -> {
                            zukiPill.text = "ZUKI LIVE - " + bleState.name
                            zukiPill.setTextColor(0xFF10B981.toInt())
                        }
                        is ClusterBleState.Error -> {
                            zukiPill.text = bleState.message + " - TAP"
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
            setPadding(22, 10, 22, 10)
            background = GradientDrawable().apply {
                setColor(0xDD0B1220.toInt())
                cornerRadius = 36f
                setStroke(2, 0xFF334155.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = 14
            }
        }
    }
}