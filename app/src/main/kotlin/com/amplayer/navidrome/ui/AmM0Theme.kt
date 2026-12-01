package com.amplayer.navidrome.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Immutable
data class AmM0Colors(
    val isDark: Boolean,
    val brandPrimary: Color,
    val brandContainer: Color,
    val bgCanvas: Color,
    val bgGrouped: Color,
    val surfaceCard: Color,
    val surfaceElevated: Color,
    val labelPrimary: Color,
    val labelSecondary: Color,
    val labelTertiary: Color,
    val separatorHairline: Color,
    val cardBorder: Color,
)

private val LightAmColors = AmM0Colors(
    isDark = false,
    brandPrimary = Color(0xFFFA233B),
    brandContainer = Color(0x1FFA233B),
    bgCanvas = Color(0xFFFFFFFF),
    bgGrouped = Color(0xFFF2F2F7),
    surfaceCard = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFF2F2F7),
    labelPrimary = Color(0xFF000000),
    labelSecondary = Color(0x993C3C43),
    labelTertiary = Color(0x4D3C3C43),
    separatorHairline = Color(0x4A3C3C43),
    cardBorder = Color(0x14000000),
)

private val DarkAmColors = AmM0Colors(
    isDark = true,
    brandPrimary = Color(0xFFFB5C74),
    brandContainer = Color(0x29FB5C74),
    bgCanvas = Color(0xFF000000),
    bgGrouped = Color(0xFF000000),
    surfaceCard = Color(0xFF1C1C1E),
    surfaceElevated = Color(0xFF2C2C2E),
    labelPrimary = Color(0xFFFFFFFF),
    labelSecondary = Color(0x99EBEBF5),
    labelTertiary = Color(0x4DEBEBF5),
    separatorHairline = Color(0x99545458),
    cardBorder = Color(0x1FFFFFFF),
)

val LocalAmM0Colors = staticCompositionLocalOf { LightAmColors }

private val AmTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 34.sp,
        lineHeight = 41.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.25).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 17.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (-0.15).sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (-0.1).sp,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.sp,
    ),
    labelSmall = TextStyle(
        fontSize = 10.sp,
        lineHeight = 13.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.45.sp,
    ),
)

@Composable
fun AmM0Theme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    customFontFamily: FontFamily? = null,
    content: @Composable () -> Unit,
) {
    val amColors = if (darkTheme) DarkAmColors else LightAmColors
    val resolvedTypography = remember(customFontFamily) {
        if (customFontFamily == null) {
            AmTypography
        } else {
            AmTypography.copy(
                displayLarge = AmTypography.displayLarge.copy(fontFamily = customFontFamily),
                displayMedium = AmTypography.displayMedium.copy(fontFamily = customFontFamily),
                displaySmall = AmTypography.displaySmall.copy(fontFamily = customFontFamily),
                headlineLarge = AmTypography.headlineLarge.copy(fontFamily = customFontFamily),
                headlineMedium = AmTypography.headlineMedium.copy(fontFamily = customFontFamily),
                headlineSmall = AmTypography.headlineSmall.copy(fontFamily = customFontFamily),
                titleLarge = AmTypography.titleLarge.copy(fontFamily = customFontFamily),
                titleMedium = AmTypography.titleMedium.copy(fontFamily = customFontFamily),
                titleSmall = AmTypography.titleSmall.copy(fontFamily = customFontFamily),
                bodyLarge = AmTypography.bodyLarge.copy(fontFamily = customFontFamily),
                bodyMedium = AmTypography.bodyMedium.copy(fontFamily = customFontFamily),
                bodySmall = AmTypography.bodySmall.copy(fontFamily = customFontFamily),
                labelLarge = AmTypography.labelLarge.copy(fontFamily = customFontFamily),
                labelMedium = AmTypography.labelMedium.copy(fontFamily = customFontFamily),
                labelSmall = AmTypography.labelSmall.copy(fontFamily = customFontFamily),
            )
        }
    }
    val m3Scheme = if (darkTheme) {
        darkColorScheme(
            primary = amColors.brandPrimary,
            onPrimary = Color.White,
            primaryContainer = amColors.brandContainer,
            onPrimaryContainer = amColors.brandPrimary,
            background = amColors.bgCanvas,
            onBackground = amColors.labelPrimary,
            surface = amColors.surfaceCard,
            onSurface = amColors.labelPrimary,
            surfaceVariant = amColors.surfaceElevated,
            onSurfaceVariant = amColors.labelSecondary,
            outline = amColors.separatorHairline,
        )
    } else {
        lightColorScheme(
            primary = amColors.brandPrimary,
            onPrimary = Color.White,
            primaryContainer = amColors.brandContainer,
            onPrimaryContainer = amColors.brandPrimary,
            background = amColors.bgGrouped,
            onBackground = amColors.labelPrimary,
            surface = amColors.surfaceCard,
            onSurface = amColors.labelPrimary,
            surfaceVariant = amColors.surfaceElevated,
            onSurfaceVariant = amColors.labelSecondary,
            outline = amColors.separatorHairline,
        )
    }

    CompositionLocalProvider(LocalAmM0Colors provides amColors) {
        MaterialTheme(
            colorScheme = m3Scheme,
            typography = resolvedTypography,
            content = content,
        )
    }
}
