package com.likhon.brokenphone.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.likhon.brokenphone.data.PrefsManager

/** Quick Settings Tile #1: 1-Tap Master ON/OFF for BrokenPhone on any phone. */
class BrokenPhoneTileService : TileService() {

    companion object {
        fun requestTileUpdate(context: Context) {
            try {
                requestListeningState(context, ComponentName(context, BrokenPhoneTileService::class.java))
            } catch (_: Throwable) {}
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val prefs = PrefsManager(this)
        val turnOn = !prefs.masterEnabled
        prefs.masterEnabled = turnOn

        val intent = Intent(this, BrokenPhoneService::class.java).apply {
            action = if (turnOn) BrokenPhoneService.ACTION_START_MASTER else BrokenPhoneService.ACTION_STOP_MASTER
            if (turnOn) putExtra(BrokenPhoneService.EXTRA_FROM_USER_ACTION, true)
        }
        try {
            if (turnOn) startForegroundService(intent) else startService(intent)
        } catch (_: Throwable) {}
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val prefs = PrefsManager(this)
        val liveState = BrokenPhoneService.state.value
        tile.state = if (prefs.masterEnabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "BrokenPhone"
        tile.subtitle = when {
            !prefs.masterEnabled -> "Off"
            liveState.isLiveStreaming -> "LIVE (${liveState.transportLabel})"
            liveState.connected -> "Connected · ${liveState.transportLabel}"
            else -> "Searching…"
        }
        tile.updateTile()
    }
}
