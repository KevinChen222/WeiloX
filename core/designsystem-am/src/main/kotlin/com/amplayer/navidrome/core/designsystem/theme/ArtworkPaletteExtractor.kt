package com.amplayer.navidrome.core.designsystem.theme

import android.graphics.Bitmap
import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.roundToInt
import kotlin.math.sqrt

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
    ): AlbumBackdropPalette = ArtworkPalettePipelines.computeAlbumBackdropPalette(
        coverArtId = coverArtId,
        pixels = pixels,
        width = width,
        height = height,
    )

    /**
     * Theme-invariant Artist Detail lower-portrait & surround-weighted solid color extractor.
     */
    internal fun computeArtistBackdropPalette(
        artworkKey: String,
        pixels: IntArray,
        width: Int,
        height: Int,
    ): ArtistBackdropPalette = ArtworkPalettePipelines.computeArtistBackdropPalette(
        artworkKey = artworkKey,
        pixels = pixels,
        width = width,
        height = height,
    )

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
    ): ArtworkPalette = ArtworkPalettePipelines.computeNowPlayingPalette(
        coverArtId = coverArtId,
        pixels = pixels,
        width = width,
        height = height,
        isDarkTheme = isDarkTheme,
        isOledMode = isOledMode,
    )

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
