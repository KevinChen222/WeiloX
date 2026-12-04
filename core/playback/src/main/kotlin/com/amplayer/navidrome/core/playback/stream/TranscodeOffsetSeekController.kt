package com.amplayer.navidrome.core.playback.stream

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Planned strategy for executing a user seek request (M2.4).
 */
sealed interface TranscodeSeekPlan {
    /** Seek directly within the current ExoPlayer media source (original file or buffered range). */
    data class LocalPlayerSeek(
        val playerPositionMs: Long,
    ) : TranscodeSeekPlan

    /**
     * Re-request the transcoded stream starting at [timeOffsetSec] via OpenSubsonic `transcodeOffset`.
     *
     * When [bypassCache] is true (`timeOffsetSec > 0`), the stream must bypass full-file `SimpleCache`
     * writes so a truncated offset stream never pollutes the cached full track.
     */
    data class ServerTranscodeOffsetSeek(
        val timeOffsetSec: Int,
        val newBaseOffsetMs: Long,
        val bypassCache: Boolean,
    ) : TranscodeSeekPlan
}

/**
 * Pure state machine tracking `seekBaseOffsetMs` for server-side transcoded streams (M2.4).
 *
 * When Navidrome transcodes audio on the fly, the HTTP response has no byte-range support.
 * Seeking beyond the buffered region issues a new `/rest/stream?timeOffset=<sec>` request and
 * exposes true track progress as `seekBaseOffsetMs + player.currentPosition`.
 */
class TranscodeOffsetSeekController {

    private var pendingSeek: Job? = null

    internal fun cancelPendingSeek() {
        pendingSeek?.cancel()
        pendingSeek = null
    }

    internal fun scheduleRemoteSeek(scope: CoroutineScope, apply: () -> Unit) {
        cancelPendingSeek()
        pendingSeek = scope.launch {
            delay(150L)
            pendingSeek = null
            apply()
        }
    }

    var activeQueueItemId: String? = null
        private set

    var seekBaseOffsetMs: Long = 0L
        private set

    /** Resets base offset to zero whenever playback moves to another queue item. */
    fun onTrackChanged(queueItemId: String?) {
        cancelPendingSeek()
        activeQueueItemId = queueItemId
        seekBaseOffsetMs = 0L
    }

    /** Records the committed server offset after rebuilding the stream at `timeOffsetSec`. */
    fun commitServerOffsetSeek(newBaseOffsetMs: Long) {
        seekBaseOffsetMs = newBaseOffsetMs.coerceAtLeast(0L)
    }

    /** Computes the true track playback position combining server offset and ExoPlayer position. */
    fun resolveEffectivePositionMs(
        playerPositionMs: Long,
        totalDurationMs: Long,
    ): Long {
        val rawPosition = seekBaseOffsetMs + playerPositionMs.coerceAtLeast(0L)
        return if (totalDurationMs > 0L) {
            rawPosition.coerceIn(0L, totalDurationMs)
        } else {
            rawPosition.coerceAtLeast(0L)
        }
    }

    /**
     * Computes remaining duration for [DurationInjectingMediaSource] when playing an offset stream.
     */
    fun remainingDurationMs(totalDurationMs: Long): Long {
        if (totalDurationMs <= 0L) return 0L
        return (totalDurationMs - seekBaseOffsetMs).coerceAtLeast(1_000L)
    }

    /**
     * Determines whether the seek can be satisfied locally or requires an OpenSubsonic
     * `timeOffset` stream reload.
     */
    fun planSeek(
        targetMs: Long,
        bufferedPositionMs: Long,
        totalDurationMs: Long,
        isTranscodedStream: Boolean,
        supportsTranscodeOffset: Boolean,
        isPlayerSeekable: Boolean = true,
    ): TranscodeSeekPlan {
        val clampedTargetMs = if (totalDurationMs > 0L) {
            targetMs.coerceIn(0L, totalDurationMs)
        } else {
            targetMs.coerceAtLeast(0L)
        }

        // Original raw files support native HTTP Range seeking directly.
        if (!isTranscodedStream) {
            return TranscodeSeekPlan.LocalPlayerSeek(playerPositionMs = (clampedTargetMs - seekBaseOffsetMs).coerceAtLeast(0L))
        }

        // Check whether the target lies inside the currently buffered window starting at seekBaseOffsetMs.
        val bufferedEndMs = seekBaseOffsetMs + bufferedPositionMs.coerceAtLeast(0L)
        if (isPlayerSeekable && clampedTargetMs in seekBaseOffsetMs..bufferedEndMs) {
            return TranscodeSeekPlan.LocalPlayerSeek(
                playerPositionMs = (clampedTargetMs - seekBaseOffsetMs).coerceAtLeast(0L),
            )
        }

        // Legacy server without transcodeOffset support: fall back to local ExoPlayer seek
        // (paired with estimateContentLength = true on the stream request).
        if (!supportsTranscodeOffset) {
            val localTarget = (clampedTargetMs - seekBaseOffsetMs).coerceAtLeast(0L)
            return TranscodeSeekPlan.LocalPlayerSeek(playerPositionMs = localTarget)
        }

        val timeOffsetSec = (clampedTargetMs / 1_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val newBaseOffsetMs = timeOffsetSec.toLong() * 1_000L
        return TranscodeSeekPlan.ServerTranscodeOffsetSeek(
            timeOffsetSec = timeOffsetSec,
            newBaseOffsetMs = newBaseOffsetMs,
            bypassCache = shouldBypassCache(timeOffsetSec),
        )
    }

    companion object {
        /**
         * Returns true when `estimateContentLength=true` should be attached as a fallback
         * for servers that do not advertise OpenSubsonic `transcodeOffset`.
         */
        fun shouldEstimateContentLength(
            isTranscodedStream: Boolean,
            supportsTranscodeOffset: Boolean,
        ): Boolean = isTranscodedStream && !supportsTranscodeOffset

        /**
         * Returns true when a stream request carries a non-zero `timeOffset` and must skip
         * writing into the full-track `SimpleCache`.
         */
        fun shouldBypassCache(timeOffsetSec: Int?): Boolean = (timeOffsetSec ?: 0) > 0
    }
}
