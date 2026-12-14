package com.vstrom.hud

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*

data class ServiceItemStatus(
    val key: String,
    val label: String,
    val intervalKm: Int,
    val lastOdoKm: Int,
    val remainingKm: Int
)

data class TrackPoint(
    val timeMs: Long,
    val lat: Double,
    val lon: Double,
    val speedKmh: Float,
    val rpm: Int,
    val tpsPct: Int,
    val tempC: Int,
    val volts: Float,
    val mapKpa: Int,
    val iatC: Int,
    val stftPct: Float,
    val leanDeg: Float
)

object MaintenanceAndTripManager {

    private const val PREFS_NAME = "vstrom_touring_prefs"
    private const val KEY_CHAIN_ODO = "svc_chain_odo"
    private const val KEY_OIL_ODO = "svc_oil_odo"
    private const val KEY_FILTER_ODO = "svc_filter_odo"
    private const val KEY_VALVE_ODO = "svc_valve_odo"
    private const val KEY_LAST_REFUEL_ODO = "last_refuel_odo"
    private const val KEY_LAST_TANK_DIST = "last_tank_dist"
    private const val KEY_RIDE_HISTORY = "ride_history_list"
    private const val KEY_BEST_0_60 = "best_0_60_sec"
    private const val KEY_BEST_0_100 = "best_0_100_sec"
    private const val KEY_BEST_40_100 = "best_40_100_sec"

    const val INTERVAL_CHAIN_KM = 500
    const val INTERVAL_OIL_KM = 3500
    const val INTERVAL_FILTER_KM = 6000
    const val INTERVAL_VALVE_KM = 12000

    @Volatile var sessionActive: Boolean = false
    @Volatile var sessionDistanceKm: Double = 0.0
    @Volatile var sessionMovingMs: Long = 0L
    @Volatile var sessionMaxSpeedKmh: Int = 0
    @Volatile var sessionMaxRpm: Int = 0
    @Volatile var sessionPeakLeftLean: Float = 0f
    @Volatile var sessionPeakRightLean: Float = 0f
    @Volatile var sessionPeakTempC: Int = 0
    @Volatile var sessionPeakVoltage: Float = 0f
    @Volatile var sessionPeakAccelG: Float = 0f
    @Volatile var sessionPeakBrakeG: Float = 0f
    @Volatile var lastKnownOdoKm: Int = 0

    @Volatile var launchState: String = "IDLE"
    @Volatile var last0to60Sec: Float = 0f
    @Volatile var last0to100Sec: Float = 0f
    @Volatile var best0to60Sec: Float = 0f
    @Volatile var best0to100Sec: Float = 0f
    @Volatile var last40to100Sec: Float = 0f
    @Volatile var best40to100Sec: Float = 0f
    @Volatile var lastLaunchFinishMs: Long = 0L

    private var stoppedSinceMs: Long = 0L
    private var launchStartMs: Long = 0L
    private var hit60InRun: Boolean = false
    private var rollStartMs: Long = 0L
    private var rollActive: Boolean = false
    private var prevSpeedSample: Float = 0f

    private var lastTickMs: Long = 0L
    private var lastMotionMs: Long = 0L
    private var lastLat: Double = Double.NaN
    private var lastLon: Double = Double.NaN
    private var lastTripAKm: Double = -1.0
    private var lastPointSavedMs: Long = 0L
    private var currentTempC: Int = 0
    private var currentLeanDeg: Float = 0f
    private val trackPoints = ArrayList<TrackPoint>(2048)

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadBestTimes(context: Context) {
        val p = prefs(context)
        best0to60Sec = p.getFloat(KEY_BEST_0_60, 0f)
        best0to100Sec = p.getFloat(KEY_BEST_0_100, 0f)
        best40to100Sec = p.getFloat(KEY_BEST_40_100, 0f)
    }

    fun estimateRangeKm(fuelBars: Int): Int {
        if (fuelBars < 0) return -1
        val usableLiters = (fuelBars.coerceIn(0, 6) / 6.0) * 11.0
        return (usableLiters * TouringSettings.mileageKmPerL).roundToInt()
    }

    fun getAvgSpeedKmh(): Int {
        if (sessionMovingMs < 5000L || sessionDistanceKm < 0.05) return 0
        val hours = sessionMovingMs / 3_600_000.0
        return (sessionDistanceKm / hours).roundToInt().coerceIn(0, 220)
    }

