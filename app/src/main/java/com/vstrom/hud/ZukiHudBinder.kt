package com.vstrom.hud

import android.app.Activity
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
import kotlinx.coroutines.launch

object ZukiHudBinder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun bind(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 27) {
            activity.setShowWhenLocked(true)
            activity.setTurnScreenOn(true)
        }
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        SuzukiBlePoller.init(activity)
        OtaUpdater.checkForUpdates(activity, manual = false)
        SuzukiBlePoller.startScan(activity, autoConnectIfSaved = true)

        val root = activity.window.decorView
        root.post {
            val pill = findZukiTextView(root) ?: createOverlayPill(activity)
            pill.setOnClickListener { SuzukiBlePoller.onHudPillTapped(activity) }
            pill.setOnLongClickListener { OtaUpdater.checkForUpdates(activity, manual = true); true }

            scope.launch {
                SuzukiBlePoller.state.collect { bleState ->
                    pill.setOnClickListener { SuzukiBlePoller.onHudPillTapped(activity) }
            pill.setOnLongClickListener { OtaUpdater.checkForUpdates(activity, manual = true); true }
                    when (bleState) {
                        is ClusterBleState.Idle -> {
                            pill.text = "ZUKI IDLE - TAP"
                            pill.setTextColor(0xFF94A3B8.toInt())
                        }
                        is ClusterBleState.Scanning -> {
                            pill.text = "ZUKI SCAN..."
                            pill.setTextColor(0xFF38BDF8.toInt())
                        }
                        is ClusterBleState.Available -> {
                            pill.text = bleState.name + " - TAP"
                            pill.setTextColor(0xFFF59E0B.toInt())
                        }
                        is ClusterBleState.Connecting -> {
                            pill.text = "LINKING " + bleState.name + "..."
                            pill.setTextColor(0xFFF59E0B.toInt())
                        }
                        is ClusterBleState.Connected -> {
                            pill.text = "ZUKI LIVE - " + bleState.name
                            pill.setTextColor(0xFF10B981.toInt())
                        }
                        is ClusterBleState.Error -> {
                            pill.text = bleState.message + " - TAP"
                            pill.setTextColor(0xFFEF4444.toInt())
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