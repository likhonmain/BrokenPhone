package com.likhon.brokenphone.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin

@Composable
fun LiquidAuroraBackground(isMasterOn: Boolean, isLive: Boolean, isWarn: Boolean) {
    val p = LocalBpPalette.current
    val infinite = rememberInfiniteTransition(label = "Aurora")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 6.2831855f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 16000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "AuroraPhase"
    )

    val lightScale = if (p.isLight) 0.48f else 1.0f
    val alphaScale by animateFloatAsState(
        targetValue = when {
            !isMasterOn -> 0.32f * lightScale
            isLive -> 1.15f * lightScale
            else -> 0.86f * lightScale
        },
        animationSpec = tween(500),
        label = "AuroraAlpha"
    )

    val topOrbColor by animateColorAsState(
        targetValue = if (isWarn) p.amber else p.auroraOrb1,
        animationSpec = tween(450),
        label = "TopOrbColor"
    )

    Canvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height

        // Orb 1 (Top-Right Accent Aura)
        val c1 = Offset(
            x = w * (0.86f + 0.08f * cos(phase)),
            y = h * (0.09f + 0.04f * sin(phase))
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(topOrbColor.copy(alpha = 0.24f * alphaScale), Color.Transparent),
                center = c1,
                radius = w * 0.78f
            ),
            radius = w * 0.78f,
            center = c1
        )

        // Orb 2 (Mid-Left Secondary Teal/Blue Aura)
        val c2 = Offset(
            x = w * (0.08f + 0.07f * sin(phase * 0.8f)),
            y = h * (0.44f + 0.05f * cos(phase * 0.7f))
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(p.auroraOrb2.copy(alpha = 0.19f * alphaScale), Color.Transparent),
                center = c2,
                radius = w * 0.72f
            ),
            radius = w * 0.72f,
            center = c2
        )

        // Orb 3 (Bottom-Right Soft Mist)
        val c3 = Offset(
            x = w * (0.82f - 0.06f * sin(phase)),
            y = h * (0.88f + 0.03f * cos(phase))
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(p.auroraOrb3.copy(alpha = 0.15f * alphaScale), Color.Transparent),
                center = c3,
                radius = w * 0.65f
            ),
            radius = w * 0.65f,
            center = c3
        )
    }
}

@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    isHero: Boolean = false,
    accentBorder: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val p = LocalBpPalette.current
    val shape = RoundedCornerShape(24.dp)
    val bgBrush = Brush.linearGradient(
        colors = if (isHero) listOf(p.glassHeroTop, p.glassHeroBottom) else listOf(p.glassCardTop, p.glassCardBottom),
        start = Offset(0f, 0f),
        end = Offset(600f, 900f)
    )
    val rimBrush = if (accentBorder != null) {
        Brush.linearGradient(
            colors = listOf(
                if (p.isLight) p.border else Color.White.copy(alpha = 0.24f),
                accentBorder,
                if (p.isLight) p.border else Color.White.copy(alpha = 0.05f)
            )
        )
    } else if (p.isLight) {
        Brush.linearGradient(
            colors = listOf(Color(0x38101816), p.accent.copy(alpha = 0.16f), Color(0x18101816))
        )
    } else {
        Brush.linearGradient(
            colors = listOf(Color.White.copy(alpha = 0.20f), p.accent.copy(alpha = 0.14f), Color.White.copy(alpha = 0.04f))
        )
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bgBrush)
            .border(1.dp, rimBrush, shape)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(16.dp),
        content = content
    )
}

