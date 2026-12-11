package com.vstrom.hud

import android.annotation.SuppressLint
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build


class BleIgnitionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_CLUSTER_FOUND = "com.vstrom.hud.ACTION_CLUSTER_FOUND"
    }

    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CLUSTER_FOUND) return
        val results: ArrayList<ScanResult>? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT)
            }

        val match = results?.firstOrNull() ?: return
        val device = match.device ?: return
        val name = match.scanRecord?.deviceName ?: device.name ?: "SBM010025770"

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
        }
        context.startActivity(launchIntent)
        SuzukiBlePoller.connectToDevice(context.applicationContext, device, name)
    }
}