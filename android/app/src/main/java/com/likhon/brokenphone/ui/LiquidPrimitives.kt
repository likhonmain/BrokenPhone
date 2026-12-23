package com.likhon.brokenphone.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin

// ============================================================================
//  APPLE-GRADE SPRING INTERACTION MODIFIER
// ============================================================================

fun Modifier.applePressClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.968f,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 560f),
        label = "ApplePressScale"
    )
    val alpha by animateFloatAsState(
        targetValue = if (!enabled) 0.45f else if (pressed) 0.88f else 1f,
        animationSpec = tween(120),
        label = "ApplePressAlpha"
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            this.alpha = alpha
        }
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = onClick
        )
}

// ============================================================================
//  CONTENT LAYER SURFACES (Solid, Calm, Zero Glass, Zero Neon Borders)
// ============================================================================

@Composable
fun InsetCard(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(0.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val p = LocalBpPalette.current
    val shape = RoundedCornerShape(20.dp)
    val baseMod = modifier
        .fillMaxWidth()
        .let {
            if (p.isLight) it.shadow(elevation = 2.dp, shape = shape, ambientColor = Color(0x14000000), spotColor = Color(0x12000000))
            else it
        }
        .clip(shape)
        .background(p.surface)
        .let { if (onClick != null) it.applePressClickable(pressedScale = 0.982f, onClick = onClick) else it }
        .padding(padding)

    Column(modifier = baseMod, content = content)
}

@Composable
fun InsetSectionHeader(
    title: String,
    trailing: String? = null,
    trailingColor: Color? = null,
    topPadding: Dp = 14.dp
) {
    val p = LocalBpPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 6.dp, top = topPadding, bottom = 7.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title.uppercase(),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.35.sp,
            color = p.textSecondary
        )
        if (!trailing.isNullOrBlank()) {
            Text(
                text = trailing,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = trailingColor ?: p.textSecondary
            )
        }
    }
}

@Composable
fun InsetHairline(startIndent: Dp = 58.dp) {
    val p = LocalBpPalette.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = startIndent)
            .height(0.6.dp)
            .background(p.separator)
    )
}

@Composable
fun SquircleIconBadge(
    topColor: Color,
    bottomColor: Color = topColor,
    sizeDp: Dp = 32.dp,
    cornerDp: Dp = 9.dp,
    icon: @Composable (Color) -> Unit
) {
    val shape = RoundedCornerShape(cornerDp)
    Box(
        modifier = Modifier
            .size(sizeDp)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(topColor, bottomColor))),
        contentAlignment = Alignment.Center
    ) {
        icon(Color.White)
    }
}

// Semantic Badge Factories (Apple / OnePlus vibrant jewel squircles)
@Composable fun BlueSquircle(sizeDp: Dp = 32.dp, cornerDp: Dp = 9.dp, icon: @Composable (Color) -> Unit) =
    SquircleIconBadge(Color(0xFF1A88FF), Color(0xFF006AE6), sizeDp, cornerDp, icon)
@Composable fun CoralSquircle(sizeDp: Dp = 32.dp, cornerDp: Dp = 9.dp, icon: @Composable (Color) -> Unit) =
    SquircleIconBadge(Color(0xFFFF6D3F), Color(0xFFE8481C), sizeDp, cornerDp, icon)
@Composable fun IndigoSquircle(sizeDp: Dp = 32.dp, cornerDp: Dp = 9.dp, icon: @Composable (Color) -> Unit) =
    SquircleIconBadge(Color(0xFF7065EE), Color(0xFF5148CF), sizeDp, cornerDp, icon)
@Composable fun GreenSquircle(sizeDp: Dp = 32.dp, cornerDp: Dp = 9.dp, icon: @Composable (Color) -> Unit) =
    SquircleIconBadge(Color(0xFF2FC356), Color(0xFF1E9B3F), sizeDp, cornerDp, icon)
@Composable fun TealSquircle(sizeDp: Dp = 32.dp, cornerDp: Dp = 9.dp, icon: @Composable (Color) -> Unit) =
    SquircleIconBadge(Color(0xFF12A7B5), Color(0xFF007F8C), sizeDp, cornerDp, icon)
@Composable fun AmberSquircle(sizeDp: Dp = 32.dp, cornerDp: Dp = 9.dp, icon: @Composable (Color) -> Unit) =
    SquircleIconBadge(Color(0xFFF59E0B), Color(0xFFD97706), sizeDp, cornerDp, icon)
@Composable fun RedSquircle(sizeDp: Dp = 32.dp, cornerDp: Dp = 9.dp, icon: @Composable (Color) -> Unit) =
    SquircleIconBadge(Color(0xFFF04842), Color(0xFFD32924), sizeDp, cornerDp, icon)
@Composable fun SlateSquircle(sizeDp: Dp = 32.dp, cornerDp: Dp = 9.dp, icon: @Composable (Color) -> Unit) =
    SquircleIconBadge(Color(0xFF636366), Color(0xFF48484A), sizeDp, cornerDp, icon)

// ============================================================================
//  APPLE CONTROLS (Filled Spring Switch, Sliding Segmented Control, Buttons)
// ============================================================================

@Composable
fun AppleSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val p = LocalBpPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()

    val trackBg by animateColorAsState(
        targetValue = if (checked) p.switchOn else p.switchOff,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "SwitchTrackBg"
    )
    val thumbWidth by animateDpAsState(
        targetValue = if (pressed) 29.dp else 25.dp,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 560f),
        label = "SwitchThumbWidth"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) (45.dp - thumbWidth) else 0.dp,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 500f),
        label = "SwitchThumbOffset"
    )

    Box(
        modifier = modifier
            .width(50.dp)
            .height(30.dp)
            .clip(CircleShape)
            .background(trackBg)
            .clickable(
                interactionSource = interactionSource,
                indication = null
            ) { onCheckedChange(!checked) }
            .padding(2.5.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .width(thumbWidth)
                .height(25.dp)
                .shadow(elevation = 3.dp, shape = CircleShape, ambientColor = Color(0x38000000), spotColor = Color(0x38000000))
                .clip(CircleShape)
                .background(Color.White)
        )
    }
}

