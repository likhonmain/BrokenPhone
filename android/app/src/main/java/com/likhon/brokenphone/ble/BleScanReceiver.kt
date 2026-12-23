package com.likhon.brokenphone.ble

import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.service.BrokenPhoneService

class BleScanReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BleBeaconScanner.ACTION_BLE_BEACON_FOUND) return
        val prefs = PrefsManager(context)
        if (!prefs.masterEnabled) return

        val results: List<ScanResult> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java)
                ?: emptyList()
        } else {
            intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT) ?: emptyList()
        }

        val best = results.mapNotNull { BleBeaconParser.parse(it) }.firstOrNull { it.pcEnabled } ?: return

        if (best.lanIp.isNotBlank()) {
            prefs.rememberPcLanIp(best.lanIp)
            if (prefs.pcLanIp.isBlank()) {
                prefs.pcLanIp = best.lanIp
            }
            prefs.udpPort = best.udpPort
        }

        val svcIntent = Intent(context, BrokenPhoneService::class.java).apply {
            action = BrokenPhoneService.ACTION_BLE_WAKE
            putExtra("lanIp", best.lanIp)
            putExtra("udpPort", best.udpPort)
            putExtra("micNeeded", best.micNeeded)
            putExtra("rssi", best.rssi)
        }
        try {
            context.startForegroundService(svcIntent)
        } catch (_: Throwable) {
            try { context.startService(svcIntent) } catch (_: Throwable) {}
        }
    }
}
