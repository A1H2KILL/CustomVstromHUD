package com.vstrom.hud

import kotlinx.coroutines.CoroutineScope

// Legacy poller disabled — replaced by Obd2Manager.kt
object Elm327Poller {
    @Volatile var pendingDtcScan = false
    @Volatile var pendingDtcClear = false
    fun start(scope: CoroutineScope) {
        // No-op: prevents competing RFCOMM connections against Obd2Manager
    }
}