@Composable
fun PowerRingOrb(isOn: Boolean, isLive: Boolean, isWarn: Boolean, onClick: () -> Unit) {
    val p = LocalBpPalette.current
    val infinite = rememberInfiniteTransition(label = "PowerPulse")
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "PulseProgress"
    )

    val ringColor by animateColorAsState(
        targetValue = when {
            !isOn -> p.textMuted.copy(alpha = 0.65f)
            isWarn -> p.amber
            isLive -> p.accent
            else -> p.secondary
        },
        animationSpec = tween(260),
        label = "PowerColor"
    )

    Box(
        modifier = Modifier
            .size(62.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseR = size.minDimension * 0.42f

            if (isLive) {
                val pr = baseR + (size.minDimension * 0.16f) * pulse
                drawCircle(
                    color = ringColor.copy(alpha = (1f - pulse) * 0.55f),
                    radius = pr,
                    center = center,
                    style = Stroke(width = 2.dp.toPx())
                )
            }

            if (isOn) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(ringColor.copy(alpha = 0.30f), Color.Transparent),
                        center = center,
                        radius = baseR * 1.38f
                    ),
                    radius = baseR * 1.38f,
                    center = center
                )
            }

            val orbBase = if (p.isLight) Color(0xF0FFFFFF) else Color(0xBB061015)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = if (isOn)
                        listOf(Color.White.copy(alpha = if (p.isLight) 0.6f else 0.18f), ringColor.copy(alpha = 0.22f), orbBase)
                    else
                        listOf(Color(0x22FFFFFF), orbBase),
                    center = Offset(center.x - baseR * 0.25f, center.y - baseR * 0.25f),
                    radius = baseR * 1.4f
                ),
                radius = baseR,
                center = center
            )

            drawCircle(
                color = ringColor,
                radius = baseR,
                center = center,
                style = Stroke(width = 1.6.dp.toPx())
            )

            val glyphR = baseR * 0.42f
            val sw = 2.4.dp.toPx()
            val glyphCol = if (isOn) ringColor else p.textSecondary
            drawArc(
                color = glyphCol,
                startAngle = -52f,
                sweepAngle = 284f,
                useCenter = false,
                topLeft = Offset(center.x - glyphR, center.y - glyphR),
                size = Size(glyphR * 2f, glyphR * 2f),
                style = Stroke(width = sw, cap = StrokeCap.Round)
            )
            drawLine(
                color = glyphCol,
                start = Offset(center.x, center.y - glyphR * 1.18f),
                end = Offset(center.x, center.y - glyphR * 0.12f),
                strokeWidth = sw,
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
fun LiquidAcousticVisualizer(
    rmsLevel: Float,
    isLive: Boolean,
    isStandby: Boolean,
    isMuted: Boolean,
    isYielded: Boolean,
    isMasterOn: Boolean
) {
    val p = LocalBpPalette.current
    val barCount = 32
    val bars = remember { FloatArray(barCount) { 0.08f } }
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
                            val energy = max(0.11f, amp * 1.15f + 0.08f)
                            (energy * mod * (0.45f + 0.65f * centerWeight)).coerceIn(0.08f, 0.98f)
                        }
                        latestStandby -> (0.09f + 0.03f * sin(phase * 0.8f + i * 0.28f)).coerceIn(0.06f, 0.16f)
                        else -> 0.06f
                    }
                    val cur = bars[i]
                    val alpha = if (target > cur) 0.34f else 0.15f
                    bars[i] = cur + (target - cur) * alpha
                }
                tick++
            }
        }
    }

    val dbText = when {
        !isMasterOn -> "OFF"
        isYielded -> "YIELDED"
        isMuted -> "MUTED"
        isLive -> {
            val db = if (rmsLevel > 0.0001f) (20.0 * log10(rmsLevel.toDouble())).coerceIn(-60.0, 0.0) else -60.0
            "${"%.1f".format(db)} dBFS"
        }
        else -> "-∞ dBFS"
    }

    val dbColor = when {
        !isMasterOn -> p.textMuted
        isYielded || isMuted -> p.amber
        isLive -> p.accent
        else -> p.secondary
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(p.well)
            .border(1.dp, p.glassSubTileBorder, RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "ACOUSTIC INPUT",
                fontFamily = BrokenPhoneThemes.MonoFamily,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.8.sp,
                color = p.textSecondary
            )
            Text(
                text = dbText,
                fontFamily = BrokenPhoneThemes.MonoFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = dbColor
            )
        }
        Spacer(Modifier.height(8.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            @Suppress("UNUSED_VARIABLE")
            val frame = tick
            val gap = 3.5.dp.toPx()
            val barW = ((size.width - gap * (barCount - 1)) / barCount).coerceAtLeast(2f)
            val brush = when {
                isMuted || isYielded -> Brush.verticalGradient(listOf(p.amber.copy(0.70f), p.amber.copy(0.28f)))
                !isMasterOn -> Brush.verticalGradient(listOf(p.textMuted.copy(0.42f), p.textMuted.copy(0.20f)))
                isStandby -> Brush.verticalGradient(listOf(p.secondary.copy(0.65f), p.secondary.copy(0.24f)))
                else -> Brush.verticalGradient(listOf(p.accent, p.secondary))
            }
            for (i in 0 until barCount) {
                val hFrac = bars[i]
                val bh = max(4.dp.toPx(), hFrac * (size.height - 4.dp.toPx()))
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
fun TelemetryTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color? = null,
    onClick: (() -> Unit)? = null
) {
    val p = LocalBpPalette.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(p.glassSubTileBg)
            .border(1.dp, p.glassSubTileBorder, RoundedCornerShape(14.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        Text(
            text = label,
            fontFamily = BrokenPhoneThemes.MonoFamily,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.4.sp,
            color = p.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            fontFamily = BrokenPhoneThemes.MonoFamily,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = valueColor ?: p.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun TransportMeshTile(
    title: String,
    subtitle: String,
    active: Boolean,
    ready: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val p = LocalBpPalette.current
    val bg = if (active) p.accentSoft else p.glassSubTileBg
    val borderCol = if (active) p.accentBorder else p.glassSubTileBorder
    val titleCol = if (active) p.accent else if (ready) p.textPrimary else p.textSecondary
    val subCol = when {
        active -> p.textPrimary
        ready -> p.secondary
        else -> p.textMuted
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, borderCol, RoundedCornerShape(14.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(vertical = 9.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = title,
            fontSize = 11.5.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
            color = titleCol,
            maxLines = 1
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = subtitle,
            fontFamily = BrokenPhoneThemes.MonoFamily,
            fontSize = 9.5.sp,
            color = subCol,
            maxLines = 1
        )
    }
}

@Composable
fun GlassTextField(
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit
) {
    val p = LocalBpPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = p.textSecondary
        )
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            placeholder = {
                Text(placeholder, fontFamily = BrokenPhoneThemes.MonoFamily, fontSize = 13.sp, color = p.textMuted)
            },
            textStyle = TextStyle(
                fontFamily = BrokenPhoneThemes.MonoFamily,
                fontSize = 13.sp,
                color = p.textPrimary
            ),
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = p.glassInputBg,
                unfocusedContainerColor = p.glassInputBg,
                focusedBorderColor = p.accent,
                unfocusedBorderColor = p.border,
                cursorColor = p.accent
            ),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
fun AccentGradientButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable (Color) -> Unit)? = null
) {
    val p = LocalBpPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Brush.horizontalGradient(listOf(p.accent, p.secondary)))
            .border(1.dp, Color(0x55FFFFFF), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 13.dp, horizontal = 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leadingIcon != null) {
            leadingIcon(p.accentFg)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            fontWeight = FontWeight.Bold,
            fontSize = 13.5.sp,
            color = p.accentFg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun GlassActionPill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    accentColor: Color? = null,
    leadingIcon: (@Composable (Color) -> Unit)? = null
) {
    val p = LocalBpPalette.current
    val col = accentColor ?: if (highlighted) p.secondary else p.textPrimary
    val bg = if (highlighted) col.copy(alpha = 0.16f) else p.glassSubTileBg
    val bdr = if (highlighted) col.copy(alpha = 0.50f) else p.border

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, bdr, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leadingIcon != null) {
            leadingIcon(if (highlighted) col else p.textSecondary)
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text = text,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (highlighted) col else p.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun LiquidToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    leadingIcon: (@Composable (Color) -> Unit)? = null
) {
    val p = LocalBpPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f).padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            if (leadingIcon != null) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(if (checked) p.accentSoft else p.glassSubTileBg)
                        .border(1.dp, if (checked) p.accentBorder else p.glassSubTileBorder, RoundedCornerShape(11.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    leadingIcon(if (checked) p.accent else p.textSecondary)
                }
            }
            Column {
                Text(
                    text = title,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = p.textPrimary
                )
                Text(
                    text = subtitle,
                    fontSize = 11.5.sp,
                    color = p.textSecondary,
                    modifier = Modifier.padding(top = 1.dp)
                )
            }
        }
        LiquidGlassSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun LiquidGlassSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val p = LocalBpPalette.current
    val trackBg by animateColorAsState(
        targetValue = if (checked) p.accentSoft else p.glassSubTileBg,
        animationSpec = tween(220),
        label = "SwitchTrack"
    )
    val trackBorder by animateColorAsState(
        targetValue = if (checked) p.accent else p.border,
        animationSpec = tween(220),
        label = "SwitchBorder"
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) p.accent else p.textSecondary.copy(alpha = 0.85f),
        animationSpec = tween(220),
        label = "SwitchThumb"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 20.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 520f),
        label = "SwitchOffset"
    )

    Box(
        modifier = Modifier
            .width(48.dp)
            .height(28.dp)
            .clip(CircleShape)
            .background(trackBg)
            .border(1.dp, trackBorder, CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onCheckedChange(!checked) }
            .padding(4.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(20.dp)
                .clip(CircleShape)
                .background(thumbColor)
        )
    }
}

@Composable
fun GlassHairlineDivider() {
    val p = LocalBpPalette.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(p.glassSubTileBorder)
    )
}

@Composable
fun SectionOverline(text: String, trailing: String? = null, trailingColor: Color? = null) {
    val p = LocalBpPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text,
            fontFamily = BrokenPhoneThemes.MonoFamily,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.65.sp,
            color = p.textSecondary
        )
        if (!trailing.isNullOrBlank()) {
            Text(
                text = trailing,
                fontFamily = BrokenPhoneThemes.MonoFamily,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = trailingColor ?: p.accent
            )
        }
    }
}

@Composable
fun FloatingGlassDock(
    selectedTab: Int,
    pendingInboxCount: Int,
    onSelectTab: (Int) -> Unit
) {
    val p = LocalBpPalette.current
    val dockShape = RoundedCornerShape(28.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(dockShape)
            .background(Brush.verticalGradient(listOf(p.glassDockTop, p.glassDockBottom)))
            .border(
                1.dp,
                Brush.verticalGradient(
                    if (p.isLight) listOf(Color(0x30101816), Color(0x18101816))
                    else listOf(Color.White.copy(0.22f), Color.White.copy(0.06f))
                ),
                dockShape
            )
            .padding(5.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        DockTabButton("Core", selectedTab == 0, false, { onSelectTab(0) }, Modifier.weight(1f)) { c ->
            CoreHubVectorIcon(c, 18)
        }
        DockTabButton("Mic", selectedTab == 1, false, { onSelectTab(1) }, Modifier.weight(1f)) { c ->
            MicVectorIcon(c, 18)
        }
        DockTabButton("Clip", selectedTab == 2, false, { onSelectTab(2) }, Modifier.weight(1f)) { c ->
            ClipboardVectorIcon(c, 18)
        }
        DockTabButton("Files", selectedTab == 3, pendingInboxCount > 0, { onSelectTab(3) }, Modifier.weight(1f)) { c ->
            FilesVectorIcon(c, 18)
        }
        DockTabButton("Settings", selectedTab == 4, false, { onSelectTab(4) }, Modifier.weight(1f)) { c ->
            SlidersVectorIcon(c, 18)
        }
    }
}

@Composable
private fun DockTabButton(
    label: String,
    selected: Boolean,
    showBadge: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable (Color) -> Unit
) {
    val p = LocalBpPalette.current
    val itemShape = RoundedCornerShape(22.dp)
    val fg by animateColorAsState(if (selected) p.accent else p.textSecondary, tween(200), label = "DockFg")
    val bg by animateColorAsState(if (selected) p.accentSoft else Color.Transparent, tween(200), label = "DockBg")
    val border by animateColorAsState(if (selected) p.accentBorder else Color.Transparent, tween(200), label = "DockBorder")

    Column(
        modifier = modifier
            .clip(itemShape)
            .background(bg)
            .border(1.dp, border, itemShape)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Box {
            icon(fg)
            if (showBadge) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 3.dp, y = (-2).dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(p.accent)
                )
            }
        }
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1
        )
    }
}

