package com.amplayer.navidrome.core.jelly

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import kotlin.math.roundToInt

/**
 * Single source of truth for global slow-motion time scaling across `:core:jelly`,
 * `:core:liquidglass`, `:core:designsystem-am`, `:core:miniplayer`, `:core:contextmenu`,
 * and any future elastic motion/transition modules.
 *
 * For a unit-mass damped harmonic oscillator, natural frequency scales as `omega_n = sqrt(k)`.
 * Scaling spring stiffness quadratically (`k' = k * f^2`) while keeping damping ratio `zeta`
 * constant stretches motion cleanly by `1 / f` without altering overshoot shape.
 */
@Immutable
object JellyTimeScale {
    const val DEFAULT_TIME_SCALE: Float = 1.0f
    const val MIN_TIME_SCALE: Float = 0.05f
    const val MAX_TIME_SCALE: Float = 4.0f
    const val MIN_BASE_STIFFNESS: Float = 1.0f
    const val MIN_EFFECTIVE_STIFFNESS: Float = 0.5f
    const val MIN_DAMPING: Float = 0.2f
    const val MAX_DAMPING: Float = 2.0f

    fun clampTimeScale(
        timeScale: Float,
        minScale: Float = MIN_TIME_SCALE,
        maxScale: Float = MAX_TIME_SCALE,
    ): Float {
        if (!timeScale.isFinite()) return DEFAULT_TIME_SCALE
        val safeMin = if (minScale.isFinite()) minScale.coerceAtLeast(MIN_TIME_SCALE) else MIN_TIME_SCALE
        val safeMax = if (maxScale.isFinite()) maxScale.coerceAtLeast(safeMin) else MAX_TIME_SCALE
        return timeScale.coerceIn(safeMin, safeMax)
    }

    /**
     * Scales [baseStiffness] by `k' = max(k * timeScale^2, 0.5f)`, strictly clamped to finite
     * positive bounds so Compose `spring()` invariants (`stiffness > 0`) always hold.
     */
    fun effectiveSpringStiffness(
        baseStiffness: Float,
        timeScale: Float = DEFAULT_TIME_SCALE,
        maxScale: Float = MAX_TIME_SCALE,
    ): Float {
        val safeFactor = clampTimeScale(timeScale = timeScale, maxScale = maxScale)
        val safeBase = if (baseStiffness.isFinite()) {
            baseStiffness.coerceAtLeast(MIN_BASE_STIFFNESS)
        } else {
            MIN_BASE_STIFFNESS
        }
        return (safeBase * safeFactor * safeFactor).coerceAtLeast(MIN_EFFECTIVE_STIFFNESS)
    }

    /**
     * Convenience alias for [effectiveSpringStiffness] (`k' = max(k * f^2, 0.5f)`).
     */
    fun scaleStiffness(
        baseStiffness: Float,
        timeScale: Float = DEFAULT_TIME_SCALE,
        maxScale: Float = MAX_TIME_SCALE,
    ): Float = effectiveSpringStiffness(
        baseStiffness = baseStiffness,
        timeScale = timeScale,
        maxScale = maxScale,
    )

    /**
     * Scales a tween duration in milliseconds inversely by [timeScale] (`d' = d / f`),
     * safely bounded within `[minMs, maxMs]`.
     */
    fun scaleDurationMs(
        baseDurationMs: Int,
        timeScale: Float = DEFAULT_TIME_SCALE,
        minMs: Int = 16,
        maxMs: Int = 4000,
    ): Int {
        val safeMin = minMs.coerceAtLeast(1)
        val safeMax = maxMs.coerceAtLeast(safeMin)
        val safeBase = baseDurationMs.coerceAtLeast(1)
        val safeFactor = clampTimeScale(timeScale)
        return (safeBase / safeFactor).roundToInt().coerceIn(safeMin, safeMax)
    }

    fun clampDampingRatio(dampingRatio: Float, fallback: Float = 0.85f): Float =
        if (dampingRatio.isFinite()) dampingRatio.coerceIn(MIN_DAMPING, MAX_DAMPING) else fallback
}

/**
 * Ambient motion time-scale CompositionLocal (`1.0f` real time, `0.5f` 2x slow-mo, `0.25f` 4x
 * slow-mo), bridged automatically by the host design system (`AppleMusicTheme`).
 */
val LocalJellyTimeScale: ProvidableCompositionLocal<Float> =
    compositionLocalOf { JellyTimeScale.DEFAULT_TIME_SCALE }
