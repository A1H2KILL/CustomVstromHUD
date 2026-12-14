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
    val tempC: Int,
    val leanDeg: Float
)

object MaintenanceAndTripManager {

    private const val PREFS_NAME = "vstrom_touring_prefs"
    private const val KEY_CHAIN_ODO = "svc_chain_odo"
    private const val KEY_OIL_ODO = "svc_oil_odo"
    private const val KEY_FILTER_ODO = "svc_filter_odo"
    private const val KEY_RIDE_HISTORY = "ride_history_list"

    const val INTERVAL_CHAIN_KM = 500
    const val INTERVAL_OIL_KM = 3500
    const val INTERVAL_FILTER_KM = 6000
    private const val KM_PER_BAR = 65 // V-Strom SX 250 (~12L tank, ~35-38 km/L)

    @Volatile var sessionActive: Boolean = false
    @Volatile var sessionDistanceKm: Double = 0.0
    @Volatile var sessionMovingMs: Long = 0L
    @Volatile var sessionMaxSpeedKmh: Int = 0
    @Volatile var sessionPeakLeftLean: Float = 0f
    @Volatile var sessionPeakRightLean: Float = 0f
    @Volatile var sessionPeakTempC: Int = 0
    @Volatile var lastKnownOdoKm: Int = 0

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
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun estimateRangeKm(fuelBars: Int): Int {
        if (fuelBars < 0) return -1
        return (fuelBars.coerceIn(0, 6) * KM_PER_BAR)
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
            item(KEY_OIL_ODO, "Engine Oil", INTERVAL_OIL_KM),
            item(KEY_FILTER_ODO, "Air Filter / Check", INTERVAL_FILTER_KM)
        )
    }

    fun getDueAlertLabel(context: Context, currentOdoKm: Int): String? {
        if (currentOdoKm <= 0) return null
        val items = getMaintenanceStatus(context, currentOdoKm)
        val urgent = items.minByOrNull { it.remainingKm } ?: return null
        return when {
            urgent.remainingKm <= 0 -> urgent.label.uppercase() + " OVERDUE (" + abs(urgent.remainingKm) + " KM)"
            urgent.remainingKm <= 100 -> urgent.label.uppercase() + " IN " + urgent.remainingKm + " KM"
            else -> null
        }
    }

    fun markServiced(context: Context, key: String, currentOdoKm: Int) {
        val odo = if (currentOdoKm > 0) currentOdoKm else lastKnownOdoKm
        if (odo <= 0) return
        prefs(context).edit().putInt(key, odo).apply()
    }

    fun onClusterData(context: Context?, odoKm: Int, tripAKm: Double, speedKmh: Int, tempC: Int) {
        if (context != null && odoKm > 0) {
            ensureBaselines(context, odoKm)
        }
        if (tempC > 0) {
            currentTempC = tempC
            if (sessionActive && tempC > sessionPeakTempC) {
                sessionPeakTempC = tempC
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

        // Fallback distance accumulation from cluster Trip A when GPS is OFF or indoors
        if (tripAKm >= 0.0) {
            if (sessionActive && lastTripAKm >= 0.0 && !SuzukiBlePoller.gpsEnabled) {
                val delta = tripAKm - lastTripAKm
                if (delta > 0.0 && delta < 5.0) {
                    sessionDistanceKm += delta
                }
            }
            lastTripAKm = tripAKm
        }

        // Auto-save ride if parked for > 3 minutes after covering at least 0.3 km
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
            if ((now - lastPointSavedMs) >= 3000L && trackPoints.size < 12000) {
                synchronized(trackPoints) {
                    trackPoints.add(TrackPoint(now, lat, lon, speedKmh, currentTempC, currentLeanDeg))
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
        return String.format(
            Locale.US,
            "%.1f km  •  %d min  •  Max %d km/h\nPeak Lean L%d°/R%d°  •  Peak Oil %s",
            sessionDistanceKm,
            mins,
            sessionMaxSpeedKmh,
            sessionPeakLeftLean.roundToInt(),
            sessionPeakRightLean.roundToInt(),
            tempStr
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
        sessionPeakLeftLean = 0f
        sessionPeakRightLean = 0f
        sessionPeakTempC = 0
        lastTickMs = 0L
        lastMotionMs = 0L
        synchronized(trackPoints) { trackPoints.clear() }
    }

    private fun saveSummaryToHistory(context: Context) {
        val stamp = SimpleDateFormat("dd MMM HH:mm", Locale.US).format(Date())
        val mins = (sessionMovingMs / 60_000L).toInt()
        val entry = String.format(
            Locale.US,
            "%s — %.1f km (%dm) | Max %d km/h | L%d°/R%d° | Oil %d°C",
            stamp, sessionDistanceKm, mins, sessionMaxSpeedKmh,
            sessionPeakLeftLean.roundToInt(), sessionPeakRightLean.roundToInt(), sessionPeakTempC
        )
        val p = prefs(context)
        val existing = p.getString(KEY_RIDE_HISTORY, "") ?: ""
        val list = existing.split("\n").filter { it.isNotBlank() }.toMutableList()
        list.add(0, entry)
        while (list.size > 10) list.removeAt(list.size - 1)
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
        csv.append("timestamp_ms,lat,lon,speed_kmh,oil_temp_c,lean_deg\n")
        for (pt in pts) {
            csv.append(pt.timeMs).append(",")
                .append(pt.lat).append(",")
                .append(pt.lon).append(",")
                .append(String.format(Locale.US, "%.1f", pt.speedKmh)).append(",")
                .append(pt.tempC).append(",")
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