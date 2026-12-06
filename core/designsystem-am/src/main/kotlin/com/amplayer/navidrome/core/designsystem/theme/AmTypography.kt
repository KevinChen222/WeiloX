package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import ui.feice.mochi.theme.MochiTextStyles
import ui.feice.mochi.theme.defaultTextStyles

/**
 * Default font family used when no custom user font is active (`FontFamily.Default` resolves to
 * Android's system sans-serif family and preserves system-level fallback chains).
 */
val DefaultAmFontFamily: FontFamily = FontFamily.Default

/**
 * 11-step Apple Music typography ramp aligned with `APPLE_MUSIC_UI_SPEC.md` §1.3.
 */
@Immutable
data class AmTypography(
    val largeTitle: TextStyle = TextStyle(
        fontFamily = DefaultAmFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 34.sp,
        lineHeight = 41.sp,
        letterSpacing = (-0.4).sp,
    ),
    val navInlineTitle: TextStyle = TextStyle(
        fontFamily = DefaultAmFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.2).sp,
    ),
    val title1: TextStyle = TextStyle(
        fontFamily = DefaultAmFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.3).sp,
    ),
    val title2: TextStyle = TextStyle(
        fontFamily = DefaultAmFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.25).sp,
    ),
    val title3: TextStyle = TextStyle(
        fontFamily = DefaultAmFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.2).sp,
    ),
    val headline: TextStyle = TextStyle(
        fontFamily = DefaultAmFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.2).sp,
    ),
    val body: TextStyle = TextStyle(
        fontFamily = DefaultAmFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 21.sp,
        letterSpacing = (-0.15).sp,
    ),
    val subhead: TextStyle = TextStyle(
        fontFamily = DefaultAmFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 19.sp,
        letterSpacing = (-0.1).sp,
    ),
    val caption1: TextStyle = TextStyle(
        fontFamily = DefaultAmFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.sp,
    ),
    val badgeMicro: TextStyle = TextStyle(
        fontFamily = DefaultAmFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.45.sp,
    ),
    val lyricsMain: TextStyle = TextStyle(
        fontFamily = DefaultAmFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.2).sp,
    ),
) {
    /**
     * Returns a copy of this typography ramp with [fontFamily] applied across all 11 styles,
     * preserving weights, sizes, line heights, letter spacing, and font feature settings.
     */
    fun withFontFamily(fontFamily: FontFamily): AmTypography = copy(
        largeTitle = largeTitle.copy(fontFamily = fontFamily),
        navInlineTitle = navInlineTitle.copy(fontFamily = fontFamily),
        title1 = title1.copy(fontFamily = fontFamily),
        title2 = title2.copy(fontFamily = fontFamily),
        title3 = title3.copy(fontFamily = fontFamily),
        headline = headline.copy(fontFamily = fontFamily),
        body = body.copy(fontFamily = fontFamily),
        subhead = subhead.copy(fontFamily = fontFamily),
        caption1 = caption1.copy(fontFamily = fontFamily),
        badgeMicro = badgeMicro.copy(fontFamily = fontFamily),
        lyricsMain = lyricsMain.copy(fontFamily = fontFamily),
    )
}

val DefaultAmTypography: AmTypography = AmTypography()

/**
 * Builds the 11-step Apple Music typography ramp using [fontFamily], defaulting to
 * [FontFamily.Default] (system default) when no custom font is supplied.
 */
fun createAmTypography(
    fontFamily: FontFamily = DefaultAmFontFamily,
): AmTypography = if (fontFamily == DefaultAmFontFamily) {
    DefaultAmTypography
} else {
    DefaultAmTypography.withFontFamily(fontFamily)
}

/**
 * Enables tabular lining numerals (`fontFeatureSettings = "tnum"`) so live playback timers,
 * remaining countdowns, and track indices never jitter horizontally when digits change.
 */
val TextStyle.tabularNumbers: TextStyle
    get() = copy(fontFeatureSettings = "tnum")

/**
 * Bridges this [AmTypography]'s active [FontFamily] (from [LocalAmCustomFontFamily]) across all
 * 20 slots of [MochiTextStyles] so Mochi components seamlessly inherit user-selected custom fonts
 * while returning the shared [defaultTextStyles] singleton when [FontFamily.Default] is active.
 */
fun AmTypography.toMochiTextStyles(): MochiTextStyles {
    val activeFamily = largeTitle.fontFamily ?: DefaultAmFontFamily
    val base = defaultTextStyles()
    if (activeFamily == DefaultAmFontFamily) return base
    return base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = activeFamily),
        displayMedium = base.displayMedium.copy(fontFamily = activeFamily),
        displaySmall = base.displaySmall.copy(fontFamily = activeFamily),
        headlineLarge = base.headlineLarge.copy(fontFamily = activeFamily),
        headlineMedium = base.headlineMedium.copy(fontFamily = activeFamily),
        headlineSmall = base.headlineSmall.copy(fontFamily = activeFamily),
        titleLarge = base.titleLarge.copy(fontFamily = activeFamily),
        titleMedium = base.titleMedium.copy(fontFamily = activeFamily),
        titleSmall = base.titleSmall.copy(fontFamily = activeFamily),
        bodyLarge = base.bodyLarge.copy(fontFamily = activeFamily),
        bodyMedium = base.bodyMedium.copy(fontFamily = activeFamily),
        bodySmall = base.bodySmall.copy(fontFamily = activeFamily),
        labelLarge = base.labelLarge.copy(fontFamily = activeFamily),
        labelMedium = base.labelMedium.copy(fontFamily = activeFamily),
        labelSmall = base.labelSmall.copy(fontFamily = activeFamily),
        largeTitle = base.largeTitle.copy(fontFamily = activeFamily),
        navTitle = base.navTitle.copy(fontFamily = activeFamily),
        body = base.body.copy(fontFamily = activeFamily),
        subhead = base.subhead.copy(fontFamily = activeFamily),
        footnote = base.footnote.copy(fontFamily = activeFamily),
    )
}
