package com.vstrom.hud

import android.content.Context
import android.graphics.*
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import kotlinx.coroutines.flow.StateFlow
import java.lang.reflect.Field
import kotlin.math.*

enum class CockpitTheme(val label: String) {
    REALDASH_GT("REALDASH GT"),
    SUZUKI_RALLY("SUZUKI RALLY"),
    CYBER_HUD("CYBER HUD")
}

class RealDashCockpitView(context: Context) : View(context), Choreographer.FrameCallback, SensorEventListener {

    companion object {
        private const val PREFS_NAME = "vstrom_cockpit_prefs"
        private const val KEY_THEME = "cockpit_theme"
        private const val MAX_RPM = 11000f
        private const val REDLINE_RPM = 9000f
        private const val SHIFT_RPM = 9500f
    }

    var currentTheme: CockpitTheme = loadSavedTheme()
        private set

    var demoMode: Boolean = false
        set(value) {
            field = value
            demoStartMs = SystemClock.uptimeMillis()
            if (!value) {
                dispSpeed = 0f
                dispRpm = 0f
                dispTemp = 0f
                dispFuel = 0f
                dispOdo = 0
                dispGear = "N"
            }
            invalidate()
        }

    // Smoothed 60 FPS display states
    private var dispRpm = 0f
    private var dispSpeed = 0f
    private var dispGpsSpeed = -1f
    private var dispTemp = 0f
    private var dispFuel = 0f
    private var dispVolt = 14.1f
    private var dispLean = 0f
    private var sensorLeanDeg = 0f
    private var peakLeftLean = 0f
    private var peakRightLean = 0f
    private var dispOdo = 0
    private var dispGear = "N"

    private var lastFrameNs = 0L
    private var demoStartMs = 0L
    private var running = false

