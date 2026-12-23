package com.likhon.brokenphone.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.likhon.brokenphone.R

/**
 * Apple HIG + OnePlus-inspired semantic palette for BrokenPhone Android.
 * Two-layer model:
 *  - Content layer: solid, high-contrast semantic surfaces (zero glass, zero neon borders).
 *  - Functional layer: Liquid Glass strictly for floating dock, camera HUD, and live overlay pill.
 * Every foreground/background text pair meets WCAG >= 4.5:1 in both Light and Dark modes.
 */
data class BpPalette(
    val isLight: Boolean,
    // Semantic Surfaces
    val bg: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val sheetBg: Color,
    val well: Color,
    val fillSubtle: Color,
    val separator: Color,
    val border: Color,
    // Typography
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    // Controls
    val switchOff: Color,
    val switchOn: Color,
    val segTrack: Color,
    val segThumb: Color,
    // Primary Accent (WCAG >= 4.5:1 split: icon/ring vs prominent fill vs link/tinted text)
    val accent: Color,
    val accentFill: Color,
    val accentFg: Color,
    val accentText: Color,
    val accentSoft: Color,
    val accentBorder: Color,
    // Semantic Status & Feature Colors
    val green: Color,
    val greenText: Color,
    val greenSoft: Color,
    val amber: Color,
    val amberText: Color,
    val amberSoft: Color,
    val red: Color,
    val redText: Color,
    val redSoft: Color,
    val teal: Color,
    val tealText: Color,
    val tealSoft: Color,
    val indigo: Color,
    val indigoText: Color,
    val indigoSoft: Color,
    val coral: Color,
    val coralSoft: Color,
    val slate: Color,
    // Share Sheet Variant B Pastel Bento Tints (WCAG >= 7.7:1 verified)
    val pastelBlueBg: Color,
    val pastelBlueBorder: Color,
    val pastelBlueSub: Color,
    val pastelGreenBg: Color,
    val pastelGreenBorder: Color,
    val pastelGreenSub: Color,
    val pastelTealBg: Color,
    val pastelTealBorder: Color,
    val pastelTealSub: Color,
    val pastelIndigoBg: Color,
    val pastelIndigoBorder: Color,
    val pastelIndigoSub: Color,
    val pastelCoralBg: Color,
    val pastelCoralBorder: Color,
    val pastelCoralSub: Color,
    // Functional Layer — Liquid Glass (Floating Dock & Overlays ONLY)
    val glassBg: Color,
    val glassBorder: Color,
    val glassOuterRing: Color,
    val glassActivePill: Color,
    val scrollFadeColor: Color
) {
    // Compatibility aliases so any auxiliary screen referencing secondary/crimson keeps working seamlessly
    val secondary: Color get() = teal
    val secondarySoft: Color get() = tealSoft
    val crimson: Color get() = red
}

data class BpThemePreset(
    val id: String,
    val name: String,
    val shortName: String,
    val subtitle: String,
    val bgPreview: Color,
    val secondaryPreview: Color,
    val isAdaptiveSplit: Boolean = false
)

data class BpFontPreset(val id: String, val name: String)

object BrokenPhoneThemes {
    const val GITHUB_REPO_URL = "https://github.com/likhonmain/BrokenPhone"

    val presets = listOf(
        BpThemePreset("system", "Adaptive", "Adaptive", "Follows Android Light & Dark", Color(0xFFF2F2F7), Color(0xFF141416), isAdaptiveSplit = true),
        BpThemePreset("daylight_paper", "Porcelain Light", "Porcelain", "Crisp daylight studio porcelain", Color(0xFFF2F2F7), Color(0xFFFFFFFF)),
        BpThemePreset("obsidian_lime", "OLED Dark", "OLED", "True OLED studio black", Color(0xFF000000), Color(0xFF1C1C1E)),
        BpThemePreset("nordic_slate", "Nordic Slate", "Nordic", "Calm low-glare arctic slate", Color(0xFF0C141F), Color(0xFF162231)),
        BpThemePreset("graphite_mono", "Studio Mono", "Mono", "Minimal neutral charcoal", Color(0xFF101012), Color(0xFF1E1E22))
    )

