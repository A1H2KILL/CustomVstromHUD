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
import kotlin.math.cos
import kotlin.math.sin

class MainActivity : AppCompatActivity(), LocationListener, SensorEventListener {

    private lateinit var hudView: HudCanvasView
    private lateinit var sensorManager: SensorManager
    private val rotMatrix = FloatArray(9)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ZukiHudBinder.bind(this)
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
            "TOGGLE_DEMO" -> HudData.toggleDemoMode()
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
        SuzukiBlePoller.start(this, lifecycleScope)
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

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val ribbonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val hitBoxes = mutableListOf<Pair<RectF, String>>()

    // Smoothed 60fps needle values
    private var animRpm = 0f
    private var animSpeed = 0f
    private var animLean = 0f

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
        val tabBarH = 68f
        val contentH = h - tabBarH

        // Resolve live or demo targets
        val now = System.currentTimeMillis()
        val targetRpm: Float
        val targetSpeed: Float
        val targetLean: Float
        val rpmActive: Boolean

        if (telemetry.demoMode) {
            val cycle = (now % 6000L) / 6000f
            val wave = sin(cycle * Math.PI * 2.0).toFloat() * 0.5f + 0.5f
            targetRpm = 1400f + wave * 9000f
            targetSpeed = 18f + wave * 134f
            targetLean = sin((now % 8000L) / 8000.0 * Math.PI * 2.0).toFloat() * 34f
            rpmActive = true
        } else {
            targetRpm = (telemetry.rpm ?: 0).toFloat()
            targetSpeed = telemetry.speedKmh.toFloat()
            targetLean = telemetry.leanAngleDeg.toFloat()
            rpmActive = telemetry.obdConnected
        }

        // Smooth 60fps glide interpolation
        animRpm += (targetRpm - animRpm) * 0.22f
        animSpeed += (targetSpeed - animSpeed) * 0.22f
        animLean += (targetLean - animLean) * 0.25f

        // Deep OLED-style carbon background
        canvas.drawColor(Color.parseColor("#05070A"))

        // Subtle telemetry grid lines in background
        borderPaint.strokeWidth = 1f
        borderPaint.color = Color.parseColor("#0D131C")
        val step = 90f
        var gx = step
        while (gx < w) {
            canvas.drawLine(gx, 0f, gx, contentH, borderPaint)
            gx += step
        }

        when (telemetry.activeTab) {
            0 -> drawGraphicalHudTab(canvas, w, contentH, animRpm, animSpeed, animLean, rpmActive)
            1 -> drawObdTab(canvas, w, contentH)
            2 -> drawTripLauncherTab(canvas, w, contentH)
        }

        drawBottomTabBar(canvas, w, h, tabBarH)

        // Pulsing Red Shift Strobe when RPM >= 9,500
        if (rpmActive && animRpm >= 9500f) {
            val flashOn = (now / 110L) % 2L == 0L
            if (flashOn) {
                borderPaint.strokeWidth = 24f
                borderPaint.color = Color.parseColor("#EF4444")
                canvas.drawRect(12f, 12f, w - 12f, h - 12f, borderPaint)
            }
        }

