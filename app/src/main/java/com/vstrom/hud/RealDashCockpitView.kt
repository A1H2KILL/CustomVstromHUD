package com.vstrom.hud

import android.content.Context
import android.graphics.*
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import kotlinx.coroutines.flow.StateFlow
import java.lang.reflect.Field
import java.util.Locale
import kotlin.math.*

enum class CockpitTheme(val label: String) {
    REALDASH_GT("GT"),
    SUZUKI_RALLY("RALLY"),
    CYBER_HUD("CYBER")
}

class RealDashCockpitView(context: Context) : View(context), SensorEventListener {

    companion object {
        private const val PREFS_NAME = "vstrom_cockpit_prefs"
        private const val KEY_THEME = "cockpit_theme"
        private const val MAX_RPM = 11000f
        private const val REDLINE_RPM = 9000f
    }

    var onThemeCycled: ((CockpitTheme) -> Unit)? = null
    var onAmbientLuxChanged: ((Float) -> Unit)? = null

    var currentTheme: CockpitTheme = loadSavedTheme()
        private set

    var demoMode: Boolean = false
        set(value) {
            field = value
            demoStartMs = SystemClock.uptimeMillis()
            if (!value) {
                dispSpeed = 0f
                dispGpsSpeed = -1f
                dispRpm = 0f
                peakHoldRpm = 0f
                dispTps = 0f
                dispTemp = 0f
                dispFuel = 0f
                dispOdo = 0
                dispGear = "N"
            }
            forceNextDraw = true
            invalidate()
        }

    private var dispRpm = 0f
    private var peakHoldRpm = 0f
    private var peakHoldUntilMs = 0L
    private var dispSpeed = 0f
    private var dispGpsSpeed = -1f
    private var dispTps = 0f
    private var dispTemp = 0f
    private var dispFuel = 0f
    private var dispVolt = 0f
    private var dispLean = 0f
    private var rawSensorLeanDeg = 0f
    private var sensorLeanDeg = 0f
    private var rawLonG = 0f
    private var dispLonG = 0f
    private var peakLeftLean = 0f
    private var peakRightLean = 0f
    private var dispOdo = 0
    private var dispGear = "N"
    private var highSunContrast = false
    private var lastLuxNotifyMs = 0L

    private var lastFrameNs = 0L
    private var lastDrawMs = 0L
    private var lastVisualHash = 0
    private var forceNextDraw = true
    private var demoStartMs = 0L
    private var attached = false
    private var renderPaused = false
    private var sensorActive = false

