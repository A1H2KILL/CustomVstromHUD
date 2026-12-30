package com.vstrom.hud

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class TouringMenuOverlay(
    private val activity: Activity,
    private val cockpitView: RealDashCockpitView,
    private val onBrightnessChanged: (Int) -> Unit,
    private val onClosed: () -> Unit
) : FrameLayout(activity) {

    private val tabs = arrayOf("RIDE", "OBD2", "NAV", "SERVICE", "ALERTS", "SYSTEM")
    private var activeTab = 0
    private val tabButtons = ArrayList<TextView>()
    private val bodyContainer: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private var obdLiveTextView: TextView? = null
    private var obdDtcTextView: TextView? = null

    private val obdLiveRefresh = object : Runnable {
        override fun run() {
            if (visibility != View.VISIBLE || activeTab != 1) return
            obdLiveTextView?.text = buildObdLiveMetricsString()
            obdDtcTextView?.text = Obd2Manager.dtcScanStatus
            handler.postDelayed(this, 400L)
        }
    }

    private fun dp(v: Int): Int = (v * activity.resources.displayMetrics.density).toInt()

    init {
        setBackgroundColor(0xE803060C.toInt())
        isClickable = true
        isFocusable = true
        visibility = View.GONE

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xFF080E1A.toInt())
                cornerRadius = dp(18).toFloat()
                setStroke(dp(2), 0xFF1E293B.toInt())
            }
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }

        val cardLp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            setMargins(dp(14), dp(10), dp(14), dp(10))
        }
        addView(card, cardLp)

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val tabScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
        }
        val tabStrip = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        for (i in tabs.indices) {
            val idx = i
            val btn = TextView(activity).apply {
                text = tabs[idx]
                textSize = 11.5f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener {
                    activeTab = idx
                    refreshTabs()
                    renderActiveTab()
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
            tabStrip.addView(btn, lp)
            tabButtons.add(btn)
        }
        tabScroll.addView(tabStrip)

        val closeBtn = makeActionChip("CLOSE ✕", 0xFFEF4444.toInt(), 0xFF2A0C12.toInt()) {
            hideMenu()
        }

        header.addView(tabScroll, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        })
        header.addView(closeBtn)
        card.addView(header)

        val div = View(activity).apply { setBackgroundColor(0xFF1E293B.toInt()) }
        card.addView(div, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
            topMargin = dp(8)
            bottomMargin = dp(8)
        })

        val scroll = ScrollView(activity).apply { isFillViewport = true }
        bodyContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(12))
        }
        scroll.addView(bodyContainer)
        card.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        refreshTabs()
    }

    fun showMenu(tabIndex: Int = activeTab) {
        activeTab = tabIndex.coerceIn(0, tabs.lastIndex)
        refreshTabs()
        renderActiveTab()
        visibility = View.VISIBLE
        bringToFront()
    }

    fun hideMenu() {
        handler.removeCallbacks(obdLiveRefresh)
        visibility = View.GONE
        onClosed()
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(obdLiveRefresh)
        super.onDetachedFromWindow()
    }

    private fun refreshTabs() {
        for (i in tabButtons.indices) {
            val active = (i == activeTab)
            tabButtons[i].setTextColor(if (active) 0xFF00E5FF.toInt() else 0xFF94A3B8.toInt())
            tabButtons[i].background = GradientDrawable().apply {
                setColor(if (active) 0xFF10253B.toInt() else 0xFF0D1524.toInt())
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), if (active) 0xFF00E5FF.toInt() else 0xFF1E293B.toInt())
            }
        }
    }

    private fun renderActiveTab() {
        handler.removeCallbacks(obdLiveRefresh)
        obdLiveTextView = null
        obdDtcTextView = null
        bodyContainer.removeAllViews()
        when (activeTab) {
            0 -> buildRideTab()
            1 -> buildObd2Tab()
            2 -> buildNavTab()
            3 -> buildServiceTab()
            4 -> buildAlertsTab()
            5 -> buildSystemTab()
        }
    }

    private fun buildRideTab() {
        val tripLine = String.format(
            Locale.US,
            "Cluster Trip A: %.1f km   •   Trip B: %.1f km   •   ODO: %d km",
            SuzukiBlePoller.liveTripAKm,
            SuzukiBlePoller.liveTripBKm,
            SuzukiBlePoller.liveOdoKm
        )
        addSectionCard(
            "LIVE RIDE SESSION",
            MaintenanceAndTripManager.getRideSummaryLine() + "\n" + tripLine
        ) { card ->
            val row = makeScrollButtonRow(card)
            row.addView(makeActionChip("EXPORT GPX / CSV", 0xFF10B981.toInt()) {
                val res = MaintenanceAndTripManager.exportRideLogs(activity)
                Toast.makeText(activity, res, Toast.LENGTH_LONG).show()
            })
            row.addView(makeActionChip("SAVE & RESET", 0xFFF59E0B.toInt()) {
                MaintenanceAndTripManager.resetSession(activity, saveHistoryFirst = true)
                Toast.makeText(activity, "Ride saved & counter reset", Toast.LENGTH_SHORT).show()
                renderActiveTab()
            })
            row.addView(makeActionChip("RESET PEAKS", 0xFF38BDF8.toInt()) {
                cockpitView.resetPeakLean()
                Obd2Manager.resetPeakVoltage()
                Toast.makeText(activity, "Peak lean, RPM & voltage cleared", Toast.LENGTH_SHORT).show()
            })
            row.addView(makeToggleChip("DEMO", cockpitView.demoMode) {
                cockpitView.demoMode = !cockpitView.demoMode
                renderActiveTab()
            })
        }

        val last60 = if (MaintenanceAndTripManager.last0to60Sec > 0f) String.format(Locale.US, "%.2fs", MaintenanceAndTripManager.last0to60Sec) else "--"
        val best60 = if (MaintenanceAndTripManager.best0to60Sec > 0f) String.format(Locale.US, "%.2fs", MaintenanceAndTripManager.best0to60Sec) else "--"
        val last100 = if (MaintenanceAndTripManager.last0to100Sec > 0f) String.format(Locale.US, "%.2fs", MaintenanceAndTripManager.last0to100Sec) else "--"
        val best100 = if (MaintenanceAndTripManager.best0to100Sec > 0f) String.format(Locale.US, "%.2fs", MaintenanceAndTripManager.best0to100Sec) else "--"
        val lastRoll = if (MaintenanceAndTripManager.last40to100Sec > 0f) String.format(Locale.US, "%.2fs", MaintenanceAndTripManager.last40to100Sec) else "--"
        val bestRoll = if (MaintenanceAndTripManager.best40to100Sec > 0f) String.format(Locale.US, "%.2fs", MaintenanceAndTripManager.best40to100Sec) else "--"

        addSectionCard(
            "PERFORMANCE TIMERS  (Launch: " + MaintenanceAndTripManager.launchState + ")",
            "0–60 km/h:   Last $last60   |   Best $best60\n" +
                "0–100 km/h:  Last $last100   |   Best $best100\n" +
                "40–100 Pull: Last $lastRoll   |   Best $bestRoll"
        ) { card ->
            val row = makeScrollButtonRow(card)
            row.addView(makeActionChip("CLEAR BEST TIMES", 0xFF94A3B8.toInt()) {
                MaintenanceAndTripManager.clearBestTimes(activity)
                renderActiveTab()
            })
        }

        addSectionCard("RECENT RIDES", MaintenanceAndTripManager.getRideHistory(activity))
    }

    private fun buildObdLiveMetricsString(): String {
        val frTag = if (Obd2Manager.activeSingleFrame) "1-FR TURBO" else "STD"
        val stateLabel = when (val s = Obd2Manager.state.value) {
            is Obd2State.Connected -> "LIVE (" + s.name + ")  •  " + String.format(Locale.US, "%.1f Hz", Obd2Manager.pollHz) + " [" + frTag + "]"
            is Obd2State.Connecting -> "CONNECTING (" + s.name + ")..."
            is Obd2State.Error -> "ERROR: " + s.message
            else -> "DISCONNECTED"
        }
        val vStr = if (Obd2Manager.liveVoltage > 5f) String.format(Locale.US, "%.1fV (Pk %.1fV)", Obd2Manager.liveVoltage, Obd2Manager.peakVoltage) else "--"
        val tempStr = if (Obd2Manager.liveTempC > 0) Obd2Manager.liveTempC.toString() + "°C" else "--"
        val iatStr = if (Obd2Manager.liveIatC > -50) Obd2Manager.liveIatC.toString() + "°C" else "--"
        val mapStr = if (Obd2Manager.liveMapKpa > 0) Obd2Manager.liveMapKpa.toString() + " kPa" else "--"
        val o2Str = if (!Obd2Manager.liveO2Volts.isNaN()) String.format(Locale.US, "%.2fV", Obd2Manager.liveO2Volts) else "--"
        val ignStr = if (!Obd2Manager.liveTimingDeg.isNaN()) String.format(Locale.US, "%.1f°", Obd2Manager.liveTimingDeg) else "--"
        val stftStr = if (!Obd2Manager.liveStftPct.isNaN()) String.format(Locale.US, "%+.1f%%", Obd2Manager.liveStftPct) else "--"
        val ltftStr = if (!Obd2Manager.liveLtftPct.isNaN()) String.format(Locale.US, "%+.1f%%", Obd2Manager.liveLtftPct) else "--"

        return "Status: $stateLabel\n" +
            "RPM: ${Obd2Manager.liveRpm}  |  ECU Speed: ${Obd2Manager.liveSpeedKmh} km/h  |  TPS: ${Obd2Manager.liveTpsPct}%  |  Load: ${Obd2Manager.liveLoadPct}%\n" +
            "Volts: $vStr  |  Oil/ECU: $tempStr  |  IAT: $iatStr  |  MAP: $mapStr\n" +
            "Timing: $ignStr  |  O2: $o2Str  |  STFT: $stftStr  |  LTFT: $ltftStr\n" +
            "Last Drop: " + Obd2Manager.lastDropReason + "\n" +
            "Trace: " + Obd2Manager.getTraceText()
    }

    private fun buildObd2Tab() {
        val savedDev = if (TouringSettings.obdDeviceName.isNotBlank()) {
            TouringSettings.obdDeviceName + " (" + TouringSettings.obdMacAddress + ")"
        } else {
            "Not selected — pair ELM327 in Android BT first"
        }

        addSectionCard("ELM327 OBD2 ADAPTER (ISO 15765-4 CAN 500K)", "Saved Adapter: " + savedDev) { card ->
            val row1 = makeScrollButtonRow(card)
            row1.addView(makeActionChip("PICK ELM327", 0xFF38BDF8.toInt()) {
                showObdPickerDialog()
            })
            row1.addView(makeActionChip("CONNECT", 0xFF10B981.toInt()) {
                Obd2Manager.connect(activity)
            })
            row1.addView(makeActionChip("SOLO (BLE OFF)", 0xFFF59E0B.toInt()) {
                SuzukiBlePoller.disconnect()
                handler.postDelayed({ Obd2Manager.connect(activity) }, 500L)
                Toast.makeText(activity, "BLE disconnected — testing OBD2 solo...", Toast.LENGTH_SHORT).show()
            })
            row1.addView(makeActionChip("DISCONNECT", 0xFFEF4444.toInt(), 0xFF2A0C12.toInt()) {
                Obd2Manager.disconnect()
            })
            row1.addView(makeActionChip(Obd2Manager.socketModeLabel(), 0xFF00E5FF.toInt()) {
                Obd2Manager.cycleSocketMode(activity)
                renderActiveTab()
            })

            val row2 = makeScrollButtonRow(card)
            row2.addView(makeToggleChip("FAST 1-FR", TouringSettings.obdFastSingleFrame) {
                TouringSettings.setObdFastSingleFrame(activity, !TouringSettings.obdFastSingleFrame)
                renderActiveTab()
            })
            row2.addView(makeToggleChip("CLONE SAFE", TouringSettings.obdCloneSafeMode) {
                TouringSettings.setObdCloneSafeMode(activity, !TouringSettings.obdCloneSafeMode)
                renderActiveTab()
            })
            row2.addView(makeToggleChip("VOLTS (ATRV)", TouringSettings.obdPollVoltageAtrv) {
                TouringSettings.setObdPollVoltageAtrv(activity, !TouringSettings.obdPollVoltageAtrv)
                renderActiveTab()
            })
            val vCalLabel = String.format(Locale.US, "V-CAL %+.1fV", TouringSettings.obdVoltageOffsetV)
            row2.addView(makeActionChip(vCalLabel, 0xFFF59E0B.toInt()) {
                val steps = floatArrayOf(-0.2f, 0.0f, 0.1f, 0.2f, 0.3f, 0.4f)
                val curIdx = steps.indexOfFirst { kotlin.math.abs(it - TouringSettings.obdVoltageOffsetV) < 0.05f }
                val nextVal = steps[(curIdx + 1) % steps.size]
                TouringSettings.setObdVoltageOffsetV(activity, nextVal)
                renderActiveTab()
            })
            row2.addView(makeToggleChip("EXTRA PIDs", TouringSettings.obdPollExtraPids) {
                TouringSettings.setObdPollExtraPids(activity, !TouringSettings.obdPollExtraPids)
                renderActiveTab()
            })
            row2.addView(makeToggleChip("AUTO-CONNECT", TouringSettings.obdAutoConnect) {
                TouringSettings.setObdAutoConnect(activity, !TouringSettings.obdAutoConnect)
                renderActiveTab()
            })
        }

        obdLiveTextView = addSectionCard("LIVE ECU TELEMETRY & AFR FUEL TRIMS", buildObdLiveMetricsString())

        obdDtcTextView = addSectionCard("ECU FAULT CODE SCANNER (MODE 03 / 04)", Obd2Manager.dtcScanStatus) { card ->
            val row = makeScrollButtonRow(card)
            row.addView(makeActionChip("SCAN FAULT CODES", 0xFF38BDF8.toInt()) {
                Obd2Manager.requestReadDtcs()
            })
            row.addView(makeActionChip("CLEAR DTC / MIL", 0xFFEF4444.toInt(), 0xFF2A0C12.toInt()) {
                AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Clear Engine Fault Codes?")
                    .setMessage("Sends OBD2 Mode 04 to reset stored DTCs and turn off the Check Engine Light. Engine should be OFF with ignition ON.")
                    .setPositiveButton("Clear Codes") { _, _ ->
                        Obd2Manager.requestClearDtcs()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            })
        }

        handler.postDelayed(obdLiveRefresh, 400L)
    }

    private fun showObdPickerDialog() {
        val paired = Obd2Manager.getPairedDevices(activity)
        if (paired.isEmpty()) {
            Toast.makeText(activity, "No paired Bluetooth devices found. Pair ELM327 in Android Bluetooth settings first.", Toast.LENGTH_LONG).show()
            return
        }
        val labels = paired.map { it.first + "  (" + it.second + ")" }.toTypedArray()
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Select Paired ELM327 Adapter")
            .setItems(labels) { _, idx ->
                val chosen = paired[idx]
                TouringSettings.setObdDevice(activity, chosen.second, chosen.first)
                Obd2Manager.connect(activity, chosen.second, chosen.first)
                renderActiveTab()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun buildNavTab() {
        val permOk = MapsNavState.isListenerEnabled(activity)
        val navOn = MapsNavState.isForwardingEnabled(activity)
        val livePreview = if (MapsNavState.active) {
            MapsNavState.arrowGlyph + " " + MapsNavState.distanceText + " — " + MapsNavState.instructionText +
                (if (MapsNavState.etaText.isNotBlank()) "\n" + MapsNavState.etaText else "")
        } else {
            "No active Google Maps route detected."
        }

        addSectionCard(
            "GOOGLE MAPS TURN-BY-TURN → HUD + V-STROM LCD",
            "Notification Access: " + (if (permOk) "GRANTED" else "NOT GRANTED") + "\n" + livePreview
        ) { card ->
            val row = makeScrollButtonRow(card)
            if (!permOk) {
                row.addView(makeActionChip("GRANT ACCESS", 0xFFF59E0B.toInt()) {
                    MapsNavState.openListenerSettings(activity)
                })
            }
            row.addView(makeToggleChip("MAPS FORWARD", navOn) {
                if (!permOk) {
                    MapsNavState.openListenerSettings(activity)
                } else {
                    MapsNavState.setForwardingEnabled(activity, !navOn)
                    renderActiveTab()
                }
            })
            row.addView(makeActionChip("TEST DASH LCD", 0xFF38BDF8.toInt()) {
                SuzukiBlePoller.sendDashTextPing("0050", "VSTROM", "LIVE")
                Toast.makeText(activity, "Sent 4s LCD test frame to bike dash", Toast.LENGTH_SHORT).show()
            })
        }

        val alertStr = if (TouringSettings.clusterSpeedAlertKmh > 0) TouringSettings.clusterSpeedAlertKmh.toString() + " km/h" else "OFF"
        addSectionCard(
            "TWO-WAY SUZUKI CLUSTER SETTINGS",
            "Dash Greeting Name (?6): " + TouringSettings.riderName + "\nDash Speed Alert (?3): " + alertStr
        ) { card ->
            val row = makeScrollButtonRow(card)
            row.addView(makeActionChip("EDIT RIDER NAME", 0xFF38BDF8.toInt()) {
                promptRiderName()
            })
            for (s in intArrayOf(0, 80, 100, 120)) {
                val lbl = if (s == 0) "ALERT OFF" else "${s} KM/H"
                row.addView(makeToggleChip(lbl, TouringSettings.clusterSpeedAlertKmh == s) {
                    TouringSettings.setClusterSpeedAlertKmh(activity, s)
                    SuzukiBlePoller.pushRiderProfileToDash()
                    renderActiveTab()
                })
            }
        }
    }

    private fun buildServiceTab() {
        val odo = if (SuzukiBlePoller.liveOdoKm > 0) SuzukiBlePoller.liveOdoKm else MaintenanceAndTripManager.lastKnownOdoKm
        val items = MaintenanceAndTripManager.getMaintenanceStatus(activity, odo)

        addSectionCard(
            "ODOMETER MAINTENANCE TRACKER  (Live ODO: " + odo + " km)",
            "Tap SERVICED after maintenance to reset countdown from current ODO."
        ) { card ->
            for (st in items) {
                val used = (st.intervalKm - st.remainingKm).coerceIn(0, st.intervalKm)
                val pct = ((used * 100) / st.intervalKm).coerceIn(0, 100)
                val statusTxt = if (st.remainingKm <= 0) {
                    "OVERDUE by " + (-st.remainingKm) + " km"
                } else {
                    st.remainingKm.toString() + " km left"
                }

                val itemRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(6), 0, dp(6))
                }

                val leftCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                val title = TextView(activity).apply {
                    text = st.label + " (" + st.intervalKm + " km)  —  " + statusTxt
                    textSize = 12.5f
                    setTextColor(if (st.remainingKm <= 100) 0xFFF59E0B.toInt() else 0xFFE2E8F0.toInt())
                }
                val pb = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100
                    progress = pct
                }
                leftCol.addView(title)
                leftCol.addView(pb, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(8)).apply {
                    topMargin = dp(4)
                })

                val resetBtn = makeActionChip("SERVICED", 0xFF10B981.toInt()) {
                    MaintenanceAndTripManager.markServiced(activity, st.key, odo)
                    Toast.makeText(activity, st.label + " reset at " + odo + " km", Toast.LENGTH_SHORT).show()
                    renderActiveTab()
                }

                itemRow.addView(leftCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(12)
                })
                itemRow.addView(resetBtn)
                card.addView(itemRow)
            }
        }

        val bars = if (SuzukiBlePoller.liveFuelBars >= 0) SuzukiBlePoller.liveFuelBars else 0
        val dte = MaintenanceAndTripManager.estimateRangeKm(bars)
        addSectionCard(
            "FUEL RANGE (DTE) & REFUEL LOG",
            "Economy Setting: " + TouringSettings.mileageKmPerL + " km/L  →  Est. Range: ~" + dte + " km\n" +
                MaintenanceAndTripManager.getLastRefuelSummary(activity)
        ) { card ->
            val row = makeScrollButtonRow(card)
            for (kmpl in intArrayOf(30, 33, 35, 38, 40)) {
                row.addView(makeToggleChip("${kmpl} km/L", TouringSettings.mileageKmPerL == kmpl) {
                    TouringSettings.setMileageKmPerL(activity, kmpl)
                    renderActiveTab()
                })
            }
            row.addView(makeActionChip("LOG REFUEL", 0xFF38BDF8.toInt()) {
                val res = MaintenanceAndTripManager.logRefuel(activity, odo)
                Toast.makeText(activity, res, Toast.LENGTH_LONG).show()
                renderActiveTab()
            })
        }
    }

    private fun buildAlertsTab() {
        addSectionCard(
            "HELMET INTERCOM AUDIO ALERTS (TTS)",
            "Ducks music over Bluetooth intercom for oil temp, warm-up, low fuel, and battery voltage alerts."
        ) { card ->
            val row = makeScrollButtonRow(card)
            row.addView(makeToggleChip("VOICE ALERTS", TouringSettings.audioAlertsEnabled) {
                TouringSettings.setAudioAlertsEnabled(activity, !TouringSettings.audioAlertsEnabled)
                renderActiveTab()
            })
            row.addView(makeToggleChip("70°C WARM-UP", TouringSettings.warmUpAlertEnabled) {
                TouringSettings.setWarmUpAlertEnabled(activity, !TouringSettings.warmUpAlertEnabled)
                renderActiveTab()
            })
            row.addView(makeToggleChip("VOLT ALERTS", TouringSettings.voltageAlertsEnabled) {
                TouringSettings.setVoltageAlertsEnabled(activity, !TouringSettings.voltageAlertsEnabled)
                renderActiveTab()
            })
            row.addView(makeActionChip("TEST VOICE", 0xFF38BDF8.toInt()) {
                val snap = cockpitView.getDisplaySnapshot()
                ThermalAlertManager.speakStatusSummary(activity, snap.first, snap.second, snap.third)
            })
        }

        addSectionCard(
            "OIL TEMPERATURE THRESHOLDS  (Warm: " + TouringSettings.warmTempC + "°C  |  Hot: " + TouringSettings.hotTempC + "°C)",
            "Controls gauge warning color, crimson screen-edge pulse, and voice alerts."
        ) { card ->
            val row1 = makeScrollButtonRow(card)
            for (w in intArrayOf(105, 110, 112, 115)) {
                row1.addView(makeToggleChip("WARM ${w}°", TouringSettings.warmTempC == w) {
                    TouringSettings.setWarmTempC(activity, w)
                    renderActiveTab()
                })
            }
            val row2 = makeScrollButtonRow(card)
            for (h in intArrayOf(118, 120, 122, 125)) {
                row2.addView(makeToggleChip("HOT ${h}°", TouringSettings.hotTempC == h) {
                    TouringSettings.setHotTempC(activity, h)
                    renderActiveTab()
                })
            }
        }

        addSectionCard(
            "SHIFT LIGHT, PEAK RPM HOLD & IMU CALIBRATION",
            "Shift Flash: " + TouringSettings.shiftRpm.toInt() + " RPM  •  Lean Offset: " +
                String.format(Locale.US, "%.1f°", TouringSettings.leanZeroOffsetDeg)
        ) { card ->
            val row = makeScrollButtonRow(card)
            for (rpm in intArrayOf(8500, 9000, 9500, 10000)) {
                row.addView(makeToggleChip("${rpm / 1000.0}K", TouringSettings.shiftRpm.toInt() == rpm) {
                    TouringSettings.setShiftRpm(activity, rpm.toFloat())
                    renderActiveTab()
                })
            }
            row.addView(makeToggleChip("PEAK RPM HOLD", TouringSettings.peakRpmHoldEnabled) {
                TouringSettings.setPeakRpmHoldEnabled(activity, !TouringSettings.peakRpmHoldEnabled)
                renderActiveTab()
            })
            row.addView(makeActionChip("ZERO LEAN & G", 0xFF10B981.toInt()) {
                val off = cockpitView.calibrateLeanZero(activity)
                Toast.makeText(activity, String.format(Locale.US, "Lean & G-sensor zeroed (offset %.1f°)", off), Toast.LENGTH_SHORT).show()
                renderActiveTab()
            })
        }
    }

    private fun buildSystemTab() {
        addSectionCard(
            "POWER & PERFORMANCE PROFILE  (Active: " + TouringSettings.powerProfileLabel() + ")",
            "ULTRA ECO: 20/2 FPS, GPS OFF  |  BALANCED: 40/4 FPS, 2.5s GPS  |  PERF: 60/5 FPS, 1s GPS"
        ) { card ->
            val row = makeScrollButtonRow(card)
            row.addView(makeToggleChip("ULTRA ECO", TouringSettings.powerProfile == TouringSettings.POWER_ULTRA_ECO) {
                TouringSettings.setPowerProfile(activity, TouringSettings.POWER_ULTRA_ECO)
                SuzukiBlePoller.refreshGpsConfig(activity)
                renderActiveTab()
            })
            row.addView(makeToggleChip("BALANCED", TouringSettings.powerProfile == TouringSettings.POWER_BALANCED) {
                TouringSettings.setPowerProfile(activity, TouringSettings.POWER_BALANCED)
                SuzukiBlePoller.refreshGpsConfig(activity)
                renderActiveTab()
            })
            row.addView(makeToggleChip("PERFORMANCE", TouringSettings.powerProfile == TouringSettings.POWER_PERFORMANCE) {
                TouringSettings.setPowerProfile(activity, TouringSettings.POWER_PERFORMANCE)
                SuzukiBlePoller.refreshGpsConfig(activity)
                renderActiveTab()
            })
            row.addView(makeToggleChip("GPS ASSIST", TouringSettings.gpsEnabled) {
                TouringSettings.setGpsEnabled(activity, !TouringSettings.gpsEnabled)
                SuzukiBlePoller.refreshGpsConfig(activity)
                renderActiveTab()
            })
        }

        addSectionCard(
            "USB IGNITION AUTO-SLEEP & DISPLAY",
            "Auto-sleeps BLE + OBD2 + GPS when switched USB power cuts off."
        ) { card ->
            val row1 = makeScrollButtonRow(card)
            row1.addView(makeToggleChip("USB SLEEP", TouringSettings.usbSleepEnabled) {
                TouringSettings.setUsbSleepEnabled(activity, !TouringSettings.usbSleepEnabled)
                renderActiveTab()
            })
            for (sec in intArrayOf(5, 8, 15)) {
                row1.addView(makeToggleChip("${sec}s DELAY", TouringSettings.usbSleepDelaySec == sec) {
                    TouringSettings.setUsbSleepDelaySec(activity, sec)
                    renderActiveTab()
                })
            }

            val row2 = makeScrollButtonRow(card)
            val brtNames = arrayOf("BRT: AUTO", "BRT: 55%", "BRT: 100%")
            for (m in 0..2) {
                row2.addView(makeToggleChip(brtNames[m], TouringSettings.brightnessMode == m) {
                    TouringSettings.setBrightnessMode(activity, m)
                    onBrightnessChanged(m)
                    renderActiveTab()
                })
            }
            val rotNames = arrayOf("ROTATE: AUTO", "ROTATE: LAND", "ROTATE: REV-L", "ROTATE: PORT")
            row2.addView(makeActionChip(rotNames[TouringSettings.rotationMode % 4], 0xFF00E5FF.toInt()) {
                val next = (TouringSettings.rotationMode + 1) % 4
                TouringSettings.setRotationMode(activity, next)
                (activity as? MainActivity)?.applyRotationMode(next)
                renderActiveTab()
            })
            row2.addView(makeToggleChip("OLED SHIFT", TouringSettings.burnInShiftEnabled) {
                TouringSettings.setBurnInShiftEnabled(activity, !TouringSettings.burnInShiftEnabled)
                renderActiveTab()
            })
        }

        val diag = "BLE Packets RX: #" + SuzukiBlePoller.rxPacketCount +
            "  |  OBD2: " + (if (Obd2Manager.isLive) String.format(Locale.US, "%.1f Hz", Obd2Manager.pollHz) else "OFFLINE") + "\n" +
            "BLE Trace: " + SuzukiBlePoller.getDebugLog()
        addSectionCard("DIAGNOSTICS & OTA UPDATES", diag) { card ->
            val row = makeScrollButtonRow(card)
            row.addView(makeActionChip("CHECK OTA UPDATE", 0xFF38BDF8.toInt()) {
                OtaUpdater.checkForUpdates(activity, manual = true)
            })
            row.addView(makeActionChip("RECONNECT BLE", 0xFF10B981.toInt()) {
                SuzukiBlePoller.disconnect()
                SuzukiBlePoller.startScan(activity, autoConnectIfSaved = true)
                Toast.makeText(activity, "Scanning for V-Strom cluster...", Toast.LENGTH_SHORT).show()
            })
        }
    }

    private fun promptRiderName() {
        val input = EditText(activity).apply {
            setText(TouringSettings.riderName)
            setTextColor(Color.WHITE)
            hint = "Max 20 ASCII chars"
        }
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Rider Name on V-Strom Dash")
            .setView(input)
            .setPositiveButton("Save & Sync") { _, _ ->
                TouringSettings.setRiderName(activity, input.text.toString())
                SuzukiBlePoller.pushRiderProfileToDash()
                renderActiveTab()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun addSectionCard(title: String, body: String, extra: ((LinearLayout) -> Unit)? = null): TextView {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xFF0E1729.toInt())
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), 0xFF1E293B.toInt())
            }
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val titleTv = TextView(activity).apply {
            text = title
            textSize = 11.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(0xFF38BDF8.toInt())
        }
        val bodyTv = TextView(activity).apply {
            text = body
            textSize = 12.5f
            setTextColor(0xFFCBD5E1.toInt())
            setPadding(0, dp(4), 0, dp(6))
        }
        box.addView(titleTv)
        box.addView(bodyTv)
        extra?.invoke(box)

        bodyContainer.addView(box, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })
        return bodyTv
    }

    private fun makeScrollButtonRow(parent: LinearLayout): LinearLayout {
        val hs = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
        }
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(2))
        }
        hs.addView(row)
        parent.addView(hs, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        return row
    }

    private fun makeActionChip(label: String, textColor: Int, bgColor: Int = 0xFF132238.toInt(), onClick: () -> Unit): TextView {
        return TextView(activity).apply {
            text = label
            textSize = 11f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(textColor)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), textColor)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
            setOnClickListener { onClick() }
        }
    }

    private fun makeToggleChip(label: String, isOn: Boolean, onClick: () -> Unit): TextView {
        val fg = if (isOn) 0xFF10B981.toInt() else 0xFF94A3B8.toInt()
        val bg = if (isOn) 0xFF0A2A22.toInt() else 0xFF111827.toInt()
        return makeActionChip(label, fg, bg, onClick)
    }
}