        // Keep animating if demo mode or needle is still gliding
        val stillMoving = abs(targetRpm - animRpm) > 8f || abs(targetSpeed - animSpeed) > 0.3f || abs(targetLean - animLean) > 0.2f
        if (telemetry.demoMode || stillMoving || (rpmActive && animRpm >= 9500f)) {
            postInvalidateOnAnimation()
        }
    }

    private fun drawGraphicalHudTab(
        canvas: Canvas,
        w: Float,
        h: Float,
        curRpm: Float,
        curSpeed: Float,
        curLean: Float,
        rpmActive: Boolean
    ) {
        val margin = 28f
        val cornerRadius = 115f
        val ribbonWidth = 34f
        val bottomY = h - 132f
        val topY = margin
        val midGap = 24f
        val centerJoinX = w * 0.5f

        // =========================================================================
        // 1. LEFT-TO-TOP CORNER SWEEPING TACHOMETER RIBBON (0 to 11,000 RPM)
        // =========================================================================
        val rpmPath = Path().apply {
            moveTo(margin, bottomY)
            lineTo(margin, topY + cornerRadius)
            arcTo(RectF(margin, topY, margin + cornerRadius * 2f, topY + cornerRadius * 2f), 180f, 90f, false)
            lineTo(centerJoinX - midGap, topY)
        }

        // Background track
        ribbonPaint.strokeWidth = ribbonWidth
        ribbonPaint.color = Color.parseColor("#111824")
        canvas.drawPath(rpmPath, ribbonPaint)

        // Inner pinstripe frame
        borderPaint.strokeWidth = 2f
        borderPaint.color = Color.parseColor("#1E293B")
        canvas.drawPath(rpmPath, borderPaint)

        val rpmMeasure = PathMeasure(rpmPath, false)
        val rpmTotalLen = rpmMeasure.length

        // Draw RPM tick marks along the corner path (0k to 11k)
        val pos = FloatArray(2)
        val tan = FloatArray(2)
        textPaint.textSize = 19f
        textPaint.textAlign = Paint.Align.CENTER
        for (k in 0..11) {
            val frac = k / 11f
            rpmMeasure.getPosTan(rpmTotalLen * frac, pos, tan)
            // Normal pointing inward toward screen center
            val nx = -tan[1]
            val ny = tan[0]
            borderPaint.strokeWidth = if (k % 2 == 0) 3.5f else 2f
            borderPaint.color = when {
                k >= 10 -> Color.parseColor("#EF4444")
                k >= 8 -> Color.parseColor("#F59E0B")
                else -> Color.parseColor("#475569")
            }
            canvas.drawLine(
                pos[0] + nx * (ribbonWidth * 0.5f),
                pos[1] + ny * (ribbonWidth * 0.5f),
                pos[0] + nx * (ribbonWidth * 0.5f + 12f),
                pos[1] + ny * (ribbonWidth * 0.5f + 12f),
                borderPaint
            )
            if (k % 2 == 0 || k == 11) {
                textPaint.color = if (k >= 10) Color.parseColor("#EF4444") else Color.parseColor("#94A3B8")
                canvas.drawText(
                    "$k",
                    pos[0] + nx * (ribbonWidth * 0.5f + 28f),
                    pos[1] + ny * (ribbonWidth * 0.5f + 28f) + 7f,
                    textPaint
                )
            }
        }

        // Active sweeping RPM fill
        val rpmRatio = if (rpmActive) (curRpm / 11000f).coerceIn(0f, 1f) else 0f
        if (rpmRatio > 0.005f) {
            val activeRpmPath = Path()
            rpmMeasure.getSegment(0f, rpmTotalLen * rpmRatio, activeRpmPath, true)
            val rpmColor = when {
                curRpm >= 9500f -> Color.parseColor("#EF4444")
                curRpm >= 8000f -> Color.parseColor("#F59E0B")
                else -> Color.parseColor("#38BDF8")
            }
            // Soft outer glow
            glowPaint.strokeWidth = ribbonWidth + 12f
            glowPaint.color = Color.argb(65, Color.red(rpmColor), Color.green(rpmColor), Color.blue(rpmColor))
            canvas.drawPath(activeRpmPath, glowPaint)

            // Crisp core bar
            ribbonPaint.strokeWidth = ribbonWidth
            ribbonPaint.color = rpmColor
            canvas.drawPath(activeRpmPath, ribbonPaint)

            // Bright leading tip marker
            rpmMeasure.getPosTan(rpmTotalLen * rpmRatio, pos, tan)
            val nx = -tan[1]
            val ny = tan[0]
            glowPaint.strokeWidth = 6f
            glowPaint.color = Color.WHITE
            canvas.drawLine(
                pos[0] - nx * (ribbonWidth * 0.5f),
                pos[1] - ny * (ribbonWidth * 0.5f),
                pos[0] + nx * (ribbonWidth * 0.5f),
                pos[1] + ny * (ribbonWidth * 0.5f),
                glowPaint
            )
        }

        // =========================================================================
        // 2. RIGHT-TO-TOP CORNER SWEEPING SPEEDOMETER RIBBON (0 to 160 KM/H)
        // =========================================================================
        val speedPath = Path().apply {
            moveTo(w - margin, bottomY)
            lineTo(w - margin, topY + cornerRadius)
            arcTo(RectF(w - margin - cornerRadius * 2f, topY, w - margin, topY + cornerRadius * 2f), 0f, -90f, false)
            lineTo(centerJoinX + midGap, topY)
        }

        ribbonPaint.strokeWidth = ribbonWidth
        ribbonPaint.color = Color.parseColor("#111824")
        canvas.drawPath(speedPath, ribbonPaint)

        borderPaint.strokeWidth = 2f
        borderPaint.color = Color.parseColor("#1E293B")
        canvas.drawPath(speedPath, borderPaint)

        val spdMeasure = PathMeasure(speedPath, false)
        val spdTotalLen = spdMeasure.length

        // Speed tick marks (0, 20, 40, 60, 80, 100, 120, 140, 160)
        for (s in 0..160 step 20) {
            val frac = s / 160f
            spdMeasure.getPosTan(spdTotalLen * frac, pos, tan)
            // Counter-clockwise path: inward normal is (tan[1], -tan[0])
            val nx = tan[1]
            val ny = -tan[0]
            borderPaint.strokeWidth = if (s % 40 == 0) 3.5f else 2f
            borderPaint.color = if (s >= 120) Color.parseColor("#F59E0B") else Color.parseColor("#475569")
            canvas.drawLine(
                pos[0] + nx * (ribbonWidth * 0.5f),
                pos[1] + ny * (ribbonWidth * 0.5f),
                pos[0] + nx * (ribbonWidth * 0.5f + 12f),
                pos[1] + ny * (ribbonWidth * 0.5f + 12f),
                borderPaint
            )
            if (s % 40 == 0) {
                textPaint.color = Color.parseColor("#94A3B8")
                canvas.drawText(
                    "$s",
                    pos[0] + nx * (ribbonWidth * 0.5f + 30f),
                    pos[1] + ny * (ribbonWidth * 0.5f + 30f) + 7f,
                    textPaint
                )
            }
        }

        val spdRatio = (curSpeed / 160f).coerceIn(0f, 1f)
        if (spdRatio > 0.005f) {
            val activeSpdPath = Path()
            spdMeasure.getSegment(0f, spdTotalLen * spdRatio, activeSpdPath, true)
            val spdColor = when {
                curSpeed >= 125f -> Color.parseColor("#F59E0B")
                curSpeed >= 85f -> Color.parseColor("#22C55E")
                else -> Color.parseColor("#10B981")
            }
            glowPaint.strokeWidth = ribbonWidth + 12f
            glowPaint.color = Color.argb(65, Color.red(spdColor), Color.green(spdColor), Color.blue(spdColor))
            canvas.drawPath(activeSpdPath, glowPaint)

            ribbonPaint.strokeWidth = ribbonWidth
            ribbonPaint.color = spdColor
            canvas.drawPath(activeSpdPath, ribbonPaint)

            spdMeasure.getPosTan(spdTotalLen * spdRatio, pos, tan)
            val nx = tan[1]
            val ny = -tan[0]
            glowPaint.strokeWidth = 6f
            glowPaint.color = Color.WHITE
            canvas.drawLine(
                pos[0] - nx * (ribbonWidth * 0.5f),
                pos[1] - ny * (ribbonWidth * 0.5f),
                pos[0] + nx * (ribbonWidth * 0.5f),
                pos[1] + ny * (ribbonWidth * 0.5f),
                glowPaint
            )
        }

        // =========================================================================
        // 3. INNER COCKPIT READOUTS (INSIDE THE CORNER RIBBONS)
        // =========================================================================
        val innerLeft = margin + ribbonWidth + 46f
        val innerRight = w - margin - ribbonWidth - 46f
        val innerTop = topY + ribbonWidth + 44f

        // Top Sub-Header inside frame: RPM Readout (Left) + Demo Toggle (Center) + Compass/Max (Right)
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.textSize = 23f
        textPaint.color = when {
            !rpmActive -> Color.parseColor("#64748B")
            curRpm >= 9500f -> Color.parseColor("#EF4444")
            else -> Color.parseColor("#38BDF8")
        }
        val rpmReadout = when {
            !rpmActive -> "RPM STANDBY (DEC 15)"
            curRpm >= 9500f -> "${curRpm.toInt()} RPM â€¢ SHIFT!"
            else -> "${curRpm.toInt()} RPM"
        }
        canvas.drawText(rpmReadout, innerLeft, innerTop + 20f, textPaint)

        // Small Demo Toggle Pill at top center so user can preview corner bars on desk
        val demoLabel = if (telemetry.demoMode) "DEMO: ON" else "DEMO SWEEP"
        val demoBg = if (telemetry.demoMode) Color.parseColor("#0EA5E9") else Color.parseColor("#111827")
        val demoFg = if (telemetry.demoMode) Color.BLACK else Color.parseColor("#94A3B8")
        drawButton(canvas, centerJoinX - 95f, innerTop - 8f, centerJoinX + 95f, innerTop + 34f, demoLabel, demoBg, demoFg, "TOGGLE_DEMO")

        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.textSize = 22f
        textPaint.color = Color.parseColor("#94A3B8")
        canvas.drawText("HDG ${telemetry.headingDeg}Â° ${cardinal(telemetry.headingDeg)} â€¢ MAX ${telemetry.maxSpeedKmh}", innerRight, innerTop + 20f, textPaint)

        // =========================================================================
        // 4. LEFT WIDGET: GRAPHICAL LEAN HORIZON DIAL + ZERO BUTTON
        // =========================================================================
        val dialCx = innerLeft + 115f
        val dialCy = h * 0.44f
        val dialR = 92f

        fillPaint.color = Color.parseColor("#0B1018")
        canvas.drawCircle(dialCx, dialCy, dialR, fillPaint)
        borderPaint.strokeWidth = 2.5f
        borderPaint.color = Color.parseColor("#1E293B")
        canvas.drawCircle(dialCx, dialCy, dialR, borderPaint)

        // Top banking arc (-45Â° to +45Â°)
        val arcRect = RectF(dialCx - dialR + 10f, dialCy - dialR + 10f, dialCx + dialR - 10f, dialCy + dialR - 10f)
        borderPaint.strokeWidth = 6f
        borderPaint.color = Color.parseColor("#1E293B")
        canvas.drawArc(arcRect, 215f, 110f, false, borderPaint)

        // Tilting horizon bar inside dial
        val rad = Math.toRadians(curLean.toDouble())
        val lineLen = dialR - 22f
        val dx = (cos(rad) * lineLen).toFloat()
        val dy = (sin(rad) * lineLen).toFloat()
        val leanInt = curLean.toInt()
        val leanColor = when {
            abs(leanInt) >= 35 -> Color.parseColor("#EF4444")
            leanInt < 0 -> Color.parseColor("#38BDF8")
            leanInt > 0 -> Color.parseColor("#F59E0B")
            else -> Color.parseColor("#22C55E")
        }
        glowPaint.strokeWidth = 6f
        glowPaint.color = leanColor
        canvas.drawLine(dialCx - dx, dialCy - dy, dialCx + dx, dialCy + dy, glowPaint)

        // Lean degree text & peak readout
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.textSize = 30f
        textPaint.color = Color.WHITE
        val leanTxt = when {
            leanInt < 0 -> "L ${abs(leanInt)}Â°"
            leanInt > 0 -> "R ${leanInt}Â°"
            else -> "0Â°"
        }
        canvas.drawText(leanTxt, dialCx, dialCy - 16f, textPaint)

        textPaint.textSize = 16f
        textPaint.color = Color.parseColor("#94A3B8")
        canvas.drawText("MAX L${telemetry.peakLeftDeg}Â° / R${telemetry.peakRightDeg}Â°", dialCx, dialCy + 42f, textPaint)

        drawButton(canvas, innerLeft + 15f, dialCy + dialR + 12f, innerLeft + 215f, dialCy + dialR + 58f, "ZERO LEAN", Color.parseColor("#111827"), Color.parseColor("#38BDF8"), "ZERO_LEAN")

        // =========================================================================
        // 5. CENTERPIECE: DIGITAL SPEED + GEAR BADGE
        // =========================================================================
        val speedCx = if (telemetry.navTitle.isNotEmpty()) w * 0.47f else w * 0.54f
        val speedCy = h * 0.50f

        // Chamfered OEM center cluster frame
        val frameW = 330f
        val frameH = 250f
        val frameRect = RectF(speedCx - frameW / 2f, speedCy - frameH * 0.62f, speedCx + frameW / 2f, speedCy + frameH * 0.42f)
        fillPaint.color = Color.parseColor("#0A0F17")
        canvas.drawRoundRect(frameRect, 24f, 24f, fillPaint)
        borderPaint.strokeWidth = 2f
        borderPaint.color = Color.parseColor("#1E293B")
        canvas.drawRoundRect(frameRect, 24f, 24f, borderPaint)

        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = Color.WHITE
        textPaint.textSize = h * 0.36f
        canvas.drawText(curSpeed.toInt().toString(), speedCx, speedCy + 34f, textPaint)

        // Gear Badge + Speed Source Pill at bottom of center frame
        val gear = estimateVStromGear(curSpeed.toInt(), if (rpmActive) curRpm.toInt() else null)
        textPaint.textSize = 23f
        textPaint.color = Color.parseColor("#38BDF8")
        canvas.drawText("KM/H â€¢ ${if (telemetry.demoMode) "DEMO" else telemetry.speedSource} â€¢ GEAR $gear", speedCx, frameRect.bottom - 18f, textPaint)

        // =========================================================================
        // 6. RIGHT WIDGET: GOOGLE MAPS TURN CARD (WHEN NAVIGATION ACTIVE)
        // =========================================================================
        if (telemetry.navTitle.isNotEmpty()) {
            val navL = w * 0.65f
            val navR = innerRight
            val navT = innerTop + 56f
            val navB = bottomY - 12f
            fillPaint.color = Color.parseColor("#0D1520")
            canvas.drawRoundRect(navL, navT, navR, navB, 18f, 18f, fillPaint)
            borderPaint.strokeWidth = 2f
            borderPaint.color = Color.parseColor("#38BDF8")
            canvas.drawRoundRect(navL, navT, navR, navB, 18f, 18f, borderPaint)

            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = Color.parseColor("#38BDF8")
            textPaint.textSize = 34f
            canvas.drawText(telemetry.navTitle.take(15), navL + 18f, navT + 56f, textPaint)

            textPaint.color = Color.WHITE
            textPaint.textSize = 22f
            canvas.drawText(telemetry.navSubtext.take(22), navL + 18f, navT + 104f, textPaint)
        }

        // =========================================================================
        // 7. BOTTOM INTEGRATED GRAPHICAL GAUGE TILES (TEMP, BATTERY, TRIP)
        // =========================================================================
        val tileTop = bottomY + 14f
        val tileBot = h - 12f
        val tileW = (w - margin * 2 - 24f) / 3f

        val tempVal = telemetry.engineTempC ?: if (telemetry.demoMode) 94 else null
        val tempCol = when {
            tempVal == null -> Color.parseColor("#22C55E")
            tempVal >= 115 -> Color.parseColor("#EF4444")
            tempVal >= 102 -> Color.parseColor("#F59E0B")
            else -> Color.parseColor("#22C55E")
        }
        val tempRatio = tempVal?.let { ((it - 40f) / 90f).coerceIn(0.08f, 1f) } ?: 0.35f
        drawGraphicalBarTile(
            canvas, margin, tileTop, margin + tileW, tileBot,
            "ENGINE TEMP", tempVal?.let { "$itÂ°C" } ?: "ZUKI BG", tempCol, tempRatio
        )

        val voltVal = telemetry.batteryVolts ?: if (telemetry.demoMode) 14.2 else null
        val voltRatio = voltVal?.let { ((it.toFloat() - 11.5f) / 3.5f).coerceIn(0.1f, 1f) } ?: 0.72f
        drawGraphicalBarTile(
            canvas, margin + tileW + 12f, tileTop, margin + tileW * 2 + 12f, tileBot,
            "BATTERY", voltVal?.let { String.format("%.1f V", it) } ?: "14.1V EST", Color.parseColor("#38BDF8"), voltRatio
        )

        val tripRatio = ((telemetry.tripDistanceKm.toFloat() % 100f) / 100f).coerceIn(0.05f, 1f)
        drawGraphicalBarTile(
            canvas, margin + (tileW + 12f) * 2, tileTop, w - margin, tileBot,
            "TRIP DIST", String.format("%.1f KM", telemetry.tripDistanceKm), Color.WHITE, tripRatio
        )
    }

    private fun drawGraphicalBarTile(
        canvas: Canvas,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        label: String,
        value: String,
        accentColor: Int,
        fillRatio: Float
    ) {
        fillPaint.color = Color.parseColor("#0B1018")
        canvas.drawRoundRect(l, t, r, b, 14f, 14f, fillPaint)
        borderPaint.strokeWidth = 1.5f
        borderPaint.color = Color.parseColor("#1E293B")
        canvas.drawRoundRect(l, t, r, b, 14f, 14f, borderPaint)

        textPaint.textAlign = Paint.Align.LEFT
        textPaint.textSize = 18f
        textPaint.color = Color.parseColor("#94A3B8")
        canvas.drawText(label, l + 16f, t + 26f, textPaint)

        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.textSize = 26f
        textPaint.color = accentColor
        canvas.drawText(value, r - 16f, t + 30f, textPaint)

        // Integrated progress bar along bottom of tile
        val barL = l + 16f
        val barR = r - 16f
        val barT = b - 22f
        val barB = b - 12f
        fillPaint.color = Color.parseColor("#16202E")
        canvas.drawRoundRect(barL, barT, barR, barB, 5f, 5f, fillPaint)
        fillPaint.color = accentColor
        canvas.drawRoundRect(barL, barT, barL + (barR - barL) * fillRatio, barB, 5f, 5f, fillPaint)
    }

    private fun drawObdTab(canvas: Canvas, w: Float, h: Float) {
        val pad = 36f
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.textSize = 28f
        textPaint.color = Color.parseColor("#38BDF8")
        canvas.drawText("OBD2 LIVE TELEMETRY & SENSOR FUSION", pad, 46f, textPaint)

        val cols = 3
        val rows = 2
        val gap = 16f
        val boxW = (w - pad * 2 - gap * (cols - 1)) / cols
        val boxH = (h - 170f) / rows

        val items = listOf(
            Triple("GPS VS OBD SPEED", "${telemetry.gpsSpeedKmh} / ${telemetry.obdSpeedKmh ?: "--"} KM/H", Color.WHITE),
            Triple("COOLANT / PEAK TEMP", "${telemetry.engineTempC ?: "--"}Â° / ${telemetry.peakTempC ?: "--"}Â°C", Color.parseColor("#22C55E")),
            Triple("ENGINE RPM", "${telemetry.rpm ?: "--"} RPM", Color.parseColor("#38BDF8")),
            Triple("THROTTLE POS (0111)", "${telemetry.throttlePct ?: "--"} %", Color.parseColor("#F59E0B")),
            Triple("ENGINE LOAD (0104)", "${telemetry.engineLoadPct ?: "--"} %", Color.WHITE),
            Triple("INTAKE TEMP (010F)", "${telemetry.intakeTempC ?: "--"} Â°C", Color.parseColor("#94A3B8"))
        )

        items.forEachIndexed { idx, (label, value, col) ->
            val r = idx / cols
            val c = idx % cols
            val l = pad + c * (boxW + gap)
            val t = 72f + r * (boxH + gap)
            drawGraphicalBarTile(canvas, l, t, l + boxW, t + boxH, label, value, col, 0.5f)
        }

        val dtcTop = h - 82f
        val dtcBottom = h - 14f
        fillPaint.color = Color.parseColor("#0B1018")
        canvas.drawRoundRect(pad, dtcTop, w - 380f, dtcBottom, 14f, 14f, fillPaint)
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = if (telemetry.dtcCodes.isEmpty()) Color.parseColor("#22C55E") else Color.parseColor("#EF4444")
        textPaint.textSize = 24f
        val dtcText = if (telemetry.dtcCodes.isEmpty()) "ECU DTC: ${telemetry.dtcStatus}" else "FAULTS: ${telemetry.dtcCodes.joinToString(", ")}"
        canvas.drawText(dtcText, pad + 20f, dtcTop + 42f, textPaint)

        drawButton(canvas, w - 360f, dtcTop, w - 195f, dtcBottom, "SCAN DTC", Color.parseColor("#1E293B"), Color.WHITE, "SCAN_DTC")
        drawButton(canvas, w - 180f, dtcTop, w - pad, dtcBottom, "CLEAR", Color.parseColor("#7F1D1D"), Color.WHITE, "CLEAR_DTC")
    }

    private fun drawTripLauncherTab(canvas: Canvas, w: Float, h: Float) {
        val pad = 36f
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.textSize = 28f
        textPaint.color = Color.parseColor("#38BDF8")
        canvas.drawText("RIDE SUMMARY & QUICK APP LAUNCHER", pad, 46f, textPaint)

        val elapsedMin = ((System.currentTimeMillis() - telemetry.tripStartMs) / 60000L).coerceAtLeast(1L)
        val avgSpeed = ((telemetry.tripDistanceKm / (elapsedMin / 60.0))).toInt()
        val boxW = (w - pad * 2 - 32f) / 3f

        drawGraphicalBarTile(canvas, pad, 72f, pad + boxW, 200f, "TRIP / PEAK LEAN", "${String.format("%.1f", telemetry.tripDistanceKm)}KM â€¢ L${telemetry.peakLeftDeg}Â°/R${telemetry.peakRightDeg}Â°", Color.WHITE, 0.6f)
        drawGraphicalBarTile(canvas, pad + boxW + 16f, 72f, pad + boxW * 2 + 16f, 200f, "TOP / AVG SPEED", "${telemetry.maxSpeedKmh} / $avgSpeed KM/H", Color.parseColor("#38BDF8"), 0.5f)
        drawButton(canvas, pad + (boxW + 16f) * 2, 72f, w - pad, 200f, "RESET TRIP", Color.parseColor("#1E293B"), Color.parseColor("#F59E0B"), "RESET_TRIP")

        val btnTop = 228f
        val btnBottom = h - 20f
        val btnW = (w - pad * 2 - 48f) / 4f
        drawButton(canvas, pad, btnTop, pad + btnW, btnBottom, "ZUKI NAV", Color.parseColor("#0F2942"), Color.parseColor("#38BDF8"), "LAUNCH_ZUKI")
        drawButton(canvas, pad + btnW + 16f, btnTop, pad + btnW * 2 + 16f, btnBottom, "GOOGLE MAPS", Color.parseColor("#112A1E"), Color.parseColor("#22C55E"), "LAUNCH_MAPS")
        drawButton(canvas, pad + (btnW + 16f) * 2, btnTop, pad + btnW * 3 + 32f, btnBottom, "BLUETOOTH", Color.parseColor("#1E293B"), Color.WHITE, "LAUNCH_BT")
        drawButton(canvas, pad + (btnW + 16f) * 3, btnTop, w - pad, btnBottom, "PHONE SETTINGS", Color.parseColor("#1E293B"), Color.parseColor("#94A3B8"), "LAUNCH_SETTINGS")
    }

    private fun drawBottomTabBar(canvas: Canvas, w: Float, h: Float, tabBarH: Float) {
        val top = h - tabBarH
        fillPaint.color = Color.parseColor("#0A0E14")
        canvas.drawRect(0f, top, w, h, fillPaint)

        val tabs = listOf("1. HUD COCKPIT" to "TAB_0", "2. OBD & SENSORS" to "TAB_1", "3. TRIP & APPS" to "TAB_2")
        val tabW = w / 3f
        tabs.forEachIndexed { idx, (label, action) ->
            val l = idx * tabW
            val r = l + tabW
            val isSelected = telemetry.activeTab == idx
            if (isSelected) {
                fillPaint.color = Color.parseColor("#142030")
                canvas.drawRect(l + 8f, top + 6f, r - 8f, h - 6f, fillPaint)
                fillPaint.color = Color.parseColor("#38BDF8")
                canvas.drawRect(l + 8f, top + 6f, r - 8f, top + 11f, fillPaint)
            }
            textPaint.textSize = 23f
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.color = if (isSelected) Color.WHITE else Color.parseColor("#64748B")
            canvas.drawText(label, l + tabW / 2f, top + 44f, textPaint)
            hitBoxes.add(RectF(l, top, r, h) to action)
        }
    }

    private fun drawButton(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, text: String, bg: Int, fg: Int, action: String) {
        fillPaint.color = bg
        canvas.drawRoundRect(l, t, r, b, 12f, 12f, fillPaint)
        borderPaint.strokeWidth = 1.5f
        borderPaint.color = Color.parseColor("#263345")
        canvas.drawRoundRect(l, t, r, b, 12f, 12f, borderPaint)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.textSize = 21f
        textPaint.color = fg
        canvas.drawText(text, (l + r) / 2f, (t + b) / 2f + 7f, textPaint)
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