    private var cachedSpeedInt = -999
    private var cachedSpeedStr = "0"
    private var cachedTempInt = -999
    private var cachedTempStr = "--°C"
    private var cachedTripTenths = -999
    private var cachedTripStr = "0.0 KM"
    private var cachedTripShort = "TRIP 0.0"
    private var cachedVoltTenths = -999
    private var cachedVoltStr = "--.-V"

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
    private val lightSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)

    private var staticCache: Bitmap? = null
    private var cachedTheme: CockpitTheme? = null

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x1038BDF8
        strokeWidth = 1.5f
        style = Paint.Style.STROKE
    }
    private val podBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF070C16.toInt()
        style = Paint.Style.FILL
    }
    private val podBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1E293B.toInt()
        strokeWidth = 2.5f
        style = Paint.Style.STROKE
    }
    private val edgeAlertPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCFF1744.toInt()
        strokeWidth = 10f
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
    private val peakMarkerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E5FF.toInt()
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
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
    private val hubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF080D18.toInt()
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
    private val navBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEE0B1726.toInt()
        style = Paint.Style.FILL
    }
    private val navBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF10B981.toInt()
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }
    private val navLeftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF8FAFC.toInt()
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDD451A03.toInt()
        style = Paint.Style.FILL
    }
    private val launchBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDD064E3B.toInt()
        style = Paint.Style.FILL
    }

    private val mainTachRect = RectF()
    private val outerBezelRect = RectF()
    private val leftPodRect = RectF()
    private val rightPodRect = RectF()
    private val tempArcRect = RectF()
    private val leanArcRect = RectF()
    private val ledRect = RectF()
    private val cardRect = RectF()
    private val navRect = RectF()
    private val badgeRect = RectF()
    private val needlePath = Path()
    private val gradMatrix = Matrix()

    private val renderRunnable = object : Runnable {
        override fun run() {
            if (!attached || renderPaused) return
            val nowNs = System.nanoTime()
            val dt = ((nowNs - lastFrameNs) / 1_000_000_000f).coerceIn(0.005f, 0.35f)
            lastFrameNs = nowNs

            updateTelemetryPhysics(dt)

            val engineOrMoving = demoMode || dispSpeed > 1.5f || dispRpm > 400f
            val nowMs = SystemClock.uptimeMillis()
            val hash = computeVisualHash()
            val forceHeartbeat = (nowMs - lastDrawMs) >= 1000L

            if (forceNextDraw || engineOrMoving || hash != lastVisualHash || forceHeartbeat) {
                forceNextDraw = false
                lastVisualHash = hash
                lastDrawMs = nowMs
                invalidate()
            }

            // Smooth 40-60 FPS when engine is running/riding; drops to ultra-low idle FPS when parked
            val delay = when (TouringSettings.powerProfile) {
                TouringSettings.POWER_ULTRA_ECO -> if (engineOrMoving) 50L else 500L
                TouringSettings.POWER_PERFORMANCE -> if (engineOrMoving) 17L else 180L
                else -> if (engineOrMoving) 25L else 260L
            }
            postDelayed(this, delay)
        }
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        TouringSettings.load(context)
        bindHudDataReflection()
    }

    private fun computeVisualHash(): Int {
        var h = dispSpeed.roundToInt()
        h = 31 * h + (dispRpm / 50f).roundToInt()
        h = 31 * h + (peakHoldRpm / 100f).roundToInt()
        h = 31 * h + dispTps.roundToInt()
        h = 31 * h + dispTemp.roundToInt()
        h = 31 * h + dispFuel.roundToInt()
        h = 31 * h + (dispVolt * 10f).roundToInt()
        h = 31 * h + dispLean.roundToInt()
        h = 31 * h + dispOdo
        h = 31 * h + (if (MapsNavState.active) MapsNavState.lastUpdateMs.toInt() else 0)
        h = 31 * h + dispGpsSpeed.roundToInt()
        return h
    }

    fun getDisplaySnapshot(): Triple<Int, Int, Int> =
        Triple(dispSpeed.roundToInt(), dispTemp.roundToInt(), dispFuel.roundToInt())

    fun calibrateLeanZero(context: Context): Float {
        TouringSettings.setLeanAndGZero(context, rawSensorLeanDeg, rawLonG)
        sensorLeanDeg = 0f
        dispLean = 0f
        dispLonG = 0f
        peakLeftLean = 0f
        peakRightLean = 0f
        forceNextDraw = true
        invalidate()
        return rawSensorLeanDeg
    }

    fun resetPeakLean() {
        peakLeftLean = 0f
        peakRightLean = 0f
        peakHoldRpm = 0f
        forceNextDraw = true
        invalidate()
    }

    fun setRenderPaused(paused: Boolean) {
        if (renderPaused == paused) return
        renderPaused = paused
        if (paused) {
            removeCallbacks(renderRunnable)
            unregisterSensors()
        } else if (attached) {
            lastFrameNs = System.nanoTime()
            forceNextDraw = true
            registerSensors()
            removeCallbacks(renderRunnable)
            post(renderRunnable)
        }
    }

    private fun registerSensors() {
        if (sensorActive) return
        accelSensor?.let { sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        lightSensor?.let { sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        sensorActive = true
    }

    private fun unregisterSensors() {
        if (!sensorActive) return
        sensorManager?.unregisterListener(this)
        sensorActive = false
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
        cachedTheme = null
        forceNextDraw = true
        invalidate()
        onThemeCycled?.invoke(next)
        return next
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                cycleTheme()
                true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                ThermalAlertManager.speakStatusSummary(
                    context,
                    dispSpeed.roundToInt(),
                    dispTemp.roundToInt(),
                    if (SuzukiBlePoller.hasLiveData) SuzukiBlePoller.liveFuelBars else dispFuel.roundToInt()
                )
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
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
        attached = true
        if (!renderPaused) {
            lastFrameNs = System.nanoTime()
            forceNextDraw = true
            registerSensors()
            removeCallbacks(renderRunnable)
            post(renderRunnable)
        }
    }

    override fun onDetachedFromWindow() {
        attached = false
        removeCallbacks(renderRunnable)
        unregisterSensors()
        staticCache?.recycle()
        staticCache = null
        cachedTheme = null
        super.onDetachedFromWindow()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
            val ax = event.values[0]
            val ay = event.values[1]
            val az = event.values[2]
            val rawDeg = Math.toDegrees(atan2(ay.toDouble(), hypot(ax.toDouble(), az.toDouble()))).toFloat()
            rawSensorLeanDeg += (rawDeg - rawSensorLeanDeg) * 0.25f
            sensorLeanDeg = (rawSensorLeanDeg - TouringSettings.leanZeroOffsetDeg).coerceIn(-48f, 48f)

            val lonSampleG = (az / 9.81f)
            rawLonG += (lonSampleG - rawLonG) * 0.22f
            dispLonG = (rawLonG - TouringSettings.gZeroLon).coerceIn(-2.0f, 2.0f)
            MaintenanceAndTripManager.onGForceSample(dispLonG)
        } else if (event.sensor.type == Sensor.TYPE_LIGHT) {
            val lux = event.values[0]
            highSunContrast = lux > 2500f
            val now = SystemClock.uptimeMillis()
            if ((now - lastLuxNotifyMs) > 2500L) {
                lastLuxNotifyMs = now
                onAmbientLuxChanged?.invoke(lux)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) {
            if (rightPodRect.contains(event.x, event.y)) {
                resetPeakLean()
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

        cachedTheme = null
        forceNextDraw = true
    }

    private fun ensureStaticCache(w: Int, h: Int) {
        if (staticCache != null && cachedTheme == currentTheme &&
            staticCache!!.width == w && staticCache!!.height == h
        ) {
            return
        }
        staticCache?.recycle()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val c = Canvas(bmp)
        val wf = w.toFloat()
        val hf = h.toFloat()

        c.drawColor(Color.BLACK)

        when (currentTheme) {
            CockpitTheme.REALDASH_GT -> {
                val step = hf * 0.12f
                var gx = step
                while (gx < wf) {
                    c.drawLine(gx, 0f, gx, hf, gridPaint)
                    gx += step
                }

                val cx = mainTachRect.centerX()
                val cy = mainTachRect.centerY()
                val dialR = mainTachRect.width() * 0.5f
                val strokeW = dialR * 0.14f

                trackArcPaint.strokeWidth = strokeW
                c.drawArc(mainTachRect, 150f, 240f, false, trackArcPaint)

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
                    tickPaint.color = if (tickRpm >= REDLINE_RPM) 0xFFFF1744.toInt() else 0xFF64748B.toInt()

                    val x1 = cx + cos(rad).toFloat() * innerR
                    val y1 = cy + sin(rad).toFloat() * innerR
                    val x2 = cx + cos(rad).toFloat() * outerR
                    val y2 = cy + sin(rad).toFloat() * outerR
                    c.drawLine(x1, y1, x2, y2, tickPaint)

                    if (isMajor) {
                        val num = i / 5
                        val textR = innerR - dialR * 0.11f
                        val tx = cx + cos(rad).toFloat() * textR
                        val ty = cy + sin(rad).toFloat() * textR + dialR * 0.035f
                        dialNumPaint.textSize = dialR * 0.095f
                        dialNumPaint.color = if (num >= 9) 0xFFFF5252.toInt() else 0xFFCBD5E1.toInt()
                        c.drawText(num.toString(), tx, ty, dialNumPaint)
                    }
                }

                c.drawRoundRect(leftPodRect, 24f, 24f, podBgPaint)
                c.drawRoundRect(rightPodRect, 24f, 24f, podBgPaint)
                podBorderPaint.color = 0xFF1E293B.toInt()
                podBorderPaint.strokeWidth = 2.5f
                c.drawRoundRect(rightPodRect, 24f, 24f, podBorderPaint)

                val lR = tempArcRect.width() * 0.5f
                subArcPaint.strokeWidth = lR * 0.18f
                subArcPaint.color = 0xFF1E293B.toInt()
                c.drawArc(tempArcRect, 140f, 260f, false, subArcPaint)

                val rR = leanArcRect.width() * 0.5f
                subArcPaint.strokeWidth = rR * 0.14f
                c.drawArc(leanArcRect, 180f, 180f, false, subArcPaint)
            }
            CockpitTheme.SUZUKI_RALLY -> {
                val pad = wf * 0.03f
                val leftBoxRight = wf * 0.54f
                cardRect.set(pad, hf * 0.25f, leftBoxRight, hf * 0.94f)
                podBorderPaint.color = 0xFF1E293B.toInt()
                podBorderPaint.strokeWidth = 2.5f
                c.drawRoundRect(cardRect, 24f, 24f, podBgPaint)
                c.drawRoundRect(cardRect, 24f, 24f, podBorderPaint)
            }
            CockpitTheme.CYBER_HUD -> {
                val cx = wf * 0.5f
                val cy = hf * 0.54f
                val r = min(hf * 0.42f, wf * 0.28f)
                val rect = RectF(cx - r, cy - r, cx + r, cy + r)
                trackArcPaint.strokeWidth = r * 0.08f
                c.drawArc(rect, 125f, 110f, false, trackArcPaint)
                c.drawArc(rect, -55f, 110f, false, trackArcPaint)
            }
        }

        staticCache = bmp
        cachedTheme = currentTheme
    }

    private fun updateTelemetryPhysics(dt: Float) {
        val alpha = 1f - exp(-14f * dt)
        val rpmAlpha = 1f - exp(-28f * dt) // Crisp, snappy tach response on throttle blips

        if (demoMode) {
            val t = ((SystemClock.uptimeMillis() - demoStartMs) % 14000L) / 1000f
            val targetRpm: Float
            val targetSpeed: Float
            val targetTps: Float
            val gear: String
            when {
                t < 3.2f -> {
                    val p = t / 3.2f
                    targetRpm = 1600f + p * 8300f
                    targetSpeed = p * 54f
                    targetTps = 25f + p * 75f
                    gear = "1"
                }
                t < 6.4f -> {
                    val p = (t - 3.2f) / 3.2f
                    targetRpm = 6200f + p * 3700f
                    targetSpeed = 54f + p * 34f
                    targetTps = 88f
                    gear = "2"
                }
                t < 9.8f -> {
                    val p = (t - 6.4f) / 3.4f
                    targetRpm = 6800f + p * 3300f
                    targetSpeed = 88f + p * 36f
                    targetTps = 95f
                    gear = "3"
                }
                else -> {
                    val p = (t - 9.8f) / 4.2f
                    targetRpm = 9800f - p * 6500f
                    targetSpeed = 124f - p * 82f
                    targetTps = 5f
                    gear = if (p < 0.5f) "4" else "2"
                }
            }
            val targetLean = sin(t * 0.9f) * 32f
            val targetTemp = 92f + (t / 14f) * 26f

            dispRpm += (targetRpm - dispRpm) * rpmAlpha
            dispSpeed += (targetSpeed - dispSpeed) * alpha
            dispTps += (targetTps - dispTps) * rpmAlpha
            dispGpsSpeed = (dispSpeed * 0.94f).coerceAtLeast(0f)
            dispLean += (targetLean - dispLean) * alpha
            dispTemp += (targetTemp - dispTemp) * alpha
            dispFuel = 5f
            dispVolt = 14.3f
            dispOdo = 4558
            dispGear = gear
        } else {
            val obdLive = Obd2Manager.isLive && (System.currentTimeMillis() - Obd2Manager.lastFrameMs) < 3500L
            val zukiLive = SuzukiBlePoller.hasLiveData
            val gpsFresh = TouringSettings.gpsEnabled &&
                SuzukiBlePoller.liveGpsSpeedKmh >= 0f &&
                (System.currentTimeMillis() - SuzukiBlePoller.lastGpsFixMs) < 5000L
            dispGpsSpeed = if (gpsFresh) SuzukiBlePoller.liveGpsSpeedKmh else -1f

            val rawSpeed = when {
                obdLive -> Obd2Manager.liveSpeedKmh.toFloat()
                zukiLive -> SuzukiBlePoller.getPredictedBikeSpeedKmh()
                else -> readNumberField(fSpeed, 0f).coerceIn(0f, 220f)
            }

            val rawRpm = if (obdLive) {
                Obd2Manager.liveRpm.toFloat().coerceIn(0f, MAX_RPM)
            } else {
                val r = readNumberField(fRpm, 0f).coerceIn(0f, MAX_RPM)
                if (r > 100f) r else if (rawSpeed > 2f) (1600f + rawSpeed * 64f).coerceIn(1500f, 10200f) else 0f
            }

            val rawTps = if (obdLive) Obd2Manager.liveTpsPct.toFloat() else 0f

            val rawTemp = when {
                obdLive && Obd2Manager.liveTempC > 0 -> Obd2Manager.liveTempC.toFloat()
                zukiLive && SuzukiBlePoller.liveEngineTempC >= 0 -> SuzukiBlePoller.liveEngineTempC.toFloat()
                else -> readNumberField(fTemp, dispTemp).coerceIn(0f, 150f)
            }

            val rawFuel = if (zukiLive && SuzukiBlePoller.liveFuelBars >= 0) {
                SuzukiBlePoller.liveFuelBars.toFloat()
            } else {
                readNumberField(fFuel, dispFuel).coerceIn(0f, 6f)
            }

            val rawVolt = if (obdLive && Obd2Manager.liveVoltage > 8f) {
                Obd2Manager.liveVoltage
            } else {
                readNumberField(fVolt, 0f)
            }

            val rawOdo = if (zukiLive && SuzukiBlePoller.liveOdoKm > 0) {
                SuzukiBlePoller.liveOdoKm
            } else {
                readNumberField(fOdo, dispOdo.toFloat()).toInt()
            }
            val hudLean = readNumberField(fLean, Float.NaN)
            val targetLean = if (!hudLean.isNaN()) hudLean else sensorLeanDeg

            dispSpeed += (rawSpeed - dispSpeed) * alpha
            dispRpm += (rawRpm - dispRpm) * rpmAlpha
            dispTps += (rawTps - dispTps) * rpmAlpha
            dispTemp += (rawTemp - dispTemp) * alpha
            dispFuel += (rawFuel - dispFuel) * alpha
            if (rawVolt > 0f) dispVolt += (rawVolt - dispVolt) * alpha else dispVolt = 0f
            dispLean += (targetLean - dispLean) * alpha
            if (rawOdo > 0) dispOdo = rawOdo

            dispGear = estimateVStromGear(dispSpeed, dispRpm)
            MaintenanceAndTripManager.onLeanSample(dispLean)
            val perfSpeed = when {
                obdLive -> Obd2Manager.liveSpeedKmh.toFloat()
                gpsFresh -> SuzukiBlePoller.liveGpsSpeedKmh
                else -> rawSpeed
            }
            MaintenanceAndTripManager.onSpeedSample(context, perfSpeed, dispRpm.roundToInt())
        }

        // Peak RPM hold logic (holds peak for 2.2s, then decays smoothly)
        val nowUptime = SystemClock.uptimeMillis()
        if (TouringSettings.peakRpmHoldEnabled) {
            if (dispRpm >= peakHoldRpm) {
                peakHoldRpm = dispRpm
                peakHoldUntilMs = nowUptime + 2200L
            } else if (nowUptime > peakHoldUntilMs) {
                peakHoldRpm = (peakHoldRpm - 3200f * dt).coerceAtLeast(dispRpm)
            }
        } else {
            peakHoldRpm = 0f
        }

        if (dispLean < -peakLeftLean) peakLeftLean = -dispLean
        if (dispLean > peakRightLean) peakRightLean = dispLean

        val spInt = dispSpeed.roundToInt()
        if (spInt != cachedSpeedInt) {
            cachedSpeedInt = spInt
            cachedSpeedStr = spInt.toString()
        }
        val tInt = if (dispTemp > 0.5f) dispTemp.roundToInt() else -1
        if (tInt != cachedTempInt) {
            cachedTempInt = tInt
            cachedTempStr = if (tInt >= 0) tInt.toString() + "°C" else "--°C"
        }
        val tripTenths = (SuzukiBlePoller.liveTripAKm * 10.0).roundToInt()
        if (tripTenths != cachedTripTenths) {
            cachedTripTenths = tripTenths
            val fmt = String.format(Locale.US, "%.1f", tripTenths / 10.0)
            cachedTripStr = fmt + " KM"
            cachedTripShort = "TRIP " + fmt
        }
        val vTenths = (dispVolt * 10f).roundToInt()
        if (vTenths != cachedVoltTenths) {
            cachedVoltTenths = vTenths
            cachedVoltStr = if (vTenths > 50) String.format(Locale.US, "%.1fV", vTenths / 10f) else "--.-V"
        }
    }

    private fun estimateVStromGear(speedKmh: Float, rpm: Float): String {
        if (speedKmh < 3f) return "N"
        if (rpm < 1200f) return "-"
        val ratio = rpm / speedKmh
        return when {
            ratio > 158f -> "1"
            ratio > 115f -> "2"
            ratio > 93f -> "3"
            ratio > 79f -> "4"
            ratio > 69f -> "5"
            else -> "6"
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        ensureStaticCache(w, h)

        val wf = w.toFloat()
        val hf = h.toFloat()

        canvas.save()
        if (TouringSettings.burnInShiftEnabled) {
            val phase = ((SystemClock.uptimeMillis() / 60_000L) % 8L).toInt()
            val dx = when (phase) { 1, 2 -> 4f; 5, 6 -> -4f; else -> 0f }
            val dy = when (phase) { 2, 3 -> 3f; 6, 7 -> -3f; else -> 0f }
            canvas.translate(dx, dy)
        }

        staticCache?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        speedTextPaint.color = if (highSunContrast) Color.WHITE else 0xFFF8FAFC.toInt()

        when (currentTheme) {
            CockpitTheme.REALDASH_GT -> drawRealDashGtDynamic(canvas, wf, hf)
            CockpitTheme.SUZUKI_RALLY -> drawSuzukiRallyDynamic(canvas, wf, hf)
            CockpitTheme.CYBER_HUD -> drawCyberHudDynamic(canvas, wf, hf)
        }

        val navFresh = MapsNavState.active && (System.currentTimeMillis() - MapsNavState.lastUpdateMs) < 30_000L
        if (navFresh) {
            drawMapsNavBanner(canvas, wf, hf)
        }

        val launchRecent = (MaintenanceAndTripManager.last0to60Sec > 0f || MaintenanceAndTripManager.last40to100Sec > 0f) &&
            (System.currentTimeMillis() - MaintenanceAndTripManager.lastLaunchFinishMs) < 8000L
        if (!demoMode && launchRecent) {
            val msg = when {
                MaintenanceAndTripManager.last0to100Sec > 0f ->
                    String.format(Locale.US, "0-60: %.2fs  •  0-100: %.2fs", MaintenanceAndTripManager.last0to60Sec, MaintenanceAndTripManager.last0to100Sec)
                MaintenanceAndTripManager.last40to100Sec > 0f ->
                    String.format(Locale.US, "40-100 PULL: %.2fs", MaintenanceAndTripManager.last40to100Sec)
                else ->
                    String.format(Locale.US, "0-60 KM/H: %.2fs", MaintenanceAndTripManager.last0to60Sec)
            }
            drawBottomBadge(canvas, wf, hf, msg, launchBgPaint, 0xFF10B981.toInt(), Color.WHITE)
        } else if (!demoMode && dispSpeed < 2f && dispOdo > 0) {
            val dueText = MaintenanceAndTripManager.getDueAlertLabel(context, dispOdo)
            if (dueText != null) {
                drawBottomBadge(canvas, wf, hf, "⚠ " + dueText, badgeBgPaint, 0xFFF59E0B.toInt(), 0xFFFDE68A.toInt())
            }
        }

        // Peripheral-vision crimson edge pulse for critical oil temp or charging fault
        val criticalTemp = dispTemp >= TouringSettings.hotTempC.toFloat()
        val criticalVolt = (dispRpm > 1200f) && (dispVolt in 5.0f..12.0f || dispVolt > 15.1f)
        if (!demoMode && (criticalTemp || criticalVolt)) {
            if (((SystemClock.uptimeMillis() / 350L) % 2L) == 0L) {
                canvas.drawRect(5f, 5f, wf - 5f, hf - 5f, edgeAlertPaint)
            }
        }
        canvas.restore()
    }

    private fun drawMapsNavBanner(canvas: Canvas, w: Float, h: Float) {
        val bw = w * 0.54f
        val left = (w - bw) * 0.5f
        val top = h * 0.105f
        val bot = h * 0.235f
        navRect.set(left, top, left + bw, bot)
        canvas.drawRoundRect(navRect, 18f, 18f, navBgPaint)
        canvas.drawRoundRect(navRect, 18f, 18f, navBorderPaint)

        val bh = bot - top
        valueTextPaint.textSize = bh * 0.62f
        valueTextPaint.color = 0xFF10B981.toInt()
        canvas.drawText(MapsNavState.arrowGlyph, left + bh * 0.55f, top + bh * 0.72f, valueTextPaint)

        navLeftPaint.textSize = bh * 0.36f
        navLeftPaint.color = Color.WHITE
        val headline = MapsNavState.distanceText + "  •  " + MapsNavState.instructionText.take(26)
        canvas.drawText(headline, left + bh * 1.05f, top + bh * 0.48f, navLeftPaint)

        if (MapsNavState.etaText.isNotBlank()) {
            navLeftPaint.textSize = bh * 0.25f
            navLeftPaint.color = 0xFF38BDF8.toInt()
            canvas.drawText(MapsNavState.etaText, left + bh * 1.05f, top + bh * 0.82f, navLeftPaint)
        }
    }

    private fun drawBottomBadge(canvas: Canvas, w: Float, h: Float, msg: String, bg: Paint, borderColor: Int, textColor: Int) {
        val bw = w * 0.44f
        val left = (w - bw) * 0.5f
        val top = h * 0.905f
        val bot = h * 0.975f
        badgeRect.set(left, top, left + bw, bot)
        canvas.drawRoundRect(badgeRect, 14f, 14f, bg)
        podBorderPaint.color = borderColor
        podBorderPaint.strokeWidth = 2f
        canvas.drawRoundRect(badgeRect, 14f, 14f, podBorderPaint)

        labelTextPaint.textSize = (bot - top) * 0.48f
        labelTextPaint.color = textColor
        canvas.drawText(msg, w * 0.5f, top + (bot - top) * 0.68f, labelTextPaint)
    }

    private fun drawTpsStrip(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        ledRect.set(left, top, right, bottom)
        ledPaint.color = 0xFF162033.toInt()
        canvas.drawRoundRect(ledRect, 5f, 5f, ledPaint)

        val frac = (dispTps / 100f).coerceIn(0f, 1f)
        if (frac > 0.01f) {
            ledRect.set(left, top, left + (right - left) * frac, bottom)
            ledPaint.color = when {
                dispTps >= 80f -> 0xFFFF1744.toInt()
                dispTps >= 50f -> 0xFFF59E0B.toInt()
                else -> 0xFF00E5FF.toInt()
            }
            canvas.drawRoundRect(ledRect, 5f, 5f, ledPaint)
        }
    }

    private fun drawRealDashGtDynamic(canvas: Canvas, w: Float, h: Float) {
        val shiftRpm = TouringSettings.shiftRpm
        if (!MapsNavState.active) {
            drawShiftLightBar(canvas, w * 0.22f, h * 0.105f, w * 0.78f, h * 0.135f, shiftRpm)
        }

        val cx = mainTachRect.centerX()
        val cy = mainTachRect.centerY()
        val dialR = mainTachRect.width() * 0.5f

        podBorderPaint.color = if (dispRpm >= shiftRpm) 0xFFFF1744.toInt() else 0xFF1E293B.toInt()
        podBorderPaint.strokeWidth = 3f
        canvas.drawOval(outerBezelRect, podBorderPaint)

        val strokeW = dialR * 0.14f
        activeArcPaint.strokeWidth = strokeW
        val rpmFrac = (dispRpm / MAX_RPM).coerceIn(0f, 1f)
        if (rpmFrac > 0.005f) {
            canvas.drawArc(mainTachRect, 150f, 240f * rpmFrac, false, activeArcPaint)
        }

        // Peak RPM hold marker tick on outer tach band
        if (TouringSettings.peakRpmHoldEnabled && peakHoldRpm > dispRpm + 250f && peakHoldRpm > 2000f) {
            val pkFrac = (peakHoldRpm / MAX_RPM).coerceIn(0f, 1f)
            val pkRad = Math.toRadians((150f + pkFrac * 240f).toDouble())
            val rIn = dialR - strokeW * 0.55f
            val rOut = dialR + strokeW * 0.55f
            peakMarkerPaint.color = if (peakHoldRpm >= REDLINE_RPM) 0xFFFF1744.toInt() else 0xFF00E5FF.toInt()
            canvas.drawLine(
                cx + cos(pkRad).toFloat() * rIn,
                cy + sin(pkRad).toFloat() * rIn,
                cx + cos(pkRad).toFloat() * rOut,
                cy + sin(pkRad).toFloat() * rOut,
                peakMarkerPaint
            )
        }

        val needleAngle = 150f + rpmFrac * 240f
        canvas.save()
        canvas.rotate(needleAngle, cx, cy)
        needlePath.reset()
        needlePath.moveTo(cx - dialR * 0.08f, cy - 4f)
        needlePath.lineTo(cx + dialR * 0.94f, cy - 1.5f)
        needlePath.lineTo(cx + dialR * 0.94f, cy + 1.5f)
        needlePath.lineTo(cx - dialR * 0.08f, cy + 4f)
        needlePath.close()
        canvas.drawPath(needlePath, needlePaint)
        canvas.restore()

        canvas.drawCircle(cx, cy, dialR * 0.44f, hubPaint)
        podBorderPaint.color = 0xFF1E293B.toInt()
        podBorderPaint.strokeWidth = 2f
        canvas.drawCircle(cx, cy, dialR * 0.44f, podBorderPaint)

        speedTextPaint.textSize = dialR * 0.36f
        canvas.drawText(cachedSpeedStr, cx, cy + dialR * 0.08f, speedTextPaint)

        labelTextPaint.textSize = dialR * 0.072f
        labelTextPaint.color = 0xFF38BDF8.toInt()
        val srcTag = when {
            Obd2Manager.isLive -> "OBD2"
            dispGpsSpeed >= 0f -> "GPS " + dispGpsSpeed.roundToInt()
            else -> "5S BLE"
        }
        canvas.drawText("KM/H  •  " + srcTag, cx, cy + dialR * 0.21f, labelTextPaint)

        valueTextPaint.textSize = dialR * 0.14f
        valueTextPaint.color = if (dispGear == "N") 0xFF10B981.toInt() else 0xFFF59E0B.toInt()
        canvas.drawText("G " + dispGear, cx, cy + dialR * 0.36f, valueTextPaint)

        labelTextPaint.textSize = dialR * 0.088f
        labelTextPaint.color = 0xFF94A3B8.toInt()
        canvas.drawText(dispRpm.roundToInt().toString() + " RPM", cx, cy + dialR * 0.68f, labelTextPaint)

        if (Obd2Manager.isLive || demoMode) {
            drawTpsStrip(canvas, cx - dialR * 0.42f, cy + dialR * 0.74f, cx + dialR * 0.42f, cy + dialR * 0.80f)
            labelTextPaint.textSize = dialR * 0.068f
            labelTextPaint.color = 0xFF00E5FF.toInt()
            canvas.drawText("TPS " + dispTps.roundToInt() + "%", cx, cy + dialR * 0.90f, labelTextPaint)
        }

        drawLeftPodDynamic(canvas)
        drawRightPodDynamic(canvas)
    }

    private fun drawShiftLightBar(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, shiftRpm: Float) {
        val count = 16
        val gap = 6f
        val segW = (right - left - gap * (count - 1)) / count
        val strobeOn = ((SystemClock.uptimeMillis() / 90L) % 2L == 0L)
        val isShiftOver = dispRpm >= shiftRpm

        for (i in 0 until count) {
            val threshold = 5000f + (i.toFloat() / (count - 1)) * (shiftRpm - 5000f).coerceAtLeast(1000f)
            val lit = dispRpm >= threshold
            val x1 = left + i * (segW + gap)
            ledRect.set(x1, top, x1 + segW, bottom)

            ledPaint.color = when {
                isShiftOver && strobeOn -> 0xFFFF1744.toInt()
                isShiftOver && !strobeOn -> 0xFFFFFFFF.toInt()
                !lit -> 0xFF121A2B.toInt()
                i < 6 -> 0xFF10B981.toInt()
                i < 11 -> 0xFFF59E0B.toInt()
                else -> 0xFFFF1744.toInt()
            }
            canvas.drawRoundRect(ledRect, 5f, 5f, ledPaint)
        }
    }

    private fun drawLeftPodDynamic(canvas: Canvas) {
        val hotC = TouringSettings.hotTempC.toFloat()
        val warmC = TouringSettings.warmTempC.toFloat()
        podBorderPaint.color = if (dispTemp >= hotC) 0xFFFF1744.toInt() else 0xFF1E293B.toInt()
        podBorderPaint.strokeWidth = 2.5f
        canvas.drawRoundRect(leftPodRect, 24f, 24f, podBorderPaint)

        val cx = tempArcRect.centerX()
        val cy = tempArcRect.centerY()
        val r = tempArcRect.width() * 0.5f

        val tempFrac = ((dispTemp - 40f) / 90f).coerceIn(0f, 1f)
        subArcPaint.strokeWidth = r * 0.18f
        subArcPaint.color = when {
            dispTemp >= hotC -> 0xFFFF1744.toInt()
            dispTemp >= warmC -> 0xFFF59E0B.toInt()
            dispTemp < 65f -> 0xFF38BDF8.toInt()
            else -> 0xFF10B981.toInt()
        }
        if (tempFrac > 0.01f) {
            canvas.drawArc(tempArcRect, 140f, 260f * tempFrac, false, subArcPaint)
        }

        valueTextPaint.textSize = r * 0.44f
        valueTextPaint.color = subArcPaint.color
        canvas.drawText(cachedTempStr, cx, cy + r * 0.14f, valueTextPaint)

        labelTextPaint.textSize = r * 0.22f
        labelTextPaint.color = 0xFF94A3B8.toInt()
        canvas.drawText("OIL TEMP", cx, cy + r * 0.65f, labelTextPaint)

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
        val dte = MaintenanceAndTripManager.estimateRangeKm(litBars)
        labelTextPaint.textSize = r * 0.19f
        canvas.drawText("FUEL " + litBars + "/6 • ~" + dte + "KM", cx, barAreaBot + r * 0.34f, labelTextPaint)
    }

    private fun drawRightPodDynamic(canvas: Canvas) {
        val cx = leanArcRect.centerX()
        val cy = leanArcRect.centerY()
        val r = leanArcRect.width() * 0.5f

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

        val midY = rightPodRect.top + rightPodRect.height() * 0.68f
        valueTextPaint.textSize = r * 0.38f
        if (Obd2Manager.isLive || demoMode) {
            valueTextPaint.color = when {
                dispVolt in 1f..12.1f || dispVolt > 15.1f -> 0xFFFF1744.toInt()
                else -> 0xFF10B981.toInt()
            }
            canvas.drawText(cachedVoltStr, cx, midY, valueTextPaint)
            labelTextPaint.textSize = r * 0.18f
            labelTextPaint.color = 0xFF94A3B8.toInt()
            canvas.drawText(cachedTripShort, cx, midY + r * 0.34f, labelTextPaint)
            canvas.drawText("ODO " + dispOdo + " KM", cx, midY + r * 0.62f, labelTextPaint)
        } else {
            valueTextPaint.color = 0xFF10B981.toInt()
            canvas.drawText(cachedTripShort, cx, midY, valueTextPaint)
            labelTextPaint.textSize = r * 0.21f
            labelTextPaint.color = 0xFF94A3B8.toInt()
            canvas.drawText("ODO " + dispOdo + " KM", cx, midY + r * 0.46f, labelTextPaint)
        }
    }

    private fun drawSuzukiRallyDynamic(canvas: Canvas, w: Float, h: Float) {
        if (!MapsNavState.active) {
            val pad = w * 0.03f
            val barTop = h * 0.13f
            val barBot = h * 0.22f
            val segs = 28
            val gap = 5f
            val sw = (w - pad * 2f - gap * (segs - 1)) / segs
            val litSegs = ((dispRpm / MAX_RPM) * segs).roundToInt().coerceIn(0, segs)
            val pkSeg = if (TouringSettings.peakRpmHoldEnabled && peakHoldRpm > 2000f) {
                ((peakHoldRpm / MAX_RPM) * segs).roundToInt().coerceIn(0, segs - 1)
            } else -1

            for (i in 0 until segs) {
                val sx = pad + i * (sw + gap)
                ledRect.set(sx, barTop, sx + sw, barBot)
                ledPaint.color = when {
                    i == pkSeg && i >= litSegs -> 0xFFFFFFFF.toInt()
                    i >= litSegs -> 0xFF121A2B.toInt()
                    i < 16 -> 0xFF00E5FF.toInt()
                    i < 22 -> 0xFFF59E0B.toInt()
                    else -> 0xFFFF1744.toInt()
                }
                canvas.drawRoundRect(ledRect, 4f, 4f, ledPaint)
            }
        }

        val pad = w * 0.03f
        val leftBoxRight = w * 0.54f
        val lCx = (pad + leftBoxRight) * 0.5f

        speedTextPaint.textSize = h * 0.34f
        canvas.drawText(cachedSpeedStr, lCx, h * 0.58f, speedTextPaint)

        labelTextPaint.textSize = h * 0.040f
        labelTextPaint.color = 0xFF38BDF8.toInt()
        val subLine = if (Obd2Manager.isLive || demoMode) {
            dispRpm.roundToInt().toString() + " RPM   •   TPS " + dispTps.roundToInt() + "%"
        } else {
            val gpsTag = if (!TouringSettings.gpsEnabled) "OFF" else if (dispGpsSpeed >= 0f) dispGpsSpeed.roundToInt().toString() + " KM/H" else "--"
            "BIKE KM/H   •   GPS: " + gpsTag
        }
        canvas.drawText(subLine, lCx, h * 0.70f, labelTextPaint)

        if (Obd2Manager.isLive || demoMode) {
            drawTpsStrip(canvas, pad + w * 0.06f, h * 0.73f, leftBoxRight - w * 0.06f, h * 0.76f)
        }

        valueTextPaint.textSize = h * 0.072f
        valueTextPaint.color = if (dispGear == "N") 0xFF10B981.toInt() else 0xFFF59E0B.toInt()
        canvas.drawText("GEAR " + dispGear + "   •   ODO " + dispOdo + " KM", lCx, h * 0.87f, valueTextPaint)

        val rLeft = leftBoxRight + pad * 0.7f
        val rRight = w - pad
        val midX = (rLeft + rRight) * 0.5f
        val topCardTop = h * 0.25f
        val midY = (topCardTop + h * 0.94f) * 0.5f
        val cGap = pad * 0.5f

        val tempAccent = when {
            dispTemp >= TouringSettings.hotTempC -> 0xFFFF1744.toInt()
            dispTemp >= TouringSettings.warmTempC -> 0xFFF59E0B.toInt()
            else -> 0xFF10B981.toInt()
        }
        drawRallyCard(canvas, rLeft, topCardTop, midX - cGap * 0.5f, midY - cGap * 0.5f,
            "OIL TEMP", cachedTempStr, tempAccent)

        drawRallyCard(canvas, midX + cGap * 0.5f, topCardTop, rRight, midY - cGap * 0.5f,
            "BANK ANGLE", abs(dispLean).roundToInt().toString() + "°",
            0xFF00E5FF.toInt())

        val bars = dispFuel.roundToInt().coerceIn(0, 6)
        val dte = MaintenanceAndTripManager.estimateRangeKm(bars)
        drawRallyCard(canvas, rLeft, midY + cGap * 0.5f, midX - cGap * 0.5f, h * 0.94f,
            "FUEL (~" + dte + " KM)", bars.toString() + " / 6",
            if (dispFuel <= 1.2f) 0xFFF59E0B.toInt() else 0xFF38BDF8.toInt())

        if (Obd2Manager.isLive || demoMode) {
            val vColor = if (dispVolt in 1f..12.1f || dispVolt > 15.1f) 0xFFFF1744.toInt() else 0xFF10B981.toInt()
            drawRallyCard(canvas, midX + cGap * 0.5f, midY + cGap * 0.5f, rRight, h * 0.94f,
                "BATTERY (" + cachedTripShort + ")", cachedVoltStr, vColor)
        } else {
            drawRallyCard(canvas, midX + cGap * 0.5f, midY + cGap * 0.5f, rRight, h * 0.94f,
                "TRIP A", cachedTripStr, 0xFF10B981.toInt())
        }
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
        labelTextPaint.textSize = (b - t) * 0.13f
        labelTextPaint.color = 0xFF94A3B8.toInt()
        canvas.drawText(title, cx, t + (b - t) * 0.28f, labelTextPaint)

        valueTextPaint.textSize = (b - t) * 0.30f
        valueTextPaint.color = accent
        canvas.drawText(value, cx, cy + (b - t) * 0.22f, valueTextPaint)
    }

    private fun drawCyberHudDynamic(canvas: Canvas, w: Float, h: Float) {
        val cx = w * 0.5f
        val cy = h * 0.54f
        val r = min(h * 0.42f, w * 0.28f)
        cardRect.set(cx - r, cy - r, cx + r, cy + r)

        val rpmSweep = 110f * (dispRpm / MAX_RPM).coerceIn(0f, 1f)
        subArcPaint.strokeWidth = r * 0.08f
        subArcPaint.color = if (dispRpm >= TouringSettings.shiftRpm) 0xFFFF1744.toInt() else 0xFF00E5FF.toInt()
        if (rpmSweep > 0.5f) {
            canvas.drawArc(cardRect, 235f - rpmSweep, rpmSweep, false, subArcPaint)
        }

        val tempSweep = 110f * ((dispTemp - 40f) / 90f).coerceIn(0f, 1f)
        subArcPaint.color = if (dispTemp >= TouringSettings.hotTempC) 0xFFFF1744.toInt() else 0xFF10B981.toInt()
        if (tempSweep > 0.5f) {
            canvas.drawArc(cardRect, -55f, tempSweep, false, subArcPaint)
        }

        speedTextPaint.textSize = r * 0.56f
        canvas.drawText(cachedSpeedStr, cx, cy + r * 0.12f, speedTextPaint)

        labelTextPaint.textSize = r * 0.095f
        labelTextPaint.color = 0xFF00E5FF.toInt()
        val midTag = if (Obd2Manager.isLive || demoMode) {
            "TPS " + dispTps.roundToInt() + "%  •  " + cachedVoltStr
        } else {
            val gpsText = if (!TouringSettings.gpsEnabled) "OFF" else if (dispGpsSpeed >= 0f) dispGpsSpeed.roundToInt().toString() else "--"
            "GPS " + gpsText
        }
        canvas.drawText(
            midTag + "  •  G" + dispGear + "  •  " + cachedTempStr,
            cx,
            cy + r * 0.38f,
            labelTextPaint
        )

        labelTextPaint.textSize = r * 0.085f
        labelTextPaint.color = 0xFF94A3B8.toInt()
        canvas.drawText(
            String.format(Locale.US, "G-FORCE %+.2fG  •  LEAN %d°", dispLonG, dispLean.roundToInt()),
            cx,
            cy + r * 0.56f,
            labelTextPaint
        )
    }
}