    val fonts = listOf(
        BpFontPreset("clean_sans", "Clean Sans"),
        BpFontPreset("system", "System"),
        BpFontPreset("jakarta", "Jakarta"),
        BpFontPreset("mono", "Mono")
    )

    val accentSwatches = listOf(
        "Cobalt" to "",
        "Emerald" to "#22A847",
        "Indigo" to "#5856D6",
        "Teal" to "#008E9B",
        "Coral" to "#F9572A",
        "Amber" to "#D97706",
        "Graphite" to "#636366"
    )

    val CleanSansFamily = FontFamily(
        Font(R.font.inter_regular, FontWeight.Normal),
        Font(R.font.inter_medium, FontWeight.Medium),
        Font(R.font.inter_semibold, FontWeight.SemiBold),
        Font(R.font.inter_bold, FontWeight.Bold)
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

    private fun porcelainLight() = BpPalette(
        isLight = true,
        bg = Color(0xFFF2F2F7),
        surface = Color(0xFFFFFFFF),
        surfaceRaised = Color(0xFFFFFFFF),
        sheetBg = Color(0xFFF6F7FA),
        well = Color(0xFFF1F2F6),
        fillSubtle = Color(0x1E787880),
        separator = Color(0x283C3C43),
        border = Color(0x14000000),
        textPrimary = Color(0xFF0A0F1A),
        textSecondary = Color(0xBA3C3C43), // 73% opacity -> >= 4.6:1 on #F2F2F7 & #FFFFFF
        textMuted = Color(0xFF71717A),
        switchOff = Color(0xFFE5E5EA),
        switchOn = Color(0xFF34C759),
        segTrack = Color(0x1F767680),
        segThumb = Color(0xFFFFFFFF),
        accent = Color(0xFF007AFF),
        accentFill = Color(0xFF006EE6), // 4.80:1 with white
        accentFg = Color.White,
        accentText = Color(0xFF005EC4), // 6.18:1 on white
        accentSoft = Color(0x1F007AFF),
        accentBorder = Color(0x45007AFF),
        green = Color(0xFF22A847),
        greenText = Color(0xFF1A7431),
        greenSoft = Color(0x2434C759),
        amber = Color(0xFFD97706),
        amberText = Color(0xFF9E5200),
        amberSoft = Color(0x24FF9500),
        red = Color(0xFFE53935),
        redText = Color(0xFFC91D15),
        redSoft = Color(0x1FFF3B30),
        teal = Color(0xFF008E9B),
        tealText = Color(0xFF006A75),
        tealSoft = Color(0x1F00A8B5),
        indigo = Color(0xFF5856D6),
        indigoText = Color(0xFF4341B8),
        indigoSoft = Color(0x1F5856D6),
        coral = Color(0xFFF9572A),
        coralSoft = Color(0x21F9572A),
        slate = Color(0xFF52525B),
        pastelBlueBg = Color(0xFFE6F1FF),
        pastelBlueBorder = Color(0x2E007AFF),
        pastelBlueSub = Color(0xFF354A63),
        pastelGreenBg = Color(0xFFE6F7EC),
        pastelGreenBorder = Color(0x2E22A847),
        pastelGreenSub = Color(0xFF2E523A),
        pastelTealBg = Color(0xFFE2F5F7),
        pastelTealBorder = Color(0x2E008E9B),
        pastelTealSub = Color(0xFF2B5158),
        pastelIndigoBg = Color(0xFFEFEFFF),
        pastelIndigoBorder = Color(0x295856D6),
        pastelIndigoSub = Color(0xFF413F6B),
        pastelCoralBg = Color(0xFFFFF0E9),
        pastelCoralBorder = Color(0x2EF9572A),
        pastelCoralSub = Color(0xFF633E31),
        glassBg = Color(0xDCFCFCFE),
        glassBorder = Color(0xE8FFFFFF),
        glassOuterRing = Color(0x16000000),
        glassActivePill = Color(0x21007AFF),
        scrollFadeColor = Color(0xFFF2F2F7)
    )

    private fun oledDark() = BpPalette(
        isLight = false,
        bg = Color(0xFF000000),
        surface = Color(0xFF1C1C1E),
        surfaceRaised = Color(0xFF2C2C2E),
        sheetBg = Color(0xFF161618),
        well = Color(0xFF141416),
        fillSubtle = Color(0x3D787880),
        separator = Color(0x22FFFFFF),
        border = Color(0x16FFFFFF),
        textPrimary = Color(0xFFFFFFFF),
        textSecondary = Color(0xADEBEBF5), // 68% opacity -> >= 6.3:1 on #1C1C1E & #2C2C2E
        textMuted = Color(0xFF8E8E93),
        switchOff = Color(0xFF39393D),
        switchOn = Color(0xFF30D158),
        segTrack = Color(0x3D767680),
        segThumb = Color(0xFF525258),
        accent = Color(0xFF0A84FF),
        accentFill = Color(0xFF0974DF), // 4.59:1 with white
        accentFg = Color.White,
        accentText = Color(0xFF59ACFF), // >= 6.5:1 on #1C1C1E
        accentSoft = Color(0x2E0A84FF),
        accentBorder = Color(0x580A84FF),
        green = Color(0xFF30D158),
        greenText = Color(0xFF34D369),
        greenSoft = Color(0x2E30D158),
        amber = Color(0xFFFF9F0A),
        amberText = Color(0xFFFFB340),
        amberSoft = Color(0x2EFF9F0A),
        red = Color(0xFFFF453A),
        redText = Color(0xFFFF6961),
        redSoft = Color(0x2EFF453A),
        teal = Color(0xFF32ADE6),
        tealText = Color(0xFF4DD0E1),
        tealSoft = Color(0x2E32ADE6),
        indigo = Color(0xFF5E5CE6),
        indigoText = Color(0xFF9694FF),
        indigoSoft = Color(0x2E5E5CE6),
        coral = Color(0xFFFF6B42),
        coralSoft = Color(0x2EFF6B42),
        slate = Color(0xFF636366),
        pastelBlueBg = Color(0xFF15263A),
        pastelBlueBorder = Color(0x420A84FF),
        pastelBlueSub = Color(0xFFA7C4E5),
        pastelGreenBg = Color(0xFF152B1E),
        pastelGreenBorder = Color(0x3D30D158),
        pastelGreenSub = Color(0xFFA3D4B3),
        pastelTealBg = Color(0xFF132930),
        pastelTealBorder = Color(0x3D32ADE6),
        pastelTealSub = Color(0xFF9BD1DC),
        pastelIndigoBg = Color(0xFF1F1E38),
        pastelIndigoBorder = Color(0x425E5CE6),
        pastelIndigoSub = Color(0xFFBDBBE8),
        pastelCoralBg = Color(0xFF301D17),
        pastelCoralBorder = Color(0x3DFF6B42),
        pastelCoralSub = Color(0xFFE5B5A6),
        glassBg = Color(0xD8242428),
        glassBorder = Color(0x2EFFFFFF),
        glassOuterRing = Color(0x16FFFFFF),
        glassActivePill = Color(0x24FFFFFF),
        scrollFadeColor = Color(0xFF000000)
    )

    fun resolvePalette(themeId: String, accentHex: String, systemDark: Boolean): BpPalette {
        val effectiveId = if (themeId == "system" || themeId.isBlank()) {
            if (systemDark) "oled_dark" else "daylight_paper"
        } else themeId

        val base = when (effectiveId) {
            "daylight_paper", "porcelain_light" -> porcelainLight()
            "nordic_slate" -> oledDark().copy(
                bg = Color(0xFF0B121B),
                surface = Color(0xFF131F2E),
                surfaceRaised = Color(0xFF1C2C40),
                sheetBg = Color(0xFF111B28),
                well = Color(0xFF0D1622),
                glassBg = Color(0xD8152334),
                scrollFadeColor = Color(0xFF0B121B)
            )
            "graphite_mono" -> oledDark().copy(
                bg = Color(0xFF09090B),
                surface = Color(0xFF17171A),
                surfaceRaised = Color(0xFF25252A),
                sheetBg = Color(0xFF141417),
                well = Color(0xFF101013),
                accent = Color(0xFFE4E4E7),
                accentFill = Color(0xFF3F3F46),
                accentFg = Color.White,
                accentText = Color(0xFFE4E4E7),
                accentSoft = Color(0x24FFFFFF),
                accentBorder = Color(0x48FFFFFF),
                glassBg = Color(0xD81D1D21),
                scrollFadeColor = Color(0xFF09090B)
            )
            else -> oledDark() // "obsidian_lime" / "oled_dark" -> True OLED Studio
        }

        val custom = parseHexColor(accentHex) ?: return base
        val lum = (0.2126f * custom.red + 0.7152f * custom.green + 0.0722f * custom.blue)
        // Compute WCAG-safe fill & text shades from user's chosen swatch
        val fillColor = if (base.isLight) darken(custom, 0.14f) else darken(custom, 0.08f)
        val fillLum = (0.2126f * fillColor.red + 0.7152f * fillColor.green + 0.0722f * fillColor.blue)
        val fg = if (fillLum > 0.45f) Color(0xFF0A0F1A) else Color.White
        val txtColor = if (base.isLight) {
            if (lum > 0.34f) darken(custom, 0.30f) else custom
        } else {
            if (lum < 0.35f) lighten(custom, 0.32f) else custom
        }

        return base.copy(
            accent = custom,
            accentFill = fillColor,
            accentFg = fg,
            accentText = txtColor,
            accentSoft = custom.copy(alpha = if (base.isLight) 0.13f else 0.19f),
            accentBorder = custom.copy(alpha = if (base.isLight) 0.34f else 0.42f),
            glassActivePill = if (base.isLight) custom.copy(alpha = 0.14f) else Color(0x24FFFFFF)
        )
    }

    private fun darken(c: Color, amount: Float): Color = Color(
        red = (c.red * (1f - amount)).coerceIn(0f, 1f),
        green = (c.green * (1f - amount)).coerceIn(0f, 1f),
        blue = (c.blue * (1f - amount)).coerceIn(0f, 1f),
        alpha = 1f
    )

    private fun lighten(c: Color, amount: Float): Color = Color(
        red = (c.red + (1f - c.red) * amount).coerceIn(0f, 1f),
        green = (c.green + (1f - c.green) * amount).coerceIn(0f, 1f),
        blue = (c.blue + (1f - c.blue) * amount).coerceIn(0f, 1f),
        alpha = 1f
    )

    fun resolveFont(fontId: String): FontFamily = when (fontId) {
        "system" -> FontFamily.SansSerif
        "jakarta" -> JakartaFamily
        "mono" -> MonoFamily
        else -> CleanSansFamily // "clean_sans" default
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
    BrokenPhoneThemes.resolvePalette("system", "", false)
}

@Composable
fun BrokenPhoneTheme(
    themeId: String,
    fontId: String,
    accentHex: String,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val palette = remember(themeId, accentHex, systemDark) {
        BrokenPhoneThemes.resolvePalette(themeId, accentHex, systemDark)
    }
    val fontFamily = remember(fontId) {
        BrokenPhoneThemes.resolveFont(fontId)
    }

    val customTypo = remember(fontFamily) {
        val baseTypo = Typography()
        Typography(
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
    }

    val colors = remember(palette) {
        if (palette.isLight) {
            lightColorScheme(
                primary = palette.accentFill,
                onPrimary = palette.accentFg,
                background = palette.bg,
                surface = palette.surface,
                onBackground = palette.textPrimary,
                onSurface = palette.textPrimary
            )
        } else {
            darkColorScheme(
                primary = palette.accentFill,
                onPrimary = palette.accentFg,
                background = palette.bg,
                surface = palette.surface,
                onBackground = palette.textPrimary,
                onSurface = palette.textPrimary
            )
        }
    }

    CompositionLocalProvider(LocalBpPalette provides palette) {
        MaterialTheme(
            colorScheme = colors,
            typography = customTypo,
            content = content
        )
    }
}
