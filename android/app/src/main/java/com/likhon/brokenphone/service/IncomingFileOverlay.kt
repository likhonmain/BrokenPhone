package com.likhon.brokenphone.service

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.res.ResourcesCompat
import com.likhon.brokenphone.R
import com.likhon.brokenphone.data.PrefsManager
import com.likhon.brokenphone.files.PendingIncomingFile
import com.likhon.brokenphone.ui.BrokenPhoneThemes
import java.io.File
import java.util.concurrent.Executors

/**
 * True WindowManager TYPE_APPLICATION_OVERLAY Frosted Liquid Glass 1-Tap Quick-Folder Sheet.
 * Drawn directly over ANY running Android app (WhatsApp, Chrome, Home Screen) with real
 * Android 12+ hardware behind-window blur (FLAG_BLUR_BEHIND), luminous frosted glass gradients,
 * specular edge borders, and spring-scale tactile buttons.
 */
class IncomingFileOverlay(
    private val context: Context,
    private val prefs: PrefsManager,
    private val onSaveRelative: (item: PendingIncomingFile, relativeFolder: String) -> Unit,
    private val onChooseAnyFolder: (item: PendingIncomingFile) -> Unit,
    private val onShareDirectly: (item: PendingIncomingFile) -> Unit,
    private val onOpenTemp: (item: PendingIncomingFile) -> Unit,
    private val onInstallApk: (item: PendingIncomingFile) -> Unit,
    private val onDiscard: (item: PendingIncomingFile) -> Unit
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val thumbExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "BrokenPhone-OverlayThumb").apply { isDaemon = true }
    }

    private val queue = ArrayDeque<PendingIncomingFile>()
    private var currentItem: PendingIncomingFile? = null
    private var rootOverlay: View? = null
    private var isShowing = false

    fun enqueueOrShow(item: PendingIncomingFile) {
        mainHandler.post {
            if (!Settings.canDrawOverlays(context)) return@post
            if (currentItem?.transferId == item.transferId) return@post
            queue.removeAll { it.transferId == item.transferId }
            if (!isShowing || currentItem == null) {
                currentItem = item
                showInternal(item)
            } else {
                queue.addLast(item)
                currentItem?.let { showInternal(it) }
            }
        }
    }

    fun dismissIfShowing(transferId: String) {
        mainHandler.post {
            queue.removeAll { it.transferId == transferId }
            if (currentItem?.transferId == transferId) {
                advanceOrDismissInternal()
            } else if (isShowing && currentItem != null) {
                showInternal(currentItem!!)
            }
        }
    }

    fun dismiss() {
        mainHandler.post {
            queue.clear()
            currentItem = null
            removeWindowInternal()
        }
    }

    private fun advanceOrDismissInternal() {
        val next = if (queue.isNotEmpty()) queue.removeFirst() else null
        if (next != null && File(next.stagedPath).exists()) {
            currentItem = next
            showInternal(next)
        } else {
            currentItem = null
            removeWindowInternal()
        }
    }

    private fun showInternal(item: PendingIncomingFile) {
        removeWindowInternal()
        try {
            val dp = context.resources.displayMetrics.density
            fun d(v: Float): Int = (v * dp).toInt()

            val nightFlags = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            val systemDark = nightFlags == Configuration.UI_MODE_NIGHT_YES
            val palette = BrokenPhoneThemes.resolvePalette(prefs.themeId, prefs.accentHex, systemDark)

            val cTextPrimary = palette.textPrimary.toArgb()
            val cTextSecondary = palette.textSecondary.toArgb()
            val cTextMuted = palette.textMuted.toArgb()
            val cAccentFill = palette.accentFill.toArgb()
            val cAccentFg = palette.accentFg.toArgb()
            val cAccentText = palette.accentText.toArgb()
            val cPastelBlueBg = palette.pastelBlueBg.toArgb()
            val cPastelBlueBorder = palette.pastelBlueBorder.toArgb()
            val cPastelGreenBg = palette.pastelGreenBg.toArgb()
            val cPastelGreenBorder = palette.pastelGreenBorder.toArgb()
            val cGreenText = palette.greenText.toArgb()
            val cRedText = palette.redText.toArgb()
            val cRedSoft = palette.redSoft.toArgb()
            val cRedBorder = Color.argb(76, Color.red(palette.red.toArgb()), Color.green(palette.red.toArgb()), Color.blue(palette.red.toArgb()))

            // Translucent frosted Liquid Glass surface & inner pill colors
            val sheetColors = if (palette.isLight) {
                intArrayOf(Color.parseColor("#DEF8FBFF"), Color.parseColor("#CBEAF2FC"), Color.parseColor("#D8F4F8FE"))
            } else {
                intArrayOf(Color.parseColor("#D6262933"), Color.parseColor("#C4171922"), Color.parseColor("#D61C1E28"))
            }
            val sheetRim = if (palette.isLight) Color.parseColor("#E8FFFFFF") else Color.parseColor("#44FFFFFF")
            val glassTileBg = if (palette.isLight) Color.parseColor("#B3FFFFFF") else Color.parseColor("#7A2C2E38")
            val glassTileRim = if (palette.isLight) Color.parseColor("#E0FFFFFF") else Color.parseColor("#30FFFFFF")
            val cSeparator = palette.separator.toArgb()

            val fontRegular = loadTypeface(prefs.fontId, bold = false)
            val fontBold = loadTypeface(prefs.fontId, bold = true)
            val fontMono = try {
                ResourcesCompat.getFont(context, R.font.jetbrains_mono_semibold) ?: Typeface.MONOSPACE
            } catch (_: Throwable) {
                Typeface.MONOSPACE
            }

            // Full-screen airy scrim that intercepts Back button & outside taps while letting blur shine
            val scrim = object : FrameLayout(context) {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                        dismiss()
                        return true
                    }
                    return super.dispatchKeyEvent(event)
                }
            }.apply {
                setBackgroundColor(if (palette.isLight) Color.parseColor("#3D0A0F1A") else Color.parseColor("#5C05070B"))
                isFocusableInTouchMode = true
                setOnClickListener { dismiss() }
            }

            val sheet = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(d(16f), d(11f), d(16f), d(16f))
                elevation = 20 * dp
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR, sheetColors).apply {
                    cornerRadius = 30 * dp
                    setStroke(d(1.2f).coerceAtLeast(1), sheetRim)
                }
                isClickable = true
            }

            // Grabber Pill
            val handle = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(d(38f), d(4.5f)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = d(13f)
                }
                background = GradientDrawable().apply {
                    cornerRadius = 4 * dp
                    setColor(Color.argb(108, Color.red(cTextMuted), Color.green(cTextMuted), Color.blue(cTextMuted)))
                }
            }
            sheet.addView(handle)

            // Frosted Glass File Preview Strip + Close Button
            val headerCard = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(d(11f), d(10f), d(8f), d(10f))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = d(14f) }
                background = GradientDrawable().apply {
                    cornerRadius = 18 * dp
                    setColor(glassTileBg)
                    setStroke(d(1f).coerceAtLeast(1), glassTileRim)
                }
            }

            val isApk = item.fileName.endsWith(".apk", ignoreCase = true)
            val isPdf = item.fileName.endsWith(".pdf", ignoreCase = true)
            val thumbBg = when {
                isApk -> cPastelGreenBg
                isPdf -> cRedSoft
                else -> cPastelBlueBg
            }
            val thumbFg = when {
                isApk -> cGreenText
                isPdf -> cRedText
                else -> cAccentText
            }

            val thumbFrame = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(d(48f), d(48f)).apply {
                    marginEnd = d(11f)
                }
                background = GradientDrawable().apply {
                    cornerRadius = 13 * dp
                    setColor(thumbBg)
                    setStroke(d(0.9f).coerceAtLeast(1), glassTileRim)
                }
                clipToOutline = true
            }

            val extBadge = TextView(context).apply {
                text = item.fileName.substringAfterLast('.', "FILE").uppercase().take(4)
                setTextColor(thumbFg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = fontMono
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            thumbFrame.addView(extBadge)

            if (item.mimeType.startsWith("image/", ignoreCase = true) && File(item.stagedPath).exists()) {
                val imgView = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    visibility = View.GONE
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                thumbFrame.addView(imgView)
                val stagedPath = item.stagedPath
                val targetPx = d(64f).coerceAtLeast(64)
                thumbExecutor.execute {
                    val bmp = decodeScaledBitmap(stagedPath, targetPx, targetPx)
                    if (bmp != null) {
                        mainHandler.post {
                            if (isShowing && currentItem?.transferId == item.transferId) {
                                imgView.setImageBitmap(bmp)
                                imgView.visibility = View.VISIBLE
                                extBadge.visibility = View.GONE
                            }
                        }
                    }
                }
            }
            headerCard.addView(thumbFrame)

            val metaCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            val pcName = prefs.pcName.ifBlank { "PC" }
            val queuedCount = queue.size
            val eyebrowText = if (queuedCount > 0) {
                "Received from $pcName · +$queuedCount more"
            } else {
                "Received from $pcName"
            }
            metaCol.addView(TextView(context).apply {
                text = eyebrowText
                setTextColor(cAccentText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = fontBold
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            metaCol.addView(TextView(context).apply {
                text = item.fileName
                setTextColor(cTextPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                typeface = fontBold
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            metaCol.addView(TextView(context).apply {
                text = "${formatFileSize(item.fileSize)} · Downloads untouched"
                setTextColor(cTextSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = fontRegular
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            headerCard.addView(metaCol)

            // Circular Close (×) button with comfortable touch target
            val closeBtn = TextView(context).apply {
                text = "✕"
                setTextColor(cTextSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(d(34f), d(34f)).apply {
                    marginStart = d(8f)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (palette.isLight) Color.parseColor("#1A787880") else Color.parseColor("#38787880"))
                }
                attachPressScale(this)
                setOnClickListener { dismiss() }
            }
            headerCard.addView(closeBtn)
            sheet.addView(headerCard)

            // Single Prominent Cobalt Primary Action (Clean Apple-HIG button, zero neon gradient)
            val defaultFolder = prefs.defaultPhoneSaveFolder
            val primaryBtn = TextView(context).apply {
                text = "Save to $defaultFolder"
                setTextColor(cAccentFg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = fontBold
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(d(16f), d(13f), d(16f), d(13f))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = d(10f) }
                background = GradientDrawable().apply {
                    cornerRadius = 15 * dp
                    setColor(cAccentFill)
                }
                attachPressScale(this)
                setOnClickListener {
                    advanceOrDismissInternal()
                    onSaveRelative(item, defaultFolder)
                }
            }
            sheet.addView(primaryBtn)

            // Optional APK 1-tap Frosted Green Installer button
            if (isApk) {
                val apkBtn = buildActionPill(
                    label = "Install APK & Auto-Delete",
                    textColor = cGreenText,
                    bgColor = Color.argb(214, Color.red(cPastelGreenBg), Color.green(cPastelGreenBg), Color.blue(cPastelGreenBg)),
                    borderColor = cPastelGreenBorder,
                    typeface = fontBold,
                    dp = dp
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = d(10f) }
                    setOnClickListener {
                        advanceOrDismissInternal()
                        onInstallApk(item)
                    }
                }
                sheet.addView(apkBtn)
            }

            // Quick-Save Folders section
            sheet.addView(TextView(context).apply {
                text = "QUICK-SAVE FOLDERS"
                setTextColor(cTextSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = fontBold
                letterSpacing = 0.05f
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = d(4f)
                    bottomMargin = d(8f)
                }
            })

            val chipFlow = FlowChipLayout(context, hGap = d(8f), vGap = d(8f)).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = d(14f) }
            }

            for (folder in prefs.pinnedPhoneFolders) {
                val shortLabel = folder.substringAfterLast('/').ifBlank { folder }
                chipFlow.addView(TextView(context).apply {
                    text = shortLabel
                    setTextColor(cTextPrimary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = fontRegular
                    setPadding(d(13f), d(8.5f), d(13f), d(8.5f))
                    background = GradientDrawable().apply {
                        cornerRadius = 99 * dp
                        setColor(glassTileBg)
                        setStroke(d(1f).coerceAtLeast(1), glassTileRim)
                    }
                    attachPressScale(this)
                    setOnClickListener {
                        advanceOrDismissInternal()
                        onSaveRelative(item, folder)
                    }
                })
            }

            chipFlow.addView(TextView(context).apply {
                text = "Choose Folder…"
                setTextColor(cAccentText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = fontBold
                setPadding(d(13f), d(8.5f), d(13f), d(8.5f))
                background = GradientDrawable().apply {
                    cornerRadius = 99 * dp
                    setColor(Color.argb(208, Color.red(cPastelBlueBg), Color.green(cPastelBlueBg), Color.blue(cPastelBlueBg)))
                    setStroke(d(1f).coerceAtLeast(1), cPastelBlueBorder)
                }
                attachPressScale(this)
                setOnClickListener {
                    onChooseAnyFolder(item)
                    dismiss()
                }
            })
            sheet.addView(chipFlow)

            // Hairline divider
            sheet.addView(View(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    d(0.8f).coerceAtLeast(1)
                ).apply { bottomMargin = d(12f) }
                setBackgroundColor(cSeparator)
            })

            // Bottom Frosted Action Row: Share · Open · Discard
            val actionsRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            val shareBtn = buildActionPill(
                label = "Share",
                textColor = cTextPrimary,
                bgColor = glassTileBg,
                borderColor = glassTileRim,
                typeface = fontBold,
                dp = dp
            ).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = d(8f)
                }
                setOnClickListener {
                    onShareDirectly(item)
                    dismiss()
                }
            }

            val openBtn = buildActionPill(
                label = "Open",
                textColor = cTextPrimary,
                bgColor = glassTileBg,
                borderColor = glassTileRim,
                typeface = fontBold,
                dp = dp
            ).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = d(8f)
                }
                setOnClickListener {
                    onOpenTemp(item)
                    dismiss()
                }
            }

            val discardBtn = buildActionPill(
                label = "Discard",
                textColor = cRedText,
                bgColor = cRedSoft,
                borderColor = cRedBorder,
                typeface = fontBold,
                dp = dp
            ).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    advanceOrDismissInternal()
                    onDiscard(item)
                }
            }

            actionsRow.addView(shareBtn)
            actionsRow.addView(openBtn)
            actionsRow.addView(discardBtn)
            sheet.addView(actionsRow)

            val sheetLp = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                val m = d(10f)
                setMargins(m, m, m, m)
            }
            scrim.addView(sheet, sheetLp)

            scrim.setOnApplyWindowInsetsListener { _, insets ->
                val navBottom = if (Build.VERSION.SDK_INT >= 30) {
                    insets.getInsets(WindowInsets.Type.navigationBars()).bottom
                } else {
                    @Suppress("DEPRECATION")
                    insets.systemWindowInsetBottom
                }
                val lp = sheet.layoutParams as FrameLayout.LayoutParams
                lp.bottomMargin = d(12f) + navBottom
                sheet.layoutParams = lp
                insets
            }

            var wmFlags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            if (Build.VERSION.SDK_INT >= 31) {
                wmFlags = wmFlags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            }

            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                wmFlags,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.FILL_HORIZONTAL
                if (Build.VERSION.SDK_INT >= 28) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
                if (Build.VERSION.SDK_INT >= 31) {
                    runCatching { blurBehindRadius = d(36f) }
                }
            }

            wm.addView(scrim, lp)
            scrim.requestApplyInsets()
            rootOverlay = scrim
            isShowing = true
            scrim.requestFocus()

            // Polished Apple spring-like entrance animation
            scrim.alpha = 0f
            sheet.translationY = 72 * dp
            sheet.scaleX = 0.96f
            sheet.scaleY = 0.96f
            scrim.animate().alpha(1f).setDuration(200L).start()
            sheet.animate()
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(280L)
                .setInterpolator(OvershootInterpolator(0.55f))
                .start()
        } catch (t: Throwable) {
            Log.w("BrokenPhone", "IncomingFileOverlay failed to attach: ${t.message}")
            isShowing = false
            rootOverlay = null
        }
    }

    private fun removeWindowInternal() {
        val v = rootOverlay ?: return
        rootOverlay = null
        isShowing = false
        try {
            wm.removeViewImmediate(v)
        } catch (_: Throwable) {
            runCatching { wm.removeView(v) }
        }
    }

    private fun attachPressScale(v: View) {
        v.setOnTouchListener { view, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90L).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
            }
            false
        }
    }

    private fun buildActionPill(
        label: String,
        textColor: Int,
        bgColor: Int,
        borderColor: Int,
        typeface: Typeface,
        dp: Float
    ): TextView = TextView(context).apply {
        text = label
        setTextColor(textColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        this.typeface = typeface
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding((10 * dp).toInt(), (11.5f * dp).toInt(), (10 * dp).toInt(), (11.5f * dp).toInt())
        background = GradientDrawable().apply {
            cornerRadius = 14 * dp
            setColor(bgColor)
            setStroke((1 * dp).toInt().coerceAtLeast(1), borderColor)
        }
        attachPressScale(this)
    }

    private fun loadTypeface(fontId: String, bold: Boolean): Typeface {
        return try {
            when (fontId) {
                "mono" -> ResourcesCompat.getFont(
                    context,
                    if (bold) R.font.jetbrains_mono_bold else R.font.jetbrains_mono_regular
                ) ?: Typeface.MONOSPACE
                "jakarta" -> ResourcesCompat.getFont(
                    context,
                    if (bold) R.font.plus_jakarta_sans_bold else R.font.plus_jakarta_sans_medium
                ) ?: (if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT)
                "system" -> if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                else -> ResourcesCompat.getFont(
                    context,
                    if (bold) R.font.inter_semibold else R.font.inter_medium
                ) ?: (if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT)
            }
        } catch (_: Throwable) {
            if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
    }

    private fun decodeScaledBitmap(path: String, reqW: Int, reqH: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            if (bounds.outWidth > reqW || bounds.outHeight > reqH) {
                val halfW = bounds.outWidth / 2
                val halfH = bounds.outHeight / 2
                while ((halfW / sample) >= reqW && (halfH / sample) >= reqH) {
                    sample *= 2
                }
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample.coerceAtLeast(1) }
            BitmapFactory.decodeFile(path, opts)
        } catch (_: Throwable) {
            null
        }
    }

    private fun formatFileSize(b: Long): String = when {
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> String.format("%.1f KB", b / 1024.0)
        else -> String.format("%.2f MB", b / (1024.0 * 1024.0))
    }

    /** Lightweight wrapping ViewGroup for Pinned Folder chips. */
    private class FlowChipLayout(
        context: Context,
        private val hGap: Int,
        private val vGap: Int
    ) : ViewGroup(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val maxW = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
            val availW = (maxW - paddingLeft - paddingRight).coerceAtLeast(1)
            var x = 0
            var y = 0
            var rowH = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c.visibility == GONE) continue
                measureChild(
                    c,
                    MeasureSpec.makeMeasureSpec(availW, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                )
                val cw = c.measuredWidth
                val ch = c.measuredHeight
                if (x > 0 && x + cw > availW) {
                    x = 0
                    y += rowH + vGap
                    rowH = 0
                }
                x += cw + hGap
                if (ch > rowH) rowH = ch
            }
            val totalH = paddingTop + paddingBottom + y + rowH
            setMeasuredDimension(resolveSize(maxW, widthMeasureSpec), resolveSize(totalH, heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val availW = (r - l - paddingLeft - paddingRight).coerceAtLeast(1)
            var x = paddingLeft
            var y = paddingTop
            var rowH = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c.visibility == GONE) continue
                val cw = c.measuredWidth
                val ch = c.measuredHeight
                if (x > paddingLeft && (x - paddingLeft) + cw > availW) {
                    x = paddingLeft
                    y += rowH + vGap
                    rowH = 0
                }
                c.layout(x, y, x + cw, y + ch)
                x += cw + hGap
                if (ch > rowH) rowH = ch
            }
        }
    }

    companion object {
        fun launchActivityFromService(context: Context, intent: Intent, requestCode: Int = 48999): Boolean {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return try {
                if (Build.VERSION.SDK_INT >= 34) {
                    val pi = PendingIntent.getActivity(
                        context,
                        requestCode,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    val opts = ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(
                            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                        )
                    pi.send(context, 0, null, null, null, null, opts.toBundle())
                    true
                } else {
                    context.startActivity(intent)
                    true
                }
            } catch (t: Throwable) {
                Log.w("BrokenPhone", "BAL-aware launch failed, trying direct startActivity: ${t.message}")
                try {
                    context.startActivity(intent)
                    true
                } catch (_: Throwable) {
                    false
                }
            }
        }
    }
}
