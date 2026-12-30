package com.vstrom.hud

import android.content.Context
import android.content.SharedPreferences

object TouringSettings {

    private const val PREFS_NAME = "vstrom_touring_settings_v3"

    const val POWER_ULTRA_ECO = 0
    const val POWER_BALANCED = 1
    const val POWER_PERFORMANCE = 2

    @Volatile var loaded: Boolean = false
    @Volatile var powerProfile: Int = POWER_BALANCED
    @Volatile var usbSleepEnabled: Boolean = true
    @Volatile var usbSleepDelaySec: Int = 8
    @Volatile var brightnessMode: Int = 0
    @Volatile var rotationMode: Int = 0 // 0=AUTO, 1=LAND, 2=REV-LAND, 3=PORT
    @Volatile var burnInShiftEnabled: Boolean = true
    @Volatile var riderName: String = "Abhinav"
    @Volatile var clusterSpeedAlertKmh: Int = 0
    @Volatile var mileageKmPerL: Int = 35
    @Volatile var warmTempC: Int = 112
    @Volatile var hotTempC: Int = 120
    @Volatile var warmUpAlertEnabled: Boolean = true
    @Volatile var shiftRpm: Float = 9500f
    @Volatile var peakRpmHoldEnabled: Boolean = true
    @Volatile var leanZeroOffsetDeg: Float = 0f
    @Volatile var gZeroLon: Float = 0f
    @Volatile var audioAlertsEnabled: Boolean = true
    @Volatile var gpsEnabled: Boolean = true
    @Volatile var mapsNavForwardEnabled: Boolean = true

    // Persisted OBD2 ELM327 settings (never reset on relaunch)
    @Volatile var obdAutoConnect: Boolean = true
    @Volatile var obdMacAddress: String = ""
    @Volatile var obdDeviceName: String = ""
    @Volatile var obdSocketMode: Int = 3 // SOCK_SEC_UUID
    @Volatile var obdCloneSafeMode: Boolean = false
    @Volatile var obdFastSingleFrame: Boolean = true
    @Volatile var obdPollVoltageAtrv: Boolean = true
    @Volatile var obdPollExtraPids: Boolean = true
    @Volatile var obdVoltageOffsetV: Float = 0.2f
    @Volatile var voltageAlertsEnabled: Boolean = true

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(context: Context) {
        if (loaded) return
        val p = prefs(context)
        // Carry over saved OBD MAC/Name from v2 prefs if v3 doesn't have one yet
        val v2 = context.applicationContext.getSharedPreferences("vstrom_touring_settings_v2", Context.MODE_PRIVATE)

        powerProfile = p.getInt("power_profile", v2.getInt("power_profile", POWER_BALANCED)).coerceIn(0, 2)
        usbSleepEnabled = p.getBoolean("usb_sleep_enabled", v2.getBoolean("usb_sleep_enabled", true))
        usbSleepDelaySec = p.getInt("usb_sleep_delay", v2.getInt("usb_sleep_delay", 8)).coerceIn(5, 30)
        brightnessMode = p.getInt("brightness_mode", v2.getInt("brightness_mode", 0)).coerceIn(0, 2)
        rotationMode = p.getInt("rotation_mode", 0).coerceIn(0, 3)
        burnInShiftEnabled = p.getBoolean("burn_in_shift", true)
        riderName = p.getString("rider_name", v2.getString("rider_name", "Abhinav"))?.trim()?.ifEmpty { "Abhinav" } ?: "Abhinav"
        clusterSpeedAlertKmh = p.getInt("cluster_speed_alert", 0)
        mileageKmPerL = p.getInt("mileage_kmpl", 35).coerceIn(20, 50)
        warmTempC = p.getInt("warm_temp_c", 112).coerceIn(95, 118)
        hotTempC = p.getInt("hot_temp_c", 120).coerceIn(115, 130)
        warmUpAlertEnabled = p.getBoolean("warmup_alert", true)
        shiftRpm = p.getFloat("shift_rpm", 9500f).coerceIn(8000f, 10500f)
        peakRpmHoldEnabled = p.getBoolean("peak_rpm_hold", true)
        leanZeroOffsetDeg = p.getFloat("lean_zero_deg", v2.getFloat("lean_zero_deg", 0f)).coerceIn(-30f, 30f)
        gZeroLon = p.getFloat("g_zero_lon", 0f).coerceIn(-1.5f, 1.5f)
        audioAlertsEnabled = p.getBoolean("audio_alerts", true)
        gpsEnabled = p.getBoolean("gps_enabled", true)
        mapsNavForwardEnabled = p.getBoolean("maps_nav_forward", true)

        obdAutoConnect = p.getBoolean("obd_auto_connect", true)
        obdMacAddress = p.getString("obd_mac", v2.getString("obd_mac", "")) ?: ""
        obdDeviceName = p.getString("obd_name", v2.getString("obd_name", "")) ?: ""
        obdSocketMode = p.getInt("obd_socket_mode", 3).coerceIn(0, 3)
        obdCloneSafeMode = p.getBoolean("obd_clone_safe", false)
        obdFastSingleFrame = p.getBoolean("obd_fast_1fr", true)
        obdPollVoltageAtrv = p.getBoolean("obd_poll_volts", true)
        obdPollExtraPids = p.getBoolean("obd_poll_extra", true)
        obdVoltageOffsetV = p.getFloat("obd_volt_offset", 0.2f).coerceIn(-0.6f, 0.6f)
        voltageAlertsEnabled = p.getBoolean("voltage_alerts", true)
        loaded = true
    }

