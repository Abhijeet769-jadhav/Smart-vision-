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

private val SmartVisionTypography = Typography(
    headlineMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 32.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 21.sp, lineHeight = 27.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 23.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp)
)

@Composable
fun SmartVisionTheme(content: @Composable () -> Unit) {
    val colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors
    MaterialTheme(
        colorScheme = colorScheme,
        typography = SmartVisionTypography,
        content = content
    )
}
