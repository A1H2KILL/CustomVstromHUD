package com.vstrom.hud

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.speech.tts.TextToSpeech
import java.util.Locale

object ThermalAlertManager {

    private const val PREFS_NAME = "vstrom_touring_prefs"
    private const val KEY_AUDIO_ALERTS = "audio_alerts_enabled"

    private const val WARN_TEMP_C = 115
    private const val HOT_TEMP_C = 120

    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady: Boolean = false
    private var lastWarmAlertMs: Long = 0L
    private var lastHotAlertMs: Long = 0L
    private var lowFuelSpoken: Boolean = false

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_AUDIO_ALERTS, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUDIO_ALERTS, enabled).apply()
    }

    fun init(context: Context) {
        if (tts != null) return
        try {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.US
                    if (Build.VERSION.SDK_INT >= 21) {
                        val attrs = AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                        tts?.setAudioAttributes(attrs)
                    }
                    ttsReady = true
                }
            }
        } catch (_: Exception) {
        }
    }

    fun checkTelemetry(context: Context?, tempC: Int, fuelBars: Int) {
        if (context == null || !isEnabled(context)) return
        val now = System.currentTimeMillis()

        if (tempC >= HOT_TEMP_C && (now - lastHotAlertMs) > 90_000L) {
            lastHotAlertMs = now
            lastWarmAlertMs = now
            speak(context, "Warning! High engine temperature, " + tempC + " degrees")
        } else if (tempC >= WARN_TEMP_C && (now - lastWarmAlertMs) > 180_000L) {
            lastWarmAlertMs = now
            speak(context, "Engine warm, " + tempC + " degrees")
        }

        if (fuelBars in 0..1 && !lowFuelSpoken) {
            lowFuelSpoken = true
            speak(context, "Low fuel, " + fuelBars + " bar remaining")
        } else if (fuelBars >= 2) {
            lowFuelSpoken = false
        }
    }

    fun speakStatusSummary(context: Context, speedKmh: Int, tempC: Int, fuelBars: Int) {
        val tempPart = if (tempC > 0) "Oil " + tempC + " degrees" else "Oil temp waiting"
        val fuelPart = if (fuelBars >= 0) {
            val dte = MaintenanceAndTripManager.estimateRangeKm(fuelBars)
            fuelBars.toString() + " fuel bars, about " + dte + " kilometers range"
        } else {
            "Fuel waiting"
        }
        speak(context, "Speed " + speedKmh + ". " + tempPart + ". " + fuelPart)
    }

    fun speak(context: Context, message: String) {
        init(context)
        if (ttsReady && tts != null) {
            try {
                if (Build.VERSION.SDK_INT >= 21) {
                    tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "vstrom_tts")
                } else {
                    @Suppress("DEPRECATION")
                    tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null)
                }
                return
            } catch (_: Exception) {}
        }
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 250)
        } catch (_: Exception) {}
    }
}