// ============================================================================
//  CRISP CUSTOM CANVAS VECTOR ICONS (Zero icon-font dependencies!)
// ============================================================================

@Composable
fun BrokenPhoneLogoMark(accent: Color, secondary: Color, sizeDp: Int = 24) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val w = size.width
        val h = size.height
        val sw = (sizeDp * 0.088f).dp.toPx()

        // Upper-right PC display
        drawRoundRect(
            color = secondary,
            topLeft = Offset(w * 0.38f, h * 0.14f),
            size = Size(w * 0.52f, h * 0.42f),
            cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
            style = Stroke(width = sw)
        )
        drawLine(secondary, Offset(w * 0.56f, h * 0.64f), Offset(w * 0.78f, h * 0.64f), sw, StrokeCap.Round)

        // Lower-left Smartphone cutout + accent frame
        drawRoundRect(
            color = Color(0xFF071016),
            topLeft = Offset(w * 0.10f, h * 0.30f),
            size = Size(w * 0.42f, h * 0.56f),
            cornerRadius = CornerRadius(w * 0.10f, w * 0.10f)
        )
        drawRoundRect(
            color = accent,
            topLeft = Offset(w * 0.10f, h * 0.30f),
            size = Size(w * 0.42f, h * 0.56f),
            cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
            style = Stroke(width = sw)
        )

        // Bridge arrow inside phone
        val arrow = Path().apply {
            moveTo(w * 0.23f, h * 0.66f)
            lineTo(w * 0.39f, h * 0.50f)
            moveTo(w * 0.29f, h * 0.50f)
            lineTo(w * 0.39f, h * 0.50f)
            lineTo(w * 0.39f, h * 0.60f)
        }
        drawPath(arrow, accent, style = Stroke(sw * 0.85f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun CoreHubVectorIcon(color: Color, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width
        val h = size.height
        val c = Offset(w * 0.5f, h * 0.5f)
        drawCircle(color, w * 0.15f, c)
        drawCircle(color, w * 0.38f, c, style = Stroke(sw))
        drawLine(color, Offset(w * 0.5f, h * 0.04f), Offset(w * 0.5f, h * 0.15f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.5f, h * 0.85f), Offset(w * 0.5f, h * 0.96f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.04f, h * 0.5f), Offset(w * 0.15f, h * 0.5f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.85f, h * 0.5f), Offset(w * 0.96f, h * 0.5f), sw, StrokeCap.Round)
    }
}

@Composable
fun MicVectorIcon(color: Color, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.34f, h * 0.08f),
            size = Size(w * 0.32f, h * 0.48f),
            cornerRadius = CornerRadius(w * 0.16f, w * 0.16f),
            style = Stroke(width = sw)
        )
        drawArc(
            color = color,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.20f, h * 0.22f),
            size = Size(w * 0.60f, h * 0.52f),
            style = Stroke(width = sw, cap = StrokeCap.Round)
        )
        drawLine(color, Offset(w * 0.5f, h * 0.74f), Offset(w * 0.5f, h * 0.92f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.34f, h * 0.92f), Offset(w * 0.66f, h * 0.92f), sw, StrokeCap.Round)
    }
}

