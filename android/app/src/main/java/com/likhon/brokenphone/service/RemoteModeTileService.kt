package com.likhon.brokenphone.service

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.likhon.brokenphone.data.PrefsManager

/** Quick Settings Tile #2: 1-Tap Remote Tailscale Mode (allows connecting from outside room). */
class RemoteModeTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val prefs = PrefsManager(this)
        val next = !prefs.remoteTailscaleMode
        val svc = BrokenPhoneService.instance
        if (svc != null) {
            svc.updateSyncedSettings(tailscaleEnabled = next)
        } else {
            prefs.remoteTailscaleMode = next
            prefs.settingsSyncRevision = maxOf(System.currentTimeMillis(), prefs.settingsSyncRevision + 1L)
            if (prefs.masterEnabled) {
                try {
                    startService(Intent(this, BrokenPhoneService::class.java).setAction(BrokenPhoneService.ACTION_REFRESH_SETTINGS))
                } catch (_: Throwable) {}
            }
        }
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val enabled = PrefsManager(this).remoteTailscaleMode
        tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "BrokenPhone TS"
        tile.subtitle = if (enabled) "Tailscale ON" else "Room Only"
        tile.updateTile()
    }
}