/**
 * True Apple Segmented Control with a SINGLE gliding spring pill indicator!
 * Smoothly slides between 2, 3, or 4 options (e.g. 12h / 24h / 48h / 7d, 5/10/15/25 MB, Opus/PCM16).
 */
@Composable
fun <T> AppleSegmentedControl(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    val p = LocalBpPalette.current
    val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val trackShape = RoundedCornerShape(10.dp)
    val thumbShape = RoundedCornerShape(8.dp)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(trackShape)
            .background(p.segTrack)
            .padding(3.dp)
    ) {
        val count = options.size.coerceAtLeast(1)
        val segmentWidth = maxWidth / count
        val thumbOffset by animateDpAsState(
            targetValue = segmentWidth * selectedIndex,
            animationSpec = spring(dampingRatio = 0.78f, stiffness = 460f),
            label = "SegmentedThumbOffset"
        )

        // Single Gliding Pill Indicator
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .width(segmentWidth)
                .fillMaxHeight()
                .shadow(
                    elevation = if (p.isLight) 2.5.dp else 1.dp,
                    shape = thumbShape,
                    ambientColor = Color(0x28000000),
                    spotColor = Color(0x24000000)
                )
                .clip(thumbShape)
                .background(p.segThumb)
        )

        Row(modifier = Modifier.fillMaxSize()) {
            options.forEachIndexed { index, (value, label) ->
                val isSelected = index == selectedIndex
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) p.textPrimary else p.textSecondary,
                    animationSpec = tween(180),
                    label = "SegTextCol"
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onSelect(value) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun AppleProminentButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fillColor: Color? = null,
    contentColor: Color? = null,
    leadingIcon: (@Composable (Color) -> Unit)? = null
) {
    val p = LocalBpPalette.current
    val bg = fillColor ?: p.accentFill
    val fg = contentColor ?: p.accentFg
    Row(
        modifier = modifier
            .heightIn(min = 46.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .applePressClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leadingIcon != null) {
            leadingIcon(fg)
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text = text,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun AppleTintedButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    bgColor: Color? = null,
    fgColor: Color? = null,
    enabled: Boolean = true,
    leadingIcon: (@Composable (Color) -> Unit)? = null
) {
    val p = LocalBpPalette.current
    val bg = bgColor ?: p.accentSoft
    val fg = fgColor ?: p.accentText
    Row(
        modifier = modifier
            .heightIn(min = 46.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .applePressClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leadingIcon != null) {
            leadingIcon(fg)
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text = text,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun AppleNeutralButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable (Color) -> Unit)? = null
) {
    val p = LocalBpPalette.current
    AppleTintedButton(
        text = text,
        onClick = onClick,
        modifier = modifier,
        bgColor = p.fillSubtle,
        fgColor = p.textPrimary,
        leadingIcon = leadingIcon
    )
}

@Composable
fun ApplePowerCircleButton(
    isOn: Boolean,
    isLive: Boolean,
    isWarn: Boolean,
    onClick: () -> Unit
) {
    val p = LocalBpPalette.current
    val bg by animateColorAsState(
        targetValue = when {
            !isOn -> p.fillSubtle
            isWarn -> p.amber
            isLive -> p.red
            else -> p.accentFill
        },
        animationSpec = tween(240),
        label = "PowerBtnBg"
    )
    val fg by animateColorAsState(
        targetValue = if (isOn) Color.White else p.textSecondary,
        animationSpec = tween(240),
        label = "PowerBtnFg"
    )

    Box(
        modifier = Modifier
            .size(50.dp)
            .let {
                if (isOn) it.shadow(elevation = 8.dp, shape = CircleShape, ambientColor = bg.copy(alpha = 0.45f), spotColor = bg.copy(alpha = 0.45f))
                else it
            }
            .clip(CircleShape)
            .background(bg)
            .applePressClickable(pressedScale = 0.92f, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        PowerVectorIcon(fg, 22)
    }
}

@Composable
fun AppleStatusPill(
    text: String,
    bgColor: Color,
    fgColor: Color,
    showDot: Boolean = false,
    pulseDot: Boolean = false,
    prominent: Boolean = false
) {
    val dotAlpha = if (pulseDot) {
        val inf = rememberInfiniteTransition(label = "StatusPulse")
        inf.animateFloat(
            initialValue = 1f,
            targetValue = 0.35f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "PulseAlpha"
        ).value
    } else 1f

    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(bgColor)
            .padding(
                horizontal = if (prominent) 13.dp else 10.dp,
                vertical = if (prominent) 7.dp else 5.5.dp
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (prominent) 6.5.dp else 5.5.dp)
    ) {
        if (showDot) {
            Box(
                modifier = Modifier
                    .size(if (prominent) 8.5.dp else 7.dp)
                    .clip(CircleShape)
                    .background(fgColor.copy(alpha = dotAlpha))
            )
        }
        Text(
            text = text,
            fontSize = if (prominent) 13.5.sp else 12.sp,
            fontWeight = if (prominent) FontWeight.Bold else FontWeight.SemiBold,
            color = fgColor,
            maxLines = 1
        )
    }
}

@Composable
fun AppleToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    leading: (@Composable () -> Unit)? = null
) {
    val p = LocalBpPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 54.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (leading != null) {
            leading()
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = p.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 12.5.sp,
                    color = p.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.5.dp)
                )
            }
        }
        AppleSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun AppleNavRow(
    title: String,
    subtitle: String? = null,
    subtitleMono: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    showChevron: Boolean = true,
    onClick: (() -> Unit)? = null
) {
    val p = LocalBpPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .let { if (onClick != null) it.applePressClickable(pressedScale = 0.988f, onClick = onClick) else it }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (leading != null) leading()
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = p.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontFamily = if (subtitleMono) BrokenPhoneThemes.MonoFamily else null,
                    fontSize = if (subtitleMono) 12.sp else 12.5.sp,
                    color = p.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.5.dp)
                )
            }
        }
        if (trailing != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), content = trailing)
        }
        if (showChevron) {
            ChevronRightIcon(p.textMuted, 15)
        }
    }
}

@Composable
fun AppleInsetTextField(
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit
) {
    val p = LocalBpPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = p.textSecondary
        )
        Box(modifier = Modifier.fillMaxWidth()) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    fontFamily = BrokenPhoneThemes.MonoFamily,
                    fontSize = 14.5.sp,
                    color = p.textMuted
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                cursorBrush = SolidColor(p.accent),
                textStyle = TextStyle(
                    fontFamily = BrokenPhoneThemes.MonoFamily,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = p.textPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
fun AppleCloseCircleButton(onClick: () -> Unit) {
    val p = LocalBpPalette.current
    Box(
        modifier = Modifier
            .size(44.dp)
            .applePressClickable(pressedScale = 0.90f, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(p.fillSubtle),
            contentAlignment = Alignment.Center
        ) {
            CloseVectorIcon(p.textSecondary, 13)
        }
    }
}

// ============================================================================
//  SIGNATURE INSTRUMENT: ACOUSTIC WAVEFORM MONITOR + TELEMETRY STRIP
// ============================================================================

@Composable
fun StudioAcousticVisualizer(
    rmsLevel: Float,
    isLive: Boolean,
    isStandby: Boolean,
    isMuted: Boolean,
    isYielded: Boolean,
    isMasterOn: Boolean
) {
    val p = LocalBpPalette.current
    val barCount = 32
    val bars = remember { FloatArray(barCount) { 0.10f } }
    var tick by remember { mutableLongStateOf(0L) }
    val latestRms by rememberUpdatedState(rmsLevel)
    val latestLive by rememberUpdatedState(isLive)
    val latestStandby by rememberUpdatedState(isStandby)

    LaunchedEffect(isLive, isStandby) {
        var phase = 0f
        while (true) {
            withFrameNanos {
                phase += 0.085f
                val amp = (latestRms * 4.2f).coerceIn(0f, 1f)
                for (i in 0 until barCount) {
                    val centerWeight = 1f - abs(i - (barCount - 1) / 2f) / ((barCount - 1) / 2f)
                    val target = when {
                        latestLive -> {
                            val mod = 0.52f +
                                0.24f * sin(phase * 2.0f + i * 0.48f) +
                                0.18f * cos(phase * 3.1f - i * 0.31f)
                            val energy = max(0.14f, amp * 1.15f + 0.10f)
                            (energy * mod * (0.45f + 0.65f * centerWeight)).coerceIn(0.10f, 0.98f)
                        }
                        latestStandby -> (0.12f + 0.04f * sin(phase * 0.8f + i * 0.28f)).coerceIn(0.08f, 0.20f)
                        else -> 0.08f
                    }
                    val cur = bars[i]
                    val alpha = if (target > cur) 0.34f else 0.16f
                    bars[i] = cur + (target - cur) * alpha
                }
                tick++
            }
        }
    }

    val dbText = when {
        !isMasterOn -> "Off"
        isYielded -> "Yielded"
        isMuted -> "Muted"
        isLive -> {
            val db = if (rmsLevel > 0.0001f) (20.0 * log10(rmsLevel.toDouble())).coerceIn(-60.0, 0.0) else -60.0
            "${"%.1f".format(db)} dBFS"
        }
        else -> "-∞ dBFS"
    }

    val dbColor = when {
        !isMasterOn -> p.textMuted
        isYielded || isMuted -> p.amberText
        isLive -> p.redText
        else -> p.tealText
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(15.dp))
            .background(p.well)
            .padding(horizontal = 13.dp, vertical = 11.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Acoustic Input",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = p.textSecondary
            )
            Text(
                text = dbText,
                fontFamily = BrokenPhoneThemes.MonoFamily,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = dbColor
            )
        }
        Spacer(Modifier.height(10.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp)
        ) {
            @Suppress("UNUSED_VARIABLE")
            val frame = tick
            val gap = 3.2.dp.toPx()
            val barW = ((size.width - gap * (barCount - 1)) / barCount).coerceAtLeast(2.2f)
            val brush = when {
                isMuted || isYielded -> Brush.verticalGradient(listOf(p.amber, p.amber.copy(alpha = 0.45f)))
                !isMasterOn -> Brush.verticalGradient(listOf(p.textMuted.copy(alpha = 0.40f), p.textMuted.copy(alpha = 0.22f)))
                isStandby -> Brush.verticalGradient(listOf(p.teal.copy(alpha = 0.72f), p.teal.copy(alpha = 0.30f)))
                else -> Brush.verticalGradient(listOf(p.coral, p.red))
            }
            for (i in 0 until barCount) {
                val hFrac = bars[i]
                val bh = max(4.5.dp.toPx(), hFrac * (size.height - 4.dp.toPx()))
                val x = i * (barW + gap)
                val y = (size.height - bh) / 2f
                drawRoundRect(
                    brush = brush,
                    topLeft = Offset(x, y),
                    size = Size(barW, bh),
                    cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                )
            }
        }
    }
}

@Composable
fun HairlineTelemetryStrip(
    items: List<Triple<String, String, Color?>>
) {
    val p = LocalBpPalette.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(0.6.dp).background(p.separator))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEachIndexed { idx, (label, value, color) ->
                if (idx > 0) {
                    Box(
                        modifier = Modifier
                            .width(0.6.dp)
                            .height(26.dp)
                            .background(p.separator)
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = p.textSecondary,
                        maxLines = 1
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = value,
                        fontFamily = BrokenPhoneThemes.MonoFamily,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = color ?: p.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(0.6.dp).background(p.separator))
    }
}

// ============================================================================
//  FUNCTIONAL LAYER: FLOATING LIQUID GLASS DOCK WITH GLIDING SPRING PILL
// ============================================================================

