package com.amplayer.navidrome.core.designsystem.fluid

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.os.Build
import android.util.Half
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.collections.immutable.toImmutableList

/**
 * Thread-safe access-order LRU cache storing tiny `48x48` pre-rendered fluid textures (~9 KB each).
 */
internal class FluidTextureLruCache<V : Any>(
    val maxEntries: Int = FluidArtworkProcessor.MAX_TEXTURE_CACHE_ENTRIES,
) {
    private val map = object : LinkedHashMap<String, V>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?): Boolean =
            size > maxEntries
    }

    @Synchronized
    fun get(key: String): V? = map[key]

    @Synchronized
    fun put(key: String, value: V) {
        map[key] = value
    }

    @Synchronized
    fun putIfAbsent(key: String, value: V): V {
        val existing = map[key]
        if (existing != null) return existing
        map[key] = value
        return value
    }

    @Synchronized
    fun remove(key: String) {
        map.remove(key)
    }

    @Synchronized
    fun size(): Int = map.size

    @Synchronized
    fun clear() {
        map.clear()
    }

    @Synchronized
    fun trimToSize(targetMaxEntries: Int) {
        val limit = targetMaxEntries.coerceAtLeast(0)
        if (limit == 0) {
            map.clear()
            return
        }
        val iterator = map.entries.iterator()
        while (map.size > limit && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
    }
}

/**
 * Pure Kotlin processor for 48x48 proportional fluid texture synthesis, Light/Dark/OLED attenuation,
 * LRU texture caching, and API tier routing.
 */
@Immutable
object FluidArtworkProcessor {
    const val TEXTURE_SIZE: Int = 48
    const val CROSSFADE_DURATION_MS: Int = 900
    const val MAX_TEXTURE_CACHE_ENTRIES: Int = 16

    /** 60fps target frame interval (`16.67ms`) for silky fluid motion on active player/lyrics. */
    const val FRAME_INTERVAL_60FPS_NANOS: Long = 16_666_667L

    /** Sub-frame VSYNC jitter tolerance (`1.2ms`) preventing 60Hz frame-skip stutter. */
    internal const val FRAME_VSYNC_TOLERANCE_NANOS: Long = 1_200_000L

    private val textureCache = FluidTextureLruCache<Bitmap>(maxEntries = MAX_TEXTURE_CACHE_ENTRIES)

    /**
     * Returns a stable per-instance identity token for a live non-recycled [artworkBitmap], or
     * `null` when unavailable. Passing this into [buildTextureCacheKey] guarantees that replacing
     * a bitmap under the same `coverArtId` and quantized palette never serves a stale texture.
     */
    fun bitmapIdentity(artworkBitmap: Bitmap?): Int? =
        artworkBitmap
            ?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
            ?.let(System::identityHashCode)

    fun buildTextureCacheKey(
        palette: ArtworkPalette,
        isDarkTheme: Boolean = palette.isDarkTheme,
        isOledMode: Boolean = palette.isOledMode,
        hasArtworkBitmap: Boolean = false,
        bitmapIdentity: Int? = null,
    ): String {
        val tier = when {
            isOledMode -> "oled"
            isDarkTheme -> "dark"
            else -> "light"
        }
        val sourceTag = when {
            bitmapIdentity != null -> "bmp:$bitmapIdentity"
            hasArtworkBitmap -> "bmp"
            else -> "pal"
        }
        val anchorsHash = palette.fluidAnchors.hashCode() * 31 + palette.fluidWeights.hashCode()
        return "${palette.coverArtId}|$tier|$sourceTag|$anchorsHash"
    }

    /**
     * Returns a cached 48x48 fluid texture for [cacheKey], evicting and returning `null` if recycled.
     */
    fun getCachedTexture(cacheKey: String): Bitmap? {
        val cached = textureCache.get(cacheKey) ?: return null
        if (cached.isRecycled) {
            textureCache.remove(cacheKey)
            return null
        }
        return cached
    }

    /**
     * Trims or clears cached `48x48` fluid textures under system memory pressure:
     * - `RUNNING_CRITICAL (15)` / `MODERATE (60)` / `COMPLETE (80)`: clears all slots.
     * - `RUNNING_LOW (10)` / `BACKGROUND (40)`: halves capacity; `UI_HIDDEN (20)` keeps slots warm.
     */
    fun trimMemory(level: Int) {
        trimCacheByLevel(textureCache, level, MAX_TEXTURE_CACHE_ENTRIES)
    }

    @Suppress("DEPRECATION")
    internal fun trimCacheByLevel(
        cache: FluidTextureLruCache<*>,
        level: Int,
        maxEntries: Int = MAX_TEXTURE_CACHE_ENTRIES,
    ) {
        when {
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE -> cache.clear()
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> cache.trimToSize(maxEntries / 2)
        }
    }

    internal fun cachedTextureCountForTest(): Int = textureCache.size()

    /**
     * Pre-renders (if absent) and stores a 48x48 fluid texture in the bounded 16-entry LRU cache
     * (~144 KB max) so Frame 0 of expanding MiniPlayer or Album pages renders with zero pop.
     *
     * When [artworkBitmap] is supplied and valid, builds a smooth, chroma-boosted, tone-guarded
     * cover-derived fluid texture preserving real multi-color artwork pockets with zero text bleed;
     * otherwise falls back to [createProportionalFluidTexture].
     */
    fun prewarmTexture(
        cacheKey: String,
        palette: ArtworkPalette,
        artworkBitmap: Bitmap? = null,
    ): Bitmap {
        getCachedTexture(cacheKey)?.let { return it }
        val validBitmap = artworkBitmap?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
        val generated = if (validBitmap != null) {
            createCoverFluidTexture(artworkBitmap = validBitmap, palette = palette)
        } else {
            createProportionalFluidTexture(palette = palette)
        }
        return textureCache.putIfAbsent(cacheKey, generated)
    }

