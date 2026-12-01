package com.amplayer.navidrome.core.playback

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Pure-Kotlin monotonic phase-locked playback position interpolator for 60Hz–120Hz UI animations
 * (karaoke word sweep, interlude countdown dots) driven by low-frequency ExoPlayer anchors.
 *
 * Keeps background polling at 250ms (low power / zero extra StateFlow emissions) while producing
 * smooth sub-millisecond continuous playback timestamps that:
 * - Never step backward during continuous playback even under AudioTrack DMA jitter (`±25ms`).
 * - Gently phase-lock toward the authoritative audio clock anchor without abrupt jumps.
 * - Snap immediately on explicit seeks, track switches, repeat discontinuities, or large jumps.
 * - Freeze cleanly when paused or buffering with zero clock runaway.
 */
class PlaybackPositionInterpolator {

    private var anchorPositionMs: Long = 0L
    private var anchorNanos: Long = 0L
    private var isPlaying: Boolean = false
    private var isBuffering: Boolean = false
    private var playbackSpeed: Double = 1.0
    private var durationMs: Long = 0L
    private var trackKey: String = ""
    private var hasInitialized: Boolean = false

    private var displayPositionMs: Double = 0.0
    private var lastSampleNanos: Long = 0L

    @Synchronized
    fun updateAnchor(
        positionMs: Long,
        nowNanos: Long,
        isPlaying: Boolean,
        isBuffering: Boolean,
        playbackSpeed: Float,
        durationMs: Long,
        trackKey: String,
        forceSnap: Boolean = false,
    ) {
        val safePosMs = clampToDuration(positionMs.coerceAtLeast(0L).toDouble(), durationMs)
        val safeSpeed = sanitizeSpeed(playbackSpeed)
        val trackChanged = !hasInitialized || this.trackKey != trackKey
        val shouldHardSnap = forceSnap || trackChanged

        this.anchorPositionMs = safePosMs.roundToLong()
        this.anchorNanos = nowNanos
        this.isPlaying = isPlaying
        this.isBuffering = isBuffering
        this.playbackSpeed = safeSpeed
        this.durationMs = durationMs.coerceAtLeast(0L)
        this.trackKey = trackKey

        if (shouldHardSnap) {
            displayPositionMs = safePosMs
            lastSampleNanos = nowNanos
            hasInitialized = true
            return
        }

        if (!isPlaying || isBuffering) {
            // Hold steady when paused/buffering; avoid tiny backward visual nudges from audio HAL
            // latency on pause while still snapping if the position diverged meaningfully.
            if (abs(safePosMs - displayPositionMs) > PAUSE_HOLD_TOLERANCE_MS) {
                displayPositionMs = safePosMs
            }
            lastSampleNanos = nowNanos
            return
        }

        // Playing continuously: only hard-snap if audio jumped far beyond normal jitter (e.g. external seek).
        if (abs(safePosMs - displayPositionMs) >= HARD_SNAP_THRESHOLD_MS) {
            displayPositionMs = safePosMs
            lastSampleNanos = nowNanos
        }
    }

    @Synchronized
    fun currentPositionMs(nowNanos: Long): Long {
        if (!hasInitialized) return 0L

        if (!isPlaying || isBuffering) {
            lastSampleNanos = nowNanos
            return clampToDuration(displayPositionMs, durationMs).roundToLong()
        }

        val elapsedSinceLastNanos = (nowNanos - lastSampleNanos).coerceAtLeast(0L)
        val elapsedSinceAnchorMs = ((nowNanos - anchorNanos).coerceAtLeast(0L) / NANOS_PER_MS)
            .coerceAtMost(MAX_ANCHOR_EXTRAPOLATION_MS)
        val targetMs = clampToDuration(
            anchorPositionMs.toDouble() + elapsedSinceAnchorMs * playbackSpeed,
            durationMs,
        )

        if (elapsedSinceLastNanos == 0L) {
            return clampToDuration(displayPositionMs, durationMs).roundToLong()
        }

        // If the UI was hidden or suspended for a long gap, snap cleanly to the true audio position.
        if (elapsedSinceLastNanos > MAX_CONTINUOUS_STEP_NANOS) {
            displayPositionMs = targetMs
            lastSampleNanos = nowNanos
            return displayPositionMs.roundToLong()
        }

        val dtMs = elapsedSinceLastNanos / NANOS_PER_MS
        val nominalStepMs = dtMs * playbackSpeed
        val predictedMs = displayPositionMs + nominalStepMs
        val errorMs = targetMs - predictedMs

        val nextPosMs = if (abs(errorMs) >= HARD_SNAP_THRESHOLD_MS) {
            targetMs
        } else if (errorMs >= 0.0) {
            val boost = (errorMs * CATCHUP_GAIN).coerceIn(0.0, MAX_CATCHUP_BOOST)
            val stepped = predictedMs + nominalStepMs * boost
            maxOf(displayPositionMs, minOf(stepped, targetMs))
        } else {
            // Audio anchor is slightly behind our display clock (e.g. AudioTrack DMA jitter):
            // never step backward; gently slow the virtual clock until audio catches up.
            val rateScale = (1.0 + errorMs * SLOWDOWN_GAIN).coerceIn(MIN_SLOWDOWN_SCALE, 1.0)
            maxOf(displayPositionMs, displayPositionMs + nominalStepMs * rateScale)
        }

        displayPositionMs = clampToDuration(nextPosMs, durationMs)
        lastSampleNanos = nowNanos
        return displayPositionMs.roundToLong()
    }

    private fun clampToDuration(valueMs: Double, durationMs: Long): Double {
        val nonNegative = valueMs.coerceAtLeast(0.0)
        return if (durationMs > 0L) minOf(nonNegative, durationMs.toDouble()) else nonNegative
    }

    private fun sanitizeSpeed(speed: Float): Double =
        if (speed.isFinite() && speed > 0f) speed.toDouble().coerceIn(0.25, 4.0) else 1.0

    internal companion object {
        private const val NANOS_PER_MS: Double = 1_000_000.0
        const val HARD_SNAP_THRESHOLD_MS: Double = 350.0
        const val PAUSE_HOLD_TOLERANCE_MS: Double = 60.0
        const val MAX_CONTINUOUS_STEP_NANOS: Long = 250_000_000L
        const val MAX_ANCHOR_EXTRAPOLATION_MS: Double = 1_200.0
        private const val CATCHUP_GAIN: Double = 0.004
        private const val MAX_CATCHUP_BOOST: Double = 0.15
        private const val SLOWDOWN_GAIN: Double = 0.005
        private const val MIN_SLOWDOWN_SCALE: Double = 0.25
    }
}
