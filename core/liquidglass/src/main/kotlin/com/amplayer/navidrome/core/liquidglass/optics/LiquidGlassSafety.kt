package com.amplayer.navidrome.core.liquidglass.optics

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Shape
import kotlin.math.max
import kotlin.math.min

const val LIQUID_GLASS_MIN_DIMENSION_PX: Float = 4f
const val LIQUID_GLASS_MIN_LENS_DIMENSION_PX: Float = 8f
const val LIQUID_GLASS_MIN_BLUR_PX: Float = 0.05f
const val HALF_RES_BACKDROP_MIN_BLUR_PX: Float = 8f

/**
 * Resolves the Nyquist-lossless offscreen sampling scale for a blurred Liquid Glass backdrop:
 * - When [blurRadiusPx] >= [HALF_RES_BACKDROP_MIN_BLUR_PX] (e.g. unified `4dp` = `10..16px` on
 *   FHD+/QHD+ displays) and [chromaticAberration] is disabled, `0.5f` sampling with half blur and
 *   refraction radii + `2x` hardware bilinear upsample matches full-resolution optics while
 *   reducing GPU fill-rate and Gaussian blur work by ~4–8x.
 * - Below `8px` blur (e.g. crystal-clear active sliding lenses) or when chromatic dispersion is
 *   requested, stays at `1.0f` full resolution.
 */
fun resolveBackdropSamplingScale(
    blurRadiusPx: Float,
    chromaticAberration: Boolean = false,
    allowHalfRes: Boolean = true,
): Float {
    if (!allowHalfRes || chromaticAberration) return 1f
    if (!blurRadiusPx.isFinite() || blurRadiusPx < HALF_RES_BACKDROP_MIN_BLUR_PX) return 1f
    return 0.5f
}

/**
 * Validated, bounds-clamped optical parameters passed into `kyant0:backdrop`'s `blur()` and
 * `lens()` AGSL effects for a single frame.
 */
@Immutable
data class SafeLiquidGlassEffects(
    val skipAllEffects: Boolean,
    val blurRadiusPx: Float,
    val applyLens: Boolean,
    val refractionHeightPx: Float,
    val refractionAmountPx: Float,
)

/**
 * Returns `true` iff [shape] is a [CornerBasedShape] (including `ContinuousRoundedRectangle`,
 * `ContinuousCapsule`, `RoundedCornerShape`, `CircleShape`, and `AbsoluteRoundedCornerShape`)
 * supported by `kyant0:backdrop`'s `lens()` AGSL shader without throwing.
 */
fun isLiquidGlassLensSupportedShape(shape: Shape): Boolean = shape is CornerBasedShape

/**
 * Pure Kotlin safety clamp for `drawBackdrop` optical effects:
 * - When canvas width/height is non-finite or `minDimension < 4px`, sets [SafeLiquidGlassEffects.skipAllEffects]
 *   so `vibrancy()`, `blur()`, and `lens()` are completely bypassed (preventing zero-size / NaN
 *   AGSL uniform and RenderEffect crashes during attach/layout/scroll transitions).
 * - Clamps `refractionHeightPx` strictly below `minDimension * 0.5f` (`<= 0.40f * minDimension`)
 *   and skips `lens()` for unsupported shapes (such as `RectangleShape`) or tiny surfaces `< 8px`.
 */
fun computeSafeLiquidGlassEffects(
    widthPx: Float,
    heightPx: Float,
    blurRadiusPx: Float,
    refractionHeightPx: Float,
    refractionAmountPx: Float,
    shapeSupportedForLens: Boolean = true,
): SafeLiquidGlassEffects {
    if (!widthPx.isFinite() || !heightPx.isFinite()) {
        return SafeLiquidGlassEffects(
            skipAllEffects = true,
            blurRadiusPx = 0f,
            applyLens = false,
            refractionHeightPx = 0f,
            refractionAmountPx = 0f,
        )
    }

    val minDim = min(widthPx, heightPx)
    if (minDim < LIQUID_GLASS_MIN_DIMENSION_PX) {
        return SafeLiquidGlassEffects(
            skipAllEffects = true,
            blurRadiusPx = 0f,
            applyLens = false,
            refractionHeightPx = 0f,
            refractionAmountPx = 0f,
        )
    }

    val safeBlur = if (blurRadiusPx.isFinite() && blurRadiusPx > LIQUID_GLASS_MIN_BLUR_PX) {
        blurRadiusPx.coerceAtMost(max(minDim * 0.65f, 1f))
    } else {
        0f
    }

    if (!shapeSupportedForLens ||
        minDim < LIQUID_GLASS_MIN_LENS_DIMENSION_PX ||
        !refractionHeightPx.isFinite() ||
        !refractionAmountPx.isFinite() ||
        refractionHeightPx <= 0.5f ||
        refractionAmountPx <= 0.5f
    ) {
        return SafeLiquidGlassEffects(
            skipAllEffects = false,
            blurRadiusPx = safeBlur,
            applyLens = false,
            refractionHeightPx = 0f,
            refractionAmountPx = 0f,
        )
    }

    // Strictly keep 2 * refractionHeight < minDim to guarantee valid SDF refraction gradients.
    val maxSafeHeight = minDim * 0.40f
    val maxSafeAmount = minDim * 0.45f
    val safeHeight = refractionHeightPx.coerceIn(0f, maxSafeHeight)
    val safeAmount = refractionAmountPx.coerceIn(0f, maxSafeAmount)
    val canApplyLens = safeHeight > 0.5f && safeAmount > 0.5f

    return SafeLiquidGlassEffects(
        skipAllEffects = false,
        blurRadiusPx = safeBlur,
        applyLens = canApplyLens,
        refractionHeightPx = if (canApplyLens) safeHeight else 0f,
        refractionAmountPx = if (canApplyLens) safeAmount else 0f,
    )
}

/**
 * Thread-local re-entrancy guard tracking which [LiquidBackdrop] layers are actively recording
 * their source trees into offscreen `GraphicsLayer`s.
 *
 * - Per-token checks (`isRecording(token)`) block recursive self-draw of a backdrop into itself
 *   while allowing nested sibling glass surfaces (e.g. a pinned top bar or detail corner controls
 *   inside an outer browse backdrop) to sample their own already-recorded sibling backdrop without
 *   having their RenderNode overwritten empty during the outer layer's recording pass.
 * - Zero-arg `isRecording()` reports whether any backdrop recording is active on the current
 *   thread (e.g. for behind-dock luminance capture probes).
 */
object LiquidBackdropRecordingGuard {
    private val anonymousDepth: ThreadLocal<Int> = object : ThreadLocal<Int>() {
        override fun initialValue(): Int = 0
    }
    private val activeBackdrops: ThreadLocal<ArrayList<Any>> = object : ThreadLocal<ArrayList<Any>>() {
        override fun initialValue(): ArrayList<Any> = ArrayList(4)
    }

    fun isRecording(): Boolean {
        val anon = anonymousDepth.get() ?: 0
        if (anon > 0) return true
        val list = activeBackdrops.get()
        return list != null && list.isNotEmpty()
    }

    fun isRecording(backdropToken: Any): Boolean {
        val anon = anonymousDepth.get() ?: 0
        if (anon > 0) return true
        val list = activeBackdrops.get() ?: return false
        for (i in 0 until list.size) {
            if (list[i] === backdropToken) return true
        }
        return false
    }

    fun <T> whileRecording(block: () -> T): T = whileRecording(backdropToken = null, block = block)

    fun <T> whileRecording(
        backdropToken: Any?,
        block: () -> T,
    ): T {
        if (backdropToken == null) {
            val prev = anonymousDepth.get() ?: 0
            anonymousDepth.set(prev + 1)
            return try {
                block()
            } finally {
                anonymousDepth.set(prev)
            }
        }
        val list = activeBackdrops.get() ?: ArrayList<Any>(4).also { activeBackdrops.set(it) }
        list.add(backdropToken)
        return try {
            block()
        } finally {
            if (list.isNotEmpty()) {
                list.removeAt(list.lastIndex)
            }
        }
    }
}
