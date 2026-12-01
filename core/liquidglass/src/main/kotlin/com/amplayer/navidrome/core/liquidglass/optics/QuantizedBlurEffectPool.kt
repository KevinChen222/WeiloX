package com.amplayer.navidrome.core.liquidglass.optics

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import kotlin.math.roundToInt

/**
 * Pure quantization helper mapping normalized blur fraction `[0f, 1f]` and `maxBlurPx` into
 * discrete pixel steps so overlays reuse a tiny bounded set of hardware `RenderEffect` instances
 * instead of allocating per frame, clearing to `0f` at or below [clearThreshold].
 */
fun quantizeBlurRadiusPx(
    fraction: Float,
    maxBlurPx: Float,
    stepPx: Float = 2f,
    clearThreshold: Float = 0.005f,
): Float {
    if (!fraction.isFinite() || !maxBlurPx.isFinite()) return 0f
    if (fraction <= clearThreshold || maxBlurPx <= 0f) return 0f
    val safeStep = if (stepPx.isFinite()) stepPx.coerceAtLeast(0.5f) else 2f
    val raw = fraction.coerceIn(0f, 1f) * maxBlurPx
    val quantized = (raw / safeStep).roundToInt() * safeStep
    return if (quantized < 1f) 0f else quantized.coerceAtMost(maxBlurPx)
}

/**
 * Reusable, bounded single-pass GPU `RenderEffect` blur cache for API 31+ (`Shader.TileMode.CLAMP`,
 * zero white edge halo). Shared by `:core:contextmenu`, full-screen overlays, and future modal or
 * elastic bloom transitions so each surface avoids duplicating `HashMap<Int, RenderEffect>` pools
 * and automatically clears native references on disposal.
 */
@Stable
class QuantizedBlurEffectPool(
    private val maxEntries: Int = 32,
    private val stepPx: Float = 2f,
    private val clearThreshold: Float = 0.005f,
) {
    private val cache = LinkedHashMap<Int, RenderEffect>(maxEntries.coerceAtLeast(4), 0.75f, true)

    val size: Int
        get() = cache.size

    /**
     * Returns a cached hardware blur `RenderEffect` for [fraction] in `[0f, 1f]` scaled up to
     * [maxBlurPx], or `null` when API < 31, fraction <= [clearThreshold], or quantized radius < 1px.
     */
    fun getOrNull(
        fraction: Float,
        maxBlurPx: Float,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): RenderEffect? {
        if (sdkInt < Build.VERSION_CODES.S) return null
        val quantizedPx = quantizeBlurRadiusPx(
            fraction = fraction,
            maxBlurPx = maxBlurPx,
            stepPx = stepPx,
            clearThreshold = clearThreshold,
        )
        return getOrCreateForQuantizedPx(quantizedPx)
    }

    /**
     * Returns a cached hardware blur `RenderEffect` for a direct pixel radius [radiusPx] (e.g.
     * MiniPlayer text melt blur), quantized by [stepPx] and returning `null` below [minRadiusPx]
     * or on API < 31.
     */
    fun getOrNullForRadiusPx(
        radiusPx: Float,
        minRadiusPx: Float = 0.5f,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): RenderEffect? {
        if (sdkInt < Build.VERSION_CODES.S) return null
        if (!radiusPx.isFinite() || radiusPx < minRadiusPx) return null
        val safeStep = if (stepPx.isFinite()) stepPx.coerceAtLeast(0.5f) else 2f
        val quantizedPx = (radiusPx / safeStep).roundToInt() * safeStep
        if (quantizedPx < minRadiusPx) return null
        return getOrCreateForQuantizedPx(quantizedPx)
    }

    private fun getOrCreateForQuantizedPx(quantizedPx: Float): RenderEffect? {
        if (!quantizedPx.isFinite() || quantizedPx < 0.5f) return null
        val key = (quantizedPx * 2f).roundToInt()
        return cache.getOrPut(key) {
            if (cache.size >= maxEntries.coerceAtLeast(4)) {
                val eldest = cache.entries.firstOrNull()?.key
                if (eldest != null) cache.remove(eldest)
            }
            AndroidRenderEffect.createBlurEffect(
                quantizedPx,
                quantizedPx,
                Shader.TileMode.CLAMP,
            ).asComposeRenderEffect()
        }
    }

    fun clear() {
        cache.clear()
    }
}

/**
 * Remembers a [QuantizedBlurEffectPool] scoped to the Composable lifecycle and automatically
 * releases cached GPU `RenderEffect` handles when the host leaves composition.
 */
@Composable
fun rememberQuantizedBlurEffectPool(
    maxEntries: Int = 32,
    stepPx: Float = 2f,
    clearThreshold: Float = 0.005f,
): QuantizedBlurEffectPool {
    val pool = remember(maxEntries, stepPx, clearThreshold) {
        QuantizedBlurEffectPool(
            maxEntries = maxEntries,
            stepPx = stepPx,
            clearThreshold = clearThreshold,
        )
    }
    DisposableEffect(pool) {
        onDispose { pool.clear() }
    }
    return pool
}
