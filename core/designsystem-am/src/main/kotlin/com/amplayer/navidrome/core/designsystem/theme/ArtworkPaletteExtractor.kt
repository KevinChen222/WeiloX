package com.amplayer.navidrome.core.designsystem.theme

import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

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

/**
 * Perceptual HCT (Hue, Chroma, CIE L* Tone) representation used by [ArtworkPaletteExtractor].
 */
@Immutable
data class HctColor(
    val hue: Double,
    val chroma: Double,
    val tone: Double,
)

/**
 * Pure Kotlin perceptual color math (CIE L*a*b* / L*Ch / HCT Tone-preserving gamut solver) and
 * WCAG 2.1 contrast utilities with zero external heavy dependencies.
 */
object HctColorMath {
    private const val D65_X = 0.95047
    private const val D65_Y = 1.00000
    private const val D65_Z = 1.08883
    private const val LAB_EPSILON = 216.0 / 24389.0
    private const val LAB_KAPPA = 24389.0 / 27.0

    internal data class LabTriple(
        val lStar: Double,
        val aStar: Double,
        val bStar: Double,
    )

    internal fun rgbToLab(r255: Double, g255: Double, b255: Double): LabTriple {
        val r = srgbToLinear((r255 / 255.0).coerceIn(0.0, 1.0))
        val g = srgbToLinear((g255 / 255.0).coerceIn(0.0, 1.0))
        val b = srgbToLinear((b255 / 255.0).coerceIn(0.0, 1.0))

        val x = 0.4124564 * r + 0.3575761 * g + 0.1804375 * b
        val y = 0.2126729 * r + 0.7151522 * g + 0.0721750 * b
        val z = 0.0193339 * r + 0.1191920 * g + 0.9503041 * b

        val fx = labF(x / D65_X)
        val fy = labF(y / D65_Y)
        val fz = labF(z / D65_Z)

        val lStar = (116.0 * fy - 16.0).coerceIn(0.0, 100.0)
        val aStar = 500.0 * (fx - fy)
        val bStar = 200.0 * (fy - fz)
        return LabTriple(lStar = lStar, aStar = aStar, bStar = bStar)
    }

    fun argbToHct(argb: Int): HctColor {
        val lab = rgbToLab(
            r255 = ((argb ushr 16) and 0xFF).toDouble(),
            g255 = ((argb ushr 8) and 0xFF).toDouble(),
            b255 = (argb and 0xFF).toDouble(),
        )
        val chroma = sqrt(lab.aStar * lab.aStar + lab.bStar * lab.bStar)
        val rawHue = Math.toDegrees(atan2(lab.bStar, lab.aStar))
        val hue = normalizeHue(rawHue)
        return HctColor(hue = hue, chroma = chroma, tone = lab.lStar)
    }

    /**
     * Solves an sRGB ARGB color for exact CIE L* [tone] and [hue], clamping [chroma] into the
     * maximum in-gamut sRGB value via binary search so WCAG contrast targets are strictly honored.
     */
    fun hctToArgb(hue: Double, chroma: Double, tone: Double): Int {
        val clampedTone = tone.coerceIn(0.0, 100.0)
        if (clampedTone <= 0.05) return 0xFF000000.toInt()
        if (clampedTone >= 99.95) return 0xFFFFFFFF.toInt()

        val clampedChroma = chroma.coerceAtLeast(0.0)
        val normalizedHue = normalizeHue(hue)
        val hueRad = Math.toRadians(normalizedHue)
        val cosH = cos(hueRad)
        val sinH = sin(hueRad)

        val direct = lchToLinearRgbIfInGamut(clampedTone, clampedChroma, cosH, sinH)
        val rgb = if (direct != null) {
            direct
        } else {
            var lo = 0.0
            var hi = clampedChroma
            var best = lchToLinearRgbIfInGamut(clampedTone, 0.0, cosH, sinH)
                ?: doubleArrayOf(toneToLuminance(clampedTone), toneToLuminance(clampedTone), toneToLuminance(clampedTone))
            repeat(18) {
                val mid = (lo + hi) * 0.5
                val candidate = lchToLinearRgbIfInGamut(clampedTone, mid, cosH, sinH)
                if (candidate != null) {
                    best = candidate
                    lo = mid
                } else {
                    hi = mid
                }
            }
            best
        }

        val r = (linearToSrgb(rgb[0]).coerceIn(0.0, 1.0) * 255.0).roundToInt().coerceIn(0, 255)
        val g = (linearToSrgb(rgb[1]).coerceIn(0.0, 1.0) * 255.0).roundToInt().coerceIn(0, 255)
        val b = (linearToSrgb(rgb[2]).coerceIn(0.0, 1.0) * 255.0).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun hctToColor(hue: Double, chroma: Double, tone: Double): Color =
        Color(hctToArgb(hue = hue, chroma = chroma, tone = tone))

    fun relativeLuminance(argb: Int): Double {
        val r = srgbToLinear(((argb ushr 16) and 0xFF) / 255.0)
        val g = srgbToLinear(((argb ushr 8) and 0xFF) / 255.0)
        val b = srgbToLinear((argb and 0xFF) / 255.0)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun relativeLuminance(color: Color): Double = relativeLuminance(color.toArgb())

    /**
     * Computes WCAG 2.1 contrast ratio in `[1.0, 21.0]`.
     */
    fun contrastRatio(foregroundArgb: Int, backgroundArgb: Int): Double {
        val l1 = relativeLuminance(foregroundArgb)
        val l2 = relativeLuminance(backgroundArgb)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    fun contrastRatio(foreground: Color, background: Color): Double =
        contrastRatio(foreground.toArgb(), background.toArgb())

    fun normalizeHue(hue: Double): Double {
        val mod = hue % 360.0
        return if (mod < 0.0) mod + 360.0 else mod
    }

    fun hueDistance(h1: Double, h2: Double): Double {
        val diff = abs(normalizeHue(h1) - normalizeHue(h2))
        return if (diff > 180.0) 360.0 - diff else diff
    }

    /**
     * Interpolates along the shorter angular arc from [h1] toward [h2] by [fraction] in `[0, 1]`.
     */
    fun lerpHue(h1: Double, h2: Double, fraction: Double): Double {
        val a = normalizeHue(h1)
        val b = normalizeHue(h2)
        var delta = b - a
        if (delta > 180.0) delta -= 360.0
        if (delta < -180.0) delta += 360.0
        return normalizeHue(a + delta * fraction)
    }

    private fun toneToLuminance(tone: Double): Double =
        if (tone > 8.0) ((tone + 16.0) / 116.0).pow(3.0) else tone / LAB_KAPPA

    private fun lchToLinearRgbIfInGamut(
        lStar: Double,
        chroma: Double,
        cosH: Double,
        sinH: Double,
    ): DoubleArray? {
        val aStar = chroma * cosH
        val bStar = chroma * sinH
        val fy = (lStar + 16.0) / 116.0
        val fx = aStar / 500.0 + fy
        val fz = fy - bStar / 200.0

        val x = D65_X * labFInverse(fx)
        val y = D65_Y * toneToLuminance(lStar)
        val z = D65_Z * labFInverse(fz)

        val r = 3.2404542 * x - 1.5371385 * y - 0.4985314 * z
        val g = -0.9692660 * x + 1.8760108 * y + 0.0415560 * z
        val b = 0.0556434 * x - 0.2040259 * y + 1.0572252 * z

        val eps = 1e-5
        if (r < -eps || r > 1.0 + eps || g < -eps || g > 1.0 + eps || b < -eps || b > 1.0 + eps) {
            return null
        }
        return doubleArrayOf(r.coerceIn(0.0, 1.0), g.coerceIn(0.0, 1.0), b.coerceIn(0.0, 1.0))
    }

    private fun labF(t: Double): Double =
        if (t > LAB_EPSILON) cbrt(t) else (LAB_KAPPA * t + 16.0) / 116.0

    private fun labFInverse(f: Double): Double {
        val f3 = f * f * f
        return if (f3 > LAB_EPSILON) f3 else (116.0 * f - 16.0) / LAB_KAPPA
    }

    private fun srgbToLinear(c: Double): Double =
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun linearToSrgb(c: Double): Double =
        if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1.0 / 2.4) - 0.055
}

/**
 * Dual-pipeline perceptual palette extractor with strictly isolated in-memory LRU caches:
 *
 * 1. **Now Playing fluid pipeline** (`extractFromBitmap` / `extractFromPixels` / `getCached`):
 *    keyed by `player:<coverArtId>:<light|dark|oled>`, producing multi-color atmospheric gradients
 *    adapted to Light / Dark / OLED app themes with restrained chroma and guaranteed white-control
 *    contrast.
 * 2. **Album Detail solid pipeline** (`extractAlbumBackdropFromBitmap` / `extractAlbumBackdropFromPixels`
 *    / `getCachedAlbumBackdrop`): keyed strictly by `album:<coverArtId>` (theme-invariant!),
 *    weighting the artwork's outer surround ring so the cover seamlessly merges into a pure solid
 *    background across Light, Dark, and OLED modes.
 */
@Stable
class ArtworkPaletteExtractor(
    private val maxCacheEntries: Int = DEFAULT_CACHE_ENTRIES,
) {
    private val nowPlayingCacheLock = Any()
    private val nowPlayingCache =
        object : LinkedHashMap<String, ArtworkPalette>(maxCacheEntries, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, ArtworkPalette>?,
            ): Boolean = size > maxCacheEntries
        }

    private val albumBackdropCacheLock = Any()
    private val albumBackdropCache =
        object : LinkedHashMap<String, AlbumBackdropPalette>(maxCacheEntries, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, AlbumBackdropPalette>?,
            ): Boolean = size > maxCacheEntries
        }