@Composable
fun FloatingGlassDock(
    selectedTab: Int,
    pendingInboxCount: Int,
    onSelectTab: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val p = LocalBpPalette.current
    val dockShape = RoundedCornerShape(30.dp)
    val pillShape = RoundedCornerShape(25.dp)
    val dockGlassBrush = if (p.isLight) {
        Brush.verticalGradient(listOf(Color(0xD6FFFFFF), Color(0xC2EDF3FB)))
    } else {
        Brush.verticalGradient(listOf(Color(0xD22B2E38), Color(0xC41A1C24)))
    }
    val dockRimBrush = if (p.isLight) {
        Brush.verticalGradient(listOf(Color(0xF2FFFFFF), Color(0x4DFFFFFF)))
    } else {
        Brush.verticalGradient(listOf(Color(0x4EFFFFFF), Color(0x16FFFFFF)))
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .shadow(
                elevation = if (p.isLight) 16.dp else 20.dp,
                shape = dockShape,
                ambientColor = Color(0x28000000),
                spotColor = Color(0x24000000)
            )
            .clip(dockShape)
            .background(dockGlassBrush)
            .border(1.1.dp, dockRimBrush, dockShape)
            .padding(5.dp)
    ) {
        val tabCount = 5
        val slotWidth = maxWidth / tabCount
        val pillOffset by animateDpAsState(
            targetValue = slotWidth * selectedTab.coerceIn(0, tabCount - 1),
            animationSpec = spring(dampingRatio = 0.78f, stiffness = 440f),
            label = "DockPillSlide"
        )

        // Single Gliding Active Glass Capsule
        Box(
            modifier = Modifier
                .offset(x = pillOffset)
                .width(slotWidth)
                .height(48.dp)
                .clip(pillShape)
                .background(p.glassActivePill)
        )

        Row(modifier = Modifier.fillMaxWidth()) {
            DockTabSlot("Core", selectedTab == 0, 0, { onSelectTab(0) }, Modifier.weight(1f)) { c, sel ->
                if (sel) HubFilledIcon(c, 19) else HubVectorIcon(c, 19)
            }
            DockTabSlot("Mic", selectedTab == 1, 0, { onSelectTab(1) }, Modifier.weight(1f)) { c, sel ->
                if (sel) MicFilledIcon(c, 19) else MicVectorIcon(c, 19)
            }
            DockTabSlot("Clip", selectedTab == 2, 0, { onSelectTab(2) }, Modifier.weight(1f)) { c, sel ->
                if (sel) ClipboardFilledIcon(c, 19) else ClipboardVectorIcon(c, 19)
            }
            DockTabSlot("Files", selectedTab == 3, pendingInboxCount, { onSelectTab(3) }, Modifier.weight(1f)) { c, sel ->
                if (sel) FilesFilledIcon(c, 19) else FilesVectorIcon(c, 19)
            }
            DockTabSlot("Settings", selectedTab == 4, 0, { onSelectTab(4) }, Modifier.weight(1f)) { c, sel ->
                if (sel) SlidersFilledIcon(c, 19) else SlidersVectorIcon(c, 19)
            }
        }
    }
}

@Composable
private fun DockTabSlot(
    label: String,
    selected: Boolean,
    badgeCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable (Color, Boolean) -> Unit
) {
    val p = LocalBpPalette.current
    val fg by animateColorAsState(
        targetValue = if (selected) p.accentText else p.textSecondary,
        animationSpec = tween(200),
        label = "DockTabFg"
    )
    val iconScale by animateFloatAsState(
        targetValue = if (selected) 1.06f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 500f),
        label = "DockIconScale"
    )

    Column(
        modifier = modifier
            .height(48.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier.graphicsLayer {
                scaleX = iconScale
                scaleY = iconScale
            }
        ) {
            icon(fg, selected)
            if (badgeCount > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 8.dp, y = (-4).dp)
                        .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFFF3B30))
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (badgeCount > 9) "9+" else "$badgeCount",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        lineHeight = 12.sp
                    )
                }
            }
        }
        Spacer(Modifier.height(2.5.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1
        )
    }
}

// ============================================================================
//  CRISP UNIFORM-STROKE & FILLED VECTOR ICONS (Zero External Icon Fonts)
// ============================================================================

@Composable
fun PowerVectorIcon(color: Color, sizeDp: Int = 20) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 2.3.dp.toPx()
        val r = size.minDimension * 0.38f
        val c = Offset(size.width / 2f, size.height / 2f)
        drawArc(
            color = color,
            startAngle = -52f,
            sweepAngle = 284f,
            useCenter = false,
            topLeft = Offset(c.x - r, c.y - r),
            size = Size(r * 2f, r * 2f),
            style = Stroke(width = sw, cap = StrokeCap.Round)
        )
        drawLine(color, Offset(c.x, c.y - r * 1.15f), Offset(c.x, c.y - r * 0.08f), sw, StrokeCap.Round)
    }
}

@Composable
fun LaptopVectorIcon(color: Color, sizeDp: Int = 19) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width; val h = size.height
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.14f, h * 0.18f),
            size = Size(w * 0.72f, h * 0.50f),
            cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
            style = Stroke(sw)
        )
        drawLine(color, Offset(w * 0.08f, h * 0.80f), Offset(w * 0.92f, h * 0.80f), sw, StrokeCap.Round)
    }
}

@Composable
fun UsbVectorIcon(color: Color, sizeDp: Int = 16) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.8.dp.toPx()
        val w = size.width; val h = size.height
        drawLine(color, Offset(w * 0.22f, h * 0.78f), Offset(w * 0.78f, h * 0.22f), sw, StrokeCap.Round)
        drawCircle(color, w * 0.10f, Offset(w * 0.20f, h * 0.80f))
        drawCircle(color, w * 0.09f, Offset(w * 0.42f, h * 0.30f), style = Stroke(sw))
        drawLine(color, Offset(w * 0.42f, h * 0.39f), Offset(w * 0.32f, h * 0.68f), sw * 0.85f, StrokeCap.Round)
        drawRect(color, Offset(w * 0.68f, h * 0.56f), Size(w * 0.16f, h * 0.16f))
        drawLine(color, Offset(w * 0.50f, h * 0.50f), Offset(w * 0.72f, h * 0.64f), sw * 0.85f, StrokeCap.Round)
    }
}

@Composable
fun WifiVectorIcon(color: Color, sizeDp: Int = 16) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width; val h = size.height
        drawArc(color, 225f, 90f, false, Offset(w * 0.08f, h * 0.18f), Size(w * 0.84f, h * 0.84f), style = Stroke(sw, cap = StrokeCap.Round))
        drawArc(color, 225f, 90f, false, Offset(w * 0.24f, h * 0.36f), Size(w * 0.52f, h * 0.52f), style = Stroke(sw, cap = StrokeCap.Round))
        drawCircle(color, w * 0.08f, Offset(w * 0.50f, h * 0.78f))
    }
}

