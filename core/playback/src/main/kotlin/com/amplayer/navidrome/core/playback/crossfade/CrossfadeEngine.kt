package com.amplayer.navidrome.core.playback.crossfade

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.amplayer.navidrome.core.playback.PlaybackAudioSourceObservation
import com.amplayer.navidrome.core.playback.PlayerAudioChain
import com.amplayer.navidrome.core.playback.dsp.DspProcessorChain
import com.amplayer.navidrome.core.playback.dsp.DspSettings
import com.amplayer.navidrome.core.playback.dsp.ReplayGainAudioProcessor
import com.amplayer.navidrome.core.playback.stream.logPlaybackFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal data class CrossfadeTransition(val currentId: String, val nextId: String)

/** Owns the lazily created secondary player and the two app-controlled volume ramps. */
@UnstableApi
internal class CrossfadeEngine(
    private val scope: CoroutineScope,
    private val createSecondaryPlayer: () -> PlayerAudioChain,
    private val onSecondaryPlayerReleased: () -> Unit = {},
) {
    private var fadeJob: Job? = null
    private var focusFadeJob: Job? = null
    private var secondaryChain: PlayerAudioChain? = null
    private var removeSecondaryListener: (() -> Unit)? = null
    private var configureSecondaryGain: ((ReplayGainAudioProcessor) -> Unit)? = null
    private var primaryVolumeBeforeFade: Float? = null
    private var focusVolumeBeforeFade: Float? = null
    private var failedTransition: CrossfadeTransition? = null

    fun resetFailedTransition() {
        failedTransition = null
    }

    val isCrossfading: Boolean
        get() = fadeJob?.isActive == true

    fun maybeStartCrossfade(
        primaryPlayer: ExoPlayer,
        remainingMs: Long,
        effectiveCrossfadeSec: Int,
        transition: CrossfadeTransition,
        isStillCurrent: () -> Boolean,
        nextMediaItem: () -> MediaItem,
        configureReplayGain: (ReplayGainAudioProcessor) -> Unit,
        configureDsp: (DspProcessorChain) -> Unit = {},
        onCrossfadeComplete: (promoted: PlayerAudioChain) -> Boolean,
    ) {
        if (failedTransition != transition) resetFailedTransition()
        if (effectiveCrossfadeSec <= 0 || failedTransition == transition) return
        if (!primaryPlayer.isPlaying || isCrossfading || !isStillCurrent()) return

        val playbackParameters = primaryPlayer.playbackParameters
        val remainingAtCurrentSpeedMs = remainingMs / playbackParameters.speed
        if (remainingAtCurrentSpeedMs <= MIN_REMAINING_MS || remainingAtCurrentSpeedMs > effectiveCrossfadeSec * 1_000L) return

        cancelFades(primaryPlayer)
        val endPositionMs = primaryPlayer.currentPosition + remainingMs
        val fade = scope.launch(start = CoroutineStart.LAZY) {
            var promoted: PlayerAudioChain? = null
            var restoredFullVolume = 1f
            try {
                val chain = createSecondaryPlayer().also { secondaryChain = it }
                val secondary = chain.player
                configureSecondaryGain = configureReplayGain
                configureDsp(chain.dspChain)
                configureReplayGain(chain.replayGain)
                secondary.playbackParameters = playbackParameters
                secondary.volume = 0f
                // Give the secondary player its own source observation so post-promotion telemetry,
                // transcode-offset seek, and decoder retry work identically without sharing state.
                val item = nextMediaItem()
                val secondaryItem = if (item.localConfiguration?.tag is PlaybackAudioSourceObservation) {
                    item.buildUpon().setTag(PlaybackAudioSourceObservation()).build()
                } else {
                    item
                }
                secondary.setMediaItem(secondaryItem)
                secondary.prepare()
                secondary.play()

                fun stillFading(): Boolean {
                    if (!primaryPlayer.isPlaying || !isStillCurrent()) return false
                    secondary.playerError?.let { error ->
                        failedTransition = transition
                        logPlaybackFailure("crossfade", error)
                        return false
                    }
                    return true
                }

                if (!secondary.isPlaying) {
                    if (!stillFading()) return@launch
                    val remainingAtSpeed = (endPositionMs - primaryPlayer.currentPosition) / primaryPlayer.playbackParameters.speed
                    val prepareBudgetMs = remainingAtSpeed.toLong() - MIN_REMAINING_MS
                    if (prepareBudgetMs <= 0 || !awaitSecondaryPlayback(secondary, prepareBudgetMs)) {
                        failedTransition = transition
                        secondary.playerError?.let { logPlaybackFailure("crossfade", it) }
                        return@launch
                    }
                    if (!stillFading()) return@launch
                }
                val fadeStartPositionMs = primaryPlayer.currentPosition
                val fadeDurationMs = (endPositionMs - fadeStartPositionMs -
                    HANDOFF_LEAD_MS * primaryPlayer.playbackParameters.speed).coerceAtLeast(1f)
                val fullVolume = primaryPlayer.volume
                restoredFullVolume = fullVolume
                primaryVolumeBeforeFade = fullVolume
                while (isActive) {
                    if (!stillFading()) return@launch
                    if (!secondary.isPlaying || secondary.playbackParameters != primaryPlayer.playbackParameters) {
                        failedTransition = transition
                        return@launch
                    }
                    val elapsedMs = primaryPlayer.currentPosition - fadeStartPositionMs
                    val progress = (elapsedMs / fadeDurationMs).coerceIn(0f, 1f)
                    primaryPlayer.volume = fullVolume * CrossfadePolicy.logarithmicFadeOutGain(progress)
                    secondary.volume = fullVolume * CrossfadePolicy.logarithmicFadeInGain(progress)
                    if (progress >= 1f) break
                    delay(RAMP_STEP_MS)
                }
                if (!isActive || !stillFading()) return@launch

                // Keep secondary playing continuously at full volume and transfer ownership out
                // before `finally` runs so it is never released or re-seeked.
                primaryPlayer.volume = 0f
                secondary.volume = fullVolume
                removeSecondaryListener?.invoke()
                removeSecondaryListener = null
                promoted = secondaryChain
                secondaryChain = null
                configureSecondaryGain = null
                primaryVolumeBeforeFade = null
                if (fadeJob === coroutineContext[Job]) {
                    fadeJob = null
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                failedTransition = transition
                logPlaybackFailure("crossfade", error)
                return@launch
            } finally {
                // A cancelled or failed crossfade restores the primary volume and releases secondary.
                if (promoted == null && fadeJob === coroutineContext[Job]) {
                    fadeJob = null
                    finishCrossfade(primaryPlayer)
                }
            }
            val promotedChain = promoted ?: return@launch
            val accepted = isActive && isStillCurrent() && onCrossfadeComplete(promotedChain)
            if (!accepted) {
                primaryPlayer.volume = restoredFullVolume
                try {
                    promotedChain.player.release()
                } finally {
                    onSecondaryPlayerReleased()
                }
            }
        }
        fadeJob = fade
        fade.start()
    }

    private suspend fun awaitSecondaryPlayback(secondary: Player, timeoutMs: Long): Boolean {
        val ready = CompletableDeferred<Boolean>()
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) ready.complete(true)
            }

            override fun onPlayerError(error: PlaybackException) {
                ready.complete(false)
            }
        }
        val removeListener = { secondary.removeListener(listener) }
        secondary.addListener(listener)
        removeSecondaryListener = removeListener
        return try {
            when {
                secondary.isPlaying -> true
                secondary.playerError != null -> false
                else -> withTimeoutOrNull(timeoutMs) { ready.await() } == true
            }
        } finally {
            if (removeSecondaryListener === removeListener) {
                removeSecondaryListener = null
                removeListener()
            }
        }
    }

    fun fadeInAfterTransientFocusLoss(player: Player, durationMs: Long = TRANSIENT_FOCUS_FADE_IN_MS) {
        cancelFades(player)
        val fullVolume = player.volume
        focusVolumeBeforeFade = fullVolume
        focusFadeJob = scope.launch {
            val safeDuration = durationMs.coerceAtLeast(50L)
            val startTime = kotlin.time.TimeSource.Monotonic.markNow()
            player.volume = fullVolume * FOCUS_FADE_MIN_VOLUME
            while (isActive) {
                val elapsedMs = startTime.elapsedNow().inWholeMilliseconds
                val progress = (elapsedMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
                val gain = FOCUS_FADE_MIN_VOLUME +
                    (1.0f - FOCUS_FADE_MIN_VOLUME) * CrossfadePolicy.logarithmicFadeInGain(progress)
                player.volume = fullVolume * gain.coerceIn(0f, 1f)
                if (progress >= 1f) break
                delay(RAMP_STEP_MS)
            }
            player.volume = fullVolume
            focusVolumeBeforeFade = null
        }
    }

    fun syncPlaybackParameters(parameters: PlaybackParameters) {
        secondaryChain?.player?.setPlaybackParameters(parameters)
    }

    fun refreshReplayGain() {
        secondaryChain?.let { configureSecondaryGain?.invoke(it.replayGain) }
    }

    fun refreshDsp(settings: DspSettings, directBypass: Boolean) {
        secondaryChain?.dspChain?.applySettings(settings, directBypass)
    }

    fun cancelCrossfade(primaryPlayer: Player?) {
        val fade = fadeJob
        fadeJob = null
        fade?.cancel()
        finishCrossfade(primaryPlayer)
    }

    fun cancelFades(primaryPlayer: Player?) {
        cancelCrossfade(primaryPlayer)
        focusFadeJob?.cancel()
        focusFadeJob = null
        focusVolumeBeforeFade?.let { primaryPlayer?.volume = it }
        focusVolumeBeforeFade = null
    }

    private fun finishCrossfade(primaryPlayer: Player?) {
        primaryVolumeBeforeFade?.let { primaryPlayer?.volume = it }
        primaryVolumeBeforeFade = null
        val secondary = secondaryChain?.player
        secondaryChain = null
        configureSecondaryGain = null
        removeSecondaryListener?.invoke()
        removeSecondaryListener = null
        if (secondary != null) {
            try {
                secondary.release()
            } finally {
                onSecondaryPlayerReleased()
            }
        }
    }

    companion object {
        const val TRANSIENT_FOCUS_FADE_IN_MS: Long = 400L
        private const val MIN_REMAINING_MS = 300L
        private const val RAMP_STEP_MS = 40L
        private const val HANDOFF_LEAD_MS = 120L
        private const val FOCUS_FADE_MIN_VOLUME = 0.05f
    }
}
