package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Theme-invariant immersive solid backdrop palette extracted exclusively for Album Detail screens.
 *
 * Unlike Now Playing's theme-aware multi-color fluid gradient, the Album Detail backdrop is driven
 * purely by the album artwork's outer surround ground color (e.g., pure white for white-ground
 * covers, soft matcha yellow-green for pastel-green borders, deep charcoal for dark covers) so the
 * cover blends seamlessly into a single solid canvas across Light, Dark, and OLED app themes.
 *
 * - [backgroundColor]: single solid canvas color (no gradient).
 * - [isLightBackdrop]: true when dark ink (`#0A0A0C`) achieves higher WCAG contrast than white ink
 *   (and guarantees >= 5.0:1 contrast for the chosen foreground polarity).
 * - [tone]: CIE L* perceptual lightness in `[0f, 100f]` of [backgroundColor].
 */
@Immutable
data class AlbumBackdropPalette(
    val coverArtId: String,
    val backgroundColor: Color,
    val isLightBackdrop: Boolean,
    val isAchromatic: Boolean,
    val tone: Float,
    val accentColorLight: Color = AmLightColors.brandPrimary,
    val accentColorDark: Color = AmDarkColors.brandPrimary,
) {
    fun accentColor(isDark: Boolean): Color =
        if (isDark) accentColorDark else accentColorLight

    fun toLiquidGlassPalette(): LiquidGlassPalette = LiquidGlassPalette(
        anchorColor = backgroundColor,
        accentColorLight = accentColorLight,
        accentColorDark = accentColorDark,
        isAchromatic = isAchromatic,
    )

    companion object {
        val Default: AlbumBackdropPalette = AlbumBackdropPalette(
            coverArtId = "default_album",
            backgroundColor = Color(0xFF1F1D24),
            isLightBackdrop = false,
            isAchromatic = true,
            tone = 12.2f,
        )

        /**
         * Derives a safe [AlbumBackdropPalette] from an arbitrary solid fallback [color].
         */
        fun fromFallbackColor(
            coverArtId: String,
            color: Color,
            accentColorLight: Color = AmLightColors.brandPrimary,
            accentColorDark: Color = AmDarkColors.brandPrimary,
        ): AlbumBackdropPalette {
            val hct = HctColorMath.argbToHct(color.toArgb())
            val isLight = ArtworkPaletteExtractor.isLightAlbumBackdrop(
                backgroundColor = color,
                tone = hct.tone,
            )
            return AlbumBackdropPalette(
                coverArtId = coverArtId,
                backgroundColor = color,
                isLightBackdrop = isLight,
                isAchromatic = hct.chroma < ArtworkPaletteExtractor.ALBUM_ACHROMATIC_CHROMA_THRESHOLD,
                tone = hct.tone.toFloat(),
                accentColorLight = accentColorLight,
                accentColorDark = accentColorDark,
            )
        }
    }
}

/**
 * Theme-invariant full-bleed solid backdrop palette extracted exclusively for Artist Detail
 * screens.
 *
 * Weighted toward the lower portrait band and outer studio surround so the full-bleed artist hero
 * gradient melts seamlessly into the scrollable page canvas below, with perceptual lightness
 * clamped into a muted editorial low-mid band (`L* in [18.0, 39.8]`) that guarantees crisp white
 * foreground typography (`WCAG >= 6.3:1` on canvas, `>= 4.6:1` inside `+12%` translucent cards)
 * identically across Light, Dark, and OLED modes.
 */
@Immutable
data class ArtistBackdropPalette(
    val artworkKey: String,
    val backgroundColor: Color,
    val isAchromatic: Boolean,
    val tone: Float,
    val accentColorDark: Color = AmDarkColors.brandPrimary,
) {
    fun toLiquidGlassPalette(): LiquidGlassPalette = LiquidGlassPalette(
        anchorColor = backgroundColor,
        accentColorLight = accentColorDark,
        accentColorDark = accentColorDark,
        isAchromatic = isAchromatic,
    )

    fun toArtworkPalette(): ArtworkPalette = ArtworkPalette(
        coverArtId = artworkKey,
        fluidAnchors = persistentListOf(
            backgroundColor,
            backgroundColor,
            backgroundColor,
            backgroundColor,
        ),
        artworkShadowColor = backgroundColor,
        detailAccentColorLight = accentColorDark,
        detailAccentColorDark = accentColorDark,
        isAchromatic = isAchromatic,
        isOledMode = false,
        isDarkTheme = true,
    )

    companion object {
        /** Neutral dark editorial slate shown during cold decode before portrait pixels arrive. */
        val Default: ArtistBackdropPalette = ArtistBackdropPalette(
            artworkKey = "default_artist",
            backgroundColor = Color(0xFF2C2F36),
            isAchromatic = true,
            tone = 19.8f,
        )

        private val DETERMINISTIC_FALLBACK_HUES: DoubleArray = doubleArrayOf(
            138.0,
            214.0,
            258.0,
            28.0,
            188.0,
            340.0,
            92.0,
            234.0,
        )

        /**
         * Returns a deterministic, harmonious low-chroma dark editorial backdrop for artists that
         * have neither a custom photo nor server/album artwork, invariant across theme modes.
         */
        fun deterministicFallback(artistKey: String?): ArtistBackdropPalette {
            if (artistKey.isNullOrBlank()) return Default
            var hash = 2166136261L
            for (ch in artistKey) {
                hash = (hash xor ch.code.toLong()) * 16777619L
            }
            val bucket = ((hash ushr 1) % DETERMINISTIC_FALLBACK_HUES.size.toLong()).toInt()
            val hue = DETERMINISTIC_FALLBACK_HUES[bucket]
            val color = HctColorMath.hctToColor(
                hue = hue,
                chroma = 11.0,
                tone = 26.0,
            )
            val hct = HctColorMath.argbToHct(color.toArgb())
            return ArtistBackdropPalette(
                artworkKey = "fallback:$artistKey",
                backgroundColor = color,
                isAchromatic = false,
                tone = hct.tone.toFloat(),
            )
        }
    }
}

