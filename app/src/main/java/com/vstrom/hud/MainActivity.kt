package com.vstrom.hud

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TouringSettings.load(this)
        applyRotationMode(TouringSettings.rotationMode)
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        setContentView(root)
        ZukiHudBinder.bind(this)
    }

    fun applyRotationMode(mode: Int) {
        requestedOrientation = when (mode % 4) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            2 -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            3 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (SuzukiBlePoller.hasRequiredPermissions(this)) {
            SuzukiBlePoller.init(this)
            SuzukiBlePoller.startScan(this, autoConnectIfSaved = true)
        }
    }
}