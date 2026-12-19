package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlayerAudioChain
import com.amplayer.navidrome.core.playback.crossfade.ClaimedCrossfadePromotion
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
    private val elapsedRealtimeMsProvider: (() -> Long)? = null,
    private val standbyPrewarmLeadMs: Long = CrossfadeEngine.DEFAULT_STANDBY_PREWARM_LEAD_MS,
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

    val activeCrossfadeTransition: CrossfadeTransition?
        get() = crossfade?.currentTransition

    fun attach(
        chain: PlayerAudioChain,
        createSecondary: () -> PlayerAudioChain,
        snapshot: PlaybackQueueSnapshot,
        onSecondaryPlayerReleased: () -> Unit = {},
    ) {
        detach()
        primary = chain
        crossfade = CrossfadeEngine(
            scope = scope,
            createSecondaryPlayer = createSecondary,
            onSecondaryPlayerReleased = onSecondaryPlayerReleased,
            elapsedRealtimeMsProvider = elapsedRealtimeMsProvider,
        )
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

    fun claimCrossfadeForImmediatePromotion(
        targetNextId: String,
        allowStandbyAtZero: Boolean,
    ): ClaimedCrossfadePromotion? = crossfade?.claimForImmediatePromotion(
        primaryPlayer = primary?.player,
        targetNextId = targetNextId,
        allowStandbyAtZero = allowStandbyAtZero,
    )

    fun releaseUnacceptedPromotedPlayer(chain: PlayerAudioChain) {
        crossfade?.releaseUnacceptedPromotion(chain)
    }

    fun maybeCrossfade(
        snapshot: PlaybackQueueSnapshot,
        remainingMs: Long,
        mediaItemForId: (String) -> MediaItem?,
        isStillCurrent: (CrossfadeTransition) -> Boolean,
        onComplete: (CrossfadeTransition, PlayerAudioChain) -> Boolean,
    ): Long? = maybeCrossfade(
        snapshot = snapshot,
        remainingMs = remainingMs,
        trackDurationMs = C.TIME_UNSET,
        mediaItemForId = mediaItemForId,
        isStillCurrent = isStillCurrent,
        onComplete = onComplete,
    )

    fun maybeCrossfade(
        snapshot: PlaybackQueueSnapshot,
        remainingMs: Long,
        trackDurationMs: Long,
        mediaItemForId: (String) -> MediaItem?,
        isStillCurrent: (CrossfadeTransition) -> Boolean,
        onComplete: (CrossfadeTransition, PlayerAudioChain) -> Boolean,
    ): Long? {
        val player = primary?.player ?: return null
        val engine = crossfade ?: return null
        if (remainingMs <= 0 || !player.isPlaying || !canEvaluateCrossfade) return null
        val current = snapshot.currentItem ?: return null
        val nextQueueIndex = resolveNextCrossfadeQueueIndex(snapshot)
        if (nextQueueIndex == null) {
            if (engine.hasStandbySecondary) engine.cancelCrossfade(player)
            return null
        }
        val next = snapshot.items.getOrNull(nextQueueIndex) ?: return null
        val nextSong = next.song
        val transition = CrossfadeTransition(
            currentId = current.queueItemId,
            nextId = next.queueItemId,
            targetQueueIndex = nextQueueIndex,
        )
        if (engine.isStandbyForDifferentTransition(transition)) {
            engine.cancelCrossfade(player)
        }
        val fadeSeconds = CrossfadePolicy.resolveEffectiveCrossfadeSec(
            configuredDurationSec = settings.crossfadeDurationSec,
            currentSong = current.song,
            nextSong = nextSong,
            isShuffleEnabled = snapshot.isShuffleEnabled,
            repeatMode = snapshot.repeatMode,
            directBypass = settings.directBypass,
            hasSessionEqualizer = sessionEffects.state.value.isEnabled,
        )
        if (fadeSeconds == 0) {
            if (engine.hasStandbySecondary) engine.cancelCrossfade(player)
            return null
        }

        val speed = player.playbackParameters.speed.coerceAtLeast(0.1f)
        val fadeWindowMs = fadeSeconds * 1_000L
        val remainingAtSpeedMs = remainingMs / speed
        val untilFadeWindowMs = remainingAtSpeedMs - fadeWindowMs

        val minDurationForStandbyMs = maxOf(
            CrossfadeEngine.MIN_TRACK_DURATION_FOR_STANDBY_PREWARM_MS.toFloat(),
            (fadeWindowMs + standbyPrewarmLeadMs + CrossfadeEngine.STANDBY_SETTLE_GUARD_MS) * speed,
        ).toLong()
        val canPrewarmStandby = standbyPrewarmLeadMs > 0L &&
            trackDurationMs != C.TIME_UNSET &&
            trackDurationMs >= minDurationForStandbyMs

        if (canPrewarmStandby && untilFadeWindowMs > 0f) {
            val untilPrewarmMs = untilFadeWindowMs - standbyPrewarmLeadMs
            if (untilPrewarmMs > 0f) {
                return kotlin.math.ceil(untilPrewarmMs).toLong().coerceAtLeast(1L)
            }
            if (!engine.hasStandbyFor(transition) && !engine.hasFailedTransition(transition)) {
                val mediaItem = mediaItemForId(transition.nextId) ?: return null
                engine.maybePrepareStandby(
                    primaryPlayer = player,
                    transition = transition,
                    isStillCurrent = { isStillCurrent(transition) },
                    nextMediaItem = { mediaItem },
                    configureReplayGain = {
                        configureGain(it, nextSong, snapshot.preferAlbumReplayGain)
                    },
                    configureDsp = { dspChain ->
                        dspChain.applySettings(settings.dspSettings, settings.directBypass)
                    },
                )
            }
            return kotlin.math.ceil(untilFadeWindowMs).toLong().coerceAtLeast(1L)
        }

        if (untilFadeWindowMs > 0f) {
            return kotlin.math.ceil(untilFadeWindowMs).toLong().coerceAtLeast(1L)
        }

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

    companion object {
        internal fun resolveNextCrossfadeQueueIndex(snapshot: PlaybackQueueSnapshot): Int? {
            if (snapshot.items.isEmpty() || snapshot.currentIndex !in snapshot.items.indices) return null
            if (snapshot.repeatMode == RepeatMode.ONE) return null
            val currentId = snapshot.items[snapshot.currentIndex].queueItemId
            val nextLinearIndex = snapshot.currentIndex + 1
            val candidateIndex = when {
                nextLinearIndex in snapshot.items.indices -> nextLinearIndex
                snapshot.repeatMode == RepeatMode.ALL && snapshot.items.size > 1 -> 0
                else -> return null
            }
            return candidateIndex.takeIf { snapshot.items[it].queueItemId != currentId }
        }
    }
}