    fun ensureBaselines(context: Context, currentOdoKm: Int) {
        if (currentOdoKm <= 0) return
        lastKnownOdoKm = currentOdoKm
        val p = prefs(context)
        val ed = p.edit()
        var dirty = false
        if (p.getInt(KEY_CHAIN_ODO, -1) < 0) { ed.putInt(KEY_CHAIN_ODO, currentOdoKm); dirty = true }
        if (p.getInt(KEY_OIL_ODO, -1) < 0) { ed.putInt(KEY_OIL_ODO, currentOdoKm); dirty = true }
        if (p.getInt(KEY_FILTER_ODO, -1) < 0) { ed.putInt(KEY_FILTER_ODO, currentOdoKm); dirty = true }
        if (p.getInt(KEY_VALVE_ODO, -1) < 0) { ed.putInt(KEY_VALVE_ODO, currentOdoKm); dirty = true }
        if (dirty) ed.apply()
    }

    fun getMaintenanceStatus(context: Context, currentOdoKm: Int): List<ServiceItemStatus> {
        val odo = if (currentOdoKm > 0) currentOdoKm else lastKnownOdoKm
        if (odo > 0) ensureBaselines(context, odo)
        val p = prefs(context)

        fun item(key: String, label: String, interval: Int): ServiceItemStatus {
            val base = p.getInt(key, odo.coerceAtLeast(0))
            val rem = if (odo > 0) (base + interval) - odo else interval
            return ServiceItemStatus(key, label, interval, base, rem)
        }

        return listOf(
            item(KEY_CHAIN_ODO, "Chain Lube", INTERVAL_CHAIN_KM),
            item(KEY_OIL_ODO, "Engine Oil (10W-40)", INTERVAL_OIL_KM),
            item(KEY_FILTER_ODO, "Air Filter / Clean", INTERVAL_FILTER_KM),
            item(KEY_VALVE_ODO, "Valves & Spark Plug", INTERVAL_VALVE_KM)
        )
    }

    fun getDueAlertLabel(context: Context, currentOdoKm: Int): String? {
        if (currentOdoKm <= 0) return null
        val items = getMaintenanceStatus(context, currentOdoKm)
        val urgent = items.minByOrNull { it.remainingKm } ?: return null
        return when {
            urgent.remainingKm <= 0 -> urgent.label.uppercase(Locale.US) + " OVERDUE (" + abs(urgent.remainingKm) + " KM)"
            urgent.remainingKm <= 100 -> urgent.label.uppercase(Locale.US) + " IN " + urgent.remainingKm + " KM"
            else -> null
        }
    }

    fun markServiced(context: Context, key: String, currentOdoKm: Int) {
        val odo = if (currentOdoKm > 0) currentOdoKm else lastKnownOdoKm
        if (odo <= 0) return
        prefs(context).edit().putInt(key, odo).apply()
    }

    fun logRefuel(context: Context, currentOdoKm: Int): String {
        val odo = if (currentOdoKm > 0) currentOdoKm else lastKnownOdoKm
        if (odo <= 0) return "Connect to bike first so ODO is available"
        val p = prefs(context)
        val prev = p.getInt(KEY_LAST_REFUEL_ODO, -1)
        val dist = if (prev in 1 until odo) odo - prev else 0
        p.edit()
            .putInt(KEY_LAST_REFUEL_ODO, odo)
            .putInt(KEY_LAST_TANK_DIST, dist)
            .apply()
        return if (dist > 0) {
            "Refuel logged at " + odo + " km (" + dist + " km on previous tank)"
        } else {
            "First refuel baseline logged at " + odo + " km"
        }
    }

    fun getLastRefuelSummary(context: Context): String {
        val p = prefs(context)
        val lastOdo = p.getInt(KEY_LAST_REFUEL_ODO, -1)
        val lastDist = p.getInt(KEY_LAST_TANK_DIST, 0)
        return when {
            lastOdo <= 0 -> "No refuel logged yet"
            lastDist > 0 -> "Last fill: " + lastOdo + " km  (Prev tank: " + lastDist + " km)"
            else -> "Last fill: " + lastOdo + " km"
        }
    }

    fun onVoltageSample(volts: Float) {
        if (volts > sessionPeakVoltage) sessionPeakVoltage = volts
    }