    // Cached reflection bindings for HudData (zero per-frame lookup cost)
    private var hudInstance: Any? = null
    private var fSpeed: Field? = null
    private var fRpm: Field? = null
    private var fTemp: Field? = null
    private var fFuel: Field? = null
    private var fVolt: Field? = null
    private var fGear: Field? = null
    private var fOdo: Field? = null
    private var fLean: Field? = null

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    // Pre-allocated Paints, Paths, Rects, and Shaders (zero allocation in onDraw)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x1438BDF8
        strokeWidth = 1.5f
        style = Paint.Style.STROKE
    }
    private val podBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCC0B1220.toInt()
        style = Paint.Style.FILL
    }
    private val podBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1E293B.toInt()
        strokeWidth = 2.5f
        style = Paint.Style.STROKE
    }
    private val trackArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF162033.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val activeArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val subArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFF2A55.toInt()
        style = Paint.Style.FILL
    }
    private val needleGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55FF2A55
        style = Paint.Style.FILL
    }
    private val hubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF0F172A.toInt()
        style = Paint.Style.FILL
    }
    private val speedTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF8FAFC.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF94A3B8.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val valueTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE2E8F0.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val dialNumPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val ledPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val horizonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E5FF.toInt()
        strokeWidth = 4f
        style = Paint.Style.STROKE
    }

    private val mainTachRect = RectF()
    private val outerBezelRect = RectF()
    private val leftPodRect = RectF()
    private val rightPodRect = RectF()
    private val tempArcRect = RectF()
    private val leanArcRect = RectF()
    private val ledRect = RectF()
    private val cardRect = RectF()
    private val needlePath = Path()
    private val gradMatrix = Matrix()
    private var tachSweepShader: SweepGradient? = null

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        bindHudDataReflection()
    }

    private fun loadSavedTheme(): CockpitTheme {
        val name = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_THEME, CockpitTheme.REALDASH_GT.name) ?: CockpitTheme.REALDASH_GT.name
        return try {
            CockpitTheme.valueOf(name)
        } catch (_: Exception) {
            CockpitTheme.REALDASH_GT
        }
    }

    fun cycleTheme(): CockpitTheme {
        val values = CockpitTheme.values()
        val next = values[(currentTheme.ordinal + 1) % values.size]
        currentTheme = next
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME, next.name)
            .apply()
        invalidate()
        return next
    }

    private fun bindHudDataReflection() {
        try {
            val cls = Class.forName("com.vstrom.hud.HudData")
            hudInstance = cls.declaredFields.firstOrNull { it.name == "INSTANCE" }
                ?.apply { isAccessible = true }?.get(null)

            fun findField(vararg names: String): Field? {
                for (n in names) {
                    val f = cls.declaredFields.firstOrNull { it.name.equals(n, ignoreCase = true) }
                    if (f != null) {
                        f.isAccessible = true
                        return f
                    }
                }
                return null
            }

            fSpeed = findField("speed", "speedKmh", "clusterSpeed", "gpsSpeed")
            fRpm = findField("rpm", "engineRpm")
            fTemp = findField("engineTemp", "engineTempC", "oilTemp", "coolantTemp")
            fFuel = findField("fuel", "fuelBars", "fuelLevel")
            fVolt = findField("voltage", "batteryVoltage", "volts")
            fGear = findField("gear", "currentGear")
            fOdo = findField("odo", "odometer", "odometerKm")
            fLean = findField("leanAngle", "roll", "bankAngle")
        } catch (_: Exception) {
        }
    }

    private fun readNumberField(field: Field?, fallback: Float): Float {
        val inst = hudInstance ?: return fallback
        val f = field ?: return fallback
        return try {
            val v = f.get(inst)
            val raw = if (v is StateFlow<*>) v.value else v
            when (raw) {
                is Number -> raw.toFloat()
                else -> fallback
            }
        } catch (_: Exception) {
            fallback
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        lastFrameNs = System.nanoTime()
        Choreographer.getInstance().postFrameCallback(this)
        accelSensor?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    override fun onDetachedFromWindow() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        sensorManager?.unregisterListener(this)
        super.onDetachedFromWindow()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val ax = event.values[0]
        val ay = event.values[1]
        val az = event.values[2]
        // Compute landscape roll/bank angle in degrees
        val rawDeg = Math.toDegrees(atan2(ay.toDouble(), hypot(ax.toDouble(), az.toDouble()))).toFloat()
        val clamped = rawDeg.coerceIn(-48f, 48f)
        sensorLeanDeg += (clamped - sensorLeanDeg) * 0.18f
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) {
            // Tapping right telemetry pod resets peak left/right lean memory
            if (rightPodRect.contains(event.x, event.y)) {
                peakLeftLean = 0f
                peakRightLean = 0f
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        val wf = w.toFloat()
        val hf = h.toFloat()

        bgPaint.shader = RadialGradient(
            wf * 0.5f, hf * 0.52f, max(wf, hf) * 0.72f,
            intArrayOf(0xFF0C1526.toInt(), 0xFF060A12.toInt(), 0xFF030509.toInt()),
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )

        val cx = wf * 0.5f
        val cy = hf * 0.56f
        val dialRadius = min(hf * 0.43f, wf * 0.25f)

        mainTachRect.set(cx - dialRadius, cy - dialRadius, cx + dialRadius, cy + dialRadius)
        val bezelR = dialRadius * 1.10f
        outerBezelRect.set(cx - bezelR, cy - bezelR, cx + bezelR, cy + bezelR)

        val colors = intArrayOf(
            0xFF00E5FF.toInt(),
            0xFF00E676.toInt(),
            0xFFFFB300.toInt(),
            0xFFFF1744.toInt(),
            0xFFFF1744.toInt()
        )
        val positions = floatArrayOf(0.0f, 0.36f, 0.52f, 0.62f, 1.0f)
        val shader = SweepGradient(cx, cy, colors, positions)
        gradMatrix.reset()
        gradMatrix.postRotate(150f, cx, cy)
        shader.setLocalMatrix(gradMatrix)
        tachSweepShader = shader
        activeArcPaint.shader = shader

        val sideMargin = wf * 0.025f
        val topY = hf * 0.17f
        val botY = hf * 0.94f
        val podWidth = (cx - bezelR) - sideMargin * 1.8f

        leftPodRect.set(sideMargin, topY, sideMargin + podWidth, botY)
        rightPodRect.set(wf - sideMargin - podWidth, topY, wf - sideMargin, botY)

        val subR = min(podWidth * 0.36f, (botY - topY) * 0.24f)
        val lCx = leftPodRect.centerX()
        val lCy = topY + subR * 1.45f
        tempArcRect.set(lCx - subR, lCy - subR, lCx + subR, lCy + subR)

        val rCx = rightPodRect.centerX()
        val rCy = topY + subR * 1.45f
        leanArcRect.set(rCx - subR, rCy - subR, rCx + subR, rCy + subR)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val dt = ((frameTimeNanos - lastFrameNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
        lastFrameNs = frameTimeNanos

        updateTelemetryPhysics(dt)
        invalidate()
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun updateTelemetryPhysics(dt: Float) {
        val alpha = 1f - exp(-14f * dt)

        if (demoMode) {
            val t = ((SystemClock.uptimeMillis() - demoStartMs) % 14000L) / 1000f
            // Simulate 1st -> 4th gear pull up to 10,200 RPM with cornering lean
            val targetRpm: Float
            val targetSpeed: Float
            val gear: String
            when {
                t < 3.2f -> {
                    val p = t / 3.2f
                    targetRpm = 1600f + p * 8300f
                    targetSpeed = p * 54f
                    gear = "1"
                }
                t < 6.4f -> {
                    val p = (t - 3.2f) / 3.2f
                    targetRpm = 6200f + p * 3700f
                    targetSpeed = 54f + p * 34f
                    gear = "2"
                }
                t < 9.8f -> {
                    val p = (t - 6.4f) / 3.4f
                    targetRpm = 6800f + p * 3300f
                    targetSpeed = 88f + p * 36f
                    gear = "3"
                }
                else -> {
                    val p = (t - 9.8f) / 4.2f
                    targetRpm = 9800f - p * 6500f
                    targetSpeed = 124f - p * 82f
                    gear = if (p < 0.5f) "4" else "2"
                }
            }
            val targetLean = sin(t * 0.9f) * 32f
            val targetTemp = 92f + (t / 14f) * 26f

            dispRpm += (targetRpm - dispRpm) * alpha
            dispSpeed += (targetSpeed - dispSpeed) * alpha
            dispLean += (targetLean - dispLean) * alpha
            dispTemp += (targetTemp - dispTemp) * alpha
            dispFuel = 5f
            dispVolt = 14.3f
            dispGear = gear
        } else {
            val zukiLive = SuzukiBlePoller.hasLiveData
            val rawSpeed = if (zukiLive) SuzukiBlePoller.liveSpeedKmh.toFloat() else readNumberField(fSpeed, 0f).coerceIn(0f, 220f)
            val rawRpm = readNumberField(fRpm, 0f).coerceIn(0f, MAX_RPM)
            val rawTemp = if (zukiLive && SuzukiBlePoller.liveEngineTempC >= 0) {
                SuzukiBlePoller.liveEngineTempC.toFloat()
            } else {
                readNumberField(fTemp, dispTemp).coerceIn(0f, 150f)
            }
            val rawFuel = if (zukiLive && SuzukiBlePoller.liveFuelBars >= 0) {
                SuzukiBlePoller.liveFuelBars.toFloat()
            } else {
                readNumberField(fFuel, dispFuel).coerceIn(0f, 6f)
            }
            val rawVolt = readNumberField(fVolt, dispVolt).coerceIn(9f, 16.5f)
            val rawOdo = if (zukiLive && SuzukiBlePoller.liveOdoKm > 0) {
                SuzukiBlePoller.liveOdoKm
            } else {
                readNumberField(fOdo, dispOdo.toFloat()).toInt()
            }
            val hudLean = readNumberField(fLean, Float.NaN)
            val targetLean = if (!hudLean.isNaN()) hudLean else sensorLeanDeg

            // If cluster gives speed without OBD2 RPM, synthesize realistic cruising RPM estimate
            val effectiveRpm = if (rawRpm > 100f) {
                rawRpm
            } else if (rawSpeed > 2f) {
                (1600f + rawSpeed * 64f).coerceIn(1500f, 10200f)
            } else {
                0f
            }

            dispSpeed += (rawSpeed - dispSpeed) * alpha
            dispRpm += (effectiveRpm - dispRpm) * alpha
            dispTemp += (rawTemp - dispTemp) * alpha
            dispFuel += (rawFuel - dispFuel) * alpha
            dispVolt += (rawVolt - dispVolt) * alpha
            dispLean += (targetLean - dispLean) * alpha
            if (rawOdo > 0) dispOdo = rawOdo

            dispGear = estimateGear(dispSpeed, dispRpm)
        }

        if (dispLean < -peakLeftLean) peakLeftLean = -dispLean
        if (dispLean > peakRightLean) peakRightLean = dispLean
    }

    private fun estimateGear(speedKmh: Float, rpm: Float): String {
        if (speedKmh < 3f) return "N"
        if (rpm < 1200f) return "-"
        val ratio = rpm / speedKmh
        return when {
            ratio > 155f -> "1"
            ratio > 112f -> "2"
            ratio > 88f -> "3"
            ratio > 73f -> "4"
            ratio > 62f -> "5"
            else -> "6"
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Base radial cockpit background
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        when (currentTheme) {
            CockpitTheme.REALDASH_GT -> drawRealDashGt(canvas, w, h)
            CockpitTheme.SUZUKI_RALLY -> drawSuzukiRally(canvas, w, h)
            CockpitTheme.CYBER_HUD -> drawCyberHud(canvas, w, h)
        }
    }

    // =========================================================================
    // THEME 1: REALDASH GT (240-deg Sweeping Tach, Needle, Shift LEDs, Twin Pods)
    // =========================================================================
    private fun drawRealDashGt(canvas: Canvas, w: Float, h: Float) {
        // Subtle technical background grid
        val step = h * 0.12f
        var gx = step
        while (gx < w) {
            canvas.drawLine(gx, 0f, gx, h, gridPaint)
            gx += step
        }

        // Top 16-LED Sequential Shift Light Array
        drawShiftLightBar(canvas, w * 0.22f, h * 0.105f, w * 0.78f, h * 0.135f)

        val cx = mainTachRect.centerX()
        val cy = mainTachRect.centerY()
        val dialR = mainTachRect.width() * 0.5f

        // Outer metallic bezel ring
        podBorderPaint.color = if (dispRpm >= SHIFT_RPM) 0xFFFF1744.toInt() else 0xFF1E293B.toInt()
        podBorderPaint.strokeWidth = 3f
        canvas.drawOval(outerBezelRect, podBorderPaint)

        // Tachometer track + live SweepGradient powerband
        val strokeW = dialR * 0.14f
        trackArcPaint.strokeWidth = strokeW
        activeArcPaint.strokeWidth = strokeW

        canvas.drawArc(mainTachRect, 150f, 240f, false, trackArcPaint)
        val rpmFrac = (dispRpm / MAX_RPM).coerceIn(0f, 1f)
        canvas.drawArc(mainTachRect, 150f, 240f * rpmFrac, false, activeArcPaint)

        // Major & minor radial tick marks (0 to 11k RPM)
        val totalTicks = 55
        for (i in 0..totalTicks) {
            val frac = i.toFloat() / totalTicks
            val angleDeg = 150f + frac * 240f
            val rad = Math.toRadians(angleDeg.toDouble())
            val isMajor = (i % 5 == 0)
            val tickRpm = frac * MAX_RPM

            val innerR = dialR - strokeW * 0.65f - (if (isMajor) dialR * 0.09f else dialR * 0.045f)
            val outerR = dialR - strokeW * 0.65f

            tickPaint.strokeWidth = if (isMajor) 4f else 2f
            tickPaint.color = when {
                tickRpm >= REDLINE_RPM -> 0xFFFF1744.toInt()
                tickRpm <= dispRpm -> 0xFFE2E8F0.toInt()
                else -> 0xFF475569.toInt()
            }

            val x1 = cx + cos(rad).toFloat() * innerR
            val y1 = cy + sin(rad).toFloat() * innerR
            val x2 = cx + cos(rad).toFloat() * outerR
            val y2 = cy + sin(rad).toFloat() * outerR
            canvas.drawLine(x1, y1, x2, y2, tickPaint)

            if (isMajor) {
                val num = i / 5
                val textR = innerR - dialR * 0.11f
                val tx = cx + cos(rad).toFloat() * textR
                val ty = cy + sin(rad).toFloat() * textR + dialR * 0.035f
                dialNumPaint.textSize = dialR * 0.095f
                dialNumPaint.color = if (num >= 9) 0xFFFF5252.toInt() else 0xFFCBD5E1.toInt()
                canvas.drawText(num.toString(), tx, ty, dialNumPaint)
            }
        }

        // Glowing Analog Needle
        val needleAngle = 150f + rpmFrac * 240f
        canvas.save()
        canvas.rotate(needleAngle, cx, cy)
        needlePath.reset()
        needlePath.moveTo(cx - dialR * 0.08f, cy - 4f)
        needlePath.lineTo(cx + dialR * 0.94f, cy - 1.5f)
        needlePath.lineTo(cx + dialR * 0.94f, cy + 1.5f)
        needlePath.lineTo(cx - dialR * 0.08f, cy + 4f)
        needlePath.close()
        canvas.drawPath(needlePath, needleGlowPaint)
        canvas.drawPath(needlePath, needlePaint)
        canvas.restore()

        // Center Speed & Gear Core
        canvas.drawCircle(cx, cy, dialR * 0.44f, hubPaint)
        podBorderPaint.color = 0xFF1E293B.toInt()
        podBorderPaint.strokeWidth = 2f
        canvas.drawCircle(cx, cy, dialR * 0.44f, podBorderPaint)

        speedTextPaint.textSize = dialR * 0.36f
        canvas.drawText(dispSpeed.roundToInt().toString(), cx, cy + dialR * 0.08f, speedTextPaint)

        labelTextPaint.textSize = dialR * 0.085f
        labelTextPaint.color = 0xFF38BDF8.toInt()
        val gtSub = if (dispGpsSpeed >= 0f) "KM/H  •  GPS " + dispGpsSpeed.roundToInt() else "KM/H  •  5S BLE"
        canvas.drawText(gtSub, cx, cy + dialR * 0.21f, labelTextPaint)

        // Gear badge inside bottom of tach
        valueTextPaint.textSize = dialR * 0.14f
        valueTextPaint.color = if (dispGear == "N") 0xFF10B981.toInt() else 0xFFF59E0B.toInt()
        canvas.drawText("G " + dispGear, cx, cy + dialR * 0.36f, valueTextPaint)

        // Digital RPM readout below tach
        labelTextPaint.textSize = dialR * 0.09f
        labelTextPaint.color = 0xFF94A3B8.toInt()
        canvas.drawText(dispRpm.roundToInt().toString() + " RPM", cx, cy + dialR * 0.72f, labelTextPaint)

        // Left Pod: Oil/Engine Temp + Fuel Level
        drawLeftTelemetryPod(canvas)

        // Right Pod: Artificial Horizon Lean Angle + Voltage & ODO
        drawRightTelemetryPod(canvas)
    }

    private fun drawShiftLightBar(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        val count = 16
        val gap = 6f
        val segW = (right - left - gap * (count - 1)) / count
        val strobeOn = ((SystemClock.uptimeMillis() / 70L) % 2L == 0L)
        val isShiftOver = dispRpm >= SHIFT_RPM

        for (i in 0 until count) {
            val threshold = 5500f + (i.toFloat() / (count - 1)) * 4500f
            val lit = dispRpm >= threshold
            val x1 = left + i * (segW + gap)
            ledRect.set(x1, top, x1 + segW, bottom)

            ledPaint.color = when {
                isShiftOver && strobeOn -> 0xFFFF1744.toInt()
                isShiftOver && !strobeOn -> 0xFFFFFFFF.toInt()
                !lit -> 0xFF162033.toInt()
                i < 6 -> 0xFF10B981.toInt()
                i < 11 -> 0xFFF59E0B.toInt()
                else -> 0xFFFF1744.toInt()
            }
            canvas.drawRoundRect(ledRect, 5f, 5f, ledPaint)
        }
    }

    private fun drawLeftTelemetryPod(canvas: Canvas) {
        podBorderPaint.color = if (dispTemp >= 118f) 0xFFFF1744.toInt() else 0xFF1E293B.toInt()
        podBorderPaint.strokeWidth = 2.5f
        canvas.drawRoundRect(leftPodRect, 24f, 24f, podBgPaint)
        canvas.drawRoundRect(leftPodRect, 24f, 24f, podBorderPaint)

        val cx = tempArcRect.centerX()
        val cy = tempArcRect.centerY()
        val r = tempArcRect.width() * 0.5f

        subArcPaint.strokeWidth = r * 0.18f
        subArcPaint.color = 0xFF1E293B.toInt()
        canvas.drawArc(tempArcRect, 140f, 260f, false, subArcPaint)

        val tempFrac = ((dispTemp - 40f) / 90f).coerceIn(0f, 1f)
        subArcPaint.color = when {
            dispTemp >= 118f -> 0xFFFF1744.toInt()
            dispTemp >= 108f -> 0xFFF59E0B.toInt()
            dispTemp < 65f -> 0xFF38BDF8.toInt()
            else -> 0xFF10B981.toInt()
        }
        canvas.drawArc(tempArcRect, 140f, 260f * tempFrac, false, subArcPaint)

        valueTextPaint.textSize = r * 0.44f
        valueTextPaint.color = subArcPaint.color
        canvas.drawText((if (dispTemp > 0.5f) dispTemp.roundToInt().toString() + "°C" else "--°C"), cx, cy + r * 0.14f, valueTextPaint)

        labelTextPaint.textSize = r * 0.22f
        labelTextPaint.color = 0xFF94A3B8.toInt()
        canvas.drawText("OIL TEMP", cx, cy + r * 0.65f, labelTextPaint)

        // 6-Bar Fuel Gauge in bottom half of left pod
        val barAreaTop = leftPodRect.top + leftPodRect.height() * 0.64f
        val barAreaBot = leftPodRect.bottom - leftPodRect.height() * 0.12f
        val barLeft = leftPodRect.left + leftPodRect.width() * 0.14f
        val barRight = leftPodRect.right - leftPodRect.width() * 0.14f
        val bars = 6
        val gap = 6f
        val bw = (barRight - barLeft - gap * (bars - 1)) / bars
        val litBars = dispFuel.roundToInt().coerceIn(0, bars)

        for (b in 0 until bars) {
            val bx = barLeft + b * (bw + gap)
            ledRect.set(bx, barAreaTop, bx + bw, barAreaBot)
            ledPaint.color = when {
                b >= litBars -> 0xFF1E293B.toInt()
                litBars <= 1 -> 0xFFF59E0B.toInt()
                else -> 0xFF38BDF8.toInt()
            }
            canvas.drawRoundRect(ledRect, 6f, 6f, ledPaint)
        }
        labelTextPaint.textSize = r * 0.21f
        canvas.drawText("FUEL  " + litBars + "/6", cx, barAreaBot + r * 0.34f, labelTextPaint)
    }

    private fun drawRightTelemetryPod(canvas: Canvas) {
        podBorderPaint.color = 0xFF1E293B.toInt()
        podBorderPaint.strokeWidth = 2.5f
        canvas.drawRoundRect(rightPodRect, 24f, 24f, podBgPaint)
        canvas.drawRoundRect(rightPodRect, 24f, 24f, podBorderPaint)

        val cx = leanArcRect.centerX()
        val cy = leanArcRect.centerY()
        val r = leanArcRect.width() * 0.5f

        // RealDash Gyro Artificial Horizon
        subArcPaint.strokeWidth = r * 0.14f
        subArcPaint.color = 0xFF1E293B.toInt()
        canvas.drawArc(leanArcRect, 180f, 180f, false, subArcPaint)

        canvas.save()
        canvas.rotate(-dispLean, cx, cy)
        horizonPaint.color = if (abs(dispLean) > 35f) 0xFFF59E0B.toInt() else 0xFF00E5FF.toInt()
        canvas.drawLine(cx - r * 0.78f, cy, cx + r * 0.78f, cy, horizonPaint)
        canvas.drawLine(cx, cy - r * 0.22f, cx, cy + r * 0.22f, horizonPaint)
        canvas.restore()

        val sideTag = when {
            dispLean < -1.5f -> "L " + abs(dispLean).roundToInt() + "°"
            dispLean > 1.5f -> "R " + abs(dispLean).roundToInt() + "°"
            else -> "0°"
        }
        valueTextPaint.textSize = r * 0.42f
        valueTextPaint.color = 0xFFF8FAFC.toInt()
        canvas.drawText(sideTag, cx, cy + r * 0.55f, valueTextPaint)

        labelTextPaint.textSize = r * 0.19f
        labelTextPaint.color = 0xFF64748B.toInt()
        canvas.drawText(
            "MAX L" + peakLeftLean.roundToInt() + "°  R" + peakRightLean.roundToInt() + "°",
            cx,
            cy + r * 0.85f,
            labelTextPaint
        )

        // Bottom half: Battery Voltage & Odometer
        val midY = rightPodRect.top + rightPodRect.height() * 0.68f
        valueTextPaint.textSize = r * 0.40f
        valueTextPaint.color = if (dispVolt < 12.2f) 0xFFF59E0B.toInt() else 0xFF10B981.toInt()
        canvas.drawText(String.format("%.1f V", dispVolt), cx, midY, valueTextPaint)

        labelTextPaint.textSize = r * 0.21f
        labelTextPaint.color = 0xFF94A3B8.toInt()
        canvas.drawText("ODO " + dispOdo + " KM", cx, midY + r * 0.46f, labelTextPaint)
    }

    // =========================================================================
    // THEME 2: SUZUKI RALLY (Adventure Tower + Segmented Powerband + Big Cards)
    // =========================================================================
    private fun drawSuzukiRally(canvas: Canvas, w: Float, h: Float) {
        val pad = w * 0.03f
        val barTop = h * 0.13f
        val barBot = h * 0.22f
        val segs = 28
        val gap = 5f
        val sw = (w - pad * 2f - gap * (segs - 1)) / segs
        val litSegs = ((dispRpm / MAX_RPM) * segs).roundToInt().coerceIn(0, segs)

        for (i in 0 until segs) {
            val sx = pad + i * (sw + gap)
            ledRect.set(sx, barTop, sx + sw, barBot)
            ledPaint.color = when {
                i >= litSegs -> 0xFF162033.toInt()
                i < 16 -> 0xFF00E5FF.toInt()
                i < 22 -> 0xFFF59E0B.toInt()
                else -> 0xFFFF1744.toInt()
            }
            canvas.drawRoundRect(ledRect, 4f, 4f, ledPaint)
        }

        // Left Giant Speed + RPM Tower
        val leftBoxRight = w * 0.54f
        cardRect.set(pad, h * 0.25f, leftBoxRight, h * 0.94f)
        podBorderPaint.color = 0xFF1E293B.toInt()
        canvas.drawRoundRect(cardRect, 24f, 24f, podBgPaint)
        canvas.drawRoundRect(cardRect, 24f, 24f, podBorderPaint)

        val lCx = cardRect.centerX()
        speedTextPaint.textSize = h * 0.34f
        canvas.drawText(dispSpeed.roundToInt().toString(), lCx, h * 0.62f, speedTextPaint)

        labelTextPaint.textSize = h * 0.045f
        labelTextPaint.color = 0xFF38BDF8.toInt()
        val gpsTag = if (dispGpsSpeed >= 0f) dispGpsSpeed.roundToInt().toString() + " KM/H" else "--"
        canvas.drawText("BIKE KM/H   •   GPS: " + gpsTag, lCx, h * 0.74f, labelTextPaint)

        valueTextPaint.textSize = h * 0.08f
        valueTextPaint.color = if (dispGear == "N") 0xFF10B981.toInt() else 0xFFF59E0B.toInt()
        canvas.drawText("GEAR " + dispGear + "   |   ODO " + dispOdo + " KM", lCx, h * 0.87f, valueTextPaint)

        // Right 2x2 Rally Telemetry Cards
        val rLeft = leftBoxRight + pad * 0.7f
        val rRight = w - pad
        val midX = (rLeft + rRight) * 0.5f
        val topCardTop = h * 0.25f
        val midY = (topCardTop + h * 0.94f) * 0.5f
        val cGap = pad * 0.5f

        drawRallyCard(canvas, rLeft, topCardTop, midX - cGap * 0.5f, midY - cGap * 0.5f,
            "OIL TEMP", (if (dispTemp > 0.5f) dispTemp.roundToInt().toString() + "°C" else "--°C"),
            if (dispTemp >= 118f) 0xFFFF1744.toInt() else 0xFF10B981.toInt())

        drawRallyCard(canvas, midX + cGap * 0.5f, topCardTop, rRight, midY - cGap * 0.5f,
            "BANK ANGLE", abs(dispLean).roundToInt().toString() + "°",
            0xFF00E5FF.toInt())

        drawRallyCard(canvas, rLeft, midY + cGap * 0.5f, midX - cGap * 0.5f, h * 0.94f,
            "FUEL BARS", dispFuel.roundToInt().toString() + " / 6",
            if (dispFuel <= 1.2f) 0xFFF59E0B.toInt() else 0xFF38BDF8.toInt())

        drawRallyCard(canvas, midX + cGap * 0.5f, midY + cGap * 0.5f, rRight, h * 0.94f,
            "BATTERY", String.format("%.1fV", dispVolt),
            0xFF10B981.toInt())
    }

    private fun drawRallyCard(
        canvas: Canvas,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        title: String,
        value: String,
        accent: Int
    ) {
        cardRect.set(l, t, r, b)
        podBorderPaint.color = accent
        podBorderPaint.strokeWidth = 3f
        canvas.drawRoundRect(cardRect, 20f, 20f, podBgPaint)
        canvas.drawRoundRect(cardRect, 20f, 20f, podBorderPaint)

        val cx = cardRect.centerX()
        val cy = cardRect.centerY()
        labelTextPaint.textSize = (b - t) * 0.14f
        labelTextPaint.color = 0xFF94A3B8.toInt()
        canvas.drawText(title, cx, t + (b - t) * 0.28f, labelTextPaint)

        valueTextPaint.textSize = (b - t) * 0.30f
        valueTextPaint.color = accent
        canvas.drawText(value, cx, cy + (b - t) * 0.22f, valueTextPaint)
    }

    // =========================================================================
    // THEME 3: CYBER HUD (Minimalist Night / Windshield Telemetry Arcs)
    // =========================================================================
    private fun drawCyberHud(canvas: Canvas, w: Float, h: Float) {
        val cx = w * 0.5f
        val cy = h * 0.54f
        val r = min(h * 0.42f, w * 0.28f)

        mainTachRect.set(cx - r, cy - r, cx + r, cy + r)
        trackArcPaint.strokeWidth = r * 0.08f
        activeArcPaint.strokeWidth = r * 0.08f

        // Left & Right symmetric telemetry wings
        canvas.drawArc(mainTachRect, 125f, 110f, false, trackArcPaint)
        canvas.drawArc(mainTachRect, -55f, 110f, false, trackArcPaint)

        val rpmSweep = 110f * (dispRpm / MAX_RPM).coerceIn(0f, 1f)
        subArcPaint.strokeWidth = r * 0.08f
        subArcPaint.color = if (dispRpm >= SHIFT_RPM) 0xFFFF1744.toInt() else 0xFF00E5FF.toInt()
        canvas.drawArc(mainTachRect, 235f - rpmSweep, rpmSweep, false, subArcPaint)

        val tempSweep = 110f * ((dispTemp - 40f) / 90f).coerceIn(0f, 1f)
        subArcPaint.color = if (dispTemp >= 118f) 0xFFFF1744.toInt() else 0xFF10B981.toInt()
        canvas.drawArc(mainTachRect, -55f, tempSweep, false, subArcPaint)

        speedTextPaint.textSize = r * 0.56f
        canvas.drawText(dispSpeed.roundToInt().toString(), cx, cy + r * 0.16f, speedTextPaint)

        labelTextPaint.textSize = r * 0.11f
        labelTextPaint.color = 0xFF00E5FF.toInt()
        canvas.drawText(
            "GPS " + (if (dispGpsSpeed >= 0f) dispGpsSpeed.roundToInt().toString() else "--") + "   •   G" + dispGear + "   •   " + (if (dispTemp > 0.5f) dispTemp.roundToInt().toString() + "°C" else "--°C"),
            cx,
            cy + r * 0.44f,
            labelTextPaint
        )
    }
}