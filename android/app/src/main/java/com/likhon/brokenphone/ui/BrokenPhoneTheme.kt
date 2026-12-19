package com.likhon.brokenphone.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.likhon.brokenphone.R

data class BpPalette(
    val isLight: Boolean,
    val bg: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val well: Color,
    val border: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val accentFg: Color,
    val accentSoft: Color,
    val accentBorder: Color,
    val secondary: Color,
    val secondarySoft: Color,
    val secondaryBorder: Color,
    val glassCardTop: Color,
    val glassCardBottom: Color,
    val glassHeroTop: Color,
    val glassHeroBottom: Color,
    val glassSubTileBg: Color,
    val glassSubTileBorder: Color,
    val glassInputBg: Color,
    val glassDockTop: Color,
    val glassDockBottom: Color,
    val auroraOrb1: Color,
    val auroraOrb2: Color,
    val auroraOrb3: Color,
    val amber: Color = Color(0xFFF59E0B),
    val amberSoft: Color = Color(0x22F59E0B),
    val amberBorder: Color = Color(0x66F59E0B),
    val crimson: Color = Color(0xFFEF4444)
)

data class BpThemePreset(
    val id: String,
    val name: String,
    val subtitle: String,
    val bgPreview: Color,
    val accentPreview: Color
)

data class BpFontPreset(val id: String, val name: String)

object BrokenPhoneThemes {
    const val GITHUB_REPO_URL = "https://github.com/likhonmain/BrokenPhone"

    val presets = listOf(
        BpThemePreset("obsidian_lime", "Obsidian Lime", "Liquid glass obsidian + bio-lime", Color(0xFF05090C), Color(0xFFA3FF3C)),
        BpThemePreset("system", "System Adaptive", "Follows OS Light/Dark", Color(0xFF0A0F16), Color(0xFF3B82F6)),
        BpThemePreset("graphite_mono", "Graphite Mono", "Pure calm studio monochrome", Color(0xFF09090B), Color(0xFFF4F4F5)),
        BpThemePreset("daylight_paper", "Daylight Paper", "Frosted porcelain light glass", Color(0xFFF4F6F5), Color(0xFF16A34A)),
        BpThemePreset("nordic_slate", "Nordic Slate", "Low-glare arctic glass slate", Color(0xFF0B121B), Color(0xFF60A5FA))
    )

    val fonts = listOf(
        BpFontPreset("jakarta", "Jakarta"),
        BpFontPreset("system", "System"),
        BpFontPreset("mono", "Mono")
    )

    val accentSwatches = listOf(
        "Default" to "",
        "Bio Lime" to "#A3FF3C",
        "Emerald" to "#10B981",
        "Sky" to "#38BDF8",
        "Cobalt" to "#3B82F6",
        "Amber" to "#F59E0B",
        "Coral" to "#FB7185",
        "Mono" to "#E4E4E7"
    )

    val JakartaFamily = FontFamily(
        Font(R.font.plus_jakarta_sans_regular, FontWeight.Normal),
        Font(R.font.plus_jakarta_sans_medium, FontWeight.Medium),
        Font(R.font.plus_jakarta_sans_semibold, FontWeight.SemiBold),
        Font(R.font.plus_jakarta_sans_bold, FontWeight.Bold)
    )

    val MonoFamily = FontFamily(
        Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
        Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
        Font(R.font.jetbrains_mono_semibold, FontWeight.SemiBold),
        Font(R.font.jetbrains_mono_bold, FontWeight.Bold)
    )

