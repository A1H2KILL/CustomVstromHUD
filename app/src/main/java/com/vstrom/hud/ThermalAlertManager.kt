package com.vstrom.hud

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.speech.tts.TextToSpeech
import java.util.Locale

object ThermalAlertManager {

    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady: Boolean = false
    private var lastWarmAlertMs: Long = 0L
    private var lastHotAlertMs: Long = 0L
    private var lastVoltAlertMs: Long = 0L
    private var lowFuelSpoken: Boolean = false
    private var seenColdEngine: Boolean = false
    private var warmUpSpoken: Boolean = false

    fun init(context: Context) {
        TouringSettings.load(context)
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
        if (context == null || !TouringSettings.audioAlertsEnabled) return
        val now = System.currentTimeMillis()

        if (tempC in 1..60) {
            seenColdEngine = true
            if (tempC < 50) warmUpSpoken = false
        } else if (TouringSettings.warmUpAlertEnabled && seenColdEngine && !warmUpSpoken && tempC >= 70) {
            warmUpSpoken = true
            speak(context, "Engine warmed up, ready to ride")
        }

        if (tempC >= TouringSettings.hotTempC && (now - lastHotAlertMs) > 90_000L) {
            lastHotAlertMs = now
            lastWarmAlertMs = now
            speak(context, "Warning! High oil temperature, " + tempC + " degrees")
        } else if (tempC >= TouringSettings.warmTempC && (now - lastWarmAlertMs) > 180_000L) {
            lastWarmAlertMs = now
            speak(context, "Engine warm, " + tempC + " degrees")
        }

        if (fuelBars in 0..1 && !lowFuelSpoken) {
            lowFuelSpoken = true
            val dte = MaintenanceAndTripManager.estimateRangeKm(fuelBars)
            speak(context, "Low fuel, " + fuelBars + " bar, about " + dte + " kilometers range")
        } else if (fuelBars >= 2) {
            lowFuelSpoken = false
        }
    }

    fun checkVoltage(context: Context?, volts: Float, rpm: Int) {
        if (context == null || !TouringSettings.audioAlertsEnabled || !TouringSettings.voltageAlertsEnabled) return
        if (rpm < 1100 || volts < 8.5f) return
        val now = System.currentTimeMillis()
        if ((now - lastVoltAlertMs) < 120_000L) return

        if (volts < 12.2f) {
            lastVoltAlertMs = now
            speak(context, String.format(Locale.US, "Warning! Low battery charging voltage, %.1f volts", volts))
        } else if (volts > 15.0f) {
            lastVoltAlertMs = now
            speak(context, String.format(Locale.US, "Warning! High battery voltage, %.1f volts", volts))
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
        val voltPart = if (Obd2Manager.isLive && Obd2Manager.liveVoltage > 8f) {
            String.format(Locale.US, ". Battery %.1f volts", Obd2Manager.liveVoltage)
        } else {
            ""
        }
        speak(context, "Speed " + speedKmh + ". " + tempPart + ". " + fuelPart + voltPart)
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