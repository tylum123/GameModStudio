package com.gamemodstudio.core.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Obsidian Dark Studio palette designed for long translation & modding sessions on mobile.
 */
object StudioPalette {
    val CanvasDeep = Color(0xFF0B0E14)
    val SurfaceElevated = Color(0xFF121722)
    val SurfaceCard = Color(0xFF181F2E)
    val SurfaceCardHover = Color(0xFF20293C)
    val BorderSubtle = Color(0xFF273147)
    val BorderStrong = Color(0xFF394766)

    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)

    val AccentIndigo = Color(0xFF6366F1)
    val AccentIndigoSoft = Color(0x266366F1)
    val AccentCyan = Color(0xFF22D3EE)
    val AccentCyanSoft = Color(0x2422D3EE)
    val AccentViolet = Color(0xFFA78BFA)
    val AccentVioletSoft = Color(0x26A78BFA)

    val StatusSuccess = Color(0xFF10B981)
    val StatusSuccessSoft = Color(0x2410B981)
    val StatusWarning = Color(0xFFF59E0B)
    val StatusWarningSoft = Color(0x26F59E0B)
    val StatusDanger = Color(0xFFF43F5E)
    val StatusDangerSoft = Color(0x26F43F5E)
}

@Immutable
data class StudioSemanticColors(
    val cardBackground: Color = StudioPalette.SurfaceCard,
    val cardBorder: Color = StudioPalette.BorderSubtle,
    val mutedText: Color = StudioPalette.TextMuted,
    val controlCodeBg: Color = StudioPalette.AccentCyanSoft,
    val controlCodeFg: Color = StudioPalette.AccentCyan,
    val aiBadgeBg: Color = StudioPalette.AccentVioletSoft,
    val aiBadgeFg: Color = StudioPalette.AccentViolet,
    val reviewedBg: Color = StudioPalette.StatusSuccessSoft,
    val reviewedFg: Color = StudioPalette.StatusSuccess,
    val moddedBg: Color = StudioPalette.StatusWarningSoft,
    val moddedFg: Color = StudioPalette.StatusWarning,
    val dangerBg: Color = StudioPalette.StatusDangerSoft,
    val dangerFg: Color = StudioPalette.StatusDanger
)

val LocalStudioColors = staticCompositionLocalOf { StudioSemanticColors() }

private val ObsidianColorScheme = darkColorScheme(
    primary = StudioPalette.AccentIndigo,
    onPrimary = Color.White,
    primaryContainer = StudioPalette.AccentIndigoSoft,
    onPrimaryContainer = Color(0xFFC7D2FE),
    secondary = StudioPalette.AccentCyan,
    onSecondary = StudioPalette.CanvasDeep,
    secondaryContainer = StudioPalette.AccentCyanSoft,
    onSecondaryContainer = StudioPalette.AccentCyan,
    tertiary = StudioPalette.AccentViolet,
    background = StudioPalette.CanvasDeep,
    onBackground = StudioPalette.TextPrimary,
    surface = StudioPalette.SurfaceElevated,
    onSurface = StudioPalette.TextPrimary,
    surfaceVariant = StudioPalette.SurfaceCard,
    onSurfaceVariant = StudioPalette.TextSecondary,
    outline = StudioPalette.BorderStrong,
    outlineVariant = StudioPalette.BorderSubtle,
    error = StudioPalette.StatusDanger,
    onError = Color.White
)

val StudioTypography = Typography(
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

@Composable
fun GameModStudioTheme(
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(LocalStudioColors provides StudioSemanticColors()) {
        MaterialTheme(
            colorScheme = ObsidianColorScheme,
            typography = StudioTypography,
            content = content
        )
    }
}

object StudioTheme {
    val colors: StudioSemanticColors
        @Composable get() = LocalStudioColors.current
}
