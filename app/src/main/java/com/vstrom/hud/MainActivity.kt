package com.vstrom.hud

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2

class MainActivity : AppCompatActivity(), LocationListener, SensorEventListener {

    private lateinit var hudView: HudCanvasView
    private lateinit var sensorManager: SensorManager
    private val rotMatrix = FloatArray(9)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableTrueFullscreen()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 1.0f }

        hudView = HudCanvasView(this) { action -> handleHudAction(action) }
        setContentView(hudView)

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        requestPermissionsAndStart()

        lifecycleScope.launch {
            HudData.state.collect { state ->
                hudView.telemetry = state
                hudView.invalidate()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        enableTrueFullscreen()
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        @Suppress("DEPRECATION")
        sensorManager.getDefaultSensor(Sensor.TYPE_ORIENTATION)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
    }

    private fun enableTrueFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun handleHudAction(action: String) {
        when (action) {
            "TAB_0" -> HudData.setTab(0)
            "TAB_1" -> HudData.setTab(1)
            "TAB_2" -> HudData.setTab(2)
            "ZERO_LEAN" -> HudData.calibrateUpright()
            "SCAN_DTC" -> Elm327Poller.pendingDtcScan = true
            "CLEAR_DTC" -> Elm327Poller.pendingDtcClear = true
            "RESET_TRIP" -> HudData.resetTrip()
            "LAUNCH_ZUKI" -> launchPackageOrFallback("com.zuki.nav", Settings.ACTION_BLUETOOTH_SETTINGS)
            "LAUNCH_MAPS" -> launchPackageOrFallback("com.google.android.apps.maps", Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            "LAUNCH_BT" -> startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            "LAUNCH_SETTINGS" -> startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun launchPackageOrFallback(pkg: String, fallbackAction: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent != null) {
            startActivity(intent)
        } else {
            startActivity(Intent(fallbackAction))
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
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 400L, 0f, this)
        }
        Elm327Poller.start(lifecycleScope)
    }

    override fun onLocationChanged(location: Location) {
        if (location.hasSpeed()) {
            HudData.updateGpsSpeed((location.speed * 3.6f).toInt())
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        when (event.sensor.type) {
            Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                val gx = rotMatrix[6]
                val gy = rotMatrix[7]
                val rollDeg = Math.toDegrees(atan2(gy.toDouble(), gx.toDouble())).toFloat()
                HudData.updateRawRoll(rollDeg, gx)
            }
            @Suppress("DEPRECATION")
            Sensor.TYPE_ORIENTATION -> {
                if (event.values.isNotEmpty()) {
                    HudData.updateHeading(event.values[0].toInt())
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}

class HudCanvasView(context: Context, private val onAction: (String) -> Unit) : View(context) {
    var telemetry = TelemetryState()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 28f
    }
    private val hitBoxes = mutableListOf<Pair<RectF, String>>()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) {
            val x = event.x
            val y = event.y
            hitBoxes.firstOrNull { it.first.contains(x, y) }?.let {
                onAction(it.second)
                return true
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        hitBoxes.clear()
        val w = width.toFloat()
        val h = height.toFloat()
        val tabBarH = 74f
        val contentH = h - tabBarH

        canvas.drawColor(Color.parseColor("#07090C"))

        when (telemetry.activeTab) {
            0 -> drawHudTab(canvas, w, contentH)
            1 -> drawObdTab(canvas, w, contentH)
            2 -> drawTripLauncherTab(canvas, w, contentH)
        }

        drawBottomTabBar(canvas, w, h, tabBarH)

        // Pulsing Red Shift Flash when RPM >= 9,500
        val rpm = telemetry.rpm ?: 0
        if (telemetry.obdConnected && rpm >= 9500) {
            val flashOn = (System.currentTimeMillis() / 120L) % 2L == 0L
            if (flashOn) {
                strokePaint.color = Color.parseColor("#EF4444")
                canvas.drawRect(14f, 14f, w - 14f, h - 14f, strokePaint)
            }
            postInvalidateDelayed(120L)
        }
    }

    private fun drawHudTab(canvas: Canvas, w: Float, h: Float) {
        val segments = 36
        val pad = 36f
        val gap = 6f
        val segW = (w - pad * 2 - gap * (segments - 1)) / segments
        val rpm = telemetry.rpm ?: 0
        val activeSegs = if (telemetry.obdConnected) ((rpm / 11000f) * segments).toInt().coerceIn(0, segments) else 0

        for (i in 0 until segments) {
            val left = pad + i * (segW + gap)
            val top = 46f + (if (i > 24) 0f else (24 - i) * 0.45f)
            val bottom = 94f
            paint.color = when {
                i >= activeSegs -> Color.parseColor("#161E29")
                i >= 30 -> Color.parseColor("#EF4444")
                i >= 24 -> Color.parseColor("#F59E0B")
                else -> Color.parseColor("#38BDF8")
            }
            canvas.drawRoundRect(left, top, left + segW, bottom, 4f, 4f, paint)
        }

        paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        paint.textSize = 23f
        paint.textAlign = Paint.Align.LEFT
        paint.color = when {
            !telemetry.obdConnected -> Color.parseColor("#64748B")
            rpm >= 9500 -> Color.parseColor("#EF4444")
            else -> Color.parseColor("#38BDF8")
        }
        val rpmText = when {
            !telemetry.obdConnected -> "RPM STANDBY • DEC 15"
            rpm >= 9500 -> "RPM $rpm • SHIFT!"
            else -> "RPM $rpm"
        }
        canvas.drawText(rpmText, pad, 32f, paint)

        paint.textAlign = Paint.Align.RIGHT
        paint.color = Color.parseColor("#94A3B8")
        canvas.drawText("HDG ${telemetry.headingDeg}° ${cardinal(telemetry.headingDeg)} • MAX ${telemetry.maxSpeedKmh}", w - pad, 32f, paint)

        // Lean Angle Widget + Zero Calibrate Button (Upper Left under RPM bar)
        val lean = telemetry.leanAngleDeg
        val leanBoxL = pad
        val leanBoxT = 112f
        val leanBoxR = 320f
        val leanBoxB = 228f
        paint.color = Color.parseColor("#111827")
        canvas.drawRoundRect(leanBoxL, leanBoxT, leanBoxR, leanBoxB, 14f, 14f, paint)

        val leanStr = when {
            lean < 0 -> "L ${abs(lean)}°"
            lean > 0 -> "R ${lean}°"
            else -> "0°"
        }
        val leanCol = when {
            abs(lean) >= 35 -> Color.parseColor("#EF4444")
            lean < 0 -> Color.parseColor("#38BDF8")
            lean > 0 -> Color.parseColor("#F59E0B")
            else -> Color.WHITE
        }
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = 36f
        paint.color = leanCol
        canvas.drawText("LEAN $leanStr", leanBoxL + 16f, leanBoxT + 46f, paint)

        // Visual Lean Bar (-50° to +50°)
        val barMid = (leanBoxL + leanBoxR) / 2f
        val trackHalf = 115f
        paint.color = Color.parseColor("#1E293B")
        canvas.drawRect(barMid - trackHalf, leanBoxT + 62f, barMid + trackHalf, leanBoxT + 74f, paint)
        val clampedRatio = (lean / 50f).coerceIn(-1f, 1f)
        paint.color = leanCol
        if (clampedRatio < 0f) {
            canvas.drawRect(barMid + trackHalf * clampedRatio, leanBoxT + 62f, barMid, leanBoxT + 74f, paint)
        } else if (clampedRatio > 0f) {
            canvas.drawRect(barMid, leanBoxT + 62f, barMid + trackHalf * clampedRatio, leanBoxT + 74f, paint)
        }

        paint.textSize = 18f
        paint.color = Color.parseColor("#94A3B8")
        canvas.drawText("MAX L ${telemetry.peakLeftDeg}°  |  R ${telemetry.peakRightDeg}°", leanBoxL + 16f, leanBoxB - 14f, paint)

        drawButton(canvas, leanBoxL, leanBoxB + 12f, leanBoxR, leanBoxB + 66f, "ZERO LEAN", Color.parseColor("#1E293B"), Color.parseColor("#38BDF8"), "ZERO_LEAN")

        // Center Speed + Estimated Gear
        val centerX = if (telemetry.navTitle.isNotEmpty()) w * 0.45f else w * 0.56f
        paint.textAlign = Paint.Align.CENTER
        paint.color = Color.WHITE
        paint.textSize = h * 0.48f
        canvas.drawText(telemetry.speedKmh.toString(), centerX, h * 0.63f, paint)

        paint.textSize = 26f
        paint.color = Color.parseColor("#38BDF8")
        val gear = estimateVStromGear(telemetry.speedKmh, telemetry.rpm)
        canvas.drawText("KM/H • ${telemetry.speedSource} • GEAR $gear", centerX, h * 0.72f, paint)

        // Google Maps Turn Banner (Right side when active)
        if (telemetry.navTitle.isNotEmpty()) {
            paint.textAlign = Paint.Align.LEFT
            val cardLeft = w * 0.66f
            paint.color = Color.parseColor("#111827")
            canvas.drawRoundRect(cardLeft, 112f, w - pad, h * 0.73f, 20f, 20f, paint)

            paint.color = Color.parseColor("#38BDF8")
            paint.textSize = 38f
            canvas.drawText(telemetry.navTitle.take(16), cardLeft + 20f, h * 0.38f, paint)

            paint.color = Color.WHITE
            paint.textSize = 24f
            canvas.drawText(telemetry.navSubtext.take(24), cardLeft + 20f, h * 0.54f, paint)
        }

        // Bottom 3 Telemetry Cards
        val cardTop = h * 0.78f
        val cardBottom = h - 14f
        val cardW = (w - pad * 2 - 24f) / 3f

        val tempVal = telemetry.engineTempC?.let { "$it°C" } ?: "ZUKI BG"
        val tempCol = if ((telemetry.engineTempC ?: 0) >= 115) Color.parseColor("#EF4444") else Color.parseColor("#22C55E")
        drawMiniTile(canvas, pad, cardTop, pad + cardW, cardBottom, "ENGINE TEMP", tempVal, tempCol)

        val voltVal = telemetry.batteryVolts?.let { String.format("%.1f V", it) } ?: "14.1V EST"
        drawMiniTile(canvas, pad + cardW + 12f, cardTop, pad + cardW * 2 + 12f, cardBottom, "BATTERY", voltVal, Color.parseColor("#38BDF8"))

        val tripVal = String.format("%.1f KM", telemetry.tripDistanceKm)
        drawMiniTile(canvas, pad + (cardW + 12f) * 2, cardTop, w - pad, cardBottom, "TRIP DIST", tripVal, Color.WHITE)
    }

    private fun drawObdTab(canvas: Canvas, w: Float, h: Float) {
        val pad = 36f
        paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = 28f
        paint.color = Color.parseColor("#38BDF8")
        canvas.drawText("OBD2 LIVE TELEMETRY & SENSOR FUSION", pad, 46f, paint)

        val cols = 3
        val rows = 2
        val gap = 16f
        val boxW = (w - pad * 2 - gap * (cols - 1)) / cols
        val boxH = (h - 170f) / rows

        val items = listOf(
            Triple("GPS VS OBD SPEED", "${telemetry.gpsSpeedKmh} / ${telemetry.obdSpeedKmh ?: "--"} KM/H", Color.WHITE),
            Triple("COOLANT / PEAK TEMP", "${telemetry.engineTempC ?: "--"}° / ${telemetry.peakTempC ?: "--"}°C", Color.parseColor("#22C55E")),
            Triple("ENGINE RPM", "${telemetry.rpm ?: "--"} RPM", Color.parseColor("#38BDF8")),
            Triple("THROTTLE POS (0111)", "${telemetry.throttlePct ?: "--"} %", Color.parseColor("#F59E0B")),
            Triple("ENGINE LOAD (0104)", "${telemetry.engineLoadPct ?: "--"} %", Color.WHITE),
            Triple("INTAKE TEMP (010F)", "${telemetry.intakeTempC ?: "--"} °C", Color.parseColor("#94A3B8"))
        )

        items.forEachIndexed { idx, (label, value, col) ->
            val r = idx / cols
            val c = idx % cols
            val l = pad + c * (boxW + gap)
            val t = 72f + r * (boxH + gap)
            drawMiniTile(canvas, l, t, l + boxW, t + boxH, label, value, col)
        }

        val dtcTop = h - 82f
        val dtcBottom = h - 14f
        paint.color = Color.parseColor("#111827")
        canvas.drawRoundRect(pad, dtcTop, w - 380f, dtcBottom, 14f, 14f, paint)
        paint.color = if (telemetry.dtcCodes.isEmpty()) Color.parseColor("#22C55E") else Color.parseColor("#EF4444")
        paint.textSize = 24f
        val dtcText = if (telemetry.dtcCodes.isEmpty()) "ECU DTC: ${telemetry.dtcStatus}" else "FAULTS: ${telemetry.dtcCodes.joinToString(", ")}"
        canvas.drawText(dtcText, pad + 20f, dtcTop + 42f, paint)

        drawButton(canvas, w - 360f, dtcTop, w - 195f, dtcBottom, "SCAN DTC", Color.parseColor("#1E293B"), Color.WHITE, "SCAN_DTC")
        drawButton(canvas, w - 180f, dtcTop, w - pad, dtcBottom, "CLEAR", Color.parseColor("#7F1D1D"), Color.WHITE, "CLEAR_DTC")
    }

    private fun drawTripLauncherTab(canvas: Canvas, w: Float, h: Float) {
        val pad = 36f
        paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = 28f
        paint.color = Color.parseColor("#38BDF8")
        canvas.drawText("RIDE SUMMARY & QUICK APP LAUNCHER", pad, 46f, paint)

        val elapsedMin = ((System.currentTimeMillis() - telemetry.tripStartMs) / 60000L).coerceAtLeast(1L)
        val avgSpeed = ((telemetry.tripDistanceKm / (elapsedMin / 60.0))).toInt()
        val boxW = (w - pad * 2 - 32f) / 3f

        drawMiniTile(canvas, pad, 72f, pad + boxW, 210f, "TRIP / PEAK LEAN", "${String.format("%.1f", telemetry.tripDistanceKm)}KM • L${telemetry.peakLeftDeg}°/R${telemetry.peakRightDeg}°", Color.WHITE)
        drawMiniTile(canvas, pad + boxW + 16f, 72f, pad + boxW * 2 + 16f, 210f, "TOP / AVG SPEED", "${telemetry.maxSpeedKmh} / $avgSpeed KM/H", Color.parseColor("#38BDF8"))
        drawButton(canvas, pad + (boxW + 16f) * 2, 72f, w - pad, 210f, "RESET TRIP", Color.parseColor("#1E293B"), Color.parseColor("#F59E0B"), "RESET_TRIP")

        val btnTop = 240f
        val btnBottom = h - 20f
        val btnW = (w - pad * 2 - 48f) / 4f
        drawButton(canvas, pad, btnTop, pad + btnW, btnBottom, "ZUKI NAV", Color.parseColor("#0F2942"), Color.parseColor("#38BDF8"), "LAUNCH_ZUKI")
        drawButton(canvas, pad + btnW + 16f, btnTop, pad + btnW * 2 + 16f, btnBottom, "GOOGLE MAPS", Color.parseColor("#112A1E"), Color.parseColor("#22C55E"), "LAUNCH_MAPS")
        drawButton(canvas, pad + (btnW + 16f) * 2, btnTop, pad + btnW * 3 + 32f, btnBottom, "BLUETOOTH", Color.parseColor("#1E293B"), Color.WHITE, "LAUNCH_BT")
        drawButton(canvas, pad + (btnW + 16f) * 3, btnTop, w - pad, btnBottom, "PHONE SETTINGS", Color.parseColor("#1E293B"), Color.parseColor("#94A3B8"), "LAUNCH_SETTINGS")
    }

    private fun drawBottomTabBar(canvas: Canvas, w: Float, h: Float, tabBarH: Float) {
        val top = h - tabBarH
        paint.color = Color.parseColor("#0D1219")
        canvas.drawRect(0f, top, w, h, paint)

        val tabs = listOf("1. HUD COCKPIT" to "TAB_0", "2. OBD & SENSORS" to "TAB_1", "3. TRIP & APPS" to "TAB_2")
        val tabW = w / 3f
        tabs.forEachIndexed { idx, (label, action) ->
            val l = idx * tabW
            val r = l + tabW
            val isSelected = telemetry.activeTab == idx
            if (isSelected) {
                paint.color = Color.parseColor("#172536")
                canvas.drawRect(l + 8f, top + 6f, r - 8f, h - 6f, paint)
                paint.color = Color.parseColor("#38BDF8")
                canvas.drawRect(l + 8f, top + 6f, r - 8f, top + 11f, paint)
            }
            paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            paint.textSize = 24f
            paint.textAlign = Paint.Align.CENTER
            paint.color = if (isSelected) Color.WHITE else Color.parseColor("#64748B")
            canvas.drawText(label, l + tabW / 2f, top + 46f, paint)
            hitBoxes.add(RectF(l, top, r, h) to action)
        }
    }

    private fun drawMiniTile(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, label: String, value: String, valueColor: Int) {
        paint.color = Color.parseColor("#111827")
        canvas.drawRoundRect(l, t, r, b, 14f, 14f, paint)
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = 20f
        paint.color = Color.parseColor("#94A3B8")
        canvas.drawText(label, l + 18f, t + 30f, paint)
        paint.textSize = 30f
        paint.color = valueColor
        canvas.drawText(value, l + 18f, b - 18f, paint)
    }

    private fun drawButton(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, text: String, bg: Int, fg: Int, action: String) {
        paint.color = bg
        canvas.drawRoundRect(l, t, r, b, 14f, 14f, paint)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 24f
        paint.color = fg
        canvas.drawText(text, (l + r) / 2f, (t + b) / 2f + 8f, paint)
        hitBoxes.add(RectF(l, t, r, b) to action)
    }

    private fun estimateVStromGear(speedKmh: Int, rpm: Int?): String {
        if (rpm == null || rpm < 1200 || speedKmh < 4) return "N"
        val ratio = rpm.toFloat() / speedKmh.toFloat()
        return when {
            ratio > 163f -> "1"
            ratio > 117f -> "2"
            ratio > 91f -> "3"
            ratio > 76f -> "4"
            ratio > 66f -> "5"
            else -> "6"
        }
    }

    private fun cardinal(deg: Int): String {
        val dirs = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return dirs[((deg + 22) % 360) / 45]
    }
}