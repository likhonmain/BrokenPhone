package com.likhon.brokenphone.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.likhon.brokenphone.ble.BleBeaconScanner
import com.likhon.brokenphone.data.PrefsManager

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = PrefsManager(context)
        if (!prefs.masterEnabled) return

        // Re-arm hardware-offloaded BLE scan cleanly on boot
        BleBeaconScanner.startPassiveScan(context)
        try {
            context.startForegroundService(
                Intent(context, BrokenPhoneService::class.java)
                    .setAction(BrokenPhoneService.ACTION_START_MASTER)
                    .putExtra(BrokenPhoneService.EXTRA_FROM_USER_ACTION, false)
            )
        } catch (_: Throwable) {}
    }
}
