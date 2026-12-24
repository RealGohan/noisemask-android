package com.noisemask.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object QuietMaskColors {
    val Background = Color(0xFF0B1016)
    val Surface = Color(0xFF131B24)
    val SurfaceVariant = Color(0xFF1C2633)
    val SurfaceElevated = Color(0xFF222E3D)
    val Outline = Color(0xFF2E3D4F)

    val TealPrimary = Color(0xFF52D1C6)
    val TealContainer = Color(0xFF133A38)
    val OnTeal = Color(0xFF05201E)

    val BlueSecondary = Color(0xFF7FA8FF)
    val BlueContainer = Color(0xFF1C2B47)

    val AmberWarning = Color(0xFFF5B14C)
    val AmberContainer = Color(0xFF2B2112)
    val AmberBorder = Color(0xFF70501D)
    val OnAmberContainer = Color(0xFFFFDC9E)

    val CoralStop = Color(0xFFF27D7D)
    val CoralContainer = Color(0xFF3A1D20)
    val OnCoralContainer = Color(0xFFFFCBCB)

    val TextPrimary = Color(0xFFE8EEF5)
    val TextSecondary = Color(0xFF9BAABA)
}

private val QuietMaskDarkScheme = darkColorScheme(
    primary = QuietMaskColors.TealPrimary,
    onPrimary = QuietMaskColors.OnTeal,
    primaryContainer = QuietMaskColors.TealContainer,
    onPrimaryContainer = QuietMaskColors.TealPrimary,
    secondary = QuietMaskColors.BlueSecondary,
    onSecondary = Color(0xFF0B1A33),
    secondaryContainer = QuietMaskColors.BlueContainer,
    onSecondaryContainer = QuietMaskColors.TextPrimary,
    tertiary = QuietMaskColors.AmberWarning,
    background = QuietMaskColors.Background,
    onBackground = QuietMaskColors.TextPrimary,
    surface = QuietMaskColors.Surface,
    onSurface = QuietMaskColors.TextPrimary,
    surfaceVariant = QuietMaskColors.SurfaceVariant,
    onSurfaceVariant = QuietMaskColors.TextSecondary,
    outline = QuietMaskColors.Outline,
    error = QuietMaskColors.CoralStop,
    errorContainer = QuietMaskColors.CoralContainer,
    onErrorContainer = QuietMaskColors.OnCoralContainer
)

private val QuietMaskTypography = Typography(
    titleLarge = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium
    )
)

@Composable
fun QuietMaskTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = QuietMaskDarkScheme,
        typography = QuietMaskTypography,
        content = content
    )
}
