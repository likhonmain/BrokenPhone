package com.likhon.brokenphone.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.likhon.brokenphone.data.PrefsManager

/**
 * Clean, debounced Android Toast helper for clipboard & file sync completion indicators.
 * Cancels any currently visible BrokenPhone toast before displaying the latest status so
 * bursts never queue up stale messages.
 */
object ToastHelper {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var activeToast: Toast? = null
    private var lastText: String = ""
    private var lastShownMs: Long = 0L

    fun showSyncToast(context: Context, prefs: PrefsManager, message: String, force: Boolean = false) {
        if (!force && !prefs.showSyncToasts) return
        showNow(context, message)
    }

    fun showNow(context: Context, message: String, longDuration: Boolean = false) {
        if (message.isBlank()) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (message == lastText && (now - lastShownMs) < 900L) return
            lastText = message
            lastShownMs = now
        }
        val appCtx = context.applicationContext
        mainHandler.post {
            try {
                activeToast?.cancel()
                val t = Toast.makeText(
                    appCtx,
                    message,
                    if (longDuration) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
                )
                activeToast = t
                t.show()
            } catch (_: Throwable) {}
        }
    }
}