    fun onGForceSample(lonG: Float) {
        if (!sessionActive) return
        if (lonG > sessionPeakAccelG) sessionPeakAccelG = lonG.coerceAtMost(2.5f)
        if (-lonG > sessionPeakBrakeG) sessionPeakBrakeG = (-lonG).coerceAtMost(2.5f)
    }

    fun onSpeedSample(context: Context?, speedKmh: Float, rpm: Int = 0) {
        val now = System.currentTimeMillis()
        if (rpm > sessionMaxRpm) sessionMaxRpm = rpm
        if (sessionActive && speedKmh.roundToInt() > sessionMaxSpeedKmh) {
            sessionMaxSpeedKmh = speedKmh.roundToInt()
        }

        if (prevSpeedSample < 40f && speedKmh >= 40f) {
            rollStartMs = now
            rollActive = true
        } else if (rollActive) {
            val rollSec = (now - rollStartMs) / 1000f
            if (speedKmh < 36f || rollSec > 25f) {
                rollActive = false
            } else if (speedKmh >= 100f) {
                rollActive = false
                last40to100Sec = rollSec
                lastLaunchFinishMs = now
                if (best40to100Sec <= 0f || rollSec < best40to100Sec) {
                    best40to100Sec = rollSec
                    context?.let { prefs(it).edit().putFloat(KEY_BEST_40_100, best40to100Sec).apply() }
                }
            }
        }
        prevSpeedSample = speedKmh

        if (speedKmh < 1.5f) {
            if (stoppedSinceMs == 0L) stoppedSinceMs = now
            if ((now - stoppedSinceMs) >= 1200L && launchState != "ARMED") {
                launchState = "ARMED"
                hit60InRun = false
            }
            return
        }

        stoppedSinceMs = 0L
        if (launchState == "ARMED" && speedKmh >= 3.5f) {
            launchState = "RUNNING"
            launchStartMs = now
            hit60InRun = false
        } else if (launchState == "RUNNING") {
            val elapsed = (now - launchStartMs) / 1000f
            if (elapsed > 25f) {
                launchState = "IDLE"
                return
            }
            if (!hit60InRun && speedKmh >= 60f) {
                hit60InRun = true
                last0to60Sec = elapsed
                lastLaunchFinishMs = now
                if (best0to60Sec <= 0f || elapsed < best0to60Sec) {
                    best0to60Sec = elapsed
                    context?.let { prefs(it).edit().putFloat(KEY_BEST_0_60, best0to60Sec).apply() }
                }
            }
            if (speedKmh >= 100f) {
                last0to100Sec = elapsed
                lastLaunchFinishMs = now
                launchState = "DONE"
                if (best0to100Sec <= 0f || elapsed < best0to100Sec) {
                    best0to100Sec = elapsed
                    context?.let { prefs(it).edit().putFloat(KEY_BEST_0_100, best0to100Sec).apply() }
                }
            }
        }
    }

    fun onClusterData(context: Context?, odoKm: Int, tripAKm: Double, speedKmh: Int, tempC: Int) {
        if (context != null && odoKm > 0) {
            ensureBaselines(context, odoKm)
        }
        val effectiveTemp = if (Obd2Manager.isLive && Obd2Manager.liveTempC > 0) Obd2Manager.liveTempC else tempC
        if (effectiveTemp > 0) {
            currentTempC = effectiveTemp
            if (effectiveTemp > sessionPeakTempC) {
                sessionPeakTempC = effectiveTemp
            }
        }
        if (speedKmh > sessionMaxSpeedKmh && sessionActive) {
            sessionMaxSpeedKmh = speedKmh
        }

        val now = System.currentTimeMillis()
        if (speedKmh >= 8) {
            if (!sessionActive) {
                sessionActive = true
                lastTickMs = now
            }
            lastMotionMs = now
        }

        if (sessionActive && lastTickMs > 0L) {
            val dt = (now - lastTickMs).coerceIn(0L, 10_000L)
            if (speedKmh >= 4) sessionMovingMs += dt
            lastTickMs = now
        }

        if (tripAKm >= 0.0) {
            if (sessionActive && lastTripAKm >= 0.0 && !TouringSettings.gpsEnabled) {
                val delta = tripAKm - lastTripAKm
                if (delta > 0.0 && delta < 5.0) {
                    sessionDistanceKm += delta
                }
            }
            lastTripAKm = tripAKm
        }

        if (context != null && sessionActive && lastMotionMs > 0L && (now - lastMotionMs) > 180_000L) {
            if (sessionDistanceKm >= 0.3) {
                saveSummaryToHistory(context)
            }
            sessionActive = false
        }
    }

