package com.vstrom.hud

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

data class TelemetryState(
    val speedKmh: Int = 0,
    val speedSource: String = "GPS",
    val rpm: Int? = null,
    val engineTempC: Int? = null,
    val batteryVolts: Double? = null,
    val obdConnected: Boolean = false,
    val navTitle: String = "",
    val navSubtext: String = ""
)

object HudData {
    val state = MutableStateFlow(TelemetryState())

    fun updateGpsSpeed(kmh: Int) {
        state.update {
            if (!it.obdConnected) it.copy(speedKmh = kmh, speedSource = "GPS") else it
        }
    }

    fun updateObd(rpm: Int, tempC: Int, speedKmh: Int, volts: Double) {
        state.update {
            it.copy(
                obdConnected = true,
                rpm = rpm,
                engineTempC = tempC,
                speedKmh = speedKmh,
                speedSource = "OBD2",
                batteryVolts = volts
            )
        }
    }

    fun updateNav(title: String, subtext: String) {
        state.update { it.copy(navTitle = title, navSubtext = subtext) }
    }
}