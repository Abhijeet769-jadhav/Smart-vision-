package com.smartvision.app.presentation.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.smartvision.app.core.config.AppThemeMode

private val LightColors = lightColorScheme(
    primary = SmartVisionColors.Primary,
    onPrimary = Color.White,
    primaryContainer = SmartVisionColors.PrimaryContainer,
    onPrimaryContainer = SmartVisionColors.Primary,
    secondary = SmartVisionColors.Secondary,
    onSecondary = Color.White,
    secondaryContainer = SmartVisionColors.SecondaryContainer,
    onSecondaryContainer = SmartVisionColors.Primary,
    tertiary = SmartVisionColors.Accent,
    onTertiary = Color.White,
    tertiaryContainer = SmartVisionColors.AccentContainer,
    background = SmartVisionColors.LightBackground,
    onBackground = SmartVisionColors.LightOnSurface,
    surface = SmartVisionColors.LightSurface,
    onSurface = SmartVisionColors.LightOnSurface,
    surfaceVariant = SmartVisionColors.LightSurfaceVariant,
    onSurfaceVariant = SmartVisionColors.LightOnSurfaceVariant,
    error = SmartVisionColors.Critical,
    onError = Color.White
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF93C5FD),
    onPrimary = Color(0xFF0B1F33),
    primaryContainer = Color(0xFF1E3A5F),
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = Color(0xFF60A5FA),
    onSecondary = Color(0xFF0F172A),
    secondaryContainer = Color(0xFF1E3A8A),
    onSecondaryContainer = Color(0xFFDBEAFE),
    tertiary = Color(0xFF2DD4BF),
    onTertiary = Color(0xFF042F2E),
    background = SmartVisionColors.DarkBackground,
    onBackground = SmartVisionColors.DarkOnSurface,
    surface = SmartVisionColors.DarkSurface,
    onSurface = SmartVisionColors.DarkOnSurface,
    surfaceVariant = SmartVisionColors.DarkSurfaceVariant,
    onSurfaceVariant = SmartVisionColors.DarkOnSurfaceVariant,
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A)
)

private val HighContrastLightColors = LightColors.copy(
    primary = Color(0xFF000000),
    onPrimary = Color.White,
    background = Color.White,
    surface = Color.White,
    surfaceVariant = Color(0xFFE5E7EB),
    onBackground = Color.Black,
    onSurface = Color.Black,
    onSurfaceVariant = Color(0xFF111827)
)

private val HighContrastDarkColors = DarkColors.copy(
    primary = Color(0xFFFFFF00),
    onPrimary = Color.Black,
    background = Color.Black,
    surface = Color(0xFF0A0A0A),
    surfaceVariant = Color(0xFF1F2937),
    onBackground = Color.White,
    onSurface = Color.White,
    onSurfaceVariant = Color(0xFFF3F4F6)
)

fun smartVisionTypography(largeMode: Boolean): Typography {
    val scale = if (largeMode) 1.2f else 1.0f
    return Typography(
        headlineMedium = TextStyle(
            fontWeight = FontWeight.Bold,
            fontSize = (26 * scale).sp,
            lineHeight = (32 * scale).sp
        ),
        titleLarge = TextStyle(
            fontWeight = FontWeight.Bold,
            fontSize = (21 * scale).sp,
            lineHeight = (27 * scale).sp
        ),
        titleMedium = TextStyle(
            fontWeight = FontWeight.SemiBold,
            fontSize = (17 * scale).sp,
            lineHeight = (23 * scale).sp
        ),
        bodyLarge = TextStyle(
            fontWeight = FontWeight.Normal,
            fontSize = (16 * scale).sp,
            lineHeight = (22 * scale).sp
        ),
        bodyMedium = TextStyle(
            fontWeight = FontWeight.Normal,
            fontSize = (14 * scale).sp,
            lineHeight = (20 * scale).sp
        ),
        labelLarge = TextStyle(
            fontWeight = FontWeight.SemiBold,
            fontSize = (15 * scale).sp,
            lineHeight = (20 * scale).sp
        )
    )
}

@Composable
fun SmartVisionTheme(
    themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    highContrast: Boolean = false,
    largeTypography: Boolean = false,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    }

    val colorScheme = when {
        highContrast && isDark -> HighContrastDarkColors
        highContrast && !isDark -> HighContrastLightColors
        isDark -> DarkColors
        else -> LightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = smartVisionTypography(largeTypography),
        content = content
    )
}
