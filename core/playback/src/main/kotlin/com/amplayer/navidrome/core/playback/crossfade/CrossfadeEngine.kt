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

internal data class CrossfadeTransition(
    val currentId: String,
    val nextId: String,
    val targetQueueIndex: Int = -1,
) {
    fun matchesItems(other: CrossfadeTransition): Boolean =
        currentId == other.currentId && nextId == other.nextId
}

@UnstableApi
internal data class ClaimedCrossfadePromotion(
    val transition: CrossfadeTransition,
    val promotedChain: PlayerAudioChain,
    val restoredFullVolume: Float,
)

/** Owns the lazily created secondary player and the two app-controlled volume ramps. */
@UnstableApi
internal class CrossfadeEngine(
    private val scope: CoroutineScope,
    private val createSecondaryPlayer: () -> PlayerAudioChain,
    private val onSecondaryPlayerReleased: () -> Unit = {},
    private val elapsedRealtimeMsProvider: (() -> Long)? = null,
    private val applyPrimaryGain: ((Player?, Float) -> Unit)? = null,
) {
    private fun writePrimaryGain(player: Player?, gain: Float) {
        val writer = applyPrimaryGain
        if (writer != null) writer(player, gain) else player?.volume = gain
    }
    private var fadeJob: Job? = null
    private var focusFadeJob: Job? = null
    private var secondaryChain: PlayerAudioChain? = null
    private var activePrimaryDspChain: DspProcessorChain? = null
    private var activeTransition: CrossfadeTransition? = null
    private var standbyStartPositionMs: Long = 0L
    private var isStandbyOnly: Boolean = false
    private var handoffClaimed: Boolean = false
    private var removeSecondaryListener: (() -> Unit)? = null
    private var configureSecondaryGain: ((ReplayGainAudioProcessor) -> Unit)? = null
    private var primaryVolumeBeforeFade: Float? = null
    private var focusVolumeBeforeFade: Float? = null
    private var failedTransition: CrossfadeTransition? = null

    fun resetFailedTransition() {
        failedTransition = null
    }

    fun hasFailedTransition(transition: CrossfadeTransition): Boolean =
        failedTransition?.matchesItems(transition) == true

    val currentTransition: CrossfadeTransition?
        get() = activeTransition

    val hasStandbySecondary: Boolean
        get() = isStandbyOnly && secondaryChain != null

    fun hasStandbyFor(transition: CrossfadeTransition, startPositionMs: Long = 0L): Boolean {
        val active = activeTransition ?: return false
        if (!isStandbyOnly || secondaryChain == null || !active.matchesItems(transition)) return false
        if (kotlin.math.abs(standbyStartPositionMs - startPositionMs.coerceAtLeast(0L)) > STANDBY_POSITION_TOLERANCE_MS) {
            return false
        }
        if (active.targetQueueIndex != transition.targetQueueIndex) {
            activeTransition = transition
        }
        return true
    }

    fun isStandbyForDifferentTransition(transition: CrossfadeTransition): Boolean =
        isStandbyOnly && activeTransition != null && activeTransition?.matchesItems(transition) == false

    val isCrossfading: Boolean
        get() = fadeJob?.isActive == true

    /**
     * Pre-prepares [secondaryChain] silently (`volume = 0f`, `playWhenReady = false`) slightly
     * ahead of the crossfade / Automix window so decoder startup, initial buffer priming, and
     * optional silence-trim pre-positioning at [secondaryStartPositionMs] complete before the
     * overlap ramp begins.
     */
    fun maybePrepareStandby(
        primaryPlayer: ExoPlayer,
        transition: CrossfadeTransition,
        isStillCurrent: () -> Boolean,
        nextMediaItem: () -> MediaItem,
        configureReplayGain: (ReplayGainAudioProcessor) -> Unit,
        configureDsp: (DspProcessorChain) -> Unit = {},
        secondaryStartPositionMs: Long = 0L,
    ) {
        val safeStartPosMs = secondaryStartPositionMs.coerceAtLeast(0L)
        if (failedTransition != null && !hasFailedTransition(transition)) resetFailedTransition()
        if (hasFailedTransition(transition)) return
        if (!primaryPlayer.isPlaying || isCrossfading || !isStillCurrent()) return
        if (hasStandbyFor(transition, safeStartPosMs)) return

        cancelFades(primaryPlayer)
        var createdChain: PlayerAudioChain? = null
        try {
            val chain = createSecondaryPlayer().also {
                createdChain = it
                secondaryChain = it
            }
            activeTransition = transition
            standbyStartPositionMs = safeStartPosMs
            isStandbyOnly = true
            handoffClaimed = false
            val secondary = chain.player
            configureSecondaryGain = configureReplayGain
            configureDsp(chain.dspChain)
            configureReplayGain(chain.replayGain)
            secondary.playbackParameters = primaryPlayer.playbackParameters
            secondary.volume = 0f
            secondary.playWhenReady = false
            val item = nextMediaItem()
            val secondaryItem = if (item.localConfiguration?.tag is PlaybackAudioSourceObservation) {
                item.buildUpon().setTag(PlaybackAudioSourceObservation()).build()
            } else {
                item
            }
            val listener = object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    if (secondaryChain === chain && isStandbyOnly) {
                        failedTransition = transition
                        logPlaybackFailure("crossfade-standby", error)
                        finishCrossfade(primaryPlayer = null)
                    }
                }
            }
            val removeListener = { secondary.removeListener(listener) }
            secondary.addListener(listener)
            removeSecondaryListener = removeListener
            if (safeStartPosMs > 0L) {
                secondary.setMediaItem(secondaryItem, safeStartPosMs)
            } else {
                secondary.setMediaItem(secondaryItem)
            }
            secondary.prepare()
            secondary.playerError?.let { error ->
                failedTransition = transition
                logPlaybackFailure("crossfade-standby", error)
                finishCrossfade(primaryPlayer = null)
            }
        } catch (error: Exception) {
            failedTransition = transition
            logPlaybackFailure("crossfade-standby", error)
            if (createdChain != null) {
                finishCrossfade(primaryPlayer = null)
            }
        }
    }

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
    ) = maybeStartPlannedTransition(
        primaryPlayer = primaryPlayer,
        primaryDspChain = null,
        remainingMs = remainingMs,
        plan = AutomixTransitionPlanner.fixedCrossfadePlan(effectiveCrossfadeSec),
        transition = transition,
        isStillCurrent = isStillCurrent,
        nextMediaItem = nextMediaItem,
        configureReplayGain = configureReplayGain,
        configureDsp = configureDsp,
        onCrossfadeComplete = onCrossfadeComplete,
    )

    fun maybeStartPlannedTransition(
        primaryPlayer: ExoPlayer,
        primaryDspChain: DspProcessorChain?,
        remainingMs: Long,
        plan: AutomixTransitionPlan,
        transition: CrossfadeTransition,
        isStillCurrent: () -> Boolean,
        nextMediaItem: () -> MediaItem,
        configureReplayGain: (ReplayGainAudioProcessor) -> Unit,
        configureDsp: (DspProcessorChain) -> Unit = {},
        onCrossfadeComplete: (promoted: PlayerAudioChain) -> Boolean,
    ) {
        if (failedTransition != null && !hasFailedTransition(transition)) resetFailedTransition()
        if (plan.cutOutRemainingMs <= 0L || plan.overlapDurationMs <= 0L || hasFailedTransition(transition)) return
        if (!primaryPlayer.isPlaying || isCrossfading || !isStillCurrent()) return
        if (activeTransition?.matchesItems(transition) == true && activeTransition?.targetQueueIndex != transition.targetQueueIndex) {
            activeTransition = transition
        }

        val playbackParameters = primaryPlayer.playbackParameters
        val remainingAtCurrentSpeedMs = remainingMs / playbackParameters.speed
        val triggerWindowAtSpeedMs = plan.cutOutRemainingMs / playbackParameters.speed
        if (remainingAtCurrentSpeedMs <= MIN_REMAINING_MS || remainingAtCurrentSpeedMs > triggerWindowAtSpeedMs) return

        val safeStartPosMs = plan.secondaryStartPositionMs.coerceAtLeast(0L)
        val reusableStandby = if (hasStandbyFor(transition, safeStartPosMs) && secondaryChain?.player?.playerError == null) {
            removeSecondaryListener?.invoke()
            removeSecondaryListener = null
            isStandbyOnly = false
            secondaryChain
        } else {
            null
        }
        if (reusableStandby == null) {
            cancelFades(primaryPlayer)
        } else {
            focusFadeJob?.cancel()
            focusFadeJob = null
            focusVolumeBeforeFade?.let { writePrimaryGain(primaryPlayer, it) }
            focusVolumeBeforeFade = null
        }

        activeTransition = transition
        activePrimaryDspChain = primaryDspChain
        standbyStartPositionMs = safeStartPosMs
        isStandbyOnly = false
        handoffClaimed = false
        val endPositionMs = primaryPlayer.currentPosition + remainingMs
        val gainCurve = plan.gainCurve
        val bassSwap = plan.bassSwap
        val plannedOverlapMs = plan.overlapDurationMs
        val isSilenceTrimmedAutomix = !plan.isFallback

        val fade = scope.launch(start = CoroutineStart.LAZY) {
            var promoted: PlayerAudioChain? = null
            var restoredFullVolume = 1f
            try {
                val chain = reusableStandby ?: createSecondaryPlayer().also { secondaryChain = it }
                val secondary = chain.player
                configureSecondaryGain = configureReplayGain
                configureDsp(chain.dspChain)
                configureReplayGain(chain.replayGain)
                secondary.playbackParameters = playbackParameters
                secondary.volume = 0f
                if (bassSwap.enabled) {
                    val (p0, s0) = bassSwap.gainsAt(0f)
                    primaryDspChain?.setTransientAutomixBassSwap(p0, bassSwap.cutoffHz, bassSwap.q)
                    chain.dspChain.setTransientAutomixBassSwap(s0, bassSwap.cutoffHz, bassSwap.q)
                }
                if (reusableStandby == null) {
                    // Give the secondary player its own source observation so post-promotion telemetry,
                    // transcode-offset seek, and decoder retry work identically without sharing state.
                    val item = nextMediaItem()
                    val secondaryItem = if (item.localConfiguration?.tag is PlaybackAudioSourceObservation) {
                        item.buildUpon().setTag(PlaybackAudioSourceObservation()).build()
                    } else {
                        item
                    }
                    if (safeStartPosMs > 0L) {
                        secondary.setMediaItem(secondaryItem, safeStartPosMs)
                    } else {
                        secondary.setMediaItem(secondaryItem)
                    }
                    secondary.prepare()
                }
                secondary.play()

                fun stillFading(): Boolean {
                    if (handoffClaimed || !primaryPlayer.isPlaying || !isStillCurrent()) return false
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
                val fadeStartElapsedMs = elapsedRealtimeMsProvider?.invoke()
                val remainingMediaMs = (endPositionMs - fadeStartPositionMs).coerceAtLeast(1L).toFloat()
                val leadMediaMs = minOf(
                    HANDOFF_LEAD_MS * primaryPlayer.playbackParameters.speed,
                    remainingMediaMs * MAX_HANDOFF_LEAD_FRACTION,
                )
                val maxAvailableFadeMediaMs = (remainingMediaMs - leadMediaMs).coerceAtLeast(1f)
                val fadeDurationMs = if (isSilenceTrimmedAutomix) {
                    minOf(plannedOverlapMs.toFloat(), maxAvailableFadeMediaMs).coerceAtLeast(1f)
                } else {
                    maxAvailableFadeMediaMs
                }
                val fullVolume = if (applyPrimaryGain != null) 1f else primaryPlayer.volume
                restoredFullVolume = fullVolume
                primaryVolumeBeforeFade = fullVolume
                while (isActive) {
                    if (!stillFading()) return@launch
                    if (!secondary.isPlaying || secondary.playbackParameters != primaryPlayer.playbackParameters) {
                        failedTransition = transition
                        return@launch
                    }
                    val mediaElapsedMs = (primaryPlayer.currentPosition - fadeStartPositionMs).coerceAtLeast(0L).toFloat()
                    val wallElapsedMediaMs = if (fadeStartElapsedMs != null) {
                        ((elapsedRealtimeMsProvider.invoke() - fadeStartElapsedMs).coerceAtLeast(0L)).toFloat() *
                            primaryPlayer.playbackParameters.speed
                    } else 0f
                    val elapsedMs = maxOf(mediaElapsedMs, wallElapsedMediaMs)
                    val progress = (elapsedMs / fadeDurationMs).coerceIn(0f, 1f)
                    writePrimaryGain(primaryPlayer, fullVolume * AutomixGainCurves.fadeOutGain(gainCurve, progress))
                    secondary.volume = fullVolume * AutomixGainCurves.fadeInGain(gainCurve, progress)
                    if (bassSwap.enabled) {
                        val (primaryDb, secondaryDb) = bassSwap.gainsAt(progress)
                        primaryDspChain?.setTransientAutomixBassSwap(primaryDb, bassSwap.cutoffHz, bassSwap.q)
                        chain.dspChain.setTransientAutomixBassSwap(secondaryDb, bassSwap.cutoffHz, bassSwap.q)
                    }
                    if (progress >= 1f) break
                    delay(RAMP_STEP_MS)
                }
                if (!isActive || !stillFading()) return@launch

                // Claim atomic single-handoff ownership, zero transient bass-swap coefficients, and
                // keep secondary playing continuously at full volume before `finally` runs.
                handoffClaimed = true
                chain.dspChain.clearTransientAutomixDsp()
                primaryDspChain?.clearTransientAutomixDsp()
                primaryPlayer.volume = 0f
                secondary.volume = fullVolume
                removeSecondaryListener?.invoke()
                removeSecondaryListener = null
                promoted = secondaryChain
                secondaryChain = null
                activePrimaryDspChain = null
                activeTransition = null
                standbyStartPositionMs = 0L
                isStandbyOnly = false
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
                // A cancelled or failed crossfade restores the primary volume, clears bass-swap, and releases secondary.
                if (promoted == null && fadeJob === coroutineContext[Job]) {
                    fadeJob = null
                    finishCrossfade(primaryPlayer)
                }
            }
            val promotedChain = promoted ?: return@launch
            val accepted = isActive && isStillCurrent() && onCrossfadeComplete(promotedChain)
            if (!accepted) {
                writePrimaryGain(primaryPlayer, restoredFullVolume)
                releaseSecondaryPlayerInstance(promotedChain.player)
            }
        }
        fadeJob = fade
        fade.start()
    }

    /**
     * Atomically claims the live (or standby-ready) [secondaryChain] for immediate in-place
     * promotion when `primaryPlayer` reaches EOF early (`AUTO_TRANSITION`) or the user skips
     * forward to [targetNextId], preventing duplicate ~2s intro playback.
     */
    fun claimForImmediatePromotion(
        primaryPlayer: Player?,
        targetNextId: String,
        allowStandbyAtZero: Boolean,
    ): ClaimedCrossfadePromotion? {
        val transition = activeTransition ?: return null
        if (handoffClaimed || transition.nextId != targetNextId) return null
        val chain = secondaryChain ?: return null
        val secondary = chain.player
        if (secondary.playerError != null) return null

        val hasStartedAudio = !isStandbyOnly && (secondary.isPlaying || secondary.currentPosition > 0L)
        val isStandbyReady = allowStandbyAtZero && secondary.playbackState == Player.STATE_READY
        if (!hasStartedAudio && !isStandbyReady) return null

        handoffClaimed = true
        chain.dspChain.clearTransientAutomixDsp()
        activePrimaryDspChain?.clearTransientAutomixDsp()
        activePrimaryDspChain = null
        val restoredFullVolume = primaryVolumeBeforeFade
            ?: focusVolumeBeforeFade
            ?: primaryPlayer?.volume?.takeIf { it > 0f }
            ?: 1f

        // Mute outgoing primary immediately so zero samples of Track B at 0:00 escape on old primary.
        primaryPlayer?.volume = 0f
        removeSecondaryListener?.invoke()
        removeSecondaryListener = null

        secondaryChain = null
        activeTransition = null
        standbyStartPositionMs = 0L
        isStandbyOnly = false
        configureSecondaryGain = null
        primaryVolumeBeforeFade = null
        focusVolumeBeforeFade = null

        val activeFade = fadeJob
        fadeJob = null
        activeFade?.cancel()

        focusFadeJob?.cancel()
        focusFadeJob = null

        secondary.volume = restoredFullVolume
        if (!secondary.isPlaying) {
            secondary.play()
        }

        return ClaimedCrossfadePromotion(
            transition = transition,
            promotedChain = chain,
            restoredFullVolume = restoredFullVolume,
        )
    }

    fun releaseUnacceptedPromotion(chain: PlayerAudioChain) {
        releaseSecondaryPlayerInstance(chain.player)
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
        val fullVolume = if (applyPrimaryGain != null) 1f else player.volume
        focusVolumeBeforeFade = fullVolume
        focusFadeJob = scope.launch {
            val safeDuration = durationMs.coerceAtLeast(50L)
            val startTime = kotlin.time.TimeSource.Monotonic.markNow()
            writePrimaryGain(player, fullVolume * FOCUS_FADE_MIN_VOLUME)
            while (isActive) {
                val elapsedMs = startTime.elapsedNow().inWholeMilliseconds
                val progress = (elapsedMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
                val gain = FOCUS_FADE_MIN_VOLUME + (1.0f - FOCUS_FADE_MIN_VOLUME) * CrossfadePolicy.logarithmicFadeInGain(progress)
                writePrimaryGain(player, fullVolume * gain.coerceIn(0f, 1f))
                if (progress >= 1f) break
                delay(RAMP_STEP_MS)
            }
            writePrimaryGain(player, fullVolume)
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
        focusVolumeBeforeFade?.let { writePrimaryGain(primaryPlayer, it) }
        focusVolumeBeforeFade = null
    }

    private fun finishCrossfade(primaryPlayer: Player?) {
        activePrimaryDspChain?.clearTransientAutomixDsp()
        activePrimaryDspChain = null
        primaryVolumeBeforeFade?.let { writePrimaryGain(primaryPlayer, it) }
        primaryVolumeBeforeFade = null
        val chain = secondaryChain
        chain?.dspChain?.clearTransientAutomixDsp()
        val secondary = chain?.player
        secondaryChain = null
        activeTransition = null
        standbyStartPositionMs = 0L
        isStandbyOnly = false
        configureSecondaryGain = null
        removeSecondaryListener?.invoke()
        removeSecondaryListener = null
        if (secondary != null) releaseSecondaryPlayerInstance(secondary)
    }

    private fun releaseSecondaryPlayerInstance(player: ExoPlayer) {
        try {
            player.release()
        } finally {
            onSecondaryPlayerReleased()
        }
    }

    companion object {
        const val TRANSIENT_FOCUS_FADE_IN_MS: Long = 400L
        const val DEFAULT_STANDBY_PREWARM_LEAD_MS: Long = 2_500L
        const val MIN_TRACK_DURATION_FOR_STANDBY_PREWARM_MS: Long = 20_000L
        const val STANDBY_SETTLE_GUARD_MS: Long = 1_500L
        private const val MIN_REMAINING_MS = 300L
        private const val STANDBY_POSITION_TOLERANCE_MS = 120L
        private const val RAMP_STEP_MS = 40L
        private const val HANDOFF_LEAD_MS = 220L
        private const val MAX_HANDOFF_LEAD_FRACTION = 0.25f
        private const val FOCUS_FADE_MIN_VOLUME = 0.05f
    }
}