    fun setPowerProfile(context: Context, profile: Int) {
        load(context)
        powerProfile = profile.coerceIn(0, 2)
        prefs(context).edit().putInt("power_profile", powerProfile).apply()
        if (powerProfile == POWER_ULTRA_ECO && gpsEnabled) {
            setGpsEnabled(context, false)
        }
    }

    fun powerProfileLabel(): String = when (powerProfile) {
        POWER_ULTRA_ECO -> "ULTRA ECO"
        POWER_PERFORMANCE -> "PERFORMANCE"
        else -> "BALANCED"
    }

    fun setUsbSleepEnabled(context: Context, enabled: Boolean) {
        usbSleepEnabled = enabled
        prefs(context).edit().putBoolean("usb_sleep_enabled", enabled).apply()
    }

    fun setUsbSleepDelaySec(context: Context, sec: Int) {
        usbSleepDelaySec = sec.coerceIn(5, 30)
        prefs(context).edit().putInt("usb_sleep_delay", usbSleepDelaySec).apply()
    }

    fun setRotationMode(context: Context, mode: Int) {
        rotationMode = mode % 4
        prefs(context).edit().putInt("rotation_mode", rotationMode).apply()
    }

    fun setBrightnessMode(context: Context, mode: Int) {
        brightnessMode = mode % 3
        prefs(context).edit().putInt("brightness_mode", brightnessMode).apply()
    }

    fun setBurnInShiftEnabled(context: Context, enabled: Boolean) {
        burnInShiftEnabled = enabled
        prefs(context).edit().putBoolean("burn_in_shift", enabled).apply()
    }

    fun setRiderName(context: Context, name: String) {
        val clean = buildString {
            for (c in name.trim()) {
                if (c.code in 0x20..0x7E) append(c)
            }
        }.take(20).ifEmpty { "Abhinav" }
        riderName = clean
        prefs(context).edit().putString("rider_name", clean).apply()
    }

    fun setClusterSpeedAlertKmh(context: Context, kmh: Int) {
        clusterSpeedAlertKmh = kmh.coerceIn(0, 200)
        prefs(context).edit().putInt("cluster_speed_alert", clusterSpeedAlertKmh).apply()
    }

    fun setMileageKmPerL(context: Context, kmpl: Int) {
        mileageKmPerL = kmpl.coerceIn(20, 50)
        prefs(context).edit().putInt("mileage_kmpl", mileageKmPerL).apply()
    }