    fun onGpsFix(lat: Double, lon: Double, speedKmh: Float) {
        val now = System.currentTimeMillis()
        val spdInt = speedKmh.roundToInt()
        if (speedKmh >= 8f) {
            if (!sessionActive) {
                sessionActive = true
                lastTickMs = now
            }
            lastMotionMs = now
        }

        if (sessionActive) {
            if (spdInt > sessionMaxSpeedKmh) sessionMaxSpeedKmh = spdInt
            if (!lastLat.isNaN() && !lastLon.isNaN() && speedKmh >= 3f) {
                val stepKm = haversineKm(lastLat, lastLon, lat, lon)
                if (stepKm > 0.002 && stepKm < 1.5) {
                    sessionDistanceKm += stepKm
                }
            }
            if ((now - lastPointSavedMs) >= 2000L && trackPoints.size < 12000) {
                val rpmNow = if (Obd2Manager.isLive) Obd2Manager.liveRpm else 0
                val tpsNow = if (Obd2Manager.isLive) Obd2Manager.liveTpsPct else 0
                val vNow = if (Obd2Manager.isLive) Obd2Manager.liveVoltage else 0f
                val tempNow = if (Obd2Manager.isLive && Obd2Manager.liveTempC > 0) Obd2Manager.liveTempC else currentTempC
                val mapNow = if (Obd2Manager.isLive) Obd2Manager.liveMapKpa else 0
                val iatNow = if (Obd2Manager.isLive && Obd2Manager.liveIatC > -50) Obd2Manager.liveIatC else 0
                val stftNow = if (Obd2Manager.isLive && !Obd2Manager.liveStftPct.isNaN()) Obd2Manager.liveStftPct else 0f
                synchronized(trackPoints) {
                    trackPoints.add(TrackPoint(now, lat, lon, speedKmh, rpmNow, tpsNow, tempNow, vNow, mapNow, iatNow, stftNow, currentLeanDeg))
                }
                lastPointSavedMs = now
            }
        }
        lastLat = lat
        lastLon = lon
    }

    fun onLeanSample(leanDeg: Float) {
        currentLeanDeg = leanDeg
        if (!sessionActive) return
        if (leanDeg < -sessionPeakLeftLean) sessionPeakLeftLean = -leanDeg
        if (leanDeg > sessionPeakRightLean) sessionPeakRightLean = leanDeg
    }

    fun getRideSummaryLine(): String {
        val mins = (sessionMovingMs / 60_000L).toInt()
        val tempStr = if (sessionPeakTempC > 0) sessionPeakTempC.toString() + "°C" else "--"
        val rpmStr = if (sessionMaxRpm > 0) "  •  Peak " + sessionMaxRpm + " RPM" else ""
        val voltStr = if (sessionPeakVoltage > 5f) String.format(Locale.US, "  •  Peak %.1fV", sessionPeakVoltage) else ""
        return String.format(
            Locale.US,
            "%.1f km  •  %d min  •  Avg %d / Max %d km/h%s\nLean L%d°/R%d°  •  G +%.2f/-%.2f  •  Oil %s%s",
            sessionDistanceKm,
            mins,
            getAvgSpeedKmh(),
            sessionMaxSpeedKmh,
            rpmStr,
            sessionPeakLeftLean.roundToInt(),
            sessionPeakRightLean.roundToInt(),
            sessionPeakAccelG,
            sessionPeakBrakeG,
            tempStr,
            voltStr
        )
    }

    fun resetSession(context: Context, saveHistoryFirst: Boolean) {
        if (saveHistoryFirst && sessionDistanceKm >= 0.1) {
            saveSummaryToHistory(context)
        }
        sessionActive = false
        sessionDistanceKm = 0.0
        sessionMovingMs = 0L
        sessionMaxSpeedKmh = 0
        sessionMaxRpm = 0
        sessionPeakLeftLean = 0f
        sessionPeakRightLean = 0f
        sessionPeakTempC = 0
        sessionPeakVoltage = 0f
        sessionPeakAccelG = 0f
        sessionPeakBrakeG = 0f
        Obd2Manager.resetPeakVoltage()
        lastTickMs = 0L
        lastMotionMs = 0L
        synchronized(trackPoints) { trackPoints.clear() }
    }