    fun selectFluidPipeline(sdkInt: Int): FluidRenderPipeline = when {
        sdkInt >= Build.VERSION_CODES.TIRAMISU -> FluidRenderPipeline.AGSL_SHADER
        sdkInt >= Build.VERSION_CODES.S -> FluidRenderPipeline.RENDER_EFFECT_DRIFT
        else -> FluidRenderPipeline.RADIAL_GRADIENT
    }

    /**
     * Computes theme-aware attenuation for [FluidArtworkBackground], calibrated for HCT-clamped
     * palettes so Lyrics view (`darkenBoost = 0.25f`) stays chromatic and luminous without
     * crushing dark anchors into muddy grey while preserving ~8:1+ `#FFFFFF` lyric contrast:
     * - **Light mode**: minimal base (`0.04f`), gently deepens under lyrics (`0.19f` at `boost=0.25f`).
     * - **Dark mode**: balanced atmospheric base (`0.10f`), rich lyrics readability (`0.21f` at `boost=0.25f`).
     * - **OLED mode**: deep OLED ink (`0.34f`), ultra-deep under lyrics (`0.44f` at `boost=0.25f`).
     */
    fun computeEffectiveDarken(
        isDarkTheme: Boolean,
        isOledMode: Boolean,
        darkenBoost: Float = 0f,
    ): Float {
        val boost = if (darkenBoost.isFinite()) darkenBoost.coerceAtLeast(0f) else 0f
        return when {
            isOledMode -> (0.34f + boost * 0.40f).coerceIn(0.30f, 0.58f)
            isDarkTheme -> (0.10f + boost * 0.44f).coerceIn(0.08f, 0.42f)
            else -> (0.04f + boost * 0.60f).coerceIn(0.02f, 0.42f)
        }
    }

    /**
     * Returns the active fluid animation frame pacing interval in nanoseconds.
     * Both Now Playing and Lyrics run at smooth 60fps (`16.67ms`) whenever [shouldRunFluidClock]
     * is active, and drop to 0% CPU when paused/collapsed/backgrounded/occluded/power-saving.
     */
    fun computeFrameIntervalNanos(
        darkenBoost: Float = 0f,
    ): Long = FRAME_INTERVAL_60FPS_NANOS

    /**
     * Evaluates whether enough frame time has elapsed to advance the fluid clock, incorporating
     * a small VSYNC jitter tolerance so 60Hz panels never drop alternate frames while 120Hz panels
     * remain locked to 60fps.
     */
    fun shouldStepFluidFrame(
        deltaNanos: Long,
        frameIntervalNanos: Long = FRAME_INTERVAL_60FPS_NANOS,
    ): Boolean {
        val threshold = (frameIntervalNanos - FRAME_VSYNC_TOLERANCE_NANOS).coerceAtLeast(1L)
        return deltaNanos >= threshold
    }

    /**
     * Computes an inter-frame sleep duration (in milliseconds) after a rendered 60fps fluid step
     * on high-refresh-rate (`>60Hz`) displays so intermediate VSYNCs that would fail
     * [shouldStepFluidFrame] do not wake the animation coroutine.
     *
     * Returns `0L` on `<=65Hz` displays so 60Hz panels never risk oversleeping a VSYNC.
     */
    fun computePostStepSleepMillis(displayRefreshRateHz: Float): Long {
        if (!displayRefreshRateHz.isFinite() || displayRefreshRateHz <= 65f) return 0L
        val vsyncMs = 1_000f / displayRefreshRateHz.coerceAtMost(240f)
        return if (vsyncMs < 14.5f) 8L else 0L
    }

    /**
     * Pure-JVM mirror of the AGSL shader's theme-aware luminous gain + smooth chroma-preserving
     * readability ceiling. Keeps mid-screen sRGB luminance within the comfortable ~21–43% band
     * under lyrics so `#FFFFFF` active text maintains ~8:1+ contrast without greying out vivid hues.
     */
    fun computeReadabilityGuardedLuma(
        rawLuma: Float,
        darkenFactor: Float,
    ): Float {
        val luma = if (rawLuma.isFinite()) rawLuma.coerceIn(0f, 1f) else 0f
        val darken = if (darkenFactor.isFinite()) darkenFactor.coerceIn(0f, 1f) else 0f
        val baseGain = (1.30f - darken * 0.78f).coerceIn(0.62f, 1.26f)
        val postLuma = (luma * baseGain).coerceIn(0f, 1f)
        val lumaCeiling = (0.455f - darken * 0.12f).coerceIn(0.36f, 0.45f)
        val kneeStart = lumaCeiling * 0.80f
        if (postLuma <= kneeStart) return postLuma
        val span = (lumaCeiling - kneeStart).coerceAtLeast(0.01f)
        val excess = postLuma - kneeStart
        return kneeStart + span * (excess / (excess + span))
    }