@Composable
fun BluetoothVectorIcon(color: Color, sizeDp: Int = 16) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.85.dp.toPx()
        val w = size.width; val h = size.height
        val path = Path().apply {
            moveTo(w * 0.28f, h * 0.30f)
            lineTo(w * 0.74f, h * 0.70f)
            lineTo(w * 0.50f, h * 0.90f)
            lineTo(w * 0.50f, h * 0.10f)
            lineTo(w * 0.74f, h * 0.30f)
            lineTo(w * 0.28f, h * 0.70f)
        }
        drawPath(path, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun HubVectorIcon(color: Color, sizeDp: Int = 19) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.85.dp.toPx()
        val w = size.width; val h = size.height; val c = Offset(w * 0.5f, h * 0.5f)
        drawCircle(color, w * 0.14f, c)
        drawCircle(color, w * 0.36f, c, style = Stroke(sw))
        drawLine(color, Offset(w * 0.5f, h * 0.06f), Offset(w * 0.5f, h * 0.15f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.5f, h * 0.85f), Offset(w * 0.5f, h * 0.94f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.06f, h * 0.5f), Offset(w * 0.15f, h * 0.5f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.85f, h * 0.5f), Offset(w * 0.94f, h * 0.5f), sw, StrokeCap.Round)
    }
}

@Composable
fun HubFilledIcon(color: Color, sizeDp: Int = 19) {
    val bg = LocalBpPalette.current.glassBg
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val c = Offset(size.width * 0.5f, size.height * 0.5f)
        drawCircle(color, size.minDimension * 0.42f, c)
        drawCircle(bg, size.minDimension * 0.18f, c)
        drawCircle(color, size.minDimension * 0.09f, c)
    }
}

@Composable
fun MicVectorIcon(color: Color, sizeDp: Int = 18) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width; val h = size.height
        drawRoundRect(color, Offset(w * 0.34f, h * 0.08f), Size(w * 0.32f, h * 0.46f), CornerRadius(w * 0.16f, w * 0.16f), style = Stroke(sw))
        drawArc(color, 0f, 180f, false, Offset(w * 0.20f, h * 0.22f), Size(w * 0.60f, h * 0.50f), style = Stroke(sw, cap = StrokeCap.Round))
        drawLine(color, Offset(w * 0.5f, h * 0.72f), Offset(w * 0.5f, h * 0.92f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.34f, h * 0.92f), Offset(w * 0.66f, h * 0.92f), sw, StrokeCap.Round)
    }
}

@Composable
fun MicFilledIcon(color: Color, sizeDp: Int = 19) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 2.0.dp.toPx()
        val w = size.width; val h = size.height
        drawRoundRect(color, Offset(w * 0.34f, h * 0.08f), Size(w * 0.32f, h * 0.48f), CornerRadius(w * 0.16f, w * 0.16f))
        drawArc(color, 0f, 180f, false, Offset(w * 0.20f, h * 0.22f), Size(w * 0.60f, h * 0.50f), style = Stroke(sw, cap = StrokeCap.Round))
        drawLine(color, Offset(w * 0.5f, h * 0.72f), Offset(w * 0.5f, h * 0.92f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.34f, h * 0.92f), Offset(w * 0.66f, h * 0.92f), sw, StrokeCap.Round)
    }
}

@Composable
fun MuteVectorIcon(color: Color, muted: Boolean, sizeDp: Int = 17) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width; val h = size.height
        drawRoundRect(color, Offset(w * 0.35f, h * 0.10f), Size(w * 0.30f, h * 0.44f), CornerRadius(w * 0.15f, w * 0.15f), style = Stroke(sw))
        drawArc(color, 0f, 180f, false, Offset(w * 0.20f, h * 0.24f), Size(w * 0.60f, h * 0.48f), style = Stroke(sw, cap = StrokeCap.Round))
        drawLine(color, Offset(w * 0.5f, h * 0.72f), Offset(w * 0.5f, h * 0.90f), sw, StrokeCap.Round)
        if (muted) drawLine(color, Offset(w * 0.14f, h * 0.14f), Offset(w * 0.86f, h * 0.86f), sw, StrokeCap.Round)
    }
}

@Composable
fun ClipboardVectorIcon(color: Color, sizeDp: Int = 18) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.85.dp.toPx()
        val w = size.width; val h = size.height
        drawRoundRect(color, Offset(w * 0.18f, h * 0.18f), Size(w * 0.64f, h * 0.74f), CornerRadius(w * 0.13f, w * 0.13f), style = Stroke(sw))
        drawRoundRect(color, Offset(w * 0.34f, h * 0.08f), Size(w * 0.32f, h * 0.16f), CornerRadius(w * 0.07f, w * 0.07f), style = Stroke(sw))
        drawLine(color, Offset(w * 0.32f, h * 0.48f), Offset(w * 0.68f, h * 0.48f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.32f, h * 0.68f), Offset(w * 0.58f, h * 0.68f), sw, StrokeCap.Round)
    }
}

@Composable
fun ClipboardFilledIcon(color: Color, sizeDp: Int = 19) {
    val bg = LocalBpPalette.current.glassBg
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val w = size.width; val h = size.height
        drawRoundRect(color, Offset(w * 0.17f, h * 0.18f), Size(w * 0.66f, h * 0.74f), CornerRadius(w * 0.14f, w * 0.14f))
        drawRoundRect(color, Offset(w * 0.32f, h * 0.08f), Size(w * 0.36f, h * 0.18f), CornerRadius(w * 0.08f, w * 0.08f))
        val sw = 1.8.dp.toPx()
        drawLine(bg, Offset(w * 0.32f, h * 0.48f), Offset(w * 0.68f, h * 0.48f), sw, StrokeCap.Round)
        drawLine(bg, Offset(w * 0.32f, h * 0.66f), Offset(w * 0.56f, h * 0.66f), sw, StrokeCap.Round)
    }
}

