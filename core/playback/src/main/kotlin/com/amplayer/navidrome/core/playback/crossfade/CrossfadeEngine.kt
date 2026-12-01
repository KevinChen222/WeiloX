package com.amplayer.navidrome.core.playback.crossfade

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.amplayer.navidrome.core.playback.PlaybackAudioSourceObservation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Executes logarithmic crossfade transitions between tracks (M2.6) and smooth 400ms
 * volume fade-in after transient audio focus recovery (M2.11).
 *
 * Secondary crossfade [ExoPlayer] is created lazily ONLY when crossfade is actually active,
 * preserving zero extra memory overhead when crossfade is disabled (`0s`) or exempted during
 * sequential album playback.
 */
@UnstableApi
internal class CrossfadeEngine(
    private val scope: CoroutineScope,
    private val createSecondaryPlayer: () -> ExoPlayer,
) {
    private var fadeJob: Job? = null
    private var focusFadeJob: Job? = null
    private var secondaryPlayer: ExoPlayer? = null
    private var activeCrossfadeTargetIndex: Int? = null

    val isCrossfading: Boolean
        get() = fadeJob?.isActive == true

    /**
     * Evaluates whether a crossfade into [nextMediaItem] at [nextQueueIndex] should start now.
     *
     * When [effectiveCrossfadeSec] > 0 and remaining playback time enters the crossfade window,
     * pre-starts [nextMediaItem] on the lazy secondary player and smoothly ramps primary out
     * and secondary in using [CrossfadePolicy.logarithmicFadeOutGain] / [CrossfadePolicy.logarithmicFadeInGain],
     * then hands off to [onCrossfadeComplete] to advance the primary player seamlessly.
     */
    fun maybeStartCrossfade(
        primaryPlayer: ExoPlayer,
        remainingMs: Long,
        effectiveCrossfadeSec: Int,
        nextQueueIndex: Int,
        nextMediaItem: MediaItem?,
        onCrossfadeComplete: (targetIndex: Int, handoffPositionMs: Long) -> Unit,
    ) {
        if (effectiveCrossfadeSec <= 0 || nextMediaItem == null) return
        if (!primaryPlayer.isPlaying) return
        if (isCrossfading && activeCrossfadeTargetIndex == nextQueueIndex) return

        val crossfadeDurationMs = effectiveCrossfadeSec.toLong() * 1_000L
        if (remainingMs <= 300L || remainingMs > crossfadeDurationMs) return

        cancelCrossfade(primaryPlayer)
        activeCrossfadeTargetIndex = nextQueueIndex

        val actualDurationMs = minOf(crossfadeDurationMs, remainingMs).coerceAtLeast(300L)
        val secondary = obtainSecondaryPlayer()
        secondary.volume = 0f
        // The source tag records opens by the primary player only.
        val secondaryItem = if (nextMediaItem.localConfiguration?.tag is PlaybackAudioSourceObservation) {
            nextMediaItem.buildUpon().setTag(null).build()
        } else {
            nextMediaItem
        }
        secondary.setMediaItem(secondaryItem)
        secondary.prepare()
        secondary.play()

        fadeJob = scope.launch {
            try {
                val startTimeMs = System.currentTimeMillis()
                while (isActive) {
                    val elapsedMs = System.currentTimeMillis() - startTimeMs
                    val progress = (elapsedMs.toFloat() / actualDurationMs.toFloat()).coerceIn(0f, 1f)
                    primaryPlayer.volume = CrossfadePolicy.logarithmicFadeOutGain(progress)
                    secondary.volume = CrossfadePolicy.logarithmicFadeInGain(progress)
                    if (progress >= 1f) break
                    delay(RAMP_STEP_MS)
                }

                val handoffPositionMs = secondary.currentPosition.coerceAtLeast(0L)
                stopAndReleaseSecondary()
                primaryPlayer.volume = 1.0f
                activeCrossfadeTargetIndex = null
                onCrossfadeComplete(nextQueueIndex, handoffPositionMs)
            } finally {
                if (activeCrossfadeTargetIndex == nextQueueIndex) {
                    activeCrossfadeTargetIndex = null
                }
            }
        }
    }

    /**
     * Smooth 400ms volume fade-in invoked when resuming playback after transient audio focus loss (M2.11).
     */
    fun fadeInAfterTransientFocusLoss(
        player: Player,
        durationMs: Long = TRANSIENT_FOCUS_FADE_IN_MS,
    ) {
        focusFadeJob?.cancel()
        focusFadeJob = scope.launch {
            val safeDuration = durationMs.coerceAtLeast(50L)
            val startTimeMs = System.currentTimeMillis()
            player.volume = FOCUS_FADE_MIN_VOLUME
            while (isActive) {
                val elapsedMs = System.currentTimeMillis() - startTimeMs
                val progress = (elapsedMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
                val gain = FOCUS_FADE_MIN_VOLUME +
                    (1.0f - FOCUS_FADE_MIN_VOLUME) * CrossfadePolicy.logarithmicFadeInGain(progress)
                player.volume = gain.coerceIn(0f, 1f)
                if (progress >= 1f) break
                delay(RAMP_STEP_MS)
            }
            player.volume = 1.0f
        }
    }

    fun cancelCrossfade(primaryPlayer: Player? = null) {
        fadeJob?.cancel()
        fadeJob = null
        activeCrossfadeTargetIndex = null
        stopAndReleaseSecondary()
        primaryPlayer?.volume = 1.0f
    }

    fun release() {
        fadeJob?.cancel()
        fadeJob = null
        focusFadeJob?.cancel()
        focusFadeJob = null
        activeCrossfadeTargetIndex = null
        stopAndReleaseSecondary()
    }

    private fun obtainSecondaryPlayer(): ExoPlayer {
        return secondaryPlayer ?: createSecondaryPlayer().also { secondaryPlayer = it }
    }

    private fun stopAndReleaseSecondary() {
        secondaryPlayer?.runCatching {
            stop()
            clearMediaItems()
            release()
        }
        secondaryPlayer = null
    }

    companion object {
        const val TRANSIENT_FOCUS_FADE_IN_MS: Long = 400L
        private const val RAMP_STEP_MS: Long = 40L
        private const val FOCUS_FADE_MIN_VOLUME: Float = 0.05f
    }
}
