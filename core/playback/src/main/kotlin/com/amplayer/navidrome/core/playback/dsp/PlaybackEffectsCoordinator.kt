package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlayerAudioChain
import com.amplayer.navidrome.core.playback.crossfade.CrossfadeEngine
import com.amplayer.navidrome.core.playback.crossfade.CrossfadePolicy
import com.amplayer.navidrome.core.playback.crossfade.CrossfadeTransition
import com.amplayer.navidrome.core.playback.timer.SleepTimerMode
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import kotlinx.coroutines.CoroutineScope

/** Applies effective DSP and transition settings to the player chains on the application looper. */
@UnstableApi
internal class PlaybackEffectsCoordinator(
    private val scope: CoroutineScope,
    private val sessionEffects: AudioEffectsManager,
) {
    private var primary: PlayerAudioChain? = null
    private var crossfade: CrossfadeEngine? = null
    private var settings = PlaybackSettings()
    private var currentSpeedConfig = PlaybackSpeedConfig()
    private var sleepTimer = SleepTimerState()

    val appliedReplayGainDb: Double? get() = primary?.replayGain?.currentAppliedGainDb
    val configuredEffectiveSpeed: Float get() = currentSpeedConfig.sanitizedSpeed
    val effectiveSpeed: Float get() = primary?.player?.playbackParameters?.speed ?: currentSpeedConfig.sanitizedSpeed

    private val SleepTimerState.blocksCrossfade: Boolean
        get() = isFadingOut || mode == SleepTimerMode.END_OF_CURRENT_TRACK

    val canEvaluateCrossfade: Boolean
        get() = settings.crossfadeDurationSec > 0 && !settings.directBypass && !sleepTimer.blocksCrossfade &&
            !sessionEffects.state.value.isEnabled && crossfade?.isCrossfading == false

    fun attach(
        chain: PlayerAudioChain,
        createSecondary: () -> PlayerAudioChain,
        snapshot: PlaybackQueueSnapshot,
        onSecondaryPlayerReleased: () -> Unit = {},
    ) {
        detach()
        primary = chain
        crossfade = CrossfadeEngine(scope, createSecondary, onSecondaryPlayerReleased)
        chain.dspChain.applySettings(settings.dspSettings, settings.directBypass)
        applyReplayGain(snapshot)
        val targetSpeed = settings.effectiveSpeedConfigFor(snapshot.currentItem?.song)
        currentSpeedConfig = targetSpeed
        chain.player.setPlaybackParameters(targetSpeed.toPlaybackParameters())
        onAudioSessionIdChanged(chain.player.audioSessionId)
    }

    fun promotePrimary(promoted: PlayerAudioChain) {
        primary = promoted
        onAudioSessionIdChanged(promoted.player.audioSessionId)
    }

    fun detach() {
        crossfade?.cancelFades(primary?.player)
        crossfade = null
        primary = null
        sessionEffects.release()
    }

    fun updateSettings(updated: PlaybackSettings, snapshot: PlaybackQueueSnapshot) {
        val previous = settings
        val previousSpeed = currentSpeedConfig
        settings = updated
        val chain = primary
        chain?.dspChain?.applySettings(updated.dspSettings, updated.directBypass)
        if (updated.directBypass != previous.directBypass) {
            crossfade?.cancelFades(chain?.player)
            sessionEffects.setDirectBypass(updated.directBypass)
            if (updated.directBypass && chain != null) {
                if (sleepTimer.isFadingOut) chain.player.volume = 1f
                // Rotate away from the session previously advertised to external effects.
                chain.player.setAudioSessionId(C.AUDIO_SESSION_ID_UNSET)
            }
        } else if (updated.crossfadeDurationSec != previous.crossfadeDurationSec) {
            cancelCrossfade()
        }
        val targetSpeed = updated.effectiveSpeedConfigFor(snapshot.currentItem?.song)
        currentSpeedConfig = targetSpeed
        if (updated.directBypass != previous.directBypass || targetSpeed != previousSpeed) {
            chain?.player?.setPlaybackParameters(targetSpeed.toPlaybackParameters())
        }
        applyReplayGain(snapshot)
        crossfade?.refreshDsp(updated.dspSettings, updated.directBypass)
        crossfade?.refreshReplayGain()
    }

    fun applyPlaybackSpeed(snapshot: PlaybackQueueSnapshot): Boolean {
        val previousSpeed = currentSpeedConfig
        val targetSpeed = settings.effectiveSpeedConfigFor(snapshot.currentItem?.song)
        currentSpeedConfig = targetSpeed
        val targetParams = targetSpeed.toPlaybackParameters()
        val player = primary?.player
        val changed = targetSpeed != previousSpeed
        if (changed || (player != null && player.playbackParameters != targetParams)) {
            player?.setPlaybackParameters(targetParams)
        }
        return changed
    }

    fun onAudioSessionIdChanged(sessionId: Int) = sessionEffects.onAudioSessionIdChanged(sessionId)

    fun onPlaybackParametersChanged(parameters: PlaybackParameters) {
        if (settings.directBypass && parameters != PlaybackParameters.DEFAULT) {
            primary?.player?.setPlaybackParameters(PlaybackParameters.DEFAULT)
        } else {
            crossfade?.syncPlaybackParameters(parameters)
        }
    }

    fun onFocusRecovered() {
        if (settings.directBypass || sleepTimer.isFadingOut) return
        primary?.player?.takeIf { it.isPlaying }?.let { crossfade?.fadeInAfterTransientFocusLoss(it) }
    }

    fun onSleepTimerChanged(state: SleepTimerState): Boolean {
        val eligibilityChanged = sleepTimer.blocksCrossfade != state.blocksCrossfade
        sleepTimer = state
        if (state.isFadingOut) onPlaybackInterrupted()
        else if (state.blocksCrossfade) cancelCrossfade()
        return eligibilityChanged
    }

    fun setSleepTimerVolume(volume: Float) {
        if (settings.directBypass) return
        if (volume < 1f) onPlaybackInterrupted()
        primary?.player?.volume = volume
    }

    fun onEqualizerStateChanged(state: EqualizerState) {
        if (state.isEnabled && !state.isBypassed) cancelCrossfade()
    }

    fun applyReplayGain(snapshot: PlaybackQueueSnapshot) {
        primary?.replayGain?.let { configureGain(it, snapshot.currentItem?.song, snapshot.preferAlbumReplayGain) }
    }

    private fun configureGain(processor: ReplayGainAudioProcessor, song: Song?, preferAlbumGain: Boolean) {
        processor.updateReplayGain(
            info = song?.replayGain,
            mode = settings.replayGainMode,
            preferAlbumGain = preferAlbumGain,
            preAmpDb = settings.replayGainPreAmpDb,
            preventClipping = settings.dspSettings.replayGainPreventClipping,
        )
    }

    fun onPlaybackInterrupted() {
        crossfade?.cancelFades(primary?.player)
    }

    fun cancelCrossfade() = crossfade?.cancelCrossfade(primary?.player)

    fun resetCrossfadeAttempt() = crossfade?.resetFailedTransition()

    fun maybeCrossfade(
        snapshot: PlaybackQueueSnapshot,
        remainingMs: Long,
        mediaItemForId: (String) -> MediaItem?,
        isStillCurrent: (CrossfadeTransition) -> Boolean,
        onComplete: (CrossfadeTransition, PlayerAudioChain) -> Boolean,
    ): Long? {
        val player = primary?.player ?: return null
        val engine = crossfade ?: return null
        if (remainingMs <= 0 || !player.isPlaying || !canEvaluateCrossfade) return null
        val current = snapshot.currentItem ?: return null
        val next = snapshot.items.getOrNull(snapshot.currentIndex + 1) ?: return null
        val nextSong = next.song
        val transition = CrossfadeTransition(current.queueItemId, next.queueItemId)
        val fadeSeconds = CrossfadePolicy.resolveEffectiveCrossfadeSec(
            configuredDurationSec = settings.crossfadeDurationSec,
            currentSong = snapshot.currentItem?.song,
            nextSong = nextSong,
            isShuffleEnabled = snapshot.isShuffleEnabled,
            repeatMode = snapshot.repeatMode,
            directBypass = settings.directBypass,
            hasSessionEqualizer = sessionEffects.state.value.isEnabled,
        )
        if (fadeSeconds == 0) return null
        val untilWindowMs = remainingMs / player.playbackParameters.speed - fadeSeconds * 1_000L
        if (untilWindowMs > 0) return kotlin.math.ceil(untilWindowMs).toLong()

        val mediaItem = mediaItemForId(transition.nextId) ?: return null
        engine.maybeStartCrossfade(
            primaryPlayer = player,
            remainingMs = remainingMs,
            effectiveCrossfadeSec = fadeSeconds,
            transition = transition,
            isStillCurrent = { isStillCurrent(transition) },
            nextMediaItem = { mediaItem },
            configureReplayGain = {
                configureGain(it, nextSong, snapshot.preferAlbumReplayGain)
            },
            configureDsp = { dspChain ->
                dspChain.applySettings(settings.dspSettings, settings.directBypass)
            },
            onCrossfadeComplete = { onComplete(transition, it) },
        )
        return null
    }
}