@Composable
fun FilesVectorIcon(color: Color, sizeDp: Int = 18) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.85.dp.toPx()
        val w = size.width; val h = size.height
        val path = Path().apply {
            moveTo(w * 0.12f, h * 0.24f); lineTo(w * 0.40f, h * 0.24f); lineTo(w * 0.49f, h * 0.34f)
            lineTo(w * 0.88f, h * 0.34f); lineTo(w * 0.88f, h * 0.82f); lineTo(w * 0.12f, h * 0.82f); close()
        }
        drawPath(path, color, style = Stroke(sw, join = StrokeJoin.Round))
    }
}

@Composable
fun FilesFilledIcon(color: Color, sizeDp: Int = 19) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val w = size.width; val h = size.height
        val path = Path().apply {
            moveTo(w * 0.12f, h * 0.22f); lineTo(w * 0.40f, h * 0.22f); lineTo(w * 0.50f, h * 0.33f)
            lineTo(w * 0.88f, h * 0.33f); lineTo(w * 0.88f, h * 0.83f); lineTo(w * 0.12f, h * 0.83f); close()
        }
        drawPath(path, color)
    }
}

@Composable
fun SlidersVectorIcon(color: Color, sizeDp: Int = 18) {
    val bg = LocalBpPalette.current.glassBg
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.85.dp.toPx()
        val w = size.width; val h = size.height
        val ys = listOf(h * 0.24f, h * 0.50f, h * 0.76f)
        val xs = listOf(w * 0.34f, w * 0.68f, w * 0.44f)
        for (i in 0..2) {
            drawLine(color, Offset(w * 0.12f, ys[i]), Offset(w * 0.88f, ys[i]), sw, StrokeCap.Round)
            drawCircle(bg, 2.9.dp.toPx(), Offset(xs[i], ys[i]))
            drawCircle(color, 2.9.dp.toPx(), Offset(xs[i], ys[i]), style = Stroke(sw))
        }
    }
}

@Composable
fun SlidersFilledIcon(color: Color, sizeDp: Int = 19) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 2.0.dp.toPx()
        val w = size.width; val h = size.height
        val ys = listOf(h * 0.24f, h * 0.50f, h * 0.76f)
        val xs = listOf(w * 0.34f, w * 0.68f, w * 0.44f)
        for (i in 0..2) {
            drawLine(color, Offset(w * 0.12f, ys[i]), Offset(w * 0.88f, ys[i]), sw, StrokeCap.Round)
            drawCircle(color, 3.3.dp.toPx(), Offset(xs[i], ys[i]))
        }
    }
}

@Composable
fun GlobeVectorIcon(color: Color, sizeDp: Int = 16) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.8.dp.toPx()
        val r = size.minDimension * 0.42f; val c = Offset(size.width / 2f, size.height / 2f)
        drawCircle(color, r, c, style = Stroke(sw))
        drawLine(color, Offset(c.x - r, c.y), Offset(c.x + r, c.y), sw)
        drawOval(color, Offset(c.x - r * 0.45f, c.y - r), Size(r * 0.90f, r * 2f), style = Stroke(sw))
    }
}

@Composable
fun QrScanVectorIcon(color: Color, sizeDp: Int = 17) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width; val h = size.height
        val p = Path().apply {
            moveTo(w * 0.12f, h * 0.32f); lineTo(w * 0.12f, h * 0.12f); lineTo(w * 0.32f, h * 0.12f)
            moveTo(w * 0.68f, h * 0.12f); lineTo(w * 0.88f, h * 0.12f); lineTo(w * 0.88f, h * 0.32f)
            moveTo(w * 0.88f, h * 0.68f); lineTo(w * 0.88f, h * 0.88f); lineTo(w * 0.68f, h * 0.88f)
            moveTo(w * 0.32f, h * 0.88f); lineTo(w * 0.12f, h * 0.88f); lineTo(w * 0.12f, h * 0.68f)
        }
        drawPath(p, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawRect(color, Offset(w * 0.30f, h * 0.30f), Size(w * 0.16f, h * 0.16f))
        drawRect(color, Offset(w * 0.54f, h * 0.30f), Size(w * 0.16f, h * 0.16f))
        drawRect(color, Offset(w * 0.30f, h * 0.54f), Size(w * 0.16f, h * 0.16f))
        drawRect(color, Offset(w * 0.56f, h * 0.56f), Size(w * 0.14f, h * 0.14f))
    }
}

@Composable
fun ShieldVectorIcon(color: Color, sizeDp: Int = 17) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width; val h = size.height
        val p = Path().apply {
            moveTo(w * 0.50f, h * 0.08f); lineTo(w * 0.86f, h * 0.22f); lineTo(w * 0.86f, h * 0.52f)
            cubicTo(w * 0.86f, h * 0.74f, w * 0.68f, h * 0.86f, w * 0.50f, h * 0.94f)
            cubicTo(w * 0.32f, h * 0.86f, w * 0.14f, h * 0.74f, w * 0.14f, h * 0.52f)
            lineTo(w * 0.14f, h * 0.22f); close()
        }
        drawPath(p, color, style = Stroke(sw, join = StrokeJoin.Round))
        val ck = Path().apply { moveTo(w * 0.34f, h * 0.52f); lineTo(w * 0.46f, h * 0.64f); lineTo(w * 0.68f, h * 0.40f) }
        drawPath(ck, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun BoltVectorIcon(color: Color, sizeDp: Int = 17) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width; val h = size.height
        val p = Path().apply {
            moveTo(w * 0.56f, h * 0.08f); lineTo(w * 0.18f, h * 0.56f); lineTo(w * 0.50f, h * 0.56f)
            lineTo(w * 0.44f, h * 0.92f); lineTo(w * 0.82f, h * 0.44f); lineTo(w * 0.50f, h * 0.44f); close()
        }
        drawPath(p, color, style = Stroke(sw, join = StrokeJoin.Round))
    }
}

