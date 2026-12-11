package com.vstrom.hud

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs
import kotlin.math.max

data class TelemetryState(
    val activeTab: Int = 0, // 0 = HUD, 1 = OBD/SENSORS, 2 = TRIP & APPS
    val demoMode: Boolean = false,
    val speedKmh: Int = 0,
    val gpsSpeedKmh: Int = 0,
    val obdSpeedKmh: Int? = null,
    val maxSpeedKmh: Int = 0,
    val speedSource: String = "GPS",
    val rpm: Int? = null,
    val engineTempC: Int? = null,
    val peakTempC: Int? = null,
    val intakeTempC: Int? = null,
    val throttlePct: Int? = null,
    val engineLoadPct: Int? = null,
    val batteryVolts: Double? = null,
    val bleConnected: Boolean = false,
    val obdConnected: Boolean = false,
    val fuelBars: Int = 0,
    val odoKm: Long = 0L,
    val dtcCodes: List<String> = emptyList(),
    val dtcStatus: String = "NO SCAN YET",
    val headingDeg: Int = 0,
    val leanAngleDeg: Int = 0,     // Negative = Left, Positive = Right
    val peakLeftDeg: Int = 0,
    val peakRightDeg: Int = 0,
    val tripDistanceKm: Double = 0.0,
    val tripStartMs: Long = System.currentTimeMillis(),
    val navTitle: String = "",
    val navSubtext: String = ""
)

object HudData {
    val state = MutableStateFlow(TelemetryState())
    private var lastSpeedUpdateMs: Long = 0L

    @Volatile private var rawRollDeg: Float = 0f
    @Volatile private var zeroRollDeg: Float = 0f
    @Volatile private var rawGx: Float = 1f
    @Volatile private var orientationSign: Float = 1f

    fun setTab(index: Int) {
        state.update { it.copy(activeTab = index.coerceIn(0, 2)) }
    }

    fun toggleDemoMode() {
        state.update { it.copy(demoMode = !it.demoMode) }
    }

    fun updateHeading(deg: Int) {
        state.update { it.copy(headingDeg = (deg + 360) % 360) }
    }

    fun updateRawRoll(rollDeg: Float, gx: Float) {
        rawRollDeg = rollDeg
        rawGx = gx
        var diff = (rollDeg - zeroRollDeg) * orientationSign
        while (diff > 180f) diff -= 360f
        while (diff < -180f) diff += 360f
        val clamped = diff.toInt().coerceIn(-65, 65)

        state.update { cur ->
            val newPeakL = if (clamped < 0) max(cur.peakLeftDeg, abs(clamped)) else cur.peakLeftDeg
            val newPeakR = if (clamped > 0) max(cur.peakRightDeg, clamped) else cur.peakRightDeg
            cur.copy(
                leanAngleDeg = clamped,
                peakLeftDeg = newPeakL,
                peakRightDeg = newPeakR
            )
        }
    }

    fun calibrateUpright() {
        zeroRollDeg = rawRollDeg
        orientationSign = if (rawGx >= 0f) 1f else -1f
        state.update { it.copy(leanAngleDeg = 0) }
    }

    fun onBleDisconnected() { state.update { it.copy(bleConnected = false) } }

    fun updateClusterBle(bleSpeedKmh: Int, engineTempC: Int, fuelBars: Int, odoKm: Long) {
        state.update { cur ->
            val activeSpeed = if (cur.obdConnected) cur.speedKmh else bleSpeedKmh
            cur.copy(
                bleConnected = true,
                speedKmh = activeSpeed,
                maxSpeedKmh = max(cur.maxSpeedKmh, activeSpeed),
                speedSource = if (cur.obdConnected) "OBD2" else "CLUSTER BLE",
                engineTempC = engineTempC,
                peakTempC = cur.peakTempC?.let { max(it, engineTempC) } ?: engineTempC,
                fuelBars = fuelBars,
                odoKm = odoKm
            )
        }
    }

