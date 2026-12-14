package com.vstrom.hud

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.floor

object MapsNavState {

    private const val PREFS_NAME = "vstrom_touring_prefs"
    private const val KEY_NAV_FORWARD = "maps_nav_forward_enabled"

    @Volatile var active: Boolean = false
    @Volatile var iconId: Int = 8
    @Volatile var arrowGlyph: String = "↑"
    @Volatile var distanceText: String = ""
    @Volatile var instructionText: String = ""
    @Volatile var etaText: String = ""
    @Volatile var remainingText: String = ""
    @Volatile var lastUpdateMs: Long = 0L

    fun isListenerEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        return enabled.contains(context.packageName)
    }

    fun openListenerSettings(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {}
    }

    fun isForwardingEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_NAV_FORWARD, true)

    fun setForwardingEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_NAV_FORWARD, enabled).apply()
        if (!enabled) {
            clear(pushStopToDash = true)
        }
    }

    fun clear(pushStopToDash: Boolean) {
        active = false
        distanceText = ""
        instructionText = ""
        etaText = ""
        remainingText = ""
        if (pushStopToDash) {
            SuzukiBlePoller.sendNavigationFrame(
                iconId = 8,
                toTurnDigits = "0000",
                toTurnUnit = 'M',
                eta6 = "000000",
                remDigits = "0000",
                remUnit = 'M',
                active = false
            )
        }
    }

    // Exact DashDistance formatting from Zuki_Nav
    fun formatDashDistance(meters: Double, floorTo10: Boolean): Pair<String, Char> {
        var m = if (meters.isNaN() || meters < 0.0) 0.0 else meters
        if (floorTo10 && m > 0.0) m = floor(m / 10.0) * 10.0

        if (m <= 999.0) {
            val whole = (m + 0.5).toInt().coerceIn(0, 999)
            return whole.toString().padStart(4, '0') to 'M'
        }
        val km = BigDecimal((m.toFloat() / 1000f).toDouble())
        if (m <= 9990.0) {
            val two = km.setScale(2, RoundingMode.HALF_EVEN)
            val oneTrunc = two.setScale(1, RoundingMode.DOWN)
            if (oneTrunc >= BigDecimal.TEN) return "10.0" to 'K'
            return ("0" + oneTrunc.toPlainString()) to 'K'
        }
        if (m < 100_000.0) {
            val one = km.setScale(1, RoundingMode.HALF_EVEN)
            if (one >= BigDecimal(100)) return "0100" to 'K'
            return one.toPlainString().padStart(4, '0') to 'K'
        }
        val whole = (m.toFloat() / 1000f + 0.5f).toLong().coerceAtMost(9999L)
        return whole.toString().padStart(4, '0') to 'K'
    }

    fun formatEta6(rawText: String): String {
        val m12 = Regex("""(\d{1,2}):(\d{2})\s*([AaPp][Mm])""").find(rawText)
        if (m12 != null) {
            val h = m12.groupValues[1].toIntOrNull()?.coerceIn(1, 12) ?: 12
            val min = m12.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
            val ampm = m12.groupValues[3].uppercase(Locale.US)
            return String.format(Locale.US, "%02d%02d%s", h, min, ampm)
        }
        val m24 = Regex("""\b(\d{1,2}):(\d{2})\b""").find(rawText)
        if (m24 != null) {
            val h24 = m24.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: 0
            val min = m24.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
            val h12 = if (h24 % 12 == 0) 12 else h24 % 12
            val ampm = if (h24 < 12) "AM" else "PM"
            return String.format(Locale.US, "%02d%02d%s", h12, min, ampm)
        }
        return "000000"
    }
}

class MapsNavListenerService : NotificationListenerService() {

