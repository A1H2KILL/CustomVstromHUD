package com.vstrom.hud

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity(), LocationListener {

    private lateinit var hudView: HudCanvasView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ZukiHudBinder.bind(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 1.0f }

        hudView = HudCanvasView(this)
        setContentView(hudView)

        requestPermissionsAndStart()

        lifecycleScope.launch {
            HudData.state.collect { state ->
                hudView.telemetry = state
                hudView.invalidate()
            }
        }
    }

    private fun requestPermissionsAndStart() {
        val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        val missing = perms.filter {
            ActivityCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 101)
        } else {
            startTelemetry()
        }

        val enabledListeners = Settings.Secure.getString(contentResolver, "enabled_notification_listeners").orEmpty()
        if (!enabledListeners.contains(packageName)) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        startTelemetry()
    }

    @SuppressLint("MissingPermission")
    private fun startTelemetry() {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, this)
        }
        Elm327Poller.start(lifecycleScope)
    }

    override fun onLocationChanged(location: Location) {
        if (location.hasSpeed()) {
            val kmh = (location.speed * 3.6f).toInt()
            HudData.updateGpsSpeed(kmh)
        }
    }
}

class HudCanvasView(context: Context) : View(context) {
    var telemetry = TelemetryState()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        canvas.drawColor(Color.parseColor("#07090C"))

        val barLeft = 40f
        val barRight = w - 40f
        val barTop = 65f
        val barBottom = 115f
        paint.color = Color.parseColor("#1E293B")
        canvas.drawRect(barLeft, barTop, barRight, barBottom, paint)

        val rpm = telemetry.rpm ?: 0
        if (telemetry.obdConnected && rpm > 0) {
            val ratio = (rpm / 11000f).coerceIn(0f, 1f)
            paint.color = when {
                rpm >= 9500 -> Color.parseColor("#EF4444")
                rpm >= 8000 -> Color.parseColor("#F59E0B")
                else -> Color.parseColor("#38BDF8")
            }
            canvas.drawRect(barLeft, barTop, barLeft + (barRight - barLeft) * ratio, barBottom, paint)
        }

        paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        paint.textSize = 30f
        paint.color = if (telemetry.obdConnected) Color.parseColor("#38BDF8") else Color.parseColor("#64748B")
        val rpmLabel = if (telemetry.obdConnected) "RPM: $rpm" else "RPM: STANDBY (CONNECT 6-PIN OBD2 ON DEC 15)"
        canvas.drawText(rpmLabel, barLeft, 48f, paint)

        paint.color = Color.WHITE
        paint.textSize = h * 0.44f
        paint.textAlign = Paint.Align.CENTER
        val centerX = if (telemetry.navTitle.isNotEmpty()) w * 0.34f else w * 0.5f
        canvas.drawText(telemetry.speedKmh.toString(), centerX, h * 0.62f, paint)

        paint.textSize = 32f
        paint.color = Color.parseColor("#94A3B8")
        canvas.drawText("KM/H  •  ${telemetry.speedSource}", centerX, h * 0.71f, paint)

        if (telemetry.navTitle.isNotEmpty()) {
            paint.textAlign = Paint.Align.LEFT
            val cardLeft = w * 0.60f
            paint.color = Color.parseColor("#111827")
            canvas.drawRoundRect(cardLeft, h * 0.25f, w - 40f, h * 0.72f, 24f, 24f, paint)

            paint.color = Color.parseColor("#38BDF8")
            paint.textSize = 44f
            canvas.drawText(telemetry.navTitle.take(18), cardLeft + 28f, h * 0.42f, paint)

            paint.color = Color.WHITE
            paint.textSize = 30f
            canvas.drawText(telemetry.navSubtext.take(26), cardLeft + 28f, h * 0.56f, paint)
        }

        paint.textAlign = Paint.Align.LEFT
        paint.textSize = 32f
        val tempStr = telemetry.engineTempC?.let { "$it°C" } ?: "ZUKI BG"
        paint.color = if ((telemetry.engineTempC ?: 0) >= 115) Color.parseColor("#EF4444") else Color.parseColor("#22C55E")
        canvas.drawText("TEMP: $tempStr", 40f, h - 42f, paint)

        paint.textAlign = Paint.Align.RIGHT
        val voltStr = telemetry.batteryVolts?.let { String.format("%.1fV", it) } ?: "SUN RIDE MODE"
        paint.color = Color.parseColor("#38BDF8")
        canvas.drawText("SYS: $voltStr", w - 40f, h - 42f, paint)
    }
}