    private val artistBackdropCacheLock = Any()
    private val artistBackdropCache =
        object : LinkedHashMap<String, ArtistBackdropPalette>(maxCacheEntries, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, ArtistBackdropPalette>?,
            ): Boolean = size > maxCacheEntries
        }

    fun getCached(
        coverArtId: String,
        isOledMode: Boolean = false,
        isDarkTheme: Boolean = true,
    ): ArtworkPalette? =
        synchronized(nowPlayingCacheLock) {
            nowPlayingCache[nowPlayingCacheKey(coverArtId, isDarkTheme = isDarkTheme, isOledMode = isOledMode)]
        }

    fun getCachedAlbumBackdrop(coverArtId: String): AlbumBackdropPalette? =
        synchronized(albumBackdropCacheLock) {
            albumBackdropCache[albumBackdropCacheKey(coverArtId)]
        }

    fun getCachedArtistBackdrop(artworkKey: String): ArtistBackdropPalette? =
        synchronized(artistBackdropCacheLock) {
            artistBackdropCache[artistBackdropCacheKey(artworkKey)]
        }

    fun clearAlbumBackdropCache() {
        synchronized(albumBackdropCacheLock) {
            albumBackdropCache.clear()
        }
    }

    fun clearArtistBackdropCache() {
        synchronized(artistBackdropCacheLock) {
            artistBackdropCache.clear()
        }
    }

    fun clearCache() {
        synchronized(nowPlayingCacheLock) {
            nowPlayingCache.clear()
        }
        synchronized(albumBackdropCacheLock) {
            albumBackdropCache.clear()
        }
        synchronized(artistBackdropCacheLock) {
            artistBackdropCache.clear()
        }
    }

    /**
     * Extracts a theme-aware Now Playing [ArtworkPalette] (plus an attached theme-invariant
     * [AlbumBackdropPalette] snapshot for zero-mismatch Album Zoom & Detail handoff) from an
     * Android [Bitmap]. Reads/writes only the Now Playing LRU cache.
     */
    fun extractFromBitmap(
        coverArtId: String,
        bitmap: Bitmap,
        isOledMode: Boolean = false,
        isDarkTheme: Boolean = true,
    ): ArtworkPalette {
        getCached(coverArtId, isOledMode = isOledMode, isDarkTheme = isDarkTheme)?.let { return it }

        val sampled = sampleBitmapPixels(bitmap)
            ?: return defaultPalette(isDarkTheme = isDarkTheme || isOledMode, isOledMode = isOledMode)
                .copy(coverArtId = coverArtId)

        return extractFromPixels(
            coverArtId = coverArtId,
            pixels = sampled.pixels,
            isOledMode = isOledMode,
            isDarkTheme = isDarkTheme,
            width = sampled.width,
            height = sampled.height,
        )
    }

    /**
     * Pure JVM Now Playing pixel extraction pipeline (quantize <= 32 clusters -> multi-color
     * atmospheric seed selection -> soft-knee chroma taming -> Light/Dark/OLED tone calibration).
     * Reads/writes only the Now Playing LRU cache (never touches [albumBackdropCache]).
     */
    fun extractFromPixels(
        coverArtId: String,
        pixels: IntArray,
        isOledMode: Boolean = false,
        isDarkTheme: Boolean = true,
        width: Int = inferSquareDimension(pixels.size),
        height: Int = inferHeight(pixels.size, width),
    ): ArtworkPalette {
        val key = nowPlayingCacheKey(coverArtId, isDarkTheme = isDarkTheme, isOledMode = isOledMode)
        synchronized(nowPlayingCacheLock) {
            nowPlayingCache[key]?.let { return it }
        }

        val computed = computeNowPlayingPalette(
            coverArtId = coverArtId,
            pixels = pixels,
            width = width,
            height = height,
            isDarkTheme = isDarkTheme,
            isOledMode = isOledMode,
        )

        synchronized(nowPlayingCacheLock) {
            nowPlayingCache[key] = computed
        }
        return computed
    }

    /**
     * Extracts a theme-invariant pure-solid [AlbumBackdropPalette] from an Android [Bitmap].
     * Reads/writes only the isolated Album Detail LRU cache (keyed solely by `coverArtId`).
     */
    fun extractAlbumBackdropFromBitmap(
        coverArtId: String,
        bitmap: Bitmap,
    ): AlbumBackdropPalette {
        getCachedAlbumBackdrop(coverArtId)?.let { return it }

        val sampled = sampleBitmapPixels(bitmap)
            ?: return AlbumBackdropPalette.Default.copy(coverArtId = coverArtId)

        return extractAlbumBackdropFromPixels(
            coverArtId = coverArtId,
            pixels = sampled.pixels,
            width = sampled.width,
            height = sampled.height,
        )
    }

    /**
     * Pure JVM Album Detail solid-backdrop extraction pipeline:
     * weights the artwork's outer surround ring heavily over the central subject, merges
     * perceptually close Lab clusters, preserves pure whites and pastel grounds untouched, softly
     * tames extreme fluorescent chroma, and enforces WCAG >= 5.0:1 foreground polarity.
     *
     * Theme-invariant: returns the exact same solid color regardless of Light / Dark / OLED mode.
     * Reads/writes only [albumBackdropCache] (never touches [nowPlayingCache]).
     */
    fun extractAlbumBackdropFromPixels(
        coverArtId: String,
        pixels: IntArray,
        width: Int = inferSquareDimension(pixels.size),
        height: Int = inferHeight(pixels.size, width),
    ): AlbumBackdropPalette {
        val key = albumBackdropCacheKey(coverArtId)
        synchronized(albumBackdropCacheLock) {
            albumBackdropCache[key]?.let { return it }
        }

        val computed = computeAlbumBackdropPalette(
            coverArtId = coverArtId,
            pixels = pixels,
            width = width,
            height = height,
        )

        synchronized(albumBackdropCacheLock) {
            albumBackdropCache[key] = computed
        }
        return computed
    }

    /**
     * Extracts a theme-invariant full-bleed [ArtistBackdropPalette] from an Android [Bitmap].
     * Reads/writes only the isolated Artist Detail LRU cache (keyed solely by `artworkKey`).
     */
    fun extractArtistBackdropFromBitmap(
        artworkKey: String,
        bitmap: Bitmap,
    ): ArtistBackdropPalette {
        getCachedArtistBackdrop(artworkKey)?.let { return it }

        val sampled = sampleBitmapPixels(bitmap)
            ?: return ArtistBackdropPalette.Default.copy(artworkKey = artworkKey)

        return extractArtistBackdropFromPixels(
            artworkKey = artworkKey,
            pixels = sampled.pixels,
            width = sampled.width,
            height = sampled.height,
        )
    }

    /**
     * Pure JVM Artist Detail full-bleed backdrop extraction pipeline:
     * weights the lower portrait band and side studio surround so the bottom portrait fade melts
     * seamlessly into the page canvas, tames extreme chroma softly, and clamps perceptual lightness
     * into `[18.0, 39.8]` for crisp white foreground legibility across Light / Dark / OLED modes.
     *
     * Strictly isolated from [nowPlayingCache] and [albumBackdropCache].
     */
    fun extractArtistBackdropFromPixels(
        artworkKey: String,
        pixels: IntArray,
        width: Int = inferSquareDimension(pixels.size),
        height: Int = inferHeight(pixels.size, width),
    ): ArtistBackdropPalette {
        val key = artistBackdropCacheKey(artworkKey)
        synchronized(artistBackdropCacheLock) {
            artistBackdropCache[key]?.let { return it }
        }

        val computed = computeArtistBackdropPalette(
            artworkKey = artworkKey,
            pixels = pixels,
            width = width,
            height = height,
        )

        synchronized(artistBackdropCacheLock) {
            artistBackdropCache[key] = computed
        }
        return computed
    }

    private fun sampleBitmapPixels(bitmap: Bitmap): SampledPixels? {
        val targetSize = TARGET_SAMPLE_SIZE
        val needsResize = bitmap.width > targetSize || bitmap.height > targetSize
        val needsSoftCopy = bitmap.config == Bitmap.Config.HARDWARE
        val working = when {
            needsSoftCopy -> {
                val soft = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                if (needsResize && soft != null) {
                    val scaled = Bitmap.createScaledBitmap(soft, targetSize, targetSize, true)
                    if (scaled !== soft) soft.recycle()
                    scaled
                } else {
                    soft ?: return null
                }
            }
            needsResize -> Bitmap.createScaledBitmap(bitmap, targetSize, targetSize, true)
            else -> bitmap
        }

        val w = working.width
        val h = working.height
        val pixels = IntArray(w * h)
        working.getPixels(pixels, 0, w, 0, 0, w, h)
        if (working !== bitmap) {
            working.recycle()
        }
        return SampledPixels(pixels = pixels, width = w, height = h)
    }

    /**
     * Theme-invariant Album Detail surround-weighted solid color extractor.
     */
    internal fun computeAlbumBackdropPalette(
        coverArtId: String,
        pixels: IntArray,
        width: Int,
        height: Int,
    ): AlbumBackdropPalette {
        if (pixels.isEmpty()) {
            return AlbumBackdropPalette.Default.copy(coverArtId = coverArtId)
        }

        val effectiveW = if (width > 0 && height > 0 && width * height == pixels.size) {
            width
        } else {
            inferSquareDimension(pixels.size)
        }
        val effectiveH = if (width > 0 && height > 0 && width * height == pixels.size) {
            height
        } else {
            inferHeight(pixels.size, effectiveW)
        }
        val halfW = (effectiveW - 1).coerceAtLeast(1) * 0.5
        val halfH = (effectiveH - 1).coerceAtLeast(1) * 0.5

        val binWeight = HashMap<Int, Double>(256)
        val binSumR = HashMap<Int, Double>(256)
        val binSumG = HashMap<Int, Double>(256)
        val binSumB = HashMap<Int, Double>(256)
        var totalWeight = 0.0

        for (idx in pixels.indices) {
            val argb = pixels[idx]
            val alpha = (argb ushr 24) and 0xFF
            if (alpha < 128) continue

            val x = idx % effectiveW
            val y = (idx / effectiveW).coerceAtMost(effectiveH - 1)
            val dx = min(x, effectiveW - 1 - x) / halfW
            val dy = min(y, effectiveH - 1 - y) / halfH
            val edgeDist = min(dx, dy).coerceIn(0.0, 1.0)
            val spatialWeight = when {
                edgeDist <= 0.04 -> ALBUM_OUTERMOST_RIM_WEIGHT
                edgeDist <= 0.24 -> ALBUM_SURROUND_RING_WEIGHT
                edgeDist <= 0.44 -> ALBUM_MID_RING_WEIGHT
                else -> ALBUM_CENTER_SUBJECT_WEIGHT
            }

            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            val bin = ((r ushr 3) shl 10) or ((g ushr 3) shl 5) or (b ushr 3)
            binWeight[bin] = (binWeight[bin] ?: 0.0) + spatialWeight
            binSumR[bin] = (binSumR[bin] ?: 0.0) + r * spatialWeight
            binSumG[bin] = (binSumG[bin] ?: 0.0) + g * spatialWeight
            binSumB[bin] = (binSumB[bin] ?: 0.0) + b * spatialWeight
            totalWeight += spatialWeight
        }

        if (totalWeight <= 1e-6) {
            return AlbumBackdropPalette.Default.copy(coverArtId = coverArtId)
        }

        val topBins = binWeight.entries
            .sortedByDescending { it.value }
            .take(ALBUM_MAX_QUANTIZED_BINS)
            .map { (bin, w) ->
                val avgR = (binSumR[bin]!! / w).coerceIn(0.0, 255.0)
                val avgG = (binSumG[bin]!! / w).coerceIn(0.0, 255.0)
                val avgB = (binSumB[bin]!! / w).coerceIn(0.0, 255.0)
                val lab = HctColorMath.rgbToLab(avgR, avgG, avgB)
                MutableLabCluster(
                    weight = w,
                    lStar = lab.lStar,
                    aStar = lab.aStar,
                    bStar = lab.bStar,
                )
            }

        // Merge perceptually close bins in CIE L*a*b* (deltaE <= 14) so textured/painterly
        // surround borders coalesce into a single unified ground color instead of fragmenting.
        val merged = ArrayList<MutableLabCluster>(topBins.size)
        for (item in topBins) {
            var absorbed = false
            for (existing in merged) {
                val dL = item.lStar - existing.lStar
                val dA = item.aStar - existing.aStar
                val dB = item.bStar - existing.bStar
                val deltaE = sqrt(dL * dL + dA * dA + dB * dB)
                if (deltaE <= ALBUM_LAB_MERGE_DELTA_E) {
                    val newWeight = existing.weight + item.weight
                    existing.lStar = (existing.lStar * existing.weight + item.lStar * item.weight) / newWeight
                    existing.aStar = (existing.aStar * existing.weight + item.aStar * item.weight) / newWeight
                    existing.bStar = (existing.bStar * existing.weight + item.bStar * item.weight) / newWeight
                    existing.weight = newWeight
                    absorbed = true
                    break
                }
            }
            if (!absorbed) {
                merged.add(item)
            }
        }

        val winner = merged.maxByOrNull { it.weight }
            ?: return AlbumBackdropPalette.Default.copy(coverArtId = coverArtId)

        val rawChroma = sqrt(winner.aStar * winner.aStar + winner.bStar * winner.bStar)
        val rawHue = HctColorMath.normalizeHue(Math.toDegrees(atan2(winner.bStar, winner.aStar)))
        val rawTone = winner.lStar.coerceIn(0.0, 100.0)
        val isAchromatic = rawChroma < ALBUM_ACHROMATIC_CHROMA_THRESHOLD

        val refinedChroma = when {
            isAchromatic && rawTone >= 94.0 -> 0.0
            isAchromatic && rawTone <= 10.0 -> 0.0
            isAchromatic -> rawChroma.coerceAtMost(2.5)
            rawChroma <= ALBUM_CHROMA_KNEE -> rawChroma
            else -> (ALBUM_CHROMA_KNEE + (rawChroma - ALBUM_CHROMA_KNEE) * 0.25)
                .coerceAtMost(ALBUM_CHROMA_MAX)
        }

        // Preserve pure white / pastel / mid-tone chromatic / deep dark grounds faithfully.
        val refinedTone = when {
            isAchromatic && rawTone >= 94.0 -> (rawTone + 1.5).coerceAtMost(100.0)
            isAchromatic && rawTone <= 10.0 -> rawTone.coerceIn(3.5, 10.0)
            else -> rawTone
        }

        val backgroundColor = HctColorMath.hctToColor(
            hue = rawHue,
            chroma = refinedChroma,
            tone = refinedTone,
        )
        val finalHct = HctColorMath.argbToHct(backgroundColor.toArgb())
        val isLightBackdrop = isLightAlbumBackdrop(
            backgroundColor = backgroundColor,
            tone = finalHct.tone,
        )

        val accentLight = if (isAchromatic) {
            AmLightColors.brandPrimary
        } else {
            HctColorMath.hctToColor(
                hue = rawHue,
                chroma = rawChroma.coerceIn(36.0, 68.0),
                tone = rawTone.coerceIn(DETAIL_LIGHT_TONE_MIN, DETAIL_LIGHT_TONE_MAX),
            )
        }
        val accentDark = if (isAchromatic) {
            AmDarkColors.brandPrimary
        } else {
            HctColorMath.hctToColor(
                hue = rawHue,
                chroma = rawChroma.coerceIn(36.0, 68.0),
                tone = rawTone.coerceIn(DETAIL_DARK_TONE_MIN, DETAIL_DARK_TONE_MAX),
            )
        }

        return AlbumBackdropPalette(
            coverArtId = coverArtId,
            backgroundColor = backgroundColor,
            isLightBackdrop = isLightBackdrop,
            isAchromatic = isAchromatic,
            tone = finalHct.tone.toFloat(),
            accentColorLight = accentLight,
            accentColorDark = accentDark,
        )
    }

    /**
     * Theme-invariant Artist Detail lower-portrait & surround-weighted solid color extractor.
     */
    internal fun computeArtistBackdropPalette(
        artworkKey: String,
        pixels: IntArray,
        width: Int,
        height: Int,
    ): ArtistBackdropPalette {
        if (pixels.isEmpty()) {
            return ArtistBackdropPalette.Default.copy(artworkKey = artworkKey)
        }

        val effectiveW = if (width > 0 && height > 0 && width * height == pixels.size) {
            width
        } else {
            inferSquareDimension(pixels.size)
        }
        val effectiveH = if (width > 0 && height > 0 && width * height == pixels.size) {
            height
        } else {
            inferHeight(pixels.size, effectiveW)
        }
        val denomW = (effectiveW - 1).coerceAtLeast(1).toDouble()
        val denomH = (effectiveH - 1).coerceAtLeast(1).toDouble()

        val binWeight = HashMap<Int, Double>(256)
        val binSumR = HashMap<Int, Double>(256)
        val binSumG = HashMap<Int, Double>(256)
        val binSumB = HashMap<Int, Double>(256)
        var totalWeight = 0.0

        for (idx in pixels.indices) {
            val argb = pixels[idx]
            val alpha = (argb ushr 24) and 0xFF
            if (alpha < 128) continue

            val x = idx % effectiveW
            val y = (idx / effectiveW).coerceAtMost(effectiveH - 1)
            val nx = x / denomW
            val ny = y / denomH
            val isSideSurround = nx <= 0.22 || nx >= 0.78
            val spatialWeight = when {
                ny >= 0.72 -> ARTIST_BOTTOM_SEAM_WEIGHT
                ny >= 0.55 -> ARTIST_LOWER_BAND_WEIGHT
                ny >= 0.15 && isSideSurround -> ARTIST_SIDE_SURROUND_WEIGHT
                ny < 0.15 -> ARTIST_TOP_STRIP_WEIGHT
                else -> ARTIST_CENTER_PORTRAIT_WEIGHT
            }

            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            val bin = ((r ushr 3) shl 10) or ((g ushr 3) shl 5) or (b ushr 3)
            binWeight[bin] = (binWeight[bin] ?: 0.0) + spatialWeight
            binSumR[bin] = (binSumR[bin] ?: 0.0) + r * spatialWeight
            binSumG[bin] = (binSumG[bin] ?: 0.0) + g * spatialWeight
            binSumB[bin] = (binSumB[bin] ?: 0.0) + b * spatialWeight
            totalWeight += spatialWeight
        }

        if (totalWeight <= 1e-6) {
            return ArtistBackdropPalette.Default.copy(artworkKey = artworkKey)
        }

        val topBins = binWeight.entries
            .sortedByDescending { it.value }
            .take(ARTIST_MAX_QUANTIZED_BINS)
            .map { (bin, w) ->
                val avgR = (binSumR[bin]!! / w).coerceIn(0.0, 255.0)
                val avgG = (binSumG[bin]!! / w).coerceIn(0.0, 255.0)
                val avgB = (binSumB[bin]!! / w).coerceIn(0.0, 255.0)
                val lab = HctColorMath.rgbToLab(avgR, avgG, avgB)
                MutableLabCluster(
                    weight = w,
                    lStar = lab.lStar,
                    aStar = lab.aStar,
                    bStar = lab.bStar,
                )
            }

        val merged = ArrayList<MutableLabCluster>(topBins.size)
        for (item in topBins) {
            var absorbed = false
            for (existing in merged) {
                val dL = item.lStar - existing.lStar
                val dA = item.aStar - existing.aStar
                val dB = item.bStar - existing.bStar
                val deltaE = sqrt(dL * dL + dA * dA + dB * dB)
                if (deltaE <= ARTIST_LAB_MERGE_DELTA_E) {
                    val newWeight = existing.weight + item.weight
                    existing.lStar = (existing.lStar * existing.weight + item.lStar * item.weight) / newWeight
                    existing.aStar = (existing.aStar * existing.weight + item.aStar * item.weight) / newWeight
                    existing.bStar = (existing.bStar * existing.weight + item.bStar * item.weight) / newWeight
                    existing.weight = newWeight
                    absorbed = true
                    break
                }
            }
            if (!absorbed) {
                merged.add(item)
            }
        }

        val totalMergedWeight = merged.sumOf { it.weight }.coerceAtLeast(1e-6)
        val winner = merged.maxByOrNull { cluster ->
            val share = cluster.weight / totalMergedWeight
            val chroma = sqrt(cluster.aStar * cluster.aStar + cluster.bStar * cluster.bStar)
            val tone = cluster.lStar.coerceIn(0.0, 100.0)
            val chromaBoost = 1.0 + 0.35 * (chroma / 24.0).coerceIn(0.0, 1.0)
            val extremePenalty = if (
                chroma < ARTIST_ACHROMATIC_CHROMA_THRESHOLD &&
                (tone < 7.0 || tone > 95.0)
            ) {
                0.65
            } else {
                1.0
            }
            share * chromaBoost * extremePenalty
        } ?: return ArtistBackdropPalette.Default.copy(artworkKey = artworkKey)

        val rawChroma = sqrt(winner.aStar * winner.aStar + winner.bStar * winner.bStar)
        val rawHue = HctColorMath.normalizeHue(Math.toDegrees(atan2(winner.bStar, winner.aStar)))
        val rawTone = winner.lStar.coerceIn(0.0, 100.0)
        val isAchromatic = rawChroma < ARTIST_ACHROMATIC_CHROMA_THRESHOLD

        val refinedChroma = when {
            isAchromatic -> rawChroma.coerceAtMost(2.5)
            rawChroma <= ARTIST_CHROMA_KNEE -> rawChroma
            else -> (ARTIST_CHROMA_KNEE + (rawChroma - ARTIST_CHROMA_KNEE) * 0.25)
                .coerceAtMost(ARTIST_CHROMA_MAX)
        }

        // Map portrait lightness smoothly into a muted low-mid editorial band [18.0, 39.8] so dark
        // portraits stay moody, sage/olive studio portraits land near L* 32..39, and bright/white
        // portraits stay rich while guaranteeing WCAG >= 6.3:1 vs #FFFFFF (and >= 4.6:1 inside
        // +12% translucent cards).
        val refinedTone = when {
            rawTone <= 18.0 -> ARTIST_TONE_MIN + (rawTone / 18.0) * 6.0
            rawTone <= 42.0 -> 24.0 + ((rawTone - 18.0) / 24.0) * 14.5
            else -> 38.5 + ((rawTone - 42.0) / 58.0) * (ARTIST_TONE_MAX - 38.5)
        }.coerceIn(ARTIST_TONE_MIN, ARTIST_TONE_MAX)

        val backgroundColor = HctColorMath.hctToColor(
            hue = rawHue,
            chroma = refinedChroma,
            tone = refinedTone,
        )
        val finalHct = HctColorMath.argbToHct(backgroundColor.toArgb())

        return ArtistBackdropPalette(
            artworkKey = artworkKey,
            backgroundColor = backgroundColor,
            isAchromatic = isAchromatic,
            tone = finalHct.tone.toFloat(),
            accentColorDark = AmDarkColors.brandPrimary,
        )
    }

    /**
     * Theme-aware Now Playing multi-color fluid gradient extractor.
     */
    private fun computeNowPlayingPalette(
        coverArtId: String,
        pixels: IntArray,
        width: Int,
        height: Int,
        isDarkTheme: Boolean,
        isOledMode: Boolean,
    ): ArtworkPalette {
        val effectiveDark = isDarkTheme || isOledMode
        if (pixels.isEmpty()) {
            return defaultPalette(isDarkTheme = effectiveDark, isOledMode = isOledMode)
                .copy(
                    coverArtId = coverArtId,
                    albumBackdrop = AlbumBackdropPalette.Default.copy(coverArtId = coverArtId),
                )
        }

        // Compute the theme-invariant album solid backdrop snapshot alongside the Now Playing
        // palette (without touching albumBackdropCache so the two LRU caches stay strictly isolated).
        val albumBackdrop = computeAlbumBackdropPalette(
            coverArtId = coverArtId,
            pixels = pixels,
            width = width,
            height = height,
        )

        // 1. 5-bit/channel quantized histogram (max 32768 bins), filtering near-transparent pixels
        val counts = HashMap<Int, Int>(256)
        val sumR = HashMap<Int, Long>(256)
        val sumG = HashMap<Int, Long>(256)
        val sumB = HashMap<Int, Long>(256)
        var validPixels = 0

        for (argb in pixels) {
            val alpha = (argb ushr 24) and 0xFF
            if (alpha < 128) continue
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            val bin = ((r ushr 3) shl 10) or ((g ushr 3) shl 5) or (b ushr 3)
            counts[bin] = (counts[bin] ?: 0) + 1
            sumR[bin] = (sumR[bin] ?: 0L) + r
            sumG[bin] = (sumG[bin] ?: 0L) + g
            sumB[bin] = (sumB[bin] ?: 0L) + b
            validPixels++
        }

        if (validPixels == 0) {
            return defaultPalette(isDarkTheme = effectiveDark, isOledMode = isOledMode)
                .copy(
                    coverArtId = coverArtId,
                    albumBackdrop = albumBackdrop,
                )
        }

        // 2. Keep top 32 representative clusters
        val clusters = counts.entries
            .sortedByDescending { it.value }
            .take(MAX_QUANTIZED_COLORS)
            .map { (bin, count) ->
                val avgR = (sumR[bin]!! / count).toInt().coerceIn(0, 255)
                val avgG = (sumG[bin]!! / count).toInt().coerceIn(0, 255)
                val avgB = (sumB[bin]!! / count).toInt().coerceIn(0, 255)
                val argb = (0xFF shl 24) or (avgR shl 16) or (avgG shl 8) or avgB
                val hct = HctColorMath.argbToHct(argb)
                QuantizedCluster(
                    hct = hct,
                    weight = count.toDouble() / validPixels.toDouble(),
                )
            }

        val maxChroma = clusters.maxOfOrNull { it.hct.chroma } ?: 0.0
        val isAchromatic = maxChroma < ACHROMATIC_CHROMA_THRESHOLD

        val toneMin = when {
            isOledMode -> OLED_FLUID_TONE_MIN
            effectiveDark -> DARK_FLUID_TONE_MIN
            else -> LIGHT_FLUID_TONE_MIN
        }
        val toneMax = when {
            isOledMode -> OLED_FLUID_TONE_MAX
            effectiveDark -> DARK_FLUID_TONE_MAX
            else -> LIGHT_FLUID_TONE_MAX
        }
        val chromaMax = when {
            isOledMode -> OLED_FLUID_CHROMA_MAX
            effectiveDark -> DARK_FLUID_CHROMA_MAX
            else -> LIGHT_FLUID_CHROMA_MAX
        }

        if (isAchromatic) {
            val meanTone = clusters.sumOf { it.hct.tone * it.weight }.coerceIn(0.0, 100.0)
            val baseTone = (toneMin + (meanTone / 100.0) * (toneMax - toneMin))
                .coerceIn(toneMin, toneMax)
            val offsets = when {
                isOledMode -> doubleArrayOf(2.0, -1.0, -3.5, -5.0)
                effectiveDark -> doubleArrayOf(2.5, -1.5, -4.5, -6.5)
                else -> doubleArrayOf(2.0, -0.5, -3.5, -6.0)
            }
            val chromas = doubleArrayOf(4.5, 6.0, 3.5, 5.0)
            val anchorTones = DoubleArray(4) { idx ->
                (baseTone + offsets[idx]).coerceIn(toneMin, toneMax)
            }
            val rawToneWeights = DoubleArray(4)
            for (cluster in clusters) {
                val mappedClusterTone = (toneMin + (cluster.hct.tone / 100.0) * (toneMax - toneMin))
                    .coerceIn(toneMin, toneMax)
                var bestIdx = 0
                var bestDist = Double.MAX_VALUE
                for (idx in 0 until 4) {
                    val dist = abs(mappedClusterTone - anchorTones[idx])
                    if (dist < bestDist) {
                        bestDist = dist
                        bestIdx = idx
                    }
                }
                rawToneWeights[bestIdx] += cluster.weight
            }

            val orderedIndices = (0 until 4).sortedByDescending { rawToneWeights[it] }
            val anchors = orderedIndices.map { idx ->
                HctColorMath.hctToColor(
                    hue = NEUTRAL_SHADOW_HUE,
                    chroma = chromas[idx],
                    tone = anchorTones[idx],
                )
            }.toImmutableList()
            val fluidWeights = normalizeFluidWeights(
                DoubleArray(4) { pos -> rawToneWeights[orderedIndices[pos]] },
            )

            return ArtworkPalette(
                coverArtId = coverArtId,
                fluidAnchors = anchors,
                artworkShadowColor = HctColorMath.hctToColor(
                    hue = NEUTRAL_SHADOW_HUE,
                    chroma = NEUTRAL_SHADOW_CHROMA,
                    tone = NEUTRAL_SHADOW_TONE,
                ),
                detailAccentColorLight = AmLightColors.brandPrimary,
                detailAccentColorDark = AmDarkColors.brandPrimary,
                isAchromatic = true,
                isOledMode = isOledMode,
                fluidWeights = fluidWeights,
                isDarkTheme = effectiveDark,
                albumBackdrop = albumBackdrop,
            )
        }

        // 3. Score chromatic clusters by hue-neighborhood area + chroma vitality so both dominant
        // ground hues and key secondary atmosphere hues (e.g., Dreamer green + warm rose, Jay warm
        // umber-taupe + deep cool slate) are reliably captured.
        val hueHistogram = DoubleArray(360)
        for (c in clusters) {
            val hIdx = c.hct.hue.roundToInt().mod(360)
            hueHistogram[hIdx] += c.weight
        }

        val chromaticCandidates = clusters.filter { it.hct.chroma >= PLAYER_SEED_CHROMA_MIN }
            .ifEmpty { clusters.filter { it.hct.chroma >= ACHROMATIC_CHROMA_THRESHOLD } }

        val scored = chromaticCandidates.sortedByDescending { c ->
            val hCenter = c.hct.hue.roundToInt().mod(360)
            var excitedProportion = 0.0
            for (delta in -15..15) {
                excitedProportion += hueHistogram[(hCenter + delta).mod(360)]
            }
            val chromaFactor = (c.hct.chroma / 44.0).coerceIn(0.30, 1.80)
            excitedProportion * 0.72 + chromaFactor * 0.28
        }

        val vividPrimary = clusters.maxByOrNull { it.weight * it.hct.chroma } ?: scored.first()

        // Pick up to 4 hue-diverse seeds (>= 18 deg separation)
        val selectedSeeds = ArrayList<QuantizedCluster>(4)
        for (candidate in scored) {
            if (selectedSeeds.size >= 4) break
            val isDiverse = selectedSeeds.all { existing ->
                HctColorMath.hueDistance(existing.hct.hue, candidate.hct.hue) >= 18.0
            }
            if (isDiverse) {
                selectedSeeds.add(candidate)
            }
        }
        val realSeedCount = selectedSeeds.size.coerceAtLeast(1)
        val anchorSeed = selectedSeeds.firstOrNull() ?: vividPrimary
        if (selectedSeeds.isEmpty()) {
            selectedSeeds.add(anchorSeed)
        }

        // Synthesize harmonious bridge/companion slots when < 4 distinct cover hues exist, avoiding
        // dead-gray sRGB cancellation between contrasting dual-color pairs (e.g. pink + green).
        if (selectedSeeds.size == 2) {
            val s0 = selectedSeeds[0]
            val s1 = selectedSeeds[1]
            val dist = HctColorMath.hueDistance(s0.hct.hue, s1.hct.hue)
            if (dist <= 135.0) {
                val bridgeHue = HctColorMath.lerpHue(s0.hct.hue, s1.hct.hue, 0.50)
                val bridgeChroma = ((s0.hct.chroma + s1.hct.chroma) * 0.50 * 0.90)
                val bridgeTone = ((s0.hct.tone + s1.hct.tone) * 0.50 * 0.92)
                selectedSeeds.add(
                    QuantizedCluster(
                        hct = HctColor(hue = bridgeHue, chroma = bridgeChroma, tone = bridgeTone),
                        weight = 0.0,
                    ),
                )
                val deepCompanionHue = HctColorMath.lerpHue(s0.hct.hue, s1.hct.hue, 0.22)
                selectedSeeds.add(
                    QuantizedCluster(
                        hct = HctColor(
                            hue = deepCompanionHue,
                            chroma = s0.hct.chroma * 0.88,
                            tone = s0.hct.tone * 0.78,
                        ),
                        weight = 0.0,
                    ),
                )
            } else {
                val warmShift0 = HctColorMath.lerpHue(s0.hct.hue, s1.hct.hue, 0.14)
                val warmShift1 = HctColorMath.lerpHue(s1.hct.hue, s0.hct.hue, 0.14)
                selectedSeeds.add(
                    QuantizedCluster(
                        hct = HctColor(hue = warmShift0, chroma = s0.hct.chroma * 0.90, tone = s0.hct.tone * 0.85),
                        weight = 0.0,
                    ),
                )
                selectedSeeds.add(
                    QuantizedCluster(
                        hct = HctColor(hue = warmShift1, chroma = s1.hct.chroma * 0.90, tone = s1.hct.tone * 0.82),
                        weight = 0.0,
                    ),
                )
            }
        } else {
            val harmoniousHueOffsets = doubleArrayOf(0.0, 15.0, -15.0, 26.0)
            while (selectedSeeds.size < 4) {
                val idx = selectedSeeds.size
                selectedSeeds.add(
                    QuantizedCluster(
                        hct = HctColor(
                            hue = HctColorMath.normalizeHue(anchorSeed.hct.hue + harmoniousHueOffsets[idx]),
                            chroma = anchorSeed.hct.chroma * 0.90,
                            tone = anchorSeed.hct.tone * (1.0 - idx * 0.06),
                        ),
                        weight = 0.0,
                    ),
                )
            }
        }

        // Accumulate real pixel-area weight per genuine seed so fluidAnchors[0] is the dominant hue
        val seedAreaWeights = DoubleArray(4)
        for (cluster in clusters) {
            if (cluster.hct.chroma < PLAYER_SEED_CHROMA_MIN) continue
            var bestIdx = 0
            var bestHueDist = Double.MAX_VALUE
            var bestToneDist = Double.MAX_VALUE
            for (idx in 0 until realSeedCount) {
                val hueDist = HctColorMath.hueDistance(cluster.hct.hue, selectedSeeds[idx].hct.hue)
                val toneDist = abs(cluster.hct.tone - selectedSeeds[idx].hct.tone)
                if (hueDist < bestHueDist - 1e-6 || (abs(hueDist - bestHueDist) <= 1e-6 && toneDist < bestToneDist)) {
                    bestHueDist = hueDist
                    bestToneDist = toneDist
                    bestIdx = idx
                }
            }
            seedAreaWeights[bestIdx] += cluster.weight
        }

        val orderedSeedIndices = (0 until 4).sortedByDescending { seedAreaWeights[it] }
        val orderedSeeds = orderedSeedIndices.map { selectedSeeds[it] }
        val fluidWeights = normalizeFluidWeights(
            DoubleArray(4) { pos -> seedAreaWeights[orderedSeedIndices[pos]] },
        )

        // Global cover chromatic mood factor: low-saturation editorial covers (e.g., Jay) stay
        // understated and refined instead of artificially boosted, while colorful covers keep lush
        // yet controlled atmospheric depth.
        val weightedAvgChroma = clusters.sumOf { it.hct.chroma * it.weight }
        val coverChromaMood = ((weightedAvgChroma - 4.0) / 16.0).coerceIn(0.55, 1.0)

        val anchorToneOffsets = when {
            isOledMode -> doubleArrayOf(1.5, -0.5, -2.5, -4.0)
            effectiveDark -> doubleArrayOf(2.0, -0.5, -3.0, -5.0)
            else -> doubleArrayOf(2.5, 1.0, -3.0, -5.0)
        }

        // 4. Construct 4 atmospheric fluid anchors calibrated per Light / Dark / OLED tier
        val fluidAnchors = orderedSeeds.mapIndexed { pos, seed ->
            val clampedChroma = tameNowPlayingChroma(
                rawChroma = seed.hct.chroma,
                coverChromaMood = coverChromaMood,
                maxChroma = chromaMax,
            )
            val proportionalTone = toneMin + (seed.hct.tone / 100.0).coerceIn(0.0, 1.0) * (toneMax - toneMin)
            val variedTone = (proportionalTone + anchorToneOffsets[pos]).coerceIn(toneMin, toneMax)
            HctColorMath.hctToColor(
                hue = seed.hct.hue,
                chroma = clampedChroma,
                tone = variedTone,
            )
        }.toImmutableList()

        // 5. Ambient shadow color: Hct(H_vivid, max(C, 54.0), 34.0)
        val shadowColor = HctColorMath.hctToColor(
            hue = vividPrimary.hct.hue,
            chroma = max(vividPrimary.hct.chroma, SHADOW_CHROMA_MIN),
            tone = SHADOW_TONE,
        )

        // 6. Detail accent colors (Light T in [32, 46], Dark T in [68, 82])
        val accentChroma = vividPrimary.hct.chroma.coerceIn(42.0, 74.0)
        val detailAccentLight = HctColorMath.hctToColor(
            hue = vividPrimary.hct.hue,
            chroma = accentChroma,
            tone = vividPrimary.hct.tone.coerceIn(DETAIL_LIGHT_TONE_MIN, DETAIL_LIGHT_TONE_MAX),
        )
        val detailAccentDark = HctColorMath.hctToColor(
            hue = vividPrimary.hct.hue,
            chroma = accentChroma,
            tone = vividPrimary.hct.tone.coerceIn(DETAIL_DARK_TONE_MIN, DETAIL_DARK_TONE_MAX),
        )

        return ArtworkPalette(
            coverArtId = coverArtId,
            fluidAnchors = fluidAnchors,
            artworkShadowColor = shadowColor,
            detailAccentColorLight = detailAccentLight,
            detailAccentColorDark = detailAccentDark,
            isAchromatic = false,
            isOledMode = isOledMode,
            fluidWeights = fluidWeights,
            isDarkTheme = effectiveDark,
            albumBackdrop = albumBackdrop,
        )
    }

    /**
     * Soft-knee chroma compression for Now Playing gradients:
     * preserves understated low-chroma covers (e.g., muted beige/navy) naturally while retaining
     * lush chromatic vitality for colorful covers so orbital fluid pools stay vibrant under lyrics
     * without fluorescent glare.
     */
    private fun tameNowPlayingChroma(
        rawChroma: Double,
        coverChromaMood: Double,
        maxChroma: Double,
    ): Double {
        val scaled = rawChroma * coverChromaMood
        val knee = 26.0
        val compressed = if (scaled <= knee) {
            scaled * 0.94
        } else {
            knee * 0.94 + (scaled - knee) * 0.42
        }
        return compressed.coerceIn(FLUID_CHROMA_MIN, maxChroma)
    }

    /**
     * Normalizes 4 raw pixel-area weights into a sum-to-1.0 distribution with a gentle per-anchor
     * floor ([MIN_FLUID_WEIGHT]) so every fluid color contributes cleanly while faithfully
     * preserving dominant-vs-accent area proportions.
     */
    private fun normalizeFluidWeights(rawWeights: DoubleArray): ImmutableList<Float> {
        val total = rawWeights.sumOf { it.coerceAtLeast(0.0) }
        if (total <= 1e-9) return ArtworkPalette.DEFAULT_FLUID_WEIGHTS
        val floor = MIN_FLUID_WEIGHT.toDouble()
        val budget = (1.0 - floor * 4.0).coerceAtLeast(0.0)
        val normalized = FloatArray(4) { idx ->
            (floor + budget * (rawWeights[idx].coerceAtLeast(0.0) / total)).toFloat()
        }
        val sum = normalized.sum()
        normalized[0] = (normalized[0] + (1f - sum)).coerceAtLeast(MIN_FLUID_WEIGHT)
        return normalized.toList().toImmutableList()
    }

    private fun defaultPalette(isDarkTheme: Boolean, isOledMode: Boolean): ArtworkPalette =
        ArtworkPalette.defaultFor(isDarkTheme = isDarkTheme, isOledMode = isOledMode)

    private fun nowPlayingCacheKey(coverArtId: String, isDarkTheme: Boolean, isOledMode: Boolean): String {
        val tier = when {
            isOledMode -> "oled"
            isDarkTheme -> "dark"
            else -> "light"
        }
        return "player:$coverArtId:$tier"
    }

    private fun albumBackdropCacheKey(coverArtId: String): String = "album:$coverArtId"

    private fun artistBackdropCacheKey(artworkKey: String): String = "artist:$artworkKey"

    private data class SampledPixels(
        val pixels: IntArray,
        val width: Int,
        val height: Int,
    )

    private data class QuantizedCluster(
        val hct: HctColor,
        val weight: Double,
    )

    private class MutableLabCluster(
        var weight: Double,
        var lStar: Double,
        var aStar: Double,
        var bStar: Double,
    )

    companion object {
        const val DEFAULT_CACHE_ENTRIES: Int = 128
        const val TARGET_SAMPLE_SIZE: Int = 64
        const val MAX_QUANTIZED_COLORS: Int = 32
        const val ACHROMATIC_CHROMA_THRESHOLD: Double = 8.0
        const val PLAYER_SEED_CHROMA_MIN: Double = 6.0

        // Now Playing fluid gradient chroma & tone bands (Light / Dark / OLED)
        const val FLUID_CHROMA_MIN: Double = 4.0
        const val FLUID_CHROMA_MAX: Double = 46.0
        const val LIGHT_FLUID_CHROMA_MIN: Double = 4.0
        const val LIGHT_FLUID_CHROMA_MAX: Double = 44.0
        const val DARK_FLUID_CHROMA_MAX: Double = 46.0
        const val OLED_FLUID_CHROMA_MAX: Double = 36.0

        const val LIGHT_FLUID_TONE_MIN: Double = 30.0
        const val LIGHT_FLUID_TONE_MAX: Double = 46.5
        const val DARK_FLUID_TONE_MIN: Double = 16.5
        const val DARK_FLUID_TONE_MAX: Double = 33.5
        const val STD_FLUID_TONE_MIN: Double = DARK_FLUID_TONE_MIN
        const val STD_FLUID_TONE_MAX: Double = DARK_FLUID_TONE_MAX
        const val OLED_FLUID_TONE_MIN: Double = 6.0
        const val OLED_FLUID_TONE_MAX: Double = 19.0

        // Album Detail pure-solid surround extractor constants (theme-invariant)
        const val ALBUM_MAX_QUANTIZED_BINS: Int = 48
        const val ALBUM_LAB_MERGE_DELTA_E: Double = 14.0
        const val ALBUM_ACHROMATIC_CHROMA_THRESHOLD: Double = 6.0
        const val ALBUM_CHROMA_KNEE: Double = 54.0
        const val ALBUM_CHROMA_MAX: Double = 64.0
        const val ALBUM_DARK_GUARD_CEILING: Double = 45.5
        const val ALBUM_TWILIGHT_MIDPOINT: Double = 49.5
        const val ALBUM_LIGHT_GUARD_FLOOR: Double = 52.5
        const val ALBUM_LIGHT_BACKDROP_TONE_THRESHOLD: Double = 72.0
        const val ALBUM_WHITE_INK_MIN_CONTRAST: Double = 2.85

        /**
         * Determines whether an album detail backdrop is perceptually light enough to require dark
         * ink (`#0A0A0C`) instead of white ink. Keeps medium-light saturated covers (such as
         * violet/purple `L* ~ 55..62`) on crisp white typography while flipping genuinely light
         * pastel, silver-gray, and pure-white backdrops to dark ink.
         */
        internal fun isLightAlbumBackdrop(
            backgroundColor: Color,
            tone: Double = HctColorMath.argbToHct(backgroundColor.toArgb()).tone,
        ): Boolean = tone >= ALBUM_LIGHT_BACKDROP_TONE_THRESHOLD ||
            HctColorMath.contrastRatio(Color.White, backgroundColor) < ALBUM_WHITE_INK_MIN_CONTRAST
        const val ALBUM_OUTERMOST_RIM_WEIGHT: Double = 2.2
        const val ALBUM_SURROUND_RING_WEIGHT: Double = 5.0
        const val ALBUM_MID_RING_WEIGHT: Double = 2.0
        const val ALBUM_CENTER_SUBJECT_WEIGHT: Double = 0.35

        // Artist Detail theme-invariant full-bleed portrait extractor constants
        const val ARTIST_MAX_QUANTIZED_BINS: Int = 48
        const val ARTIST_LAB_MERGE_DELTA_E: Double = 14.0
        const val ARTIST_ACHROMATIC_CHROMA_THRESHOLD: Double = 5.5
        const val ARTIST_CHROMA_KNEE: Double = 24.0
        const val ARTIST_CHROMA_MAX: Double = 34.0
        const val ARTIST_TONE_MIN: Double = 18.0
        const val ARTIST_TONE_MAX: Double = 39.8
        const val ARTIST_BOTTOM_SEAM_WEIGHT: Double = 4.5
        const val ARTIST_LOWER_BAND_WEIGHT: Double = 3.2
        const val ARTIST_SIDE_SURROUND_WEIGHT: Double = 2.8
        const val ARTIST_TOP_STRIP_WEIGHT: Double = 1.0
        const val ARTIST_CENTER_PORTRAIT_WEIGHT: Double = 0.6

        const val SHADOW_CHROMA_MIN: Double = 54.0
        const val SHADOW_TONE: Double = 34.0
        const val NEUTRAL_SHADOW_HUE: Double = 250.0
        const val NEUTRAL_SHADOW_CHROMA: Double = 4.0
        const val NEUTRAL_SHADOW_TONE: Double = 12.0

        const val DETAIL_LIGHT_TONE_MIN: Double = 32.0
        const val DETAIL_LIGHT_TONE_MAX: Double = 46.0
        const val DETAIL_DARK_TONE_MIN: Double = 68.0
        const val DETAIL_DARK_TONE_MAX: Double = 82.0
        const val MIN_FLUID_WEIGHT: Float = 0.08f

        internal fun inferSquareDimension(pixelCount: Int): Int {
            if (pixelCount <= 0) return 1
            return sqrt(pixelCount.toDouble()).roundToInt().coerceAtLeast(1)
        }

        internal fun inferHeight(pixelCount: Int, width: Int): Int {
            if (pixelCount <= 0 || width <= 0) return 1
            return ((pixelCount + width - 1) / width).coerceAtLeast(1)
        }
    }
}