    /**
     * Pure-JVM mirror of the AGSL shader's monotonic vertical bottom vignette.
     * Leaves the upper/mid viewport (`uvY <= 0.48`) unattenuated and smoothly tapers down to
     * ~45% attenuation at the bottom edge (`uvY >= 0.95`) so blurred deep lyrics melt softly.
     */
    fun computeVerticalVignetteFactor(
        uvY: Float,
        darkenFactor: Float,
    ): Float {
        val y = if (uvY.isFinite()) uvY.coerceIn(0f, 1f) else 0f
        val darken = if (darkenFactor.isFinite()) darkenFactor.coerceIn(0f, 1f) else 0f
        val t = ((y - 0.48f) / (0.98f - 0.48f)).coerceIn(0f, 1f)
        val bottomRamp = t * t * (3f - 2f * t)
        val bottomStrength = (0.32f + darken * 0.62f).coerceIn(0.32f, 0.46f)
        return (1f - bottomRamp * bottomStrength).coerceIn(0.38f, 1f)
    }

    /**
     * Interpolates [ArtworkPalette.fluidAnchors] in perceptual Oklab space and
     * [ArtworkPalette.fluidWeights] linearly at [fraction] in `[0f, 1f]` for a stutter-free
     * 900ms crossfade and mid-transition track skips without muddy complementary-hue midpoints.
     */
    fun interpolatePaletteAnchors(
        from: ArtworkPalette,
        to: ArtworkPalette,
        fraction: Float,
    ): ArtworkPalette {
        val t = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 1f
        val blendedAnchors = List(4) { i ->
            val a = from.fluidAnchors.getOrElse(i) { from.fluidAnchors.firstOrNull() ?: Color(0xFF1A1A22) }
            val b = to.fluidAnchors.getOrElse(i) { to.fluidAnchors.firstOrNull() ?: Color(0xFF1A1A22) }
            OklabColorMath.lerpSrgbViaOklab(a, b, t)
        }
        val rawWeights = List(4) { i ->
            val a = from.fluidWeights.getOrElse(i) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[i] }
            val b = to.fluidWeights.getOrElse(i) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[i] }
            lerpFloat(a, b, t)
        }
        val weightSum = rawWeights.sum().coerceAtLeast(1e-4f)
        val blendedWeights = rawWeights.map { it / weightSum }
        return to.copy(
            fluidAnchors = blendedAnchors.toImmutableList(),
            fluidWeights = blendedWeights.toImmutableList(),
        )
    }

    /**
     * Evaluates whether the throttled fluid animation clock should tick.
     * Guarantees 0% idle CPU/GPU cost when collapsed, paused, backgrounded, power-saving,
     * occluded by a modal/context menu, or when system animations are disabled (`MotionDurationScale == 0f`).
     */
    fun shouldRunFluidClock(
        isExpanded: Boolean,
        isPlaying: Boolean,
        isLifecycleStarted: Boolean,
        motionDurationScale: Float,
        systemAnimatorScale: Float,
        isPowerSaveMode: Boolean,
        isPausedByModal: Boolean = false,
    ): Boolean =
        isExpanded &&
            isPlaying &&
            isLifecycleStarted &&
            motionDurationScale > 0f &&
            systemAnimatorScale > 0f &&
            !isPowerSaveMode &&
            !isPausedByModal

    /**
     * Linearly blends two same-sized ARGB pixel buffers at [fraction] in `[0f, 1f]`.
     * Used to snapshot an in-progress fluid crossfade when rapidly skipping tracks so the next
     * crossfade starts from the exact on-screen color state with zero snap or flash.
     */
    fun blendPixelsArgb(
        oldPixels: IntArray,
        newPixels: IntArray,
        fraction: Float,
    ): IntArray {
        val t = fraction.coerceIn(0f, 1f)
        if (t <= 0.001f) return oldPixels.copyOf()
        if (t >= 0.999f || oldPixels.size != newPixels.size) return newPixels.copyOf()
        val inv = 1f - t
        val out = IntArray(oldPixels.size)
        for (i in oldPixels.indices) {
            val a = oldPixels[i]
            val b = newPixels[i]
            val r = (((a ushr 16) and 0xFF) * inv + ((b ushr 16) and 0xFF) * t).roundToInt().coerceIn(0, 255)
            val g = (((a ushr 8) and 0xFF) * inv + ((b ushr 8) and 0xFF) * t).roundToInt().coerceIn(0, 255)
            val bl = ((a and 0xFF) * inv + (b and 0xFF) * t).roundToInt().coerceIn(0, 255)
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
        }
        return out
    }

    /** Returns `true` when Android `RGBA_F16` fluid textures are supported (`API 29+`). */
    internal fun supportsFloat16Textures(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= Build.VERSION_CODES.Q

    /**
     * Linearly blends two same-sized RGBA float texel buffers at [fraction] in `[0f, 1f]`.
     */
    internal fun blendFloatsRgba(
        oldFloats: FloatArray,
        newFloats: FloatArray,
        fraction: Float,
    ): FloatArray {
        val t = fraction.coerceIn(0f, 1f)
        if (t <= 0.001f) return oldFloats.copyOf()
        if (t >= 0.999f || oldFloats.size != newFloats.size) return newFloats.copyOf()
        val inv = 1f - t
        val out = FloatArray(oldFloats.size)
        for (i in oldFloats.indices) {
            out[i] = (oldFloats[i] * inv + newFloats[i] * t).coerceIn(0f, 1f)
        }
        return out
    }

    /**
     * Quantizes an interleaved RGBA float buffer `[r, g, b, a, ...]` into packed `ARGB_8888` ints.
     */
    internal fun floatsToArgbPixels(rgba: FloatArray): IntArray {
        val count = rgba.size / 4
        val out = IntArray(count)
        for (i in 0 until count) {
            val base = i * 4
            val r = (rgba[base] * 255f).roundToInt().coerceIn(0, 255)
            val g = (rgba[base + 1] * 255f).roundToInt().coerceIn(0, 255)
            val b = (rgba[base + 2] * 255f).roundToInt().coerceIn(0, 255)
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return out
    }

    private fun floatsToBitmap(
        rgba: FloatArray,
        size: Int,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): Bitmap {
        if (supportsFloat16Textures(sdkInt)) {
            val fp16 = runCatching {
                val count = size * size
                val byteBuffer = ByteBuffer.allocateDirect(count * 8).order(ByteOrder.nativeOrder())
                val shortBuffer = byteBuffer.asShortBuffer()
                for (i in 0 until count * 4) {
                    shortBuffer.put(Half.toHalf(rgba[i]))
                }
                byteBuffer.rewind()
                Bitmap.createBitmap(
                    size,
                    size,
                    Bitmap.Config.RGBA_F16,
                    false,
                    ColorSpace.get(ColorSpace.Named.SRGB),
                ).apply {
                    copyPixelsFromBuffer(byteBuffer)
                }
            }.getOrNull()
            if (fp16 != null) return fp16
        }
        val pixels = floatsToArgbPixels(rgba)
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, size, 0, 0, size, size)
        }
    }

    private fun bitmapToFloats(bitmap: Bitmap): FloatArray {
        val w = bitmap.width
        val h = bitmap.height
        val count = w * h
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bitmap.config == Bitmap.Config.RGBA_F16) {
            val bytes = ByteBuffer.allocateDirect(count * 8).order(ByteOrder.nativeOrder())
            bitmap.copyPixelsToBuffer(bytes)
            bytes.rewind()
            val shorts = bytes.asShortBuffer()
            val out = FloatArray(count * 4)
            for (i in out.indices) {
                val f = Half.toFloat(shorts.get(i))
                out[i] = if (f.isFinite()) f.coerceIn(0f, 1f) else 0f
            }
            return out
        }
        val pixels = IntArray(count)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val out = FloatArray(count * 4)
        for (i in 0 until count) {
            val c = pixels[i]
            val base = i * 4
            out[base] = ((c ushr 16) and 0xFF) / 255f
            out[base + 1] = ((c ushr 8) and 0xFF) / 255f
            out[base + 2] = (c and 0xFF) / 255f
            out[base + 3] = 1f
        }
        return out
    }

    /**
     * Snapshots an in-progress crossfade between [oldTexture] and [newTexture] at [fraction].
     */
    fun blendTextureBitmaps(
        oldTexture: Bitmap,
        newTexture: Bitmap,
        fraction: Float,
    ): Bitmap {
        val t = fraction.coerceIn(0f, 1f)
        if (t >= 0.99f || oldTexture.isRecycled || newTexture.isRecycled) return newTexture
        if (t <= 0.01f) return oldTexture
        val w = newTexture.width
        val h = newTexture.height
        if (oldTexture.width != w || oldTexture.height != h) return newTexture
        val oldFloats = bitmapToFloats(oldTexture)
        val newFloats = bitmapToFloats(newTexture)
        val blended = blendFloatsRgba(oldFloats, newFloats, t)
        return floatsToBitmap(blended, size = w)
    }

    /**
     * Synthesizes a smooth [size]x[size] RGBA float texel field (`4 * size * size` floats in `[0, 1]`)
     * directly from [ArtworkPalette.fluidAnchors] and [ArtworkPalette.fluidWeights] without
     * premature 8-bit quantization.
     */
    internal fun createProportionalFluidFloats(
        palette: ArtworkPalette,
        size: Int = TEXTURE_SIZE,
    ): FloatArray {
        if (size <= 0) return FloatArray(0)
        val anchors = palette.fluidAnchors
        val fallback = if (palette.isDarkTheme || palette.isOledMode) Color(0xFF2B1D26) else Color(0xFF5D6570)
        val c0 = anchors.getOrElse(0) { fallback }
        val c1 = anchors.getOrElse(1) { c0 }
        val c2 = anchors.getOrElse(2) { c0 }
        val c3 = anchors.getOrElse(3) { c1 }
        val colors = arrayOf(c0, c1, c2, c3)

        val rawWeights = FloatArray(4) { idx ->
            palette.fluidWeights.getOrElse(idx) {
                ArtworkPalette.DEFAULT_FLUID_WEIGHTS[idx]
            }.takeIf { it.isFinite() && it > 0f } ?: ArtworkPalette.DEFAULT_FLUID_WEIGHTS[idx]
        }
        val weightSum = rawWeights.sum().coerceAtLeast(1e-4f)
        val weights = FloatArray(4) { idx -> rawWeights[idx] / weightSum }

        val rVals = FloatArray(4) { idx -> colors[idx].red }
        val gVals = FloatArray(4) { idx -> colors[idx].green }
        val bVals = FloatArray(4) { idx -> colors[idx].blue }

        // Four well-separated lobe centers keeping dominant, accent, and deep anchors distinct
        // across the 48x48 field without collapsing into an over-averaged midtone soup.
        val centerX = floatArrayOf(0.20f, 0.80f, 0.22f, 0.78f)
        val centerY = floatArrayOf(0.22f, 0.26f, 0.80f, 0.78f)
        val invTwoSigma2 = FloatArray(4) { idx ->
            val sigma = 0.19f + weights[idx] * 0.22f
            1f / (2f * sigma * sigma)
        }

        val out = FloatArray(size * size * 4)
        val denom = (size - 1).coerceAtLeast(1).toFloat()
        for (y in 0 until size) {
            val v = y / denom
            val rowOffset = y * size
            for (x in 0 until size) {
                val u = x / denom
                var rAcc = 0f
                var gAcc = 0f
                var bAcc = 0f
                var wAcc = 0f
                for (k in 0 until 4) {
                    val du = u - centerX[k]
                    val dv = v - centerY[k]
                    val dist2 = du * du + dv * dv
                    val influence = weights[k] * exp((-dist2 * invTwoSigma2[k]).toDouble()).toFloat()
                    wAcc += influence
                    rAcc += rVals[k] * influence
                    gAcc += gVals[k] * influence
                    bAcc += bVals[k] * influence
                }
                val invW = if (wAcc > 1e-6f) 1f / wAcc else 1f
                val base = (rowOffset + x) * 4
                out[base] = (rAcc * invW).coerceIn(0f, 1f)
                out[base + 1] = (gAcc * invW).coerceIn(0f, 1f)
                out[base + 2] = (bAcc * invW).coerceIn(0f, 1f)
                out[base + 3] = 1f
            }
        }
        return out
    }

    /**
     * Pure Kotlin generator synthesizing a smooth [size]x[size] ARGB pixel field directly from
     * [ArtworkPalette.fluidAnchors] and their cover-area [ArtworkPalette.fluidWeights].
     */
    fun createProportionalFluidPixels(
        palette: ArtworkPalette,
        size: Int = TEXTURE_SIZE,
    ): IntArray = floatsToArgbPixels(createProportionalFluidFloats(palette = palette, size = size))

    /**
     * Float-precision cover-derived fluid texel synthesizer (`4 * size * size` RGBA floats in `[0, 1]`).
     */
    internal fun createCoverFluidFloats(
        sourcePixels: IntArray,
        sourceWidth: Int,
        sourceHeight: Int,
        palette: ArtworkPalette,
        size: Int = TEXTURE_SIZE,
    ): FloatArray {
        if (size <= 0) return FloatArray(0)
        if (sourceWidth <= 0 || sourceHeight <= 0 || sourcePixels.size < sourceWidth * sourceHeight) {
            return createProportionalFluidFloats(palette = palette, size = size)
        }
        return createCoverFluidFloatsFromRows(
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            palette = palette,
            size = size,
        ) { y, dst ->
            System.arraycopy(sourcePixels, y * sourceWidth, dst, 0, sourceWidth)
        }
    }

    internal fun createCoverFluidFloatsFromRows(
        sourceWidth: Int,
        sourceHeight: Int,
        palette: ArtworkPalette,
        size: Int = TEXTURE_SIZE,
        readRow: (y: Int, dst: IntArray) -> Unit,
    ): FloatArray {
        if (size <= 0) return FloatArray(0)
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            return createProportionalFluidFloats(palette = palette, size = size)
        }

        val count = size * size
        val fallbackColor = palette.fluidAnchors.firstOrNull()
            ?: if (palette.isDarkTheme || palette.isOledMode) Color(0xFF2B1D26) else Color(0xFF5D6570)
        val fbR = fallbackColor.red
        val fbG = fallbackColor.green
        val fbB = fallbackColor.blue

        val rBuf = FloatArray(count)
        val gBuf = FloatArray(count)
        val bBuf = FloatArray(count)

        val dstDenom = (size - 1).coerceAtLeast(1).toFloat()
        val maxSrcX = sourceWidth - 1
        val maxSrcY = sourceHeight - 1

        val rowBufA = IntArray(sourceWidth)
        val rowBufB = IntArray(sourceWidth)
        var loadedRowA = -1
        var loadedRowB = -1

        fun resolveRow(targetY: Int): IntArray {
            if (loadedRowA == targetY) return rowBufA
            if (loadedRowB == targetY) return rowBufB
            return if (loadedRowA <= loadedRowB) {
                readRow(targetY, rowBufA)
                loadedRowA = targetY
                rowBufA
            } else {
                readRow(targetY, rowBufB)
                loadedRowB = targetY
                rowBufB
            }
        }

        // 1. Bilinear resample from cover thumbnail to size x size
        for (y in 0 until size) {
            val sy = if (size > 1) y * maxSrcY / dstDenom else 0f
            val y0 = sy.toInt().coerceIn(0, maxSrcY)
            val y1 = (y0 + 1).coerceAtMost(maxSrcY)
            val fy = sy - y0
            val invFy = 1f - fy
            val row0Pixels = resolveRow(y0)
            val row1Pixels = resolveRow(y1)
            val dstRow = y * size
            for (x in 0 until size) {
                val sx = if (size > 1) x * maxSrcX / dstDenom else 0f
                val x0 = sx.toInt().coerceIn(0, maxSrcX)
                val x1 = (x0 + 1).coerceAtMost(maxSrcX)
                val fx = sx - x0
                val invFx = 1f - fx

                val c00 = row0Pixels[x0]
                val c10 = row0Pixels[x1]
                val c01 = row1Pixels[x0]
                val c11 = row1Pixels[x1]

                val w00 = invFx * invFy
                val w10 = fx * invFy
                val w01 = invFx * fy
                val w11 = fx * fy

                val a00 = ((c00 ushr 24) and 0xFF) / 255f
                val a10 = ((c10 ushr 24) and 0xFF) / 255f
                val a01 = ((c01 ushr 24) and 0xFF) / 255f
                val a11 = ((c11 ushr 24) and 0xFF) / 255f

                val r00 = (((c00 ushr 16) and 0xFF) / 255f) * a00 + fbR * (1f - a00)
                val r10 = (((c10 ushr 16) and 0xFF) / 255f) * a10 + fbR * (1f - a10)
                val r01 = (((c01 ushr 16) and 0xFF) / 255f) * a01 + fbR * (1f - a01)
                val r11 = (((c11 ushr 16) and 0xFF) / 255f) * a11 + fbR * (1f - a11)

                val g00 = (((c00 ushr 8) and 0xFF) / 255f) * a00 + fbG * (1f - a00)
                val g10 = (((c10 ushr 8) and 0xFF) / 255f) * a10 + fbG * (1f - a10)
                val g01 = (((c01 ushr 8) and 0xFF) / 255f) * a01 + fbG * (1f - a01)
                val g11 = (((c11 ushr 8) and 0xFF) / 255f) * a11 + fbG * (1f - a11)

                val b00 = ((c00 and 0xFF) / 255f) * a00 + fbB * (1f - a00)
                val b10 = ((c10 and 0xFF) / 255f) * a10 + fbB * (1f - a10)
                val b01 = ((c01 and 0xFF) / 255f) * a01 + fbB * (1f - a01)
                val b11 = ((c11 and 0xFF) / 255f) * a11 + fbB * (1f - a11)

                rBuf[dstRow + x] = r00 * w00 + r10 * w10 + r01 * w01 + r11 * w11
                gBuf[dstRow + x] = g00 * w00 + g10 * w10 + g01 * w01 + g11 * w11
                bBuf[dstRow + x] = b00 * w00 + b10 * w10 + b01 * w01 + b11 * w11
            }
        }

        // 2. 3-pass separable box blur approximating silky Gaussian (sigma ~ 4.5px at 48x48)
        val radius = (size / 12).coerceIn(2, 5)
        val kernelInv = 1f / (radius * 2 + 1)
        val tmpR = FloatArray(count)
        val tmpG = FloatArray(count)
        val tmpB = FloatArray(count)

        repeat(3) {
            for (y in 0 until size) {
                val rowOffset = y * size
                var sumR = 0f
                var sumG = 0f
                var sumB = 0f
                for (dx in -radius..radius) {
                    val idx = rowOffset + dx.coerceIn(0, size - 1)
                    sumR += rBuf[idx]
                    sumG += gBuf[idx]
                    sumB += bBuf[idx]
                }
                for (x in 0 until size) {
                    tmpR[rowOffset + x] = sumR * kernelInv
                    tmpG[rowOffset + x] = sumG * kernelInv
                    tmpB[rowOffset + x] = sumB * kernelInv
                    val outIdx = rowOffset + (x - radius).coerceIn(0, size - 1)
                    val inIdx = rowOffset + (x + radius + 1).coerceIn(0, size - 1)
                    sumR += rBuf[inIdx] - rBuf[outIdx]
                    sumG += gBuf[inIdx] - gBuf[outIdx]
                    sumB += bBuf[inIdx] - bBuf[outIdx]
                }
            }
            for (x in 0 until size) {
                var sumR = 0f
                var sumG = 0f
                var sumB = 0f
                for (dy in -radius..radius) {
                    val idx = dy.coerceIn(0, size - 1) * size + x
                    sumR += tmpR[idx]
                    sumG += tmpG[idx]
                    sumB += tmpB[idx]
                }
                for (y in 0 until size) {
                    val dst = y * size + x
                    rBuf[dst] = sumR * kernelInv
                    gBuf[dst] = sumG * kernelInv
                    bBuf[dst] = sumB * kernelInv
                    val outIdx = (y - radius).coerceIn(0, size - 1) * size + x
                    val inIdx = (y + radius + 1).coerceIn(0, size - 1) * size + x
                    sumR += tmpR[inIdx] - tmpR[outIdx]
                    sumG += tmpG[inIdx] - tmpG[outIdx]
                    sumB += tmpB[inIdx] - tmpB[outIdx]
                }
            }
        }

        // 3. Vibrant chroma lift + theme-aware tone guard + float-precision proportional anchor blend
        val proportionalFloats = createProportionalFluidFloats(palette = palette, size = size)
        val chromaGain = when {
            palette.isAchromatic -> 1.0f
            palette.isOledMode -> 1.24f
            palette.isDarkTheme -> 1.36f
            else -> 1.30f
        }
        val toneMin = when {
            palette.isOledMode -> 0.05f
            palette.isDarkTheme -> 0.11f
            else -> 0.18f
        }
        val toneMax = when {
            palette.isOledMode -> 0.30f
            palette.isDarkTheme -> 0.54f
            else -> 0.60f
        }
        val darkEps = max(toneMin / 2.2f, 0.03f)

        val out = FloatArray(count * 4)
        for (i in 0 until count) {
            val rawR = rBuf[i].coerceIn(0f, 1f)
            val rawG = gBuf[i].coerceIn(0f, 1f)
            val rawB = bBuf[i].coerceIn(0f, 1f)
            val rawLuma = (0.2126f * rawR + 0.7152f * rawG + 0.0722f * rawB).coerceIn(0f, 1f)
            val maxC = max(rawR, max(rawG, rawB))
            val minC = min(rawR, min(rawG, rawB))
            val rawSat = if (maxC > 1e-4f) (maxC - minC) / maxC else 0f

            var r = (rawLuma + (rawR - rawLuma) * chromaGain).coerceIn(0f, 1f)
            var g = (rawLuma + (rawG - rawLuma) * chromaGain).coerceIn(0f, 1f)
            var b = (rawLuma + (rawB - rawLuma) * chromaGain).coerceIn(0f, 1f)

            val base = i * 4
            val palR = proportionalFloats[base]
            val palG = proportionalFloats[base + 1]
            val palB = proportionalFloats[base + 2]

            val smoothS = rawLuma * rawLuma * (3f - 2f * rawLuma)
            val shapedLuma = rawLuma * 0.65f + smoothS * 0.35f
            val targetLuma = toneMin + (toneMax - toneMin) * shapedLuma
            val boostedLuma = 0.2126f * r + 0.7152f * g + 0.0722f * b

            // C-infinity dark-regularized tone transfer anchored to local proportional palette chromaticity.
            val palLuma = max(0.2126f * palR + 0.7152f * palG + 0.0722f * palB, 1e-4f)
            val invPalLuma = darkEps / palLuma
            val scale = (targetLuma / (boostedLuma + darkEps)).coerceIn(0.25f, 2.2f)
            r = ((r + palR * invPalLuma) * scale).coerceIn(0f, 1f)
            g = ((g + palG * invPalLuma) * scale).coerceIn(0f, 1f)
            b = ((b + palB * invPalLuma) * scale).coerceIn(0f, 1f)

            val darkMix = 1f - smoothstepFloat(0f, 0.14f, rawLuma)
            val washoutMix = smoothstepFloat(0.75f, 0.92f, rawLuma) * (1f - smoothstepFloat(0.08f, 0.22f, rawSat))
            val palMix = (0.12f + 0.10f * darkMix + 0.18f * washoutMix).coerceIn(0.12f, 0.34f)
            out[base] = lerpFloat(r, palR, palMix).coerceIn(0f, 1f)
            out[base + 1] = lerpFloat(g, palG, palMix).coerceIn(0f, 1f)
            out[base + 2] = lerpFloat(b, palB, palMix).coerceIn(0f, 1f)
            out[base + 3] = 1f
        }
        return out
    }

    /**
     * Pure Kotlin cover-derived fluid texture synthesizer (`ARGB_8888` projection of [createCoverFluidFloats]).
     */
    fun createCoverFluidPixels(
        sourcePixels: IntArray,
        sourceWidth: Int,
        sourceHeight: Int,
        palette: ArtworkPalette,
        size: Int = TEXTURE_SIZE,
    ): IntArray = floatsToArgbPixels(
        createCoverFluidFloats(
            sourcePixels = sourcePixels,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            palette = palette,
            size = size,
        ),
    )

    /**
     * Synthesizes a smooth, vibrant 48x48 (`RGBA_F16` on API 29+) fluid texture from [artworkBitmap],
     * safely handling hardware bitmaps and falling back to [createProportionalFluidTexture] if invalid.
     */
    fun createCoverFluidTexture(
        artworkBitmap: Bitmap,
        palette: ArtworkPalette,
        size: Int = TEXTURE_SIZE,
    ): Bitmap {
        if (artworkBitmap.isRecycled || artworkBitmap.width <= 0 || artworkBitmap.height <= 0) {
            return createProportionalFluidTexture(palette = palette, size = size)
        }
        val needsSoftCopy = artworkBitmap.config == Bitmap.Config.HARDWARE
        val readable = if (needsSoftCopy) {
            runCatching { artworkBitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
        } else {
            artworkBitmap
        } ?: return createProportionalFluidTexture(palette = palette, size = size)

        val floats = try {
            val w = readable.width
            val h = readable.height
            createCoverFluidFloatsFromRows(
                sourceWidth = w,
                sourceHeight = h,
                palette = palette,
                size = size,
            ) { y, dst ->
                readable.getPixels(dst, 0, w, 0, y, w, 1)
            }
        } finally {
            if (readable !== artworkBitmap) {
                readable.recycle()
            }
        }
        return floatsToBitmap(floats, size = size)
    }

    /**
     * Pure-JVM mirror of the AGSL shader's normalized-space domain-warped orbital lobe field.
     * Used by unit tests to verify distinct spatial contrast across the viewport (no portrait
     * horizontal lobe collapse) and clearly visible temporal drift within 1–2 seconds.
     */
    internal fun evaluateFluidLobeSample(
        uvX: Float,
        uvY: Float,
        timeSeconds: Float,
        palette: ArtworkPalette,
    ): Color {
        val fallback = if (palette.isDarkTheme || palette.isOledMode) Color(0xFF2B1D26) else Color(0xFF5D6570)
        val c0 = palette.fluidAnchors.getOrElse(0) { fallback }
        val c1 = palette.fluidAnchors.getOrElse(1) { c0 }
        val c2 = palette.fluidAnchors.getOrElse(2) { c0 }
        val c3 = palette.fluidAnchors.getOrElse(3) { c1 }

        val rawW = FloatArray(4) { i ->
            max(palette.fluidWeights.getOrElse(i) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[i] }, 0.08f)
        }
        val wSum = rawW.sum().coerceAtLeast(0.001f)
        val wx = rawW[0] / wSum
        val wy = rawW[1] / wSum
        val wz = rawW[2] / wSum
        val ww = rawW[3] / wSum

        val qx = uvX - 0.5f
        val qy = uvY - 0.5f
        val t = timeSeconds

        val w1x = sin(qy * 2.90f + t * 0.42f) * 0.145f + cos(qx * 2.40f - t * 0.34f) * 0.115f
        val w1y = cos(qx * 2.75f + t * 0.38f) * 0.145f + sin(qy * 2.25f + t * 0.31f) * 0.115f
        val q1x = qx + w1x
        val q1y = qy + w1y
        val w2x = sin(q1y * 4.40f - t * 0.48f + 1.25f) * 0.055f + cos(q1x * 3.80f + t * 0.36f) * 0.040f
        val w2y = cos(q1x * 4.10f + t * 0.44f + 2.35f) * 0.055f + sin(q1y * 3.60f - t * 0.33f) * 0.040f
        val wpx = qx + w1x + w2x
        val wpy = qy + w1y + w2y

        fun kernel(dx: Float, dy: Float, sigma: Float, weight: Float): Float {
            val dist2 = dx * dx + dy * dy
            val invTwoSigma2 = 1f / max(2f * sigma * sigma, 0.015f)
            val gauss = exp((-dist2 * invTwoSigma2).toDouble()).toFloat()
            val tail = 0.025f / (dist2 + sigma * sigma + 0.10f)
            return weight * (gauss + tail)
        }

        val k0 = kernel(wpx - (0.24f + 0.25f * sin(t * 0.36f + 0.4f)), wpy - (-0.06f + 0.26f * cos(t * 0.32f + 0.9f)), 0.19f + wx * 0.12f, 0.65f + wx * 1.10f)
        val k1 = kernel(wpx - (-0.26f + 0.26f * cos(t * 0.34f + 1.8f)), wpy - (0.10f + 0.28f * sin(t * 0.39f + 0.5f)), 0.18f + wy * 0.11f, 0.58f + wy * 1.05f)
        val k2 = kernel(wpx - (0.08f + 0.30f * sin(t * 0.31f + 3.1f)), wpy - (-0.38f + 0.22f * cos(t * 0.37f + 2.2f)), 0.18f + wz * 0.11f, 0.52f + wz * 1.00f)
        val k3 = kernel(wpx - (-0.14f + 0.28f * cos(t * 0.30f + 4.4f)), wpy - (0.36f + 0.22f * sin(t * 0.35f + 1.7f)), 0.20f + ww * 0.11f, 0.50f + ww * 0.90f)
        val kHi = kernel(wpx - (0.16f + 0.30f * cos(t * 0.44f + 2.6f)), wpy - (-0.18f + 0.26f * sin(t * 0.38f + 3.7f)), 0.20f, 0.48f)
        val kLo = kernel(wpx - (0.18f + 0.26f * sin(t * 0.29f + 5.1f)), wpy - (0.40f + 0.20f * cos(t * 0.33f + 0.8f)), 0.24f, 0.46f)

        val breath = 1f + 0.08f * sin(t * 0.46f + 0.7f)
        val hiBase = lerp(c0, c1, 0.32f)
        val hiLuma = 0.2126f * hiBase.red + 0.7152f * hiBase.green + 0.0722f * hiBase.blue
        val hiR = ((hiLuma + (hiBase.red - hiLuma) * 1.28f) * 1.38f * breath).coerceIn(0f, 1f)
        val hiG = ((hiLuma + (hiBase.green - hiLuma) * 1.28f) * 1.38f * breath).coerceIn(0f, 1f)
        val hiB = ((hiLuma + (hiBase.blue - hiLuma) * 1.28f) * 1.38f * breath).coerceIn(0f, 1f)

        val loBase = lerp(c3, c0, 0.22f)
        val loR = loBase.red * 0.48f
        val loG = loBase.green * 0.48f
        val loB = loBase.blue * 0.48f

        val kSum = max(k0 + k1 + k2 + k3 + kHi + kLo, 0.0001f)
        val r = ((c0.red * k0 + c1.red * k1 + c2.red * k2 + c3.red * k3 + hiR * kHi + loR * kLo) / kSum).coerceIn(0f, 1f)
        val g = ((c0.green * k0 + c1.green * k1 + c2.green * k2 + c3.green * k3 + hiG * kHi + loG * kLo) / kSum).coerceIn(0f, 1f)
        val b = ((c0.blue * k0 + c1.blue * k1 + c2.blue * k2 + c3.blue * k3 + hiB * kHi + loB * kLo) / kSum).coerceIn(0f, 1f)
        return Color(red = r, green = g, blue = b, alpha = 1f)
    }

    /**
     * Synthesizes a smooth 48x48 (`RGBA_F16` on API 29+) proportional fluid texture directly from
     * [ArtworkPalette] anchors and cover-area weights.
     */
    fun createProportionalFluidTexture(
        palette: ArtworkPalette,
        size: Int = TEXTURE_SIZE,
    ): Bitmap = floatsToBitmap(createProportionalFluidFloats(palette = palette, size = size), size = size)

    /**
     * Synthesizes a smooth 48x48 proportional texture from [ArtworkPalette] as an instant
     * zero-latency fallback before or without a decoded bitmap.
     */
    fun createPaletteFallbackTexture(
        palette: ArtworkPalette,
        size: Int = TEXTURE_SIZE,
    ): Bitmap = createProportionalFluidTexture(palette = palette, size = size)
}

private fun lerpFloat(start: Float, end: Float, fraction: Float): Float =
    start + (end - start) * fraction

private fun smoothstepFloat(edge0: Float, edge1: Float, x: Float): Float {
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