@Composable
fun MuteVectorIcon(color: Color, muted: Boolean, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.35f, h * 0.10f),
            size = Size(w * 0.30f, h * 0.44f),
            cornerRadius = CornerRadius(w * 0.15f, w * 0.15f),
            style = Stroke(width = sw)
        )
        drawArc(
            color = color,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.20f, h * 0.24f),
            size = Size(w * 0.60f, h * 0.48f),
            style = Stroke(width = sw, cap = StrokeCap.Round)
        )
        drawLine(color, Offset(w * 0.5f, h * 0.72f), Offset(w * 0.5f, h * 0.90f), sw, StrokeCap.Round)
        if (muted) {
            drawLine(color, Offset(w * 0.14f, h * 0.14f), Offset(w * 0.86f, h * 0.86f), sw, StrokeCap.Round)
        }
    }
}

@Composable
fun ClipboardVectorIcon(color: Color, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.85.dp.toPx()
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.18f, h * 0.18f),
            size = Size(w * 0.64f, h * 0.74f),
            cornerRadius = CornerRadius(w * 0.14f, w * 0.14f),
            style = Stroke(width = sw)
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.34f, h * 0.08f),
            size = Size(w * 0.32f, h * 0.18f),
            cornerRadius = CornerRadius(w * 0.08f, w * 0.08f),
            style = Stroke(width = sw)
        )
        drawLine(color, Offset(w * 0.32f, h * 0.48f), Offset(w * 0.68f, h * 0.48f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.32f, h * 0.68f), Offset(w * 0.58f, h * 0.68f), sw, StrokeCap.Round)
    }
}