    fun resolvePalette(themeId: String, accentHex: String, systemDark: Boolean): BpPalette {
        val effectiveId = if (themeId == "system") {
            if (systemDark) "system_dark" else "daylight_paper"
        } else themeId

        val base = when (effectiveId) {
            "daylight_paper" -> BpPalette(
                isLight = true,
                bg = Color(0xFFF3F6F4),
                surface = Color(0xE8FFFFFF),
                surfaceRaised = Color(0xFFF0F3F1),
                well = Color(0xFFE7ECE9),
                border = Color(0x24141F1C),
                textPrimary = Color(0xFF101816),
                textSecondary = Color(0xFF4B5B56),
                textMuted = Color(0xFF7B8C87),
                accent = Color(0xFF15803D),
                accentFg = Color.White,
                accentSoft = Color(0x1E15803D),
                accentBorder = Color(0x5A15803D),
                secondary = Color(0xFF0D9488),
                secondarySoft = Color(0x1C0D9488),
                secondaryBorder = Color(0x520D9488),
                glassCardTop = Color(0xE8FFFFFF),
                glassCardBottom = Color(0xCCF4F7F5),
                glassHeroTop = Color(0xF5FFFFFF),
                glassHeroBottom = Color(0xD8EDF4F0),
                glassSubTileBg = Color(0xB8E8EEEC),
                glassSubTileBorder = Color(0x1F101816),
                glassInputBg = Color(0xD4EDF1EF),
                glassDockTop = Color(0xF0FFFFFF),
                glassDockBottom = Color(0xE6EEF3F0),
                auroraOrb1 = Color(0xFF22C55E),
                auroraOrb2 = Color(0xFF14B8A6),
                auroraOrb3 = Color(0xFF84CC16),
                amber = Color(0xFFD97706),
                amberSoft = Color(0x1ED97706),
                amberBorder = Color(0x55D97706)
            )
            "system_dark" -> BpPalette(
                isLight = false,
                bg = Color(0xFF070B11),
                surface = Color(0xFF111824),
                surfaceRaised = Color(0xFF172030),
                well = Color(0x9C050910),
                border = Color(0x22DCEBFF),
                textPrimary = Color(0xFFF2F6FC),
                textSecondary = Color(0xFF91A3B8),
                textMuted = Color(0xFF5D7088),
                accent = Color(0xFF3B82F6),
                accentFg = Color.White,
                accentSoft = Color(0x243B82F6),
                accentBorder = Color(0x703B82F6),
                secondary = Color(0xFF2DD4BF),
                secondarySoft = Color(0x222DD4BF),
                secondaryBorder = Color(0x662DD4BF),
                glassCardTop = Color(0xB8152030),
                glassCardBottom = Color(0x960B111C),
                glassHeroTop = Color(0xC818263A),
                glassHeroBottom = Color(0xAD0A101A),
                glassSubTileBg = Color(0x8A070C14),
                glassSubTileBorder = Color(0x1ADCEBFF),
                glassInputBg = Color(0x9A060A10),
                glassDockTop = Color(0xD8111A28),
                glassDockBottom = Color(0xE8080D15),
                auroraOrb1 = Color(0xFF3B82F6),
                auroraOrb2 = Color(0xFF14B8A6),
                auroraOrb3 = Color(0xFF6366F1)
            )
            "graphite_mono" -> BpPalette(
                isLight = false,
                bg = Color(0xFF070708),
                surface = Color(0xFF111114),
                surfaceRaised = Color(0xFF1A1A1F),
                well = Color(0x9C050506),
                border = Color(0x22FFFFFF),
                textPrimary = Color(0xFFF6F6F8),
                textSecondary = Color(0xFFA0A0AA),
                textMuted = Color(0xFF64646E),
                accent = Color(0xFFF4F4F5),
                accentFg = Color(0xFF09090B),
                accentSoft = Color(0x20FFFFFF),
                accentBorder = Color(0x66FFFFFF),
                secondary = Color(0xFFA1A1AA),
                secondarySoft = Color(0x1CA1A1AA),
                secondaryBorder = Color(0x4DA1A1AA),
                glassCardTop = Color(0xB419191E),
                glassCardBottom = Color(0x940D0D10),
                glassHeroTop = Color(0xC4202026),
                glassHeroBottom = Color(0xAA0C0C0F),
                glassSubTileBg = Color(0x8808080A),
                glassSubTileBorder = Color(0x18FFFFFF),
                glassInputBg = Color(0x96060608),
                glassDockTop = Color(0xDC16161A),
                glassDockBottom = Color(0xEA0B0B0D),
                auroraOrb1 = Color(0xFFE4E4E7),
                auroraOrb2 = Color(0xFF71717A),
                auroraOrb3 = Color(0xFFA1A1AA)
            )
            "nordic_slate" -> BpPalette(
                isLight = false,
                bg = Color(0xFF080E16),
                surface = Color(0xFF101926),
                surfaceRaised = Color(0xFF172434),
                well = Color(0x9C050A10),
                border = Color(0x22D6ECFF),
                textPrimary = Color(0xFFEDF4FA),
                textSecondary = Color(0xFF8CA4BC),
                textMuted = Color(0xFF5A738C),
                accent = Color(0xFF60A5FA),
                accentFg = Color(0xFF061322),
                accentSoft = Color(0x2460A5FA),
                accentBorder = Color(0x7060A5FA),
                secondary = Color(0xFF38BDF8),
                secondarySoft = Color(0x2038BDF8),
                secondaryBorder = Color(0x6638BDF8),
                glassCardTop = Color(0xB6132131),
                glassCardBottom = Color(0x960A131E),
                glassHeroTop = Color(0xC6172A3E),
                glassHeroBottom = Color(0xAC09111B),
                glassSubTileBg = Color(0x88070E17),
                glassSubTileBorder = Color(0x18D6ECFF),
                glassInputBg = Color(0x98060B12),
                glassDockTop = Color(0xDA101B29),
                glassDockBottom = Color(0xEA080E17),
                auroraOrb1 = Color(0xFF60A5FA),
                auroraOrb2 = Color(0xFF38BDF8),
                auroraOrb3 = Color(0xFF2DD4BF)
            )
            else -> BpPalette(
                // Exact BrokenMic v1.5 Liquid Obsidian + Neon Bio-Lime & Bio-Teal Gold Standard!
                isLight = false,
                bg = Color(0xFF05090C),
                surface = Color(0xFF0D171D),
                surfaceRaised = Color(0xFF13222A),
                well = Color(0x9403080C),
                border = Color(0x22E8FFF6),
                textPrimary = Color(0xFFF2FBF7),
                textSecondary = Color(0xFF94B4AC),
                textMuted = Color(0xFF5E7C75),
                accent = Color(0xFFA3FF3C),
                accentFg = Color(0xFF071306),
                accentSoft = Color(0x24A3FF3C),
                accentBorder = Color(0x72A3FF3C),
                secondary = Color(0xFF2DD4BF),
                secondarySoft = Color(0x222DD4BF),
                secondaryBorder = Color(0x662DD4BF),
                glassCardTop = Color(0xB5101D24),
                glassCardBottom = Color(0x96081016),
                glassHeroTop = Color(0xC413242D),
                glassHeroBottom = Color(0xAB070F15),
                glassSubTileBg = Color(0x88060D12),
                glassSubTileBorder = Color(0x18E8FFF6),
                glassInputBg = Color(0x96040A0F),
                glassDockTop = Color(0xDA0E1920),
                glassDockBottom = Color(0xEA070E13),
                auroraOrb1 = Color(0xFFA3FF3C),
                auroraOrb2 = Color(0xFF2DD4BF),
                auroraOrb3 = Color(0xFF84CC16)
            )
        }

        val custom = parseHexColor(accentHex) ?: return base
        val lum = (0.299f * custom.red + 0.587f * custom.green + 0.114f * custom.blue)
        val fg = if (lum > 0.58f) Color(0xFF08110A) else Color.White
        return base.copy(
            accent = custom,
            accentFg = fg,
            accentSoft = custom.copy(alpha = if (base.isLight) 0.15f else 0.17f),
            accentBorder = custom.copy(alpha = if (base.isLight) 0.45f else 0.48f),
            auroraOrb1 = custom
        )
    }