@Composable
fun BellVectorIcon(color: Color, sizeDp: Int = 17) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width; val h = size.height
        val p = Path().apply {
            moveTo(w * 0.24f, h * 0.44f)
            cubicTo(w * 0.24f, h * 0.22f, w * 0.76f, h * 0.22f, w * 0.76f, h * 0.44f)
            lineTo(w * 0.78f, h * 0.66f); lineTo(w * 0.86f, h * 0.74f); lineTo(w * 0.14f, h * 0.74f)
            lineTo(w * 0.22f, h * 0.66f); close()
        }
        drawPath(p, color, style = Stroke(sw, join = StrokeJoin.Round))
        drawArc(color, 0f, 180f, false, Offset(w * 0.40f, h * 0.76f), Size(w * 0.20f, h * 0.16f), style = Stroke(sw, cap = StrokeCap.Round))
    }
}

@Composable
fun LayersVectorIcon(color: Color, sizeDp: Int = 17) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.85.dp.toPx()
        val w = size.width; val h = size.height
        val top = Path().apply {
            moveTo(w * 0.50f, h * 0.12f); lineTo(w * 0.88f, h * 0.34f)
            lineTo(w * 0.50f, h * 0.56f); lineTo(w * 0.12f, h * 0.34f); close()
        }
        drawPath(top, color, style = Stroke(sw, join = StrokeJoin.Round))
        val mid = Path().apply { moveTo(w * 0.12f, h * 0.56f); lineTo(w * 0.50f, h * 0.78f); lineTo(w * 0.88f, h * 0.56f) }
        drawPath(mid, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun DocVectorIcon(color: Color, sizeDp: Int = 17) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.85.dp.toPx()
        val w = size.width; val h = size.height
        val p = Path().apply {
            moveTo(w * 0.22f, h * 0.12f); lineTo(w * 0.58f, h * 0.12f); lineTo(w * 0.78f, h * 0.32f)
            lineTo(w * 0.78f, h * 0.88f); lineTo(w * 0.22f, h * 0.88f); close()
        }
        drawPath(p, color, style = Stroke(sw, join = StrokeJoin.Round))
        drawLine(color, Offset(w * 0.34f, h * 0.54f), Offset(w * 0.66f, h * 0.54f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.34f, h * 0.70f), Offset(w * 0.56f, h * 0.70f), sw, StrokeCap.Round)
    }
}

@Composable
fun ImageVectorIcon(color: Color, sizeDp: Int = 17) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.85.dp.toPx()
        val w = size.width; val h = size.height
        drawRoundRect(color, Offset(w * 0.14f, h * 0.18f), Size(w * 0.72f, h * 0.64f), CornerRadius(w * 0.12f, w * 0.12f), style = Stroke(sw))
        drawCircle(color, w * 0.07f, Offset(w * 0.36f, h * 0.40f))
        val m = Path().apply { moveTo(w * 0.24f, h * 0.80f); lineTo(w * 0.56f, h * 0.48f); lineTo(w * 0.86f, h * 0.74f) }
        drawPath(m, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun ApkVectorIcon(color: Color, sizeDp: Int = 17) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.85.dp.toPx()
        val w = size.width; val h = size.height
        val hex = Path().apply {
            moveTo(w * 0.50f, h * 0.10f); lineTo(w * 0.86f, h * 0.30f); lineTo(w * 0.86f, h * 0.70f)
            lineTo(w * 0.50f, h * 0.90f); lineTo(w * 0.14f, h * 0.70f); lineTo(w * 0.14f, h * 0.30f); close()
        }
        drawPath(hex, color, style = Stroke(sw, join = StrokeJoin.Round))
        drawLine(color, Offset(w * 0.14f, h * 0.30f), Offset(w * 0.50f, h * 0.50f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.86f, h * 0.30f), Offset(w * 0.50f, h * 0.50f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.50f, h * 0.50f), Offset(w * 0.50f, h * 0.90f), sw, StrokeCap.Round)
    }
}

@Composable
fun TrashVectorIcon(color: Color, sizeDp: Int = 16) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.85.dp.toPx()
        val w = size.width; val h = size.height
        drawLine(color, Offset(w * 0.16f, h * 0.26f), Offset(w * 0.84f, h * 0.26f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.36f, h * 0.14f), Offset(w * 0.64f, h * 0.14f), sw, StrokeCap.Round)
        val body = Path().apply {
            moveTo(w * 0.24f, h * 0.26f); lineTo(w * 0.29f, h * 0.86f); lineTo(w * 0.71f, h * 0.86f); lineTo(w * 0.76f, h * 0.26f)
        }
        drawPath(body, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun TorchVectorIcon(color: Color, sizeDp: Int = 17) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width; val h = size.height
        val p = Path().apply {
            moveTo(w * 0.26f, h * 0.12f); lineTo(w * 0.74f, h * 0.12f); lineTo(w * 0.74f, h * 0.28f)
            lineTo(w * 0.62f, h * 0.42f); lineTo(w * 0.62f, h * 0.88f); lineTo(w * 0.38f, h * 0.88f)
            lineTo(w * 0.38f, h * 0.42f); lineTo(w * 0.26f, h * 0.28f); close()
        }
        drawPath(p, color, style = Stroke(sw, join = StrokeJoin.Round))
        drawLine(color, Offset(w * 0.26f, h * 0.26f), Offset(w * 0.74f, h * 0.26f), sw)
    }
}

@Composable
fun FloatingCardVectorIcon(color: Color, sizeDp: Int = 18) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width; val h = size.height
        drawRoundRect(color, Offset(w * 0.10f, h * 0.16f), Size(w * 0.80f, h * 0.62f), CornerRadius(w * 0.14f, w * 0.14f), style = Stroke(sw))
        drawRoundRect(color, Offset(w * 0.22f, h * 0.32f), Size(w * 0.22f, h * 0.26f), CornerRadius(w * 0.05f, w * 0.05f), style = Stroke(sw * 0.85f))
        drawLine(color, Offset(w * 0.54f, h * 0.40f), Offset(w * 0.78f, h * 0.40f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.54f, h * 0.54f), Offset(w * 0.70f, h * 0.54f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.30f, h * 0.88f), Offset(w * 0.70f, h * 0.88f), sw, StrokeCap.Round)
    }
}