@Composable
fun FilesVectorIcon(color: Color, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.85.dp.toPx()
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.12f, h * 0.24f)
            lineTo(w * 0.40f, h * 0.24f)
            lineTo(w * 0.49f, h * 0.34f)
            lineTo(w * 0.88f, h * 0.34f)
            lineTo(w * 0.88f, h * 0.82f)
            lineTo(w * 0.12f, h * 0.82f)
            close()
        }
        drawPath(path, color, style = Stroke(sw, join = StrokeJoin.Round))
    }
}

@Composable
fun SlidersVectorIcon(color: Color, sizeDp: Int) {
    val bg = LocalBpPalette.current.bg
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.85.dp.toPx()
        val w = size.width
        val h = size.height
        val ys = listOf(h * 0.24f, h * 0.50f, h * 0.76f)
        val xs = listOf(w * 0.34f, w * 0.68f, w * 0.44f)
        for (i in 0..2) {
            drawLine(color, Offset(w * 0.12f, ys[i]), Offset(w * 0.88f, ys[i]), sw, StrokeCap.Round)
            drawCircle(bg, 3.0.dp.toPx(), Offset(xs[i], ys[i]))
            drawCircle(color, 3.0.dp.toPx(), Offset(xs[i], ys[i]), style = Stroke(sw))
        }
    }
}

@Composable
fun GlobeVectorIcon(color: Color, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.8.dp.toPx()
        val r = size.minDimension * 0.42f
        val c = Offset(size.width / 2f, size.height / 2f)
        drawCircle(color, r, c, style = Stroke(sw))
        drawLine(color, Offset(c.x - r, c.y), Offset(c.x + r, c.y), sw)
        drawOval(
            color = color,
            topLeft = Offset(c.x - r * 0.45f, c.y - r),
            size = Size(r * 0.90f, r * 2f),
            style = Stroke(sw)
        )
    }
}