    fun clearBestTimes(context: Context) {
        last0to60Sec = 0f
        last0to100Sec = 0f
        best0to60Sec = 0f
        best0to100Sec = 0f
        last40to100Sec = 0f
        best40to100Sec = 0f
        prefs(context).edit()
            .remove(KEY_BEST_0_60)
            .remove(KEY_BEST_0_100)
            .remove(KEY_BEST_40_100)
            .apply()
    }

    private fun saveSummaryToHistory(context: Context) {
        val stamp = SimpleDateFormat("dd MMM HH:mm", Locale.US).format(Date())
        val mins = (sessionMovingMs / 60_000L).toInt()
        val entry = String.format(
            Locale.US,
            "%s — %.1f km (%dm) | Max %d | L%d°/R%d° | Oil %d°C",
            stamp, sessionDistanceKm, mins, sessionMaxSpeedKmh,
            sessionPeakLeftLean.roundToInt(), sessionPeakRightLean.roundToInt(), sessionPeakTempC
        )
        val p = prefs(context)
        val existing = p.getString(KEY_RIDE_HISTORY, "") ?: ""
        val list = existing.split("\n").filter { it.isNotBlank() }.toMutableList()
        list.add(0, entry)
        while (list.size > 12) list.removeAt(list.size - 1)
        p.edit().putString(KEY_RIDE_HISTORY, list.joinToString("\n")).apply()
    }

    fun getRideHistory(context: Context): String {
        val raw = prefs(context).getString(KEY_RIDE_HISTORY, "") ?: ""
        return if (raw.isBlank()) "No completed rides saved yet." else raw
    }

    fun exportRideLogs(context: Context): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val csvName = "VStromRide_" + stamp + ".csv"
        val gpxName = "VStromRide_" + stamp + ".gpx"

        val pts: List<TrackPoint> = synchronized(trackPoints) { trackPoints.toList() }
        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)

        val csv = StringBuilder()
        csv.append("timestamp_ms,lat,lon,speed_kmh,rpm,tps_pct,oil_temp_c,volts,map_kpa,iat_c,stft_pct,lean_deg\n")
        for (pt in pts) {
            csv.append(pt.timeMs).append(",")
                .append(pt.lat).append(",")
                .append(pt.lon).append(",")
                .append(String.format(Locale.US, "%.1f", pt.speedKmh)).append(",")
                .append(pt.rpm).append(",")
                .append(pt.tpsPct).append(",")
                .append(pt.tempC).append(",")
                .append(String.format(Locale.US, "%.1f", pt.volts)).append(",")
                .append(pt.mapKpa).append(",")
                .append(pt.iatC).append(",")
                .append(String.format(Locale.US, "%.1f", pt.stftPct)).append(",")
                .append(String.format(Locale.US, "%.1f", pt.leanDeg)).append("\n")
        }
        if (pts.isEmpty()) {
            csv.append("# Summary: ").append(getRideSummaryLine().replace("\n", " | ")).append("\n")
        }

        val gpx = StringBuilder()
        gpx.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        gpx.append("<gpx version=\"1.1\" creator=\"VStromHUD\">\n")
        gpx.append("  <trk><name>V-Strom Ride ").append(stamp).append("</name><trkseg>\n")
        for (pt in pts) {
            gpx.append("    <trkpt lat=\"").append(pt.lat).append("\" lon=\"").append(pt.lon).append("\">")
            gpx.append("<time>").append(isoFmt.format(Date(pt.timeMs))).append("</time>")
            gpx.append("</trkpt>\n")
        }
        gpx.append("  </trkseg></trk>\n</gpx>\n")

        val csvOk = writePublicDownload(context, csvName, "text/csv", csv.toString())
        val gpxOk = if (pts.isNotEmpty()) {
            writePublicDownload(context, gpxName, "application/gpx+xml", gpx.toString())
        } else {
            false
        }

        return when {
            csvOk && gpxOk -> "Exported CSV & GPX to Downloads/VStromHUD (" + pts.size + " pts)"
            csvOk -> "Exported summary CSV to Downloads/VStromHUD"
            else -> "Export failed — check storage"
        }
    }

    private fun writePublicDownload(context: Context, fileName: String, mime: String, content: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/VStromHUD")
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return false
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                }
                true
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "VStromHUD")
                dir.mkdirs()
                File(dir, fileName).writeText(content, Charsets.UTF_8)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }
}