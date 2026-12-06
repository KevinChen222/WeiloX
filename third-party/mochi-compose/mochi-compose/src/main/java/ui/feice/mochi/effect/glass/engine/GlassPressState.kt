// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.effect.glass.engine

import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Interactive press and drag luminance bloom state for a glass surface.
 *
 * Uses smooth first-order exponential envelopes: rapid surface illumination on touch down,
 * fingertip tracking during drag, and gentle radial dispersion on release.
 */
@Stable
internal class GlassGlowState(private val scope: CoroutineScope) {
    var surfaceLift: Float by mutableFloatStateOf(0f)
        private set
    var spotAlpha: Float by mutableFloatStateOf(0f)
        private set
    var spotScale: Float by mutableFloatStateOf(1f)
        private set
    var center: Offset by mutableStateOf(Offset.Zero)
        private set

    private var down: Boolean = false
    private var job: Job? = null

    /** Normalized press illumination intensity in `0f..1f`. */
    val progress: Float
        get() = max(surfaceLift, spotAlpha).coerceIn(0f, 1f)

    fun press(at: Offset) {
        center = at
        spotScale = 1f
        down = true
        ensureTicker()
    }

    fun drag(at: Offset) {
        center = at
    }

    fun release() {
        down = false
        ensureTicker()
    }

    private fun ensureTicker() {
        if (job?.isActive == true) return
        job = scope.launch {
            var lastNanos = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val dt = ((now - lastNanos) / 1e9f).coerceIn(0f, 0.05f)
                lastNanos = now
                if (down) {
                    surfaceLift = approach(surfaceLift, 1f, dt, SurfaceAttackSec)
                    spotAlpha = approach(spotAlpha, 1f, dt, SpotAttackSec)
                    if (abs(surfaceLift - 1f) < Epsilon && abs(spotAlpha - 1f) < Epsilon) {
                        surfaceLift = 1f
                        spotAlpha = 1f
                        break
                    }
                } else {
                    surfaceLift = approach(surfaceLift, 0f, dt, SurfaceReleaseSec)
                    spotAlpha = approach(spotAlpha, 0f, dt, SpotReleaseSec)
                    spotScale = approach(spotScale, ReleaseScaleTarget, dt, SpotExpandSec)
                    if (surfaceLift < Epsilon && spotAlpha < Epsilon) {
                        surfaceLift = 0f
                        spotAlpha = 0f
                        break
                    }
                }
            }
        }
    }

    private fun approach(current: Float, target: Float, dt: Float, tau: Float): Float =
        current + (target - current) * (1f - exp(-dt / tau))

    private companion object {
        const val SurfaceAttackSec = 0.020f
        const val SurfaceReleaseSec = 0.045f
        const val SpotAttackSec = 0.055f
        const val SpotReleaseSec = 0.075f
        const val SpotExpandSec = 0.075f
        const val ReleaseScaleTarget = 3.2f
        const val Epsilon = 1e-3f
    }
}

@Composable
internal fun rememberGlassGlowState(): GlassGlowState {
    val scope = rememberCoroutineScope()
    return remember(scope) { GlassGlowState(scope) }
}

/** Tracks press interactions from [interactionSource] into a [GlassGlowState]. */
@Composable
internal fun rememberGlassGlow(interactionSource: InteractionSource?): GlassGlowState? {
    if (interactionSource == null) return null
    val state = rememberGlassGlowState()
    LaunchedEffect(interactionSource, state) {
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> state.press(interaction.pressPosition)
                is PressInteraction.Release, is PressInteraction.Cancel -> state.release()
            }
        }
    }
    return state
}

/**
 * Standard second-order damped harmonic oscillator integrated with fixed-cap sub-steps
 * for stable 60–120Hz glass group layout and press-scale animations.
 */
internal class GlassDampedSpring(
    var omega: Float,
    var zeta: Float,
    initial: Float = 0f,
) {
    var x: Float = initial
    var v: Float = 0f
    var target: Float = initial

    fun step(dt: Float) {
        if (dt <= 0f) return
        val k = omega * omega
        val c = 2f * zeta * omega
        val steps = max(1, ceil(dt / MaxSubStepSec).toInt())
        val h = dt / steps
        repeat(steps) {
            val accel = -k * (x - target) - c * v
            v += accel * h
            x += v * h
        }
    }

    fun snap(value: Float) {
        x = value
        target = value
        v = 0f
    }

    val settled: Boolean
        get() = abs(x - target) < 1e-3f && abs(v) < 1e-3f

    private companion object {
        const val MaxSubStepSec = 0.004f
    }
}
