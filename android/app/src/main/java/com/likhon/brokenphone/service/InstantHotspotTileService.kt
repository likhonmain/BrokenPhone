package com.likhon.brokenphone.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import com.likhon.brokenphone.data.PrefsManager

/**
 * 1-Tap Quick Settings Tile ("Instant Hotspot") for Galaxy Tab & Android devices:
 * Pull down Quick Settings anywhere (even mid-lecture in XNotes) -> tap once ->
 * wakes your OnePlus 15 over Bluetooth RFCOMM, turns on its real Wi-Fi hotspot,
 * and auto-connects using Tier 1 Saved Wi-Fi! Tap again to shut down the hotspot.
 */
class InstantHotspotTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val prefs = PrefsManager(this)
        val svc = BrokenPhoneService.instance
        val st = BrokenPhoneService.state.value

        if (svc == null) {
            prefs.masterEnabled = true
            val i = Intent(this, BrokenPhoneService::class.java).apply {
                action = BrokenPhoneService.ACTION_TOGGLE_INSTANT_HOTSPOT
                putExtra(BrokenPhoneService.EXTRA_FROM_USER_ACTION, true)
            }
            ContextCompat.startForegroundService(this, i)
        } else {
            val enable = !st.remoteHotspotActive
            svc.requestRemoteHotspot(enable = enable, fromUserAction = true)
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val prefs = PrefsManager(this)
        val st = BrokenPhoneService.state.value

        val active = st.remoteHotspotActive || (prefs.shareHotspot && st.localHotspotActive)
        val hostLabel = st.remoteHotspotHostName.ifBlank {
            prefs.preferredHotspotHostName.ifBlank { "Instant Hotspot" }
        }

        tile.state = when {
            !prefs.recvHotspot && !prefs.shareHotspot -> Tile.STATE_UNAVAILABLE
            active -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = "Instant Hotspot"
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when {
                st.hotspotBusy -> "Connecting…"
                st.remoteHotspotActive -> st.remoteHotspotSsid.ifBlank { "Active" }
                prefs.shareHotspot && st.localHotspotActive -> "Sharing"
                else -> hostLabel
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestTileUpdate(context: Context) {
            try {
                requestListeningState(context, ComponentName(context, InstantHotspotTileService::class.java))
            } catch (_: Throwable) {}
        }
    }
}
