package com.likhon.brokenphone.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.ui.IncomingFileActivity

class IncomingFileActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_SAVE_DEFAULT = "com.likhon.brokenphone.INCOMING_SAVE_DEFAULT"
        const val ACTION_SHARE = "com.likhon.brokenphone.INCOMING_SHARE"
        const val ACTION_DISCARD = "com.likhon.brokenphone.INCOMING_DISCARD"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val transferId = intent.getStringExtra(IncomingFileActivity.EXTRA_TRANSFER_ID) ?: return
        val svc = BrokenPhoneService.instance
        if (svc == null) {
            Toast.makeText(context, "Open BrokenPhone to finish this file action.", Toast.LENGTH_SHORT).show()
            return
        }

        when (intent.action) {
            ACTION_SAVE_DEFAULT -> {
                val defaultFolder = PrefsManager(context).defaultPhoneSaveFolder
                val (_, msg) = svc.fileTransferManager.saveToRelativeFolder(transferId, defaultFolder)
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
            ACTION_SHARE -> {
                if (!svc.fileTransferManager.shareDirectly(context, transferId)) {
                    Toast.makeText(context, "Could not share file.", Toast.LENGTH_SHORT).show()
                }
            }
            ACTION_DISCARD -> {
                svc.fileTransferManager.discard(transferId)
                Toast.makeText(context, "Discarded cleanly (no clutter saved).", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