/**
 * Perceptual HCT-clamped palette extracted from a 64x64 cover art thumbnail for the Now Playing
 * multi-color fluid backdrop, plus an optional theme-invariant [albumBackdrop] snapshot for
 * zero-mismatch Album Zoom & Album Detail handoff.
 *
 * - [fluidAnchors]: 4 tone- and chroma-calibrated fluid mesh anchors per theme tier (Light/Dark/OLED),
 *   always preserving crisp white Now Playing control legibility:
 *   - Light mode (`isDarkTheme = false, isOledMode = false`): luminous dark-mid atmospheric tones
 *     `T in [30, 46.5]` (WCAG >= 5.0:1 vs `#FFFFFF`) with restrained editorial chroma.
 *   - Dark mode (`isDarkTheme = true, isOledMode = false`): rich atmospheric tones `T in [16.5, 33.5]`
 *     (WCAG >= 5.2:1 vs `#FFFFFF`) preserving vibrant hue pools under lyrics.
 *   - OLED mode (`isOledMode = true`): ultra-deep tones `T in [6, 19]`.
 * - [artworkShadowColor]: vivid ambient shadow color, or neutral cool black for monochrome covers.
 * - [detailAccentColorLight] / [detailAccentColorDark]: high-legibility accents, falling back to
 *   Apple Music brand red for monochrome covers.
 * - [albumBackdrop]: theme-invariant pure-solid album canvas extracted from the artwork surround.
 */
@Immutable
data class ArtworkPalette(
    val coverArtId: String,
    val fluidAnchors: ImmutableList<Color>,
    val artworkShadowColor: Color,
    val detailAccentColorLight: Color,
    val detailAccentColorDark: Color,
    val isAchromatic: Boolean,
    val isOledMode: Boolean,
    val fluidWeights: ImmutableList<Float> = DEFAULT_FLUID_WEIGHTS,
    val isDarkTheme: Boolean = true,
    val albumBackdrop: AlbumBackdropPalette? = null,
) {
    fun detailAccentColor(isDark: Boolean): Color =
        if (isDark) detailAccentColorDark else detailAccentColorLight

    companion object {
        val DEFAULT_FLUID_WEIGHTS: ImmutableList<Float> =
            persistentListOf(0.40f, 0.28f, 0.20f, 0.12f)

        val DefaultLight: ArtworkPalette = ArtworkPalette(
            coverArtId = "default_light",
            fluidAnchors = persistentListOf(
                Color(0xFF636A74),
                Color(0xFF5A626D),
                Color(0xFF515863),
                Color(0xFF474E59),
            ),
            artworkShadowColor = Color(0xFF1D1E22),
            detailAccentColorLight = AmLightColors.brandPrimary,
            detailAccentColorDark = AmDarkColors.brandPrimary,
            isAchromatic = true,
            isOledMode = false,
            fluidWeights = DEFAULT_FLUID_WEIGHTS,
            isDarkTheme = false,
            albumBackdrop = AlbumBackdropPalette.Default,
        )

        val DefaultStandard: ArtworkPalette = ArtworkPalette(
            coverArtId = "default",
            fluidAnchors = persistentListOf(
                Color(0xFF2B1D26),
                Color(0xFF1F1C2A),
                Color(0xFF332028),
                Color(0xFF1A1B24),
            ),
            artworkShadowColor = Color(0xFF1D1E22),
            detailAccentColorLight = AmLightColors.brandPrimary,
            detailAccentColorDark = AmDarkColors.brandPrimary,
            isAchromatic = true,
            isOledMode = false,
            fluidWeights = DEFAULT_FLUID_WEIGHTS,
            isDarkTheme = true,
            albumBackdrop = AlbumBackdropPalette.Default,
        )

        val DefaultOled: ArtworkPalette = ArtworkPalette(
            coverArtId = "default_oled",
            fluidAnchors = persistentListOf(
                Color(0xFF121016),
                Color(0xFF0E0E14),
                Color(0xFF17121A),
                Color(0xFF0B0B10),
            ),
            artworkShadowColor = Color(0xFF1D1E22),
            detailAccentColorLight = AmLightColors.brandPrimary,
            detailAccentColorDark = AmDarkColors.brandPrimary,
            isAchromatic = true,
            isOledMode = true,
            fluidWeights = DEFAULT_FLUID_WEIGHTS,
            isDarkTheme = true,
            albumBackdrop = AlbumBackdropPalette.Default,
        )

        fun defaultFor(isDarkTheme: Boolean, isOledMode: Boolean = false): ArtworkPalette = when {
            isOledMode -> DefaultOled
            isDarkTheme -> DefaultStandard
            else -> DefaultLight
        }
    }
}

/**
 * Projects this [ArtworkPalette] into a design-system-neutral [LiquidGlassPalette] consumed by
 * `:core:liquidglass`'s dynamic tint engine.
 */
fun ArtworkPalette.toLiquidGlassPalette(): LiquidGlassPalette = LiquidGlassPalette(
    anchorColor = fluidAnchors.firstOrNull() ?: artworkShadowColor,
    accentColorLight = detailAccentColorLight,
    accentColorDark = detailAccentColorDark,
    isAchromatic = isAchromatic,
)
