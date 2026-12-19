package com.likhon.brokenphone.service

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.likhon.brokenphone.R
import kotlin.math.roundToInt

/**
 * Sleek Apple-HIG draggable frosted capsule overlay shown while the PC is actively
 * capturing audio from the phone microphone (toggleable in Mic settings).
 * - Never blurs the background screen (keeps the user's underlying apps crisp and untouched).
 * - Steady single green indicator while live (switches to amber only when muted — zero color flickering).
 * - Always-visible 3-bar acoustic wave whose height smoothly tracks voice intensity with zero layout jumping.
 * - Tap to mute/unmute instantly; drag anywhere on screen.
 */
class LiveOverlayPill(
    private val context: Context,
    private val onTapToggleMute: () -> Unit
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private var rootView: LinearLayout? = null
    private var dotView: View? = null
    private var labelView: TextView? = null
    private val eqBars = arrayOfNulls<View>(3)
    private var params: WindowManager.LayoutParams? = null
    private var shown = false
    private var smoothedLevel = 0f

    fun update(visible: Boolean, text: String, muted: Boolean, rmsLevel: Float) {
        handler.post {
            if (!visible || !Settings.canDrawOverlays(context)) {
                hideInternal()
                return@post
            }
            if (!shown) showInternal()
            val darkMode = isSystemDark()
            val dp = context.resources.displayMetrics.density

            labelView?.text = when {
                muted -> "Muted"
                text.contains("LIVE", ignoreCase = true) -> "PC Mic · Live"
                else -> text
            }

            // Single steady green while mic is active; amber only when explicitly muted
            val steadyColor = when {
                muted -> if (darkMode) Color.parseColor("#FFB340") else Color.parseColor("#D97706")
                else -> if (darkMode) Color.parseColor("#30D158") else Color.parseColor("#22A847")
            }

            val textColor = when {
                muted -> steadyColor
                darkMode -> Color.parseColor("#FFFFFF")
                else -> Color.parseColor("#0A0F1A")
            }

            val pillColors = if (darkMode) {
                intArrayOf(Color.parseColor("#CC262933"), Color.parseColor("#D6171922"))
            } else {
                intArrayOf(Color.parseColor("#D6F9FCFF"), Color.parseColor("#C8ECF3FC"))
            }
            val pillStroke = if (darkMode) Color.parseColor("#44FFFFFF") else Color.parseColor("#E8FFFFFF")

            labelView?.setTextColor(textColor)
            (dotView?.background as? GradientDrawable)?.setColor(steadyColor)
            (rootView?.background as? GradientDrawable)?.apply {
                colors = pillColors
                setStroke((1.1f * dp).roundToInt().coerceAtLeast(1), pillStroke)
            }

            // Smooth voice-intensity tracking (attack fast, release smooth) — bars STAY VISIBLE at all times!
            val targetLevel = if (muted) 0f else (rmsLevel * 6.0f).coerceIn(0f, 1f)
            val alpha = if (targetLevel > smoothedLevel) 0.45f else 0.22f
            smoothedLevel += (targetLevel - smoothedLevel) * alpha

            val weights = floatArrayOf(0.62f, 1.0f, 0.74f)
            val baseHeights = floatArrayOf(3.5f, 4.5f, 3.5f)
            for (i in 0 until 3) {
                val bar = eqBars[i] ?: continue
                bar.visibility = View.VISIBLE
                val hDp = if (muted) {
                    3.0f
                } else {
                    baseHeights[i] + (10.5f * smoothedLevel * weights[i])
                }
                val hPx = (hDp * dp).roundToInt().coerceAtLeast((3 * dp).roundToInt())
                val lp = bar.layoutParams
                if (lp != null && lp.height != hPx) {
                    lp.height = hPx
                    bar.layoutParams = lp
                }
                (bar.background as? GradientDrawable)?.setColor(steadyColor)
            }
        }
    }

    fun hide() {
        handler.post { hideInternal() }
    }

    private fun isSystemDark(): Boolean {
        val mask = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mask == Configuration.UI_MODE_NIGHT_YES
    }

    private fun showInternal() {
        if (shown) return
        try {
            val dp = context.resources.displayMetrics.density
            val darkMode = isSystemDark()
            val initialGreen = if (darkMode) Color.parseColor("#30D158") else Color.parseColor("#22A847")

            val container = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((12 * dp).toInt(), (8 * dp).toInt(), (13 * dp).toInt(), (8 * dp).toInt())
                elevation = 12 * dp
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    if (darkMode) intArrayOf(Color.parseColor("#CC262933"), Color.parseColor("#D6171922"))
                    else intArrayOf(Color.parseColor("#D6F9FCFF"), Color.parseColor("#C8ECF3FC"))
                ).apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 99 * dp
                    setStroke((1.1f * dp).toInt().coerceAtLeast(1), if (darkMode) Color.parseColor("#44FFFFFF") else Color.parseColor("#E8FFFFFF"))
                }
            }

            val dot = View(context).apply {
                val sz = (8.5f * dp).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                    marginEnd = (8 * dp).toInt()
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(initialGreen)
                }
            }

            val tv = TextView(context).apply {
                text = "PC Mic · Live"
                setTextColor(if (darkMode) Color.WHITE else Color.parseColor("#0A0F1A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                letterSpacing = -0.01f
                try {
                    typeface = ResourcesCompat.getFont(context, R.font.inter_semibold)
                } catch (_: Throwable) {}
            }

            container.addView(dot)
            container.addView(tv)

            val eqHolder = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    (16 * dp).toInt()
                ).apply { marginStart = (8 * dp).toInt() }
            }
            for (i in 0 until 3) {
                val bar = View(context).apply {
                    layoutParams = LinearLayout.LayoutParams((2.8f * dp).toInt().coerceAtLeast(2), (4 * dp).toInt()).apply {
                        marginEnd = if (i < 2) (2.2f * dp).toInt().coerceAtLeast(2) else 0
                    }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 4 * dp
                        setColor(initialGreen)
                    }
                    visibility = View.VISIBLE
                }
                eqBars[i] = bar
                eqHolder.addView(bar)
            }
            container.addView(eqHolder)

            // Intentionally NO FLAG_BLUR_BEHIND so the rest of the phone screen stays 100% sharp!
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = (14 * dp).toInt()
                y = (76 * dp).toInt()
            }

            var startX = 0
            var startY = 0
            var touchX = 0f
            var touchY = 0f
            var moved = false
            container.setOnTouchListener { _, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = lp.x
                        startY = lp.y
                        touchX = ev.rawX
                        touchY = ev.rawY
                        moved = false
                        container.animate().scaleX(0.95f).scaleY(0.95f).setDuration(110).start()
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (ev.rawX - touchX).toInt()
                        val dy = (ev.rawY - touchY).toInt()
                        if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) moved = true
                        lp.x = startX - dx
                        lp.y = startY + dy
                        try { wm.updateViewLayout(container, lp) } catch (_: Throwable) {}
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        container.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
                        if (ev.action == MotionEvent.ACTION_UP && !moved) onTapToggleMute()
                        true
                    }
                    else -> false
                }
            }

            wm.addView(container, lp)
            rootView = container
            dotView = dot
            labelView = tv
            params = lp
            smoothedLevel = 0f
            shown = true
        } catch (_: Throwable) {
            shown = false
        }
    }

    private fun hideInternal() {
        if (!shown) return
        try { rootView?.let { wm.removeView(it) } } catch (_: Throwable) {}
        rootView = null
        dotView = null
        labelView = null
        for (i in 0 until 3) eqBars[i] = null
        params = null
        smoothedLevel = 0f
        shown = false
    }
}