    private val distRegex = Regex("""(\d+(?:[.,]\d+)?)\s*(km|m|mi|ft)\b""", RegexOption.IGNORE_CASE)

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName != "com.google.android.apps.maps") return
        if (!MapsNavState.isForwardingEnabled(applicationContext)) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val sub = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        val big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()

        val combined = listOf(title, text, sub, big).filter { it.isNotBlank() }.joinToString(" | ")
        if (combined.isBlank()) return

        // Ignore non-navigation Maps notifications (e.g. review prompts, timeline)
        val isOngoing = (sbn.notification.flags and Notification.FLAG_ONGOING_EVENT) != 0
        if (!isOngoing) return

        val titleDist = parseMeters(title)
        val textDist = parseMeters(text)
        val toTurnMeters = when {
            titleDist != null -> titleDist
            textDist != null -> textDist
            else -> 0.0
        }

        val distDisplay = when {
            titleDist != null -> extractDistLabel(title)
            textDist != null -> extractDistLabel(text)
            else -> ""
        }

        val instruction = when {
            titleDist != null && text.isNotBlank() -> text
            textDist != null && title.isNotBlank() -> title
            big.isNotBlank() -> big
            text.isNotBlank() -> text
            else -> title
        }

        val remMeters = parseMeters(sub) ?: toTurnMeters
        val etaRaw = if (sub.isNotBlank()) sub else text
        val eta6 = MapsNavState.formatEta6(etaRaw)
        val (iconId, glyph) = mapInstructionToClusterIcon(instruction)

        MapsNavState.iconId = iconId
        MapsNavState.arrowGlyph = glyph
        MapsNavState.distanceText = if (distDisplay.isNotBlank()) distDisplay else "NAV"
        MapsNavState.instructionText = instruction.take(44)
        MapsNavState.etaText = if (sub.isNotBlank()) sub.take(36) else ""
        MapsNavState.remainingText = extractDistLabel(sub)
        MapsNavState.lastUpdateMs = System.currentTimeMillis()
        MapsNavState.active = true

        val (turnDigits, turnUnit) = MapsNavState.formatDashDistance(toTurnMeters, floorTo10 = true)
        val (remDigits, remUnit) = MapsNavState.formatDashDistance(remMeters, floorTo10 = false)
        SuzukiBlePoller.sendNavigationFrame(
            iconId = iconId,
            toTurnDigits = turnDigits,
            toTurnUnit = turnUnit,
            eta6 = eta6,
            remDigits = remDigits,
            remUnit = remUnit,
            active = true
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName != "com.google.android.apps.maps") return
        val isOngoing = (sbn.notification.flags and Notification.FLAG_ONGOING_EVENT) != 0
        if (isOngoing || MapsNavState.active) {
            MapsNavState.clear(pushStopToDash = true)
        }
    }

    private fun parseMeters(s: String): Double? {
        val m = distRegex.find(s) ?: return null
        val num = m.groupValues[1].replace(",", ".").toDoubleOrNull() ?: return null
        return when (m.groupValues[2].lowercase(Locale.US)) {
            "km" -> num * 1000.0
            "m" -> num
            "mi" -> num * 1609.34
            "ft" -> num * 0.3048
            else -> null
        }
    }

    private fun extractDistLabel(s: String): String {
        val m = distRegex.find(s) ?: return ""
        return m.value
    }

    // Maps Google Maps text onto Suzuki Ride Connect ClusterIcon IDs (India LHT)
    private fun mapInstructionToClusterIcon(raw: String): Pair<Int, String> {
        val s = raw.lowercase(Locale.US)
        return when {
            s.contains("u-turn") || s.contains("u turn") -> 39 to "↺"
            s.contains("roundabout") || s.contains("rotary") -> when {
                s.contains("1st") || s.contains("left") -> 21 to "↻"
                s.contains("3rd") || s.contains("right") -> 25 to "↻"
                else -> 23 to "↻"
            }
            s.contains("destination") || s.contains("arrive") -> 9 to "◎"
            s.contains("sharp left") -> 2 to "↙"
            s.contains("slight left") -> 3 to "↖"
            s.contains("keep left") || s.contains("merge left") -> 27 to "↖"
            s.contains("exit left") || s.contains("ramp left") -> 44 to "↖"
            s.contains("left") -> 1 to "←"
            s.contains("sharp right") -> 5 to "↘"
            s.contains("slight right") -> 6 to "↗"
            s.contains("keep right") || s.contains("merge right") -> 28 to "↗"
            s.contains("exit right") || s.contains("ramp right") -> 10 to "↗"
            s.contains("right") -> 4 to "→"
            else -> 8 to "↑"
        }
    }
}