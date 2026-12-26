package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlayerAudioChain
import com.amplayer.navidrome.core.playback.crossfade.AutomixPolicy
import com.amplayer.navidrome.core.playback.crossfade.AutomixPolicyInput
import com.amplayer.navidrome.core.playback.crossfade.AutomixTransitionAnalysisState
import com.amplayer.navidrome.core.playback.crossfade.AutomixTransitionAnalyzer
import com.amplayer.navidrome.core.playback.crossfade.AutomixTransitionDecision
import com.amplayer.navidrome.core.playback.crossfade.AutomixTransitionPlan
import com.amplayer.navidrome.core.playback.crossfade.AutomixTransitionPlanner
import com.amplayer.navidrome.core.playback.crossfade.ClaimedCrossfadePromotion
import com.amplayer.navidrome.core.playback.crossfade.CrossfadeEngine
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
    private val automixAnalyzer: AutomixTransitionAnalyzer? = null,
    private val activeMixerStatusProvider: () -> MixerNegotiationStatus = { MixerNegotiationStatus.NOT_APPLICABLE },
    private val isWeakOrMeteredNetworkProvider: () -> Boolean = { false },
    private val onAutomixAnalysisReady: () -> Unit = {},
    private val onPlayerVolumeApplied: (Float) -> Unit = {},
    private val isPlayPauseFadingOutProvider: () -> Boolean = { false },
) {
    private var primary: PlayerAudioChain? = null
    private var crossfade: CrossfadeEngine? = null
    private var settings = PlaybackSettings()
    private var currentSpeedConfig = PlaybackSpeedConfig()
    private var sleepTimer = SleepTimerState()
    internal val gainCompositor = PlayerGainCompositor(onVolumeApplied = onPlayerVolumeApplied)

    val appliedReplayGainDb: Double? get() = primary?.replayGain?.currentAppliedGainDb
    val configuredEffectiveSpeed: Float get() = currentSpeedConfig.sanitizedSpeed
    val effectiveSpeed: Float get() = primary?.player?.playbackParameters?.speed ?: currentSpeedConfig.sanitizedSpeed

    private val SleepTimerState.blocksCrossfade: Boolean
        get() = isFadingOut || mode == SleepTimerMode.END_OF_CURRENT_TRACK

    val canEvaluateCrossfade: Boolean
        get() = settings.isCrossfadeOrAutomixEnabled && !settings.directBypass &&
            !AutomixPolicy.isBitPerfectBypass(settings.outputBackendPreference, activeMixerStatusProvider()) &&
            !sleepTimer.blocksCrossfade && !isPlayPauseFadingOutProvider() &&
            !sessionEffects.state.value.isEnabled && crossfade?.isCrossfading == false

    val activeCrossfadeTransition: CrossfadeTransition?
        get() = crossfade?.currentTransition

    private fun syncOutroStatsTap() {
        val enableTap = settings.effectiveCrossfadeMode == CrossfadeMode.AUTOMIX &&
            !settings.directBypass &&
            !AutomixPolicy.isBitPerfectBypass(settings.outputBackendPreference, activeMixerStatusProvider()) &&
            !sleepTimer.blocksCrossfade &&
            !sessionEffects.state.value.isEnabled
        primary?.dspChain?.setOutroStatsEnabled(enableTap)
    }

    fun resetOutroStatsTap() {
        primary?.dspChain?.resetOutroStats()
        automixAnalyzer?.cancelPending()
    }

    fun attach(
        chain: PlayerAudioChain,
        createSecondary: () -> PlayerAudioChain,
        snapshot: PlaybackQueueSnapshot,
        onSecondaryPlayerReleased: () -> Unit = {},
    ) {
        detach()
        primary = chain
        gainCompositor.resetAll(applyToPlayer = false)
        crossfade = CrossfadeEngine(
            scope = scope, createSecondaryPlayer = createSecondary,
            onSecondaryPlayerReleased = onSecondaryPlayerReleased,
            elapsedRealtimeMsProvider = elapsedRealtimeMsProvider,
            applyPrimaryGain = { player, gain -> if (player != null) gainCompositor.setCrossfadeGain(player, gain) },
        )
        chain.dspChain.applySettings(settings.dspSettings, settings.directBypass)
        syncOutroStatsTap()
        applyReplayGain(snapshot)
        val targetSpeed = settings.effectiveSpeedConfigFor(snapshot.currentItem?.song)
        currentSpeedConfig = targetSpeed
        chain.player.setPlaybackParameters(targetSpeed.toPlaybackParameters())
        onAudioSessionIdChanged(chain.player.audioSessionId)
    }

    fun promotePrimary(promoted: PlayerAudioChain) {
        promoted.dspChain.clearTransientAutomixDsp(); promoted.dspChain.resetOutroStats()
        automixAnalyzer?.cancelPending()
        primary = promoted
        gainCompositor.resetCrossfadeGain(applyToPlayer = false)
        syncOutroStatsTap()
        onAudioSessionIdChanged(promoted.player.audioSessionId)
    }

    fun detach() {
        automixAnalyzer?.clear()
        primary?.dspChain?.clearTransientAutomixDsp(); primary?.dspChain?.setOutroStatsEnabled(false)
        crossfade?.cancelFades(primary?.player)
        crossfade = null; primary = null
        gainCompositor.resetAll(applyToPlayer = false)
        sessionEffects.release()
    }

    fun updateSettings(updated: PlaybackSettings, snapshot: PlaybackQueueSnapshot) {
        val previous = settings
        val previousSpeed = currentSpeedConfig
        settings = updated
        val chain = primary
        chain?.dspChain?.applySettings(updated.dspSettings, updated.directBypass)
        if (updated.directBypass != previous.directBypass) {
            automixAnalyzer?.cancelPending()
            crossfade?.cancelFades(chain?.player)
            sessionEffects.setDirectBypass(updated.directBypass)
            if (updated.directBypass && chain != null) {
                if (sleepTimer.isFadingOut || gainCompositor.effectiveGain < 1f) {
                    gainCompositor.resetAll(chain.player, applyToPlayer = true)
                }
                // Rotate away from the session previously advertised to external effects.
                chain.player.setAudioSessionId(C.AUDIO_SESSION_ID_UNSET)
            }
        } else if (updated.crossfadeDurationSec != previous.crossfadeDurationSec ||
            updated.effectiveCrossfadeMode != previous.effectiveCrossfadeMode ||
            updated.outputBackendPreference != previous.outputBackendPreference
        ) {
            cancelCrossfade()
        }
        syncOutroStatsTap()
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
        val targetSpeed = if (com.amplayer.navidrome.core.playback.usb.UsbExclusiveOutputBridge.isDirectDsdOrDopActive) PlaybackSpeedConfig() else settings.effectiveSpeedConfigFor(snapshot.currentItem?.song)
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
        if ((settings.directBypass || com.amplayer.navidrome.core.playback.usb.UsbExclusiveOutputBridge.isDirectDsdOrDopActive) && parameters != PlaybackParameters.DEFAULT) {
            primary?.player?.setPlaybackParameters(PlaybackParameters.DEFAULT)
        } else {
            crossfade?.syncPlaybackParameters(parameters)
        }
    }

    fun onFocusRecovered() {
        if (settings.directBypass || com.amplayer.navidrome.core.playback.usb.UsbExclusiveOutputBridge.isDirectDsdOrDopActive || sleepTimer.isFadingOut) return
        primary?.player?.takeIf { it.isPlaying }?.let { crossfade?.fadeInAfterTransientFocusLoss(it) }
    }

    fun onSleepTimerChanged(state: SleepTimerState): Boolean {
        val eligibilityChanged = sleepTimer.blocksCrossfade != state.blocksCrossfade
        sleepTimer = state
        if (state.isFadingOut) onPlaybackInterrupted()
        else if (state.blocksCrossfade) cancelCrossfade()
        syncOutroStatsTap()
        return eligibilityChanged
    }

    fun setSleepTimerVolume(volume: Float) {
        if (settings.directBypass || com.amplayer.navidrome.core.playback.usb.UsbExclusiveOutputBridge.isDirectDsdOrDopActive) return
        if (volume < 1f) onPlaybackInterrupted()
        gainCompositor.setSleepTimerGain(primary?.player, volume)
    }

    fun setPlayPauseFadeGain(player: Player?, gain: Float) {
        gainCompositor.setPlayPauseFadeGain(player ?: primary?.player, gain)
    }

    fun cancelCrossfadeForPause(): Float? {
        if (crossfade?.isCrossfading != true) return null
        val liveGain = gainCompositor.effectiveGain
        gainCompositor.resetCrossfadeGain(applyToPlayer = false)
        automixAnalyzer?.cancelPending(); primary?.dspChain?.clearTransientAutomixDsp(); crossfade?.cancelCrossfade(null)
        return liveGain
    }

    fun onEqualizerStateChanged(state: EqualizerState) {
        if (state.isEnabled && !state.isBypassed) cancelCrossfade()
        syncOutroStatsTap()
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
        automixAnalyzer?.cancelPending()
        primary?.dspChain?.clearTransientAutomixDsp()
        crossfade?.cancelFades(primary?.player)
    }

    fun cancelCrossfade() {
        automixAnalyzer?.cancelPending()
        primary?.dspChain?.clearTransientAutomixDsp()
        crossfade?.cancelCrossfade(primary?.player)
    }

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
    ): Long? = maybeCrossfade(snapshot, remainingMs, C.TIME_UNSET, mediaItemForId, isStillCurrent, onComplete)

    fun maybeCrossfade(
        snapshot: PlaybackQueueSnapshot,
        remainingMs: Long,
        trackDurationMs: Long,
        mediaItemForId: (String) -> MediaItem?,
        isStillCurrent: (CrossfadeTransition) -> Boolean,
        onComplete: (CrossfadeTransition, PlayerAudioChain) -> Boolean,
        transcodeProfile: TranscodeProfile = TranscodeProfile.WiFiDefault,
        isCurrentItemPreview: Boolean = false,
    ): Long? {
        val primaryChain = primary ?: return null
        val player = primaryChain.player
        val engine = crossfade ?: return null
        if (remainingMs <= 0 || !player.isPlaying || !canEvaluateCrossfade) {
            if (engine.hasStandbySecondary) engine.cancelCrossfade(player)
            automixAnalyzer?.cancelPending()
            return null
        }
        val current = snapshot.currentItem ?: return null
        val nextQueueIndex = resolveNextCrossfadeQueueIndex(snapshot)
        if (nextQueueIndex == null) {
            if (engine.hasStandbySecondary) engine.cancelCrossfade(player)
            automixAnalyzer?.cancelPending()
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

        val baseInput = AutomixPolicyInput(
            mode = settings.effectiveCrossfadeMode,
            fixedCrossfadeDurationSec = settings.crossfadeDurationSec,
            currentSong = current.song,
            nextSong = nextSong,
            isShuffleEnabled = snapshot.isShuffleEnabled,
            repeatMode = snapshot.repeatMode,
            sourceType = snapshot.sourceContext?.type,
            directBypass = settings.directBypass,
            outputBackendPreference = settings.outputBackendPreference,
            activeMixerStatus = activeMixerStatusProvider(),
            hasSessionEqualizer = sessionEffects.state.value.isEnabled,
            sleepTimerBlocksCrossfade = sleepTimer.blocksCrossfade,
            isCurrentOrNextPreview = isCurrentItemPreview,
            isWeakOrMeteredNetwork = isWeakOrMeteredNetworkProvider(),
        )

        return when (val decision = AutomixPolicy.evaluate(baseInput)) {
            is AutomixTransitionDecision.NativeGapless -> {
                if (engine.hasStandbySecondary) engine.cancelCrossfade(player)
                automixAnalyzer?.cancelPending()
                null
            }

            is AutomixTransitionDecision.FixedCrossfade -> executePlannedSchedule(
                primaryChain = primaryChain,
                engine = engine,
                snapshot = snapshot,
                nextSong = nextSong,
                transition = transition,
                plan = AutomixTransitionPlanner.fixedCrossfadePlan(decision.durationSec),
                remainingMs = remainingMs,
                trackDurationMs = trackDurationMs,
                mediaItemForId = mediaItemForId,
                isStillCurrent = isStillCurrent,
                onComplete = onComplete,
            )

            AutomixTransitionDecision.AutomixEligible -> evaluateAutomixTransition(
                primaryChain = primaryChain,
                engine = engine,
                snapshot = snapshot,
                currentSong = current.song,
                nextSong = nextSong,
                transition = transition,
                baseInput = baseInput,
                remainingMs = remainingMs,
                trackDurationMs = trackDurationMs,
                transcodeProfile = transcodeProfile,
                isCurrentItemPreview = isCurrentItemPreview,
                mediaItemForId = mediaItemForId,
                isStillCurrent = isStillCurrent,
                onComplete = onComplete,
            )
        }
    }

    private fun evaluateAutomixTransition(
        primaryChain: PlayerAudioChain,
        engine: CrossfadeEngine,
        snapshot: PlaybackQueueSnapshot,
        currentSong: Song,
        nextSong: Song,
        transition: CrossfadeTransition,
        baseInput: AutomixPolicyInput,
        remainingMs: Long,
        trackDurationMs: Long,
        transcodeProfile: TranscodeProfile,
        isCurrentItemPreview: Boolean,
        mediaItemForId: (String) -> MediaItem?,
        isStillCurrent: (CrossfadeTransition) -> Boolean,
        onComplete: (CrossfadeTransition, PlayerAudioChain) -> Boolean,
    ): Long? {
        val player = primaryChain.player
        val speed = player.playbackParameters.speed.coerceAtLeast(0.1f)
        val remainingAtSpeedMs = remainingMs / speed

        // Single wakeup near end window — zero background probe or CPU work earlier in the track.
        if (remainingAtSpeedMs > AUTOMIX_ANALYSIS_LEAD_MS) {
            return kotlin.math.ceil(remainingAtSpeedMs - AUTOMIX_ANALYSIS_LEAD_MS).toLong().coerceAtLeast(1L)
        }

        val analyzer = automixAnalyzer
        val effectiveCurrentDurationMs = trackDurationMs
            .takeIf { it != C.TIME_UNSET && it > 0L }
            ?: currentSong.durationMs.takeIf { it > 0L }
            ?: (player.currentPosition.coerceAtLeast(0L) + remainingMs)
        val effectiveNextDurationMs = nextSong.durationMs.takeIf { it > 0L } ?: DEFAULT_UNKNOWN_NEXT_DURATION_MS

        if (analyzer == null) {
            return executeFallbackDecision(
                fallbackDecision = AutomixPolicy.evaluate(baseInput.copy(isNextTrackBufferedForAnalysis = false)),
                primaryChain = primaryChain,
                engine = engine,
                snapshot = snapshot,
                nextSong = nextSong,
                transition = transition,
                remainingMs = remainingMs,
                trackDurationMs = trackDurationMs,
                mediaItemForId = mediaItemForId,
                isStillCurrent = isStillCurrent,
                onComplete = onComplete,
            )
        }

        val analysisState = analyzer.peekOrStartAnalysis(
            transition = transition,
            currentSong = currentSong,
            nextSong = nextSong,
            transcodeProfile = transcodeProfile,
            qualityTier = nextSong.takeIf { it.serverId.isPluginId }?.let { settings.streamingQualityCeiling },
            currentDurationMs = effectiveCurrentDurationMs,
            currentPositionMs = player.currentPosition.coerceAtLeast(0L),
            isCurrentPreview = isCurrentItemPreview,
            liveOutroTap = primaryChain.dspChain.outroStatsTap,
            onReady = onAutomixAnalysisReady,
        )

        return when (analysisState) {
            AutomixTransitionAnalysisState.Pending ->
                minOf(AUTOMIX_PENDING_WAIT_CAP_MS, (remainingAtSpeedMs * 0.25f).toLong().coerceAtLeast(100L))

            is AutomixTransitionAnalysisState.Bypassed -> executeFallbackDecision(
                fallbackDecision = AutomixPolicy.evaluate(
                    baseInput.copy(
                        isCurrentOrNextSabr = analysisState.flags.isSabr,
                        isCurrentOrNextDrm = analysisState.flags.isDrm,
                        isCurrentOrNextPreview = analysisState.flags.isPreview,
                    ),
                ),
                primaryChain = primaryChain,
                engine = engine,
                snapshot = snapshot,
                nextSong = nextSong,
                transition = transition,
                remainingMs = remainingMs,
                trackDurationMs = trackDurationMs,
                mediaItemForId = mediaItemForId,
                isStillCurrent = isStillCurrent,
                onComplete = onComplete,
            )

            AutomixTransitionAnalysisState.NotBuffered -> executeFallbackDecision(
                fallbackDecision = AutomixPolicy.evaluate(baseInput.copy(isNextTrackBufferedForAnalysis = false)),
                primaryChain = primaryChain,
                engine = engine,
                snapshot = snapshot,
                nextSong = nextSong,
                transition = transition,
                remainingMs = remainingMs,
                trackDurationMs = trackDurationMs,
                mediaItemForId = mediaItemForId,
                isStillCurrent = isStillCurrent,
                onComplete = onComplete,
            )

            is AutomixTransitionAnalysisState.Ready -> {
                val plan = AutomixTransitionPlanner.planTransition(
                    outgoing = analysisState.outgoing,
                    incoming = analysisState.incoming,
                    currentTrackDurationMs = effectiveCurrentDurationMs,
                    nextTrackDurationMs = effectiveNextDurationMs,
                    fallbackFixedCrossfadeSec = settings.crossfadeDurationSec,
                )
                if (plan.isGaplessNoOp) {
                    if (engine.hasStandbySecondary) engine.cancelCrossfade(player)
                    null
                } else {
                    executePlannedSchedule(
                        primaryChain = primaryChain,
                        engine = engine,
                        snapshot = snapshot,
                        nextSong = nextSong,
                        transition = transition,
                        plan = plan,
                        remainingMs = remainingMs,
                        trackDurationMs = effectiveCurrentDurationMs,
                        mediaItemForId = mediaItemForId,
                        isStillCurrent = isStillCurrent,
                        onComplete = onComplete,
                    )
                }
            }
        }
    }

    private fun executeFallbackDecision(
        fallbackDecision: AutomixTransitionDecision,
        primaryChain: PlayerAudioChain,
        engine: CrossfadeEngine,
        snapshot: PlaybackQueueSnapshot,
        nextSong: Song,
        transition: CrossfadeTransition,
        remainingMs: Long,
        trackDurationMs: Long,
        mediaItemForId: (String) -> MediaItem?,
        isStillCurrent: (CrossfadeTransition) -> Boolean,
        onComplete: (CrossfadeTransition, PlayerAudioChain) -> Boolean,
    ): Long? = when (fallbackDecision) {
        is AutomixTransitionDecision.FixedCrossfade -> executePlannedSchedule(
            primaryChain, engine, snapshot, nextSong, transition,
            AutomixTransitionPlanner.fixedCrossfadePlan(fallbackDecision.durationSec),
            remainingMs, trackDurationMs, mediaItemForId, isStillCurrent, onComplete,
        )
        else -> {
            if (engine.hasStandbySecondary) engine.cancelCrossfade(primaryChain.player)
            null
        }
    }

    private fun executePlannedSchedule(
        primaryChain: PlayerAudioChain,
        engine: CrossfadeEngine,
        snapshot: PlaybackQueueSnapshot,
        nextSong: Song,
        transition: CrossfadeTransition,
        plan: AutomixTransitionPlan,
        remainingMs: Long,
        trackDurationMs: Long,
        mediaItemForId: (String) -> MediaItem?,
        isStillCurrent: (CrossfadeTransition) -> Boolean,
        onComplete: (CrossfadeTransition, PlayerAudioChain) -> Boolean,
    ): Long? {
        val player = primaryChain.player
        val speed = player.playbackParameters.speed.coerceAtLeast(0.1f)
        val fadeWindowAtSpeedMs = plan.cutOutRemainingMs / speed
        val remainingAtSpeedMs = remainingMs / speed
        val untilFadeWindowMs = remainingAtSpeedMs - fadeWindowAtSpeedMs

        val minDurationForStandbyMs = maxOf(
            CrossfadeEngine.MIN_TRACK_DURATION_FOR_STANDBY_PREWARM_MS.toFloat(),
            (fadeWindowAtSpeedMs + standbyPrewarmLeadMs + CrossfadeEngine.STANDBY_SETTLE_GUARD_MS) * speed,
        ).toLong()
        val canPrewarmStandby = standbyPrewarmLeadMs > 0L &&
            trackDurationMs != C.TIME_UNSET &&
            trackDurationMs >= minDurationForStandbyMs

        if (canPrewarmStandby && untilFadeWindowMs > 0f) {
            val untilPrewarmMs = untilFadeWindowMs - standbyPrewarmLeadMs
            if (untilPrewarmMs > 0f) {
                return kotlin.math.ceil(untilPrewarmMs).toLong().coerceAtLeast(1L)
            }
            if (!engine.hasStandbyFor(transition, plan.secondaryStartPositionMs) &&
                !engine.hasFailedTransition(transition)
            ) {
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
                    secondaryStartPositionMs = plan.secondaryStartPositionMs,
                )
            }
            return kotlin.math.ceil(untilFadeWindowMs).toLong().coerceAtLeast(1L)
        }

        if (untilFadeWindowMs > 0f) {
            return kotlin.math.ceil(untilFadeWindowMs).toLong().coerceAtLeast(1L)
        }

        val mediaItem = mediaItemForId(transition.nextId) ?: return null
        engine.maybeStartPlannedTransition(
            primaryPlayer = player,
            primaryDspChain = primaryChain.dspChain,
            remainingMs = remainingMs,
            plan = plan,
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
        internal const val AUTOMIX_ANALYSIS_LEAD_MS: Long = 22_000L
        private const val AUTOMIX_PENDING_WAIT_CAP_MS: Long = 1_000L
        private const val DEFAULT_UNKNOWN_NEXT_DURATION_MS: Long = 180_000L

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
