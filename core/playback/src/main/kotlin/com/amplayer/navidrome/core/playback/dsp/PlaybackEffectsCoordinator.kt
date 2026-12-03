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
    private var sleepTimer = SleepTimerState()

    val appliedReplayGainDb: Double? get() = primary?.replayGain?.currentAppliedGainDb
    val effectiveSpeed: Float get() = primary?.player?.playbackParameters?.speed ?: settings.effectiveSpeedConfig.sanitizedSpeed

    fun attach(chain: PlayerAudioChain, createSecondary: () -> PlayerAudioChain, snapshot: PlaybackQueueSnapshot) {
        detach()
        primary = chain
        crossfade = CrossfadeEngine(scope, createSecondary)
        chain.dspChain.applySettings(settings.dspSettings, settings.directBypass)
        applyReplayGain(snapshot)
        chain.player.setPlaybackParameters(settings.effectiveSpeedConfig.toPlaybackParameters())
        onAudioSessionIdChanged(chain.player.audioSessionId)
    }

    fun detach() {
        crossfade?.cancelFades(primary?.player)
        crossfade = null
        primary = null
        sessionEffects.release()
    }

    fun updateSettings(updated: PlaybackSettings, snapshot: PlaybackQueueSnapshot) {
        val previous = settings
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
        if (updated.directBypass != previous.directBypass || updated.effectiveSpeedConfig != previous.effectiveSpeedConfig) {
            chain?.player?.setPlaybackParameters(updated.effectiveSpeedConfig.toPlaybackParameters())
        }
        applyReplayGain(snapshot)
        crossfade?.refreshDsp(updated.dspSettings, updated.directBypass)
        crossfade?.refreshReplayGain()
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
        primary?.player?.let { crossfade?.fadeInAfterTransientFocusLoss(it) }
    }

    fun onSleepTimerChanged(state: SleepTimerState) {
        sleepTimer = state
        if (state.isFadingOut || state.mode == SleepTimerMode.END_OF_CURRENT_TRACK) cancelCrossfade()
    }

    fun setSleepTimerVolume(volume: Float) {
        if (!settings.directBypass) primary?.player?.volume = volume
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

    fun cancelCrossfade() = crossfade?.cancelCrossfade(primary?.player)

    fun maybeCrossfade(
        snapshot: PlaybackQueueSnapshot,
        remainingMs: Long,
        mediaItemAt: (Int) -> MediaItem,
        onComplete: (targetIndex: Int, handoffPositionMs: Long) -> Unit,
    ) {
        val player = primary?.player ?: return
        val engine = crossfade ?: return
        if (remainingMs <= 0 || !player.isPlaying || engine.isCrossfading ||
            sleepTimer.isFadingOut || sleepTimer.mode == SleepTimerMode.END_OF_CURRENT_TRACK
        ) return
        val nextIndex = snapshot.currentIndex + 1
        val nextSong = snapshot.items.getOrNull(nextIndex)?.song ?: return
        val fadeSeconds = CrossfadePolicy.resolveEffectiveCrossfadeSec(
            configuredDurationSec = settings.crossfadeDurationSec,
            currentSong = snapshot.currentItem?.song,
            nextSong = nextSong,
            isShuffleEnabled = snapshot.isShuffleEnabled,
            repeatMode = snapshot.repeatMode,
            directBypass = settings.directBypass,
            hasSessionEqualizer = sessionEffects.state.value.isEnabled,
        )
        if (fadeSeconds == 0) return
        engine.maybeStartCrossfade(
            primaryPlayer = player,
            remainingMs = remainingMs,
            effectiveCrossfadeSec = fadeSeconds,
            nextQueueIndex = nextIndex,
            nextMediaItem = { mediaItemAt(nextIndex) },
            configureReplayGain = {
                configureGain(it, nextSong, snapshot.preferAlbumReplayGain)
            },
            configureDsp = { dspChain ->
                dspChain.applySettings(settings.dspSettings, settings.directBypass)
            },
            onCrossfadeComplete = onComplete,
        )
    }
}