    fun resolveFont(fontId: String): FontFamily = when (fontId) {
        "system" -> FontFamily.SansSerif
        "mono" -> MonoFamily
        else -> JakartaFamily
    }

    private fun parseHexColor(hex: String): Color? {
        val clean = hex.trim().removePrefix("#")
        if (clean.length != 6 && clean.length != 8) return null
        return try {
            val v = clean.toLong(16)
            if (clean.length == 6) Color((0xFF000000L or v).toInt()) else Color(v.toInt())
        } catch (_: Throwable) {
            null
        }
    }
}

val LocalBpPalette = staticCompositionLocalOf {
    BrokenPhoneThemes.resolvePalette("obsidian_lime", "", true)
}

@Composable
fun BrokenPhoneTheme(
    themeId: String,
    fontId: String,
    accentHex: String,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val palette = BrokenPhoneThemes.resolvePalette(themeId, accentHex, systemDark)
    val fontFamily = BrokenPhoneThemes.resolveFont(fontId)

    val baseTypo = Typography()
    val customTypo = Typography(
        displayLarge = baseTypo.displayLarge.copy(fontFamily = fontFamily),
        headlineLarge = baseTypo.headlineLarge.copy(fontFamily = fontFamily),
        headlineMedium = baseTypo.headlineMedium.copy(fontFamily = fontFamily),
        headlineSmall = baseTypo.headlineSmall.copy(fontFamily = fontFamily),
        titleLarge = baseTypo.titleLarge.copy(fontFamily = fontFamily),
        titleMedium = baseTypo.titleMedium.copy(fontFamily = fontFamily),
        titleSmall = baseTypo.titleSmall.copy(fontFamily = fontFamily),
        bodyLarge = baseTypo.bodyLarge.copy(fontFamily = fontFamily),
        bodyMedium = baseTypo.bodyMedium.copy(fontFamily = fontFamily),
        bodySmall = baseTypo.bodySmall.copy(fontFamily = fontFamily),
        labelLarge = baseTypo.labelLarge.copy(fontFamily = fontFamily),
        labelMedium = baseTypo.labelMedium.copy(fontFamily = fontFamily),
        labelSmall = baseTypo.labelSmall.copy(fontFamily = fontFamily)
    )

    val colors = if (palette.isLight) {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.accentFg,
            background = palette.bg,
            surface = palette.surface,
            onBackground = palette.textPrimary,
            onSurface = palette.textPrimary
        )
    } else {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.accentFg,
            background = palette.bg,
            surface = palette.surface,
            onBackground = palette.textPrimary,
            onSurface = palette.textPrimary
        )
    }

    CompositionLocalProvider(LocalBpPalette provides palette) {
        MaterialTheme(
            colorScheme = colors,
            typography = customTypo,
            content = content
        )
    }
}