@Composable
fun FolderSaveVectorIcon(color: Color, sizeDp: Int = 18) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width; val h = size.height
        val p = Path().apply {
            moveTo(w * 0.12f, h * 0.22f); lineTo(w * 0.40f, h * 0.22f); lineTo(w * 0.48f, h * 0.32f)
            lineTo(w * 0.88f, h * 0.32f); lineTo(w * 0.88f, h * 0.82f); lineTo(w * 0.12f, h * 0.82f); close()
        }
        drawPath(p, color, style = Stroke(sw, join = StrokeJoin.Round))
        val arr = Path().apply {
            moveTo(w * 0.50f, h * 0.44f); lineTo(w * 0.50f, h * 0.70f)
            moveTo(w * 0.38f, h * 0.58f); lineTo(w * 0.50f, h * 0.70f); lineTo(w * 0.62f, h * 0.58f)
        }
        drawPath(arr, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun FolderPickVectorIcon(color: Color, sizeDp: Int = 18) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width; val h = size.height
        val p = Path().apply {
            moveTo(w * 0.12f, h * 0.24f); lineTo(w * 0.40f, h * 0.24f); lineTo(w * 0.48f, h * 0.34f)
            lineTo(w * 0.86f, h * 0.34f); lineTo(w * 0.86f, h * 0.48f)
            moveTo(w * 0.12f, h * 0.24f); lineTo(w * 0.12f, h * 0.82f); lineTo(w * 0.54f, h * 0.82f)
        }
        drawPath(p, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(color, w * 0.14f, Offset(w * 0.70f, h * 0.66f), style = Stroke(sw))
        drawLine(color, Offset(w * 0.80f, h * 0.76f), Offset(w * 0.90f, h * 0.86f), sw, StrokeCap.Round)
    }
}

@Composable
fun CopyVectorIcon(color: Color, sizeDp: Int = 17) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.85.dp.toPx()
        val w = size.width; val h = size.height
        drawRoundRect(color, Offset(w * 0.32f, h * 0.30f), Size(w * 0.54f, h * 0.58f), CornerRadius(w * 0.12f, w * 0.12f), style = Stroke(sw))
        val back = Path().apply {
            moveTo(w * 0.66f, h * 0.22f); lineTo(w * 0.66f, h * 0.16f); lineTo(w * 0.18f, h * 0.16f)
            lineTo(w * 0.18f, h * 0.68f); lineTo(w * 0.24f, h * 0.68f)
        }
        drawPath(back, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun OpenExternalVectorIcon(color: Color, sizeDp: Int = 17) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width; val h = size.height
        val box = Path().apply {
            moveTo(w * 0.48f, h * 0.18f); lineTo(w * 0.18f, h * 0.18f); lineTo(w * 0.18f, h * 0.82f)
            lineTo(w * 0.82f, h * 0.82f); lineTo(w * 0.82f, h * 0.52f)
        }
        drawPath(box, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val arr = Path().apply {
            moveTo(w * 0.44f, h * 0.56f); lineTo(w * 0.84f, h * 0.16f)
            moveTo(w * 0.58f, h * 0.16f); lineTo(w * 0.84f, h * 0.16f); lineTo(w * 0.84f, h * 0.42f)
        }
        drawPath(arr, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun SendUpVectorIcon(color: Color, sizeDp: Int = 17) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 2.0.dp.toPx()
        val w = size.width; val h = size.height
        val arr = Path().apply {
            moveTo(w * 0.50f, h * 0.72f); lineTo(w * 0.50f, h * 0.16f)
            moveTo(w * 0.26f, h * 0.38f); lineTo(w * 0.50f, h * 0.16f); lineTo(w * 0.74f, h * 0.38f)
            moveTo(w * 0.18f, h * 0.86f); lineTo(w * 0.82f, h * 0.86f)
        }
        drawPath(arr, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun CloseVectorIcon(color: Color, sizeDp: Int = 14) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 2.1.dp.toPx()
        val w = size.width; val h = size.height
        drawLine(color, Offset(w * 0.22f, h * 0.22f), Offset(w * 0.78f, h * 0.78f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.78f, h * 0.22f), Offset(w * 0.22f, h * 0.78f), sw, StrokeCap.Round)
    }
}

@Composable
fun ChevronRightIcon(color: Color, sizeDp: Int = 15) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 2.0.dp.toPx()
        val w = size.width; val h = size.height
        val p = Path().apply { moveTo(w * 0.36f, h * 0.20f); lineTo(w * 0.68f, h * 0.50f); lineTo(w * 0.36f, h * 0.80f) }
        drawPath(p, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun CheckVectorIcon(color: Color, sizeDp: Int = 15) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 2.2.dp.toPx()
        val w = size.width; val h = size.height
        val p = Path().apply { moveTo(w * 0.18f, h * 0.52f); lineTo(w * 0.42f, h * 0.76f); lineTo(w * 0.84f, h * 0.26f) }
        drawPath(p, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun StarVectorIcon(color: Color, sizeDp: Int = 16) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.85.dp.toPx()
        val w = size.width; val h = size.height
        val p = Path().apply {
            moveTo(w * 0.50f, h * 0.10f); lineTo(w * 0.62f, h * 0.36f); lineTo(w * 0.90f, h * 0.40f)
            lineTo(w * 0.70f, h * 0.60f); lineTo(w * 0.75f, h * 0.88f); lineTo(w * 0.50f, h * 0.74f)
            lineTo(w * 0.25f, h * 0.88f); lineTo(w * 0.30f, h * 0.60f); lineTo(w * 0.10f, h * 0.40f)
            lineTo(w * 0.38f, h * 0.36f); close()
        }
        drawPath(p, color, style = Stroke(sw, join = StrokeJoin.Round))
    }
}

@Composable
fun CodeRepoVectorIcon(color: Color, sizeDp: Int = 16) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width; val h = size.height
        val p = Path().apply {
            moveTo(w * 0.34f, h * 0.28f); lineTo(w * 0.12f, h * 0.50f); lineTo(w * 0.34f, h * 0.72f)
            moveTo(w * 0.66f, h * 0.28f); lineTo(w * 0.88f, h * 0.50f); lineTo(w * 0.66f, h * 0.72f)
            moveTo(w * 0.56f, h * 0.20f); lineTo(w * 0.44f, h * 0.80f)
        }
        drawPath(p, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
