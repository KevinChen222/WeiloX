package com.amplayer.navidrome.core.playback.crossfade

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.amplayer.navidrome.core.playback.PlaybackAudioSourceObservation
import com.amplayer.navidrome.core.playback.PlayerAudioChain
import com.amplayer.navidrome.core.playback.dsp.DspProcessorChain
import com.amplayer.navidrome.core.playback.dsp.DspSettings
import com.amplayer.navidrome.core.playback.dsp.ReplayGainAudioProcessor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Owns the lazily created secondary player and the two app-controlled volume ramps. */
@UnstableApi
internal class CrossfadeEngine(
    private val scope: CoroutineScope,
    private val createSecondaryPlayer: () -> PlayerAudioChain,
) {
    private var fadeJob: Job? = null
    private var focusFadeJob: Job? = null
    private var secondaryChain: PlayerAudioChain? = null
    private var configureSecondaryGain: ((ReplayGainAudioProcessor) -> Unit)? = null
    private var primaryVolumeBeforeFade: Float? = null
    private var focusVolumeBeforeFade: Float? = null

    val isCrossfading: Boolean
        get() = fadeJob?.isActive == true

    fun maybeStartCrossfade(
        primaryPlayer: ExoPlayer,
        remainingMs: Long,
        effectiveCrossfadeSec: Int,
        nextQueueIndex: Int,
        nextMediaItem: () -> MediaItem,
        configureReplayGain: (ReplayGainAudioProcessor) -> Unit,
        configureDsp: (DspProcessorChain) -> Unit = {},
        onCrossfadeComplete: (targetIndex: Int, handoffPositionMs: Long) -> Unit,
    ) {
        if (effectiveCrossfadeSec <= 0) return
        if (!primaryPlayer.isPlaying || isCrossfading) return

        val playbackParameters = primaryPlayer.playbackParameters
        val remainingAtCurrentSpeedMs = remainingMs / playbackParameters.speed
        if (remainingAtCurrentSpeedMs <= MIN_REMAINING_MS || remainingAtCurrentSpeedMs > effectiveCrossfadeSec * 1_000L) return

        cancelFades(primaryPlayer)
        val endPositionMs = primaryPlayer.currentPosition + remainingMs
        val chain = createSecondaryPlayer().also { secondaryChain = it }
        val secondary = chain.player
        configureSecondaryGain = configureReplayGain
        configureDsp(chain.dspChain)
        configureReplayGain(chain.replayGain)
        secondary.playbackParameters = playbackParameters
        secondary.volume = 0f
        // The source tag records opens by the primary player only.
        val item = nextMediaItem()
        val secondaryItem = if (item.localConfiguration?.tag is PlaybackAudioSourceObservation) {
            item.buildUpon().setTag(null).build()
        } else {
            item
        }
        secondary.setMediaItem(secondaryItem)
        secondary.prepare()
        secondary.play()

        fadeJob = scope.launch {
            try {
                while (!secondary.isPlaying) {
                    val remainingAtSpeed = (endPositionMs - primaryPlayer.currentPosition) / primaryPlayer.playbackParameters.speed
                    if (!primaryPlayer.isPlaying || remainingAtSpeed <= MIN_REMAINING_MS || secondary.playerError != null) return@launch
                    delay(RAMP_STEP_MS)
                }
                val fadeStartPositionMs = primaryPlayer.currentPosition
                val fadeDurationMs = (endPositionMs - fadeStartPositionMs -
                    RAMP_STEP_MS * primaryPlayer.playbackParameters.speed).coerceAtLeast(1f)
                val fullVolume = primaryPlayer.volume
                primaryVolumeBeforeFade = fullVolume
                while (isActive) {
                    if (!primaryPlayer.isPlaying || !secondary.isPlaying ||
                        secondary.playbackParameters != primaryPlayer.playbackParameters
                    ) return@launch
                    val elapsedMs = primaryPlayer.currentPosition - fadeStartPositionMs
                    val progress = (elapsedMs / fadeDurationMs).coerceIn(0f, 1f)
                    primaryPlayer.volume = fullVolume * CrossfadePolicy.logarithmicFadeOutGain(progress)
                    secondary.volume = fullVolume * CrossfadePolicy.logarithmicFadeInGain(progress)
                    if (progress >= 1f) break
                    delay(RAMP_STEP_MS)
                }

                val handoffPositionMs = secondary.currentPosition.coerceAtLeast(0L)
                finishCrossfade(primaryPlayer)
                onCrossfadeComplete(nextQueueIndex, handoffPositionMs)
            } finally {
                if (secondaryChain === chain) finishCrossfade(primaryPlayer)
            }
        }
    }

    fun fadeInAfterTransientFocusLoss(player: Player, durationMs: Long = TRANSIENT_FOCUS_FADE_IN_MS) {
        cancelFades(player)
        val fullVolume = player.volume
        focusVolumeBeforeFade = fullVolume
        focusFadeJob = scope.launch {
            val safeDuration = durationMs.coerceAtLeast(50L)
            val startTimeMs = System.currentTimeMillis()
            player.volume = fullVolume * FOCUS_FADE_MIN_VOLUME
            while (isActive) {
                val elapsedMs = System.currentTimeMillis() - startTimeMs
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
        fadeJob?.cancel()
        fadeJob = null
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
        secondary?.release()
    }

    companion object {
        const val TRANSIENT_FOCUS_FADE_IN_MS: Long = 400L
        private const val MIN_REMAINING_MS = 300L
        private const val RAMP_STEP_MS = 40L
        private const val FOCUS_FADE_MIN_VOLUME = 0.05f
    }
}