    fun setWarmTempC(context: Context, tempC: Int) {
        warmTempC = tempC.coerceIn(95, 118)
        prefs(context).edit().putInt("warm_temp_c", warmTempC).apply()
    }

    fun setHotTempC(context: Context, tempC: Int) {
        hotTempC = tempC.coerceIn(115, 130)
        prefs(context).edit().putInt("hot_temp_c", hotTempC).apply()
    }

    fun setWarmUpAlertEnabled(context: Context, enabled: Boolean) {
        warmUpAlertEnabled = enabled
        prefs(context).edit().putBoolean("warmup_alert", enabled).apply()
    }

    fun setShiftRpm(context: Context, rpm: Float) {
        shiftRpm = rpm.coerceIn(8000f, 10500f)
        prefs(context).edit().putFloat("shift_rpm", shiftRpm).apply()
    }

    fun setPeakRpmHoldEnabled(context: Context, enabled: Boolean) {
        peakRpmHoldEnabled = enabled
        prefs(context).edit().putBoolean("peak_rpm_hold", enabled).apply()
    }

    fun setLeanAndGZero(context: Context, leanDeg: Float, lonG: Float) {
        leanZeroOffsetDeg = leanDeg.coerceIn(-30f, 30f)
        gZeroLon = lonG.coerceIn(-1.5f, 1.5f)
        prefs(context).edit()
            .putFloat("lean_zero_deg", leanZeroOffsetDeg)
            .putFloat("g_zero_lon", gZeroLon)
            .apply()
    }

    fun setAudioAlertsEnabled(context: Context, enabled: Boolean) {
        audioAlertsEnabled = enabled
        prefs(context).edit().putBoolean("audio_alerts", enabled).apply()
    }

    fun setGpsEnabled(context: Context, enabled: Boolean) {
        gpsEnabled = enabled
        prefs(context).edit().putBoolean("gps_enabled", enabled).apply()
    }

    fun setMapsNavForward(context: Context, enabled: Boolean) {
        mapsNavForwardEnabled = enabled
        prefs(context).edit().putBoolean("maps_nav_forward", enabled).apply()
    }

    fun setObdAutoConnect(context: Context, enabled: Boolean) {
        obdAutoConnect = enabled
        prefs(context).edit().putBoolean("obd_auto_connect", enabled).apply()
    }

    fun setObdDevice(context: Context, mac: String, name: String) {
        obdMacAddress = mac
        obdDeviceName = name
        prefs(context).edit()
            .putString("obd_mac", mac)
            .putString("obd_name", name)
            .apply()
    }

    fun setObdSocketMode(context: Context, mode: Int) {
        obdSocketMode = mode.coerceIn(0, 3)
        prefs(context).edit().putInt("obd_socket_mode", obdSocketMode).apply()
    }

    fun setObdCloneSafeMode(context: Context, enabled: Boolean) {
        obdCloneSafeMode = enabled
        prefs(context).edit().putBoolean("obd_clone_safe", enabled).apply()
    }

    fun setObdFastSingleFrame(context: Context, enabled: Boolean) {
        obdFastSingleFrame = enabled
        prefs(context).edit().putBoolean("obd_fast_1fr", enabled).apply()
    }

    fun setObdPollVoltageAtrv(context: Context, enabled: Boolean) {
        obdPollVoltageAtrv = enabled
        prefs(context).edit().putBoolean("obd_poll_volts", enabled).apply()
    }

    fun setObdPollExtraPids(context: Context, enabled: Boolean) {
        obdPollExtraPids = enabled
        prefs(context).edit().putBoolean("obd_poll_extra", enabled).apply()
    }

    fun setObdVoltageOffsetV(context: Context, offsetV: Float) {
        obdVoltageOffsetV = offsetV.coerceIn(-0.6f, 0.6f)
        prefs(context).edit().putFloat("obd_volt_offset", obdVoltageOffsetV).apply()
    }

    fun setVoltageAlertsEnabled(context: Context, enabled: Boolean) {
        voltageAlertsEnabled = enabled
        prefs(context).edit().putBoolean("voltage_alerts", enabled).apply()
    }
}