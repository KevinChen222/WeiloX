package com.amplayer.navidrome.core.liquidglass.optics

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Shape
import kotlin.math.max
import kotlin.math.min

const val LIQUID_GLASS_MIN_DIMENSION_PX: Float = 4f
const val LIQUID_GLASS_MIN_LENS_DIMENSION_PX: Float = 8f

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

    val safeBlur = if (blurRadiusPx.isFinite() && blurRadiusPx > 0.5f) {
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
 * Thread-local re-entrancy guard tracking when a [LiquidBackdrop] is actively recording its source
 * tree into its offscreen `GraphicsLayer`. Any descendant sampling the backdrop while recording
 * skips sampling cleanly, eliminating recursive RenderNode self-draw crashes.
 */
object LiquidBackdropRecordingGuard {
    private val recordingDepth: ThreadLocal<Int> = object : ThreadLocal<Int>() {
        override fun initialValue(): Int = 0
    }

    fun isRecording(): Boolean = (recordingDepth.get() ?: 0) > 0

    fun <T> whileRecording(block: () -> T): T {
        val prev = recordingDepth.get() ?: 0
        recordingDepth.set(prev + 1)
        return try {
            block()
        } finally {
            recordingDepth.set(prev)
        }
    }
}
