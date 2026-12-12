package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.PlaybackParameters
import kotlin.math.roundToInt

/**
 * Playback speed & pitch configuration (M6.7).
 *
 * Supports `0.5x..3.0x` in `0.05x` steps and toggling [lockPitch]:
 * - `lockPitch = true`: preserves original vocal/instrumental pitch (`pitch = 1.0f`).
 * - `lockPitch = false`: vinyl-style linked pitch scaling (`pitch = speed`).
 */
data class PlaybackSpeedConfig(
    val speed: Float = DEFAULT_SPEED,
    val lockPitch: Boolean = true,
) {
    val sanitizedSpeed: Float
        get() = sanitizeSpeed(speed)

    val effectivePitch: Float
        get() = if (lockPitch) DEFAULT_PITCH else sanitizedSpeed

    fun toPlaybackParameters(): PlaybackParameters =
        PlaybackParameters(sanitizedSpeed, effectivePitch)

    companion object {
        const val MIN_SPEED: Float = 0.5f
        const val MAX_SPEED: Float = 3.0f
        const val SPEED_STEP: Float = 0.05f
        const val DEFAULT_SPEED: Float = 1.0f
        const val DEFAULT_PITCH: Float = 1.0f

        val PRESET_SPEEDS: List<Float> = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

        fun sanitizeSpeed(rawSpeed: Float): Float {
            if (!rawSpeed.isFinite()) return DEFAULT_SPEED
            val clamped = rawSpeed.coerceIn(MIN_SPEED, MAX_SPEED)
            val steps = (clamped / SPEED_STEP).roundToInt()
            return (steps * SPEED_STEP).coerceIn(MIN_SPEED, MAX_SPEED)
        }
    }
}