    fun updateGpsSpeed(kmh: Int) {
        val now = System.currentTimeMillis()
        state.update { cur ->
            val dtHours = if (lastSpeedUpdateMs > 0L) ((now - lastSpeedUpdateMs).coerceIn(0L, 5000L)) / 3600000.0 else 0.0
            val addedKm = if (!cur.obdConnected && kmh >= 2) kmh * dtHours else 0.0
            val activeSpeed = if (!cur.obdConnected) kmh else cur.speedKmh
            cur.copy(
                gpsSpeedKmh = kmh,
                speedKmh = activeSpeed,
                maxSpeedKmh = max(cur.maxSpeedKmh, activeSpeed),
                speedSource = if (cur.obdConnected) "OBD2" else "GPS",
                tripDistanceKm = cur.tripDistanceKm + addedKm
            )
        }
        lastSpeedUpdateMs = now
    }

    fun updateObd(
        rpm: Int,
        tempC: Int,
        spdKmh: Int,
        volts: Double,
        throttle: Int?,
        load: Int?,
        intakeC: Int?
    ) {
        val now = System.currentTimeMillis()
        state.update { cur ->
            val dtHours = if (lastSpeedUpdateMs > 0L) ((now - lastSpeedUpdateMs).coerceIn(0L, 5000L)) / 3600000.0 else 0.0
            val addedKm = if (spdKmh >= 2) spdKmh * dtHours else 0.0
            val newPeak = cur.peakTempC?.let { max(it, tempC) } ?: tempC
            cur.copy(
                obdConnected = true,
                rpm = rpm,
                engineTempC = tempC,
                peakTempC = newPeak,
                obdSpeedKmh = spdKmh,
                speedKmh = spdKmh,
                maxSpeedKmh = max(cur.maxSpeedKmh, spdKmh),
                speedSource = "OBD2",
                batteryVolts = volts,
                throttlePct = throttle,
                engineLoadPct = load,
                intakeTempC = intakeC,
                tripDistanceKm = cur.tripDistanceKm + addedKm
            )
        }
        lastSpeedUpdateMs = now
    }

    fun updateDtc(codes: List<String>, status: String) {
        state.update { it.copy(dtcCodes = codes, dtcStatus = status) }
    }

    fun resetTrip() {
        state.update {
            it.copy(
                tripDistanceKm = 0.0,
                maxSpeedKmh = 0,
                peakLeftDeg = 0,
                peakRightDeg = 0,
                tripStartMs = System.currentTimeMillis()
            )
        }
    }

    fun updateNav(title: String, subtext: String) {
        state.update { it.copy(navTitle = title, navSubtext = subtext) }
    }

    fun updateClusterTelemetry(speedKmh: Int, engineTempC: Int, fuelBars: Int, odometerKm: Int) {
        try {
            val cls = this::class.java
            listOf("speed", "speedKmh", "clusterSpeed").forEach { n ->
                cls.declaredFields.firstOrNull { it.name.equals(n, true) }?.apply { isAccessible = true; set(this@HudData, speedKmh) }
            }
            listOf("engineTemp", "engineTempC", "coolantTemp", "oilTemp").forEach { n ->
                cls.declaredFields.firstOrNull { it.name.equals(n, true) }?.apply { isAccessible = true; set(this@HudData, engineTempC) }
            }
            listOf("fuel", "fuelBars", "fuelLevel").forEach { n ->
                cls.declaredFields.firstOrNull { it.name.equals(n, true) }?.apply { isAccessible = true; set(this@HudData, fuelBars) }
            }
            listOf("odo", "odometer", "odometerKm").forEach { n ->
                cls.declaredFields.firstOrNull { it.name.equals(n, true) }?.apply { isAccessible = true; set(this@HudData, odometerKm) }
            }
        } catch (_: Exception) {}
    }
}