@Composable
fun QrScanVectorIcon(color: Color, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width
        val h = size.height
        // Corner viewfinder brackets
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
fun ShieldVectorIcon(color: Color, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width
        val h = size.height
        val p = Path().apply {
            moveTo(w * 0.50f, h * 0.08f)
            lineTo(w * 0.86f, h * 0.22f)
            lineTo(w * 0.86f, h * 0.52f)
            cubicTo(w * 0.86f, h * 0.74f, w * 0.68f, h * 0.86f, w * 0.50f, h * 0.94f)
            cubicTo(w * 0.32f, h * 0.86f, w * 0.14f, h * 0.74f, w * 0.14f, h * 0.52f)
            lineTo(w * 0.14f, h * 0.22f)
            close()
        }
        drawPath(p, color, style = Stroke(sw, join = StrokeJoin.Round))
        val ck = Path().apply {
            moveTo(w * 0.34f, h * 0.52f)
            lineTo(w * 0.46f, h * 0.64f)
            lineTo(w * 0.68f, h * 0.40f)
        }
        drawPath(ck, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun FloatingCardVectorIcon(color: Color, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width
        val h = size.height
        drawRoundRect(color, Offset(w * 0.10f, h * 0.16f), Size(w * 0.80f, h * 0.62f), CornerRadius(w * 0.14f, w * 0.14f), style = Stroke(sw))
        drawRoundRect(color, Offset(w * 0.22f, h * 0.32f), Size(w * 0.22f, h * 0.26f), CornerRadius(w * 0.05f, w * 0.05f), style = Stroke(sw * 0.85f))
        drawLine(color, Offset(w * 0.54f, h * 0.40f), Offset(w * 0.78f, h * 0.40f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.54f, h * 0.54f), Offset(w * 0.70f, h * 0.54f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.30f, h * 0.88f), Offset(w * 0.70f, h * 0.88f), sw, StrokeCap.Round)
    }
}

@Composable
fun FolderSaveVectorIcon(color: Color, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width
        val h = size.height
        val p = Path().apply {
            moveTo(w * 0.12f, h * 0.22f)
            lineTo(w * 0.40f, h * 0.22f)
            lineTo(w * 0.48f, h * 0.32f)
            lineTo(w * 0.88f, h * 0.32f)
            lineTo(w * 0.88f, h * 0.82f)
            lineTo(w * 0.12f, h * 0.82f)
            close()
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
fun FolderPickVectorIcon(color: Color, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width
        val h = size.height
        val p = Path().apply {
            moveTo(w * 0.12f, h * 0.24f)
            lineTo(w * 0.40f, h * 0.24f)
            lineTo(w * 0.48f, h * 0.34f)
            lineTo(w * 0.86f, h * 0.34f)
            lineTo(w * 0.86f, h * 0.48f)
            moveTo(w * 0.12f, h * 0.24f)
            lineTo(w * 0.12f, h * 0.82f)
            lineTo(w * 0.54f, h * 0.82f)
        }
        drawPath(p, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(color, w * 0.14f, Offset(w * 0.70f, h * 0.66f), style = Stroke(sw))
        drawLine(color, Offset(w * 0.80f, h * 0.76f), Offset(w * 0.90f, h * 0.86f), sw, StrokeCap.Round)
    }
}

@Composable
fun CopyVectorIcon(color: Color, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.85.dp.toPx()
        val w = size.width
        val h = size.height
        drawRoundRect(color, Offset(w * 0.32f, h * 0.30f), Size(w * 0.54f, h * 0.58f), CornerRadius(w * 0.12f, w * 0.12f), style = Stroke(sw))
        val back = Path().apply {
            moveTo(w * 0.66f, h * 0.22f)
            lineTo(w * 0.66f, h * 0.16f)
            lineTo(w * 0.18f, h * 0.16f)
            lineTo(w * 0.18f, h * 0.68f)
            lineTo(w * 0.24f, h * 0.68f)
        }
        drawPath(back, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun OpenExternalVectorIcon(color: Color, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width
        val h = size.height
        val box = Path().apply {
            moveTo(w * 0.48f, h * 0.18f)
            lineTo(w * 0.18f, h * 0.18f)
            lineTo(w * 0.18f, h * 0.82f)
            lineTo(w * 0.82f, h * 0.82f)
            lineTo(w * 0.82f, h * 0.52f)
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
fun SendUpVectorIcon(color: Color, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.95.dp.toPx()
        val w = size.width
        val h = size.height
        val arr = Path().apply {
            moveTo(w * 0.50f, h * 0.72f); lineTo(w * 0.50f, h * 0.16f)
            moveTo(w * 0.26f, h * 0.38f); lineTo(w * 0.50f, h * 0.16f); lineTo(w * 0.74f, h * 0.38f)
            moveTo(w * 0.18f, h * 0.86f); lineTo(w * 0.82f, h * 0.86f)
        }
        drawPath(arr, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun CloseVectorIcon(color: Color, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 2.0.dp.toPx()
        val w = size.width
        val h = size.height
        drawLine(color, Offset(w * 0.22f, h * 0.22f), Offset(w * 0.78f, h * 0.78f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.78f, h * 0.22f), Offset(w * 0.22f, h * 0.78f), sw, StrokeCap.Round)
    }
}

@Composable
fun StarVectorIcon(color: Color, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.8.dp.toPx()
        val w = size.width
        val h = size.height
        val p = Path().apply {
            moveTo(w * 0.50f, h * 0.10f)
            lineTo(w * 0.62f, h * 0.36f)
            lineTo(w * 0.90f, h * 0.40f)
            lineTo(w * 0.70f, h * 0.60f)
            lineTo(w * 0.75f, h * 0.88f)
            lineTo(w * 0.50f, h * 0.74f)
            lineTo(w * 0.25f, h * 0.88f)
            lineTo(w * 0.30f, h * 0.60f)
            lineTo(w * 0.10f, h * 0.40f)
            lineTo(w * 0.38f, h * 0.36f)
            close()
        }
        drawPath(p, color, style = Stroke(sw, join = StrokeJoin.Round))
    }
}

@Composable
fun CodeRepoVectorIcon(color: Color, sizeDp: Int) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val sw = 1.9.dp.toPx()
        val w = size.width
        val h = size.height
        val p = Path().apply {
            moveTo(w * 0.34f, h * 0.28f); lineTo(w * 0.12f, h * 0.50f); lineTo(w * 0.34f, h * 0.72f)
            moveTo(w * 0.66f, h * 0.28f); lineTo(w * 0.88f, h * 0.50f); lineTo(w * 0.66f, h * 0.72f)
            moveTo(w * 0.56f, h * 0.20f); lineTo(w * 0.44f, h * 0.80f)
        }
        drawPath(p, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
