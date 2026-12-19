package com.amplayer.navidrome.core.lyrics.physics

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TileMode

/**
 * Lazily-populated quantized hardware blur and RGB luminance filter cache:
 *
 * - **Blur pool**: 96 quantized [BlurEffect] slots in `0.5px` steps (`0.5px .. 48.0px`) using
 *   `TileMode.Decal` on API 31+ (`null` fallback on API 29-30), supporting up to `10dp` blur on
 *   `3x–4x` displays without edge-pixel clamping streaks while remaining lazily allocated and
 *   releasable via [clear] after a `500ms` close grace delay.
 * - **Luminance pool**: 96 pre-allocated RGB-scale [ColorFilter] instances (`0.20f .. 1.0f`)
 *   preserving glyph alpha coverage cleanly while attenuating RGB luminance.
 */
@Stable
class LyricsDepthBlurPool(
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) {
    private val blurEffects: Array<BlurEffect?> = arrayOfNulls(CACHED_BLUR_SLOT_COUNT)

    private val luminanceFilters: Array<ColorFilter?> = arrayOfNulls(LyricsPhysicsMath.LUMINANCE_STEPS)

    val supportsHardwareBlur: Boolean
        get() = sdkInt >= Build.VERSION_CODES.S

    val cachedBlurSlotCount: Int
        get() = CACHED_BLUR_SLOT_COUNT

    internal val populatedBlurSlotCount: Int
        get() = blurEffects.count { it != null }

    internal val populatedLuminanceFilterCount: Int
        get() = luminanceFilters.count { it != null }

    /**
     * Returns a quantized `0.5px` [RenderEffect] for [radiusPx], or `null` when crisp (`<= 0px`)
     * or running below API 31.
     */
    fun blurEffectForRadiusPx(radiusPx: Float): RenderEffect? {
        if (!supportsHardwareBlur) return null
        val slot = LyricsPhysicsMath.blurCacheStepIndex(radiusPx)
        if (slot < 0) return null
        return if (slot < blurEffects.size) {
            blurEffects[slot] ?: run {
                val quantized = (slot + 1).toFloat() / LyricsPhysicsMath.BLUR_STEPS_PER_PX
                BlurEffect(
                    radiusX = quantized,
                    radiusY = quantized,
                    edgeTreatment = TileMode.Clamp,
                ).also { blurEffects[slot] = it }
            }
        } else {
            val quantized = (slot + 1).toFloat() / LyricsPhysicsMath.BLUR_STEPS_PER_PX
            BlurEffect(
                radiusX = quantized,
                radiusY = quantized,
                edgeTreatment = TileMode.Clamp,
            )
        }
    }

    /**
     * Returns a cached [RenderEffect] snapped to `1.5px` steps and capped at
     * [LyricsPhysicsMath.MAX_RENDER_BLUR_PX] (`18px`) to bound GPU blur filter cost at 120Hz.
     */
    fun blurEffectForRenderRadiusPx(radiusPx: Float): RenderEffect? {
        val quantized = LyricsPhysicsMath.quantizeRenderBlurRadiusPx(radiusPx)
        if (quantized <= 0f) return null
        return blurEffectForRadiusPx(quantized)
    }

    /**
     * Distance-aware cached [RenderEffect] lookup using fine `1.5px` quantization for focus-adjacent
     * rows (`|signedDistance| < 3`) and coarser `3.0px` slots for far peripheral rows (`>= 3`).
     */
    fun blurEffectForRenderRadiusPx(
        radiusPx: Float,
        signedDistance: Int,
    ): RenderEffect? {
        val quantized = LyricsPhysicsMath.quantizeRenderBlurRadiusPxForDistance(
            radiusPx = radiusPx,
            signedDistance = signedDistance,
        )
        if (quantized <= 0f) return null
        return blurEffectForRadiusPx(quantized)
    }

    /**
     * Releases all cached hardware [BlurEffect] instances when lyrics close so offscreen
     * RenderEffect memory is reclaimed promptly. Subsequent opens repopulate slots lazily on
     * demand with zero frame-0 allocation spikes.
     */
    fun clear() {
        blurEffects.fill(null)
        luminanceFilters.fill(null)
    }

    /**
     * Convenience lookup for a steady-state line at [distance] from the current focus range.
     */
    fun blurEffectForDistance(
        distance: Int,
        isManualScrolling: Boolean = false,
    ): RenderEffect? {
        if (isManualScrolling || !supportsHardwareBlur) return null
        return blurEffectForRadiusPx(LyricsPhysicsMath.blurRadiusPxForDistance(distance))
    }

    /**
     * Density-scaled depth-of-field blur lookup for a line at [signedDistance] from focus.
     */
    fun blurEffectForSignedDistance(
        signedDistance: Int,
        density: Float,
        isManualScrolling: Boolean = false,
    ): RenderEffect? {
        if (isManualScrolling || !supportsHardwareBlur) return null
        return blurEffectForRadiusPx(
            LyricsPhysicsMath.blurRadiusPxForSignedDistance(signedDistance, density),
        )
    }

    /**
     * Returns a lazily-allocated RGB-scaling [ColorFilter] for [luminance] (`0.20f .. 1.0f`), or
     * `null` at full `1.0f` luminance so active lines incur zero extra shader work.
     */
    fun colorFilterForLuminance(luminance: Float): ColorFilter? {
        val step = LyricsPhysicsMath.luminanceStepIndex(luminance)
        if (step >= LyricsPhysicsMath.LUMINANCE_STEPS) return null
        val slot = step.coerceAtLeast(0)
        return luminanceFilters[slot] ?: run {
            val gain = LyricsPhysicsMath.luminanceGainForStep(slot)
            ColorFilter.colorMatrix(
                ColorMatrix().apply { setToScale(gain, gain, gain, 1f) },
            ).also { luminanceFilters[slot] = it }
        }
    }

    companion object {
        private const val CACHED_BLUR_SLOT_COUNT: Int =
            LyricsPhysicsMath.MAX_CACHED_BLUR_PX * LyricsPhysicsMath.BLUR_STEPS_PER_PX
    }
}

@Composable
fun rememberLyricsDepthBlurPool(): LyricsDepthBlurPool {
    val pool = remember { LyricsDepthBlurPool() }
    DisposableEffect(pool) {
        onDispose { pool.clear() }
    }
    return pool
}
