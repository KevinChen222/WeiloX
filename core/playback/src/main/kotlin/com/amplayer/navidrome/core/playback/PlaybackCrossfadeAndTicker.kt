package com.amplayer.navidrome.core.playback

import androidx.annotation.MainThread
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.crossfade.CrossfadeTransition
import com.amplayer.navidrome.core.playback.dsp.AudioEffectsManager
import com.amplayer.navidrome.core.playback.dsp.PlaybackEffectsCoordinator
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.playback.timer.SleepTimerController
import com.amplayer.navidrome.core.playback.usb.UsbExclusiveOutputBridge
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Main-thread collaborator owned by [PlaybackEngine] that drives the screen-off coalesced
 * progress ticker, position interpolation anchor, UI state snapshot refresh, and crossfade
 * ramp/primary-player promotion.
 */
@UnstableApi
internal class PlaybackCrossfadeAndTicker(
    private val host: PlaybackEngineHost,
    private val uiState: MutableStateFlow<PlaybackUiState>,
    private val networkStreamPolicy: NetworkStreamPolicy,
    private val sleepTimerController: SleepTimerController,
    private val audioEffectsManager: AudioEffectsManager,
    private val queueRestoreCoordinator: QueueRestoreCoordinator,
    private val audioOutputFallbackCoordinator: AudioOutputFallbackCoordinator,
    private val autoplayQueueFeeder: AutoplayQueueFeeder,
    private val elapsedRealtimeNanosProvider: () -> Long,
    private val elapsedRealtimeMsProvider: () -> Long,
    private val isOplusNativeLyricsPlatform: Boolean,
    private val detachOutgoingPlayer: (oldExo: ExoPlayer) -> Unit,
    private val bindPromotedPrimary: (normalizedPromoted: PlayerAudioChain) -> Unit,
    private val runPromotionPlaylistMutation: (promotedExo: ExoPlayer, mutation: () -> Unit) -> Unit,
    private val finalizePromotedPlayer: (oldChain: PlayerAudioChain, normalizedPromoted: PlayerAudioChain) -> Unit,
) {
    private var progressTickerJob: Job? = null
    private val progressWakeups = Channel<Unit>(Channel.CONFLATED)
    private var isScreenInteractive: () -> Boolean = { true }
    private var lastPersistedPositionElapsedMs: Long = 0L
    private var lastTelemetryRefreshElapsedMs: Long = 0L
    private val positionInterpolator = PlaybackPositionInterpolator()
    private val scratchPeriod = Timeline.Period()
    private val scratchWindow = Timeline.Window()
    private var cachedTrackKeyQueueItemId: String? = null
    private var cachedTrackKeyServerIdValue: String? = null
    private var cachedTrackKeySongId: String? = null
    private var cachedTrackKey: String = "__"

    fun resolveTrackKey(queueItemId: String?, song: Song?): String {
        val serverIdValue = song?.serverId?.value
        val songId = song?.id
        if (queueItemId == cachedTrackKeyQueueItemId &&
            serverIdValue == cachedTrackKeyServerIdValue &&
            songId == cachedTrackKeySongId
        ) {
            return cachedTrackKey
        }
        val built = "${queueItemId.orEmpty()}_${serverIdValue.orEmpty()}_${songId.orEmpty()}"
        cachedTrackKeyQueueItemId = queueItemId
        cachedTrackKeyServerIdValue = serverIdValue
        cachedTrackKeySongId = songId
        cachedTrackKey = built
        return built
    }

    fun setScreenInteractiveProvider(provider: () -> Boolean) {
        isScreenInteractive = provider
    }

    fun resetScreenInteractiveProvider() {
        isScreenInteractive = { true }
    }

    fun currentInterpolatedPositionMs(): Long =
        positionInterpolator.currentPositionMs(elapsedRealtimeNanosProvider())

    fun updateInterpolatorAnchor(
        positionMs: Long,
        nowNanos: Long = elapsedRealtimeNanosProvider(),
        isPlaying: Boolean,
        isBuffering: Boolean,
        playbackSpeed: Float,
        durationMs: Long,
        trackKey: String,
        forceSnap: Boolean,
    ) {
        positionInterpolator.updateAnchor(
            positionMs = positionMs,
            nowNanos = nowNanos,
            isPlaying = isPlaying,
            isBuffering = isBuffering,
            playbackSpeed = playbackSpeed,
            durationMs = durationMs,
            trackKey = trackKey,
            forceSnap = forceSnap,
        )
    }

    fun refreshUiState(forceSnapClock: Boolean = false, progressOnly: Boolean = false) {
        if (forceSnapClock) wake()
        val snapshot = host.queueManager.currentSnapshot
        val exo = host.player
        val currentSong = snapshot.currentItem?.song
        val durationMs = audioOutputFallbackCoordinator.resolveDurationMs(exo, currentSong)
        val nowNanos = elapsedRealtimeNanosProvider()
        val positionMs = if (!progressOnly && exo != null && exo.playbackState != Player.STATE_IDLE) {
            audioOutputFallbackCoordinator.currentEffectivePositionMs(exo, currentSong)
        } else {
            snapshot.positionMs
        }
        val isPlayingNow = host.isEffectivelyPlaying(exo)
        val isBufferingNow = exo?.playbackState == Player.STATE_BUFFERING
        val baseOffsetMs = if (host.seekController.activeQueueItemId == snapshot.currentItem?.queueItemId) {
            host.seekController.seekBaseOffsetMs
        } else {
            0L
        }
        val bufferedPositionMs = exo?.bufferedPosition?.takeIf { it >= 0L }?.let { raw ->
            (baseOffsetMs + raw).coerceAtLeast(positionMs)
        } ?: 0L
        val activeAudioFocusNow = exo != null && (
            isPlayingNow ||
                (exo.playWhenReady && exo.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE)
            )
        updateInterpolatorAnchor(
            positionMs = positionMs,
            nowNanos = nowNanos,
            isPlaying = isPlayingNow,
            isBuffering = isBufferingNow,
            playbackSpeed = host.effects.effectiveSpeed,
            durationMs = durationMs,
            trackKey = resolveTrackKey(snapshot.currentItem?.queueItemId, currentSong),
            forceSnap = forceSnapClock,
        )

        if (progressOnly) {
            uiState.update {
                it.copy(
                    positionMs = positionMs,
                    durationMs = durationMs,
                    bufferedPositionMs = bufferedPositionMs,
                    activeAudioFocus = activeAudioFocusNow,
                    queueSnapshot = snapshot,
                )
            }
            return
        }
        lastTelemetryRefreshElapsedMs = elapsedRealtimeMsProvider()
        val profile = host.activeTranscodeProfile()
        val audioTelemetry = exo?.let { host.audioAnalytics?.snapshot(it, snapshot.currentItem?.queueItemId) }
        val isSeekableNow = audioOutputFallbackCoordinator.resolveCurrentItemSeekable(exo, currentSong)
        val currentSettings = host.currentSettings
        val usbSnap = UsbExclusiveOutputBridge.currentSessionSnapshot()

        uiState.update { prev ->
            prev.copy(
                currentSong = currentSong,
                isPlaying = isPlayingNow,
                isBuffering = isBufferingNow,
                positionMs = positionMs,
                durationMs = durationMs,
                bufferedPositionMs = bufferedPositionMs,
                activeAudioFocus = activeAudioFocusNow,
                queueSnapshot = snapshot,
                activeStreamSpec = audioOutputFallbackCoordinator.buildActiveStreamSpec(currentSong, profile, audioTelemetry),
                audioTelemetry = audioTelemetry,
                isMeteredNetwork = networkStreamPolicy.isMetered.value,
                activeTranscodeProfile = profile,
                sleepTimerState = sleepTimerController.state.value,
                playbackSpeed = currentSettings.resolvedPlaybackSpeedFor(currentSong),
                isPodcastOnlySpeedEnabled = currentSettings.isPodcastOnlySpeedEnabledFor(currentSong),
                lockPitch = currentSettings.lockPitch,
                eqState = audioEffectsManager.state.value,
                offlineMode = currentSettings.offlineMode,
                statusBarLyricsEnabled = currentSettings.statusBarLyricsEnabled,
                lockscreenLyricsEnabled = currentSettings.lockscreenLyricsEnabled,
                directBypass = currentSettings.directBypass,
                outputBackendPreference = currentSettings.outputBackendPreference,
                dsdOutputMode = currentSettings.dsdOutputMode,
                usbExclusiveEnabled = currentSettings.usbExclusiveEnabled,
                usbExclusiveState = usbSnap.state,
                usbAttachedDevices = usbSnap.attachedDevices,
                selectedUsbDeviceKey = usbSnap.selectedDeviceKey ?: currentSettings.selectedUsbDeviceKey,
                activeUsbDeviceName = usbSnap.activeDeviceName,
                pauseOnDirectOutputFailure = currentSettings.pauseOnDirectOutputFailure,
                usbDevicePreferences = currentSettings.usbDevicePreferences,
                usbVolumeWarningAcknowledged = usbSnap.volumeWarningAcknowledged,
                usbFallbackReason = usbSnap.lastErrorMessage ?: UsbExclusiveOutputBridge.currentFallbackDetail(),
                streamingQualityCeiling = currentSettings.streamingQualityCeiling,
                isCurrentItemSeekable = isSeekableNow,
                playPauseFadeEnabled = currentSettings.playPauseFadeEnabled,
                playPauseFadeDurationMs = currentSettings.playPauseFadeDurationMs,
                isPlayPauseFading = host.isPlayPauseFading,
                bufferProfile = currentSettings.bufferProfile,
                dspSettings = currentSettings.dspSettings,
                perDeviceProfilesEnabled = currentSettings.perDeviceProfilesEnabled,
                perDeviceProfiles = currentSettings.perDeviceProfiles,
                activeDeviceCategory = audioOutputFallbackCoordinator.lastObservedDeviceCategory
                    ?: PlaybackOutputRoutes.activeCategory.value,
            )
        }
        autoplayQueueFeeder.syncNextTrackPreload()
    }

    @MainThread
    fun start() {
        if (progressTickerJob?.isActive == true) return
        progressTickerJob = host.mainScope.launch {
            while (isActive) {
                val exo = host.player?.takeIf { it.isPlaying } ?: break
                val snapshot = host.queueManager.currentSnapshot
                val currentItem = snapshot.currentItem
                val currentSong = currentItem?.song
                val sampledPosMs = audioOutputFallbackCoordinator.currentEffectivePositionMs(exo, currentSong)
                host.queueManager.updatePositionMs(sampledPosMs)
                if (currentSong != null) {
                    queueRestoreCoordinator.onPodcastPlaybackTick(currentItem.queueItemId, currentSong, sampledPosMs, exo)
                }
                val scrobbleDelayMs = host.scrobblePlaybackSync.onProgressTick(
                    exo = exo,
                    isInternalMutation = host.isInternalMutation,
                    song = snapshot.currentItem?.song,
                    minPollIntervalMs = PROGRESS_POLL_INTERVAL_MS,
                )
                val crossfadeDelayMs = evaluateCrossfade(exo, snapshot)
                val totalDurationMs = audioOutputFallbackCoordinator.resolveDurationMs(exo, currentSong)
                if (totalDurationMs > 0L) {
                    val speed = host.effects.effectiveSpeed.coerceAtLeast(0.1f)
                    val remainingAtSpeedMs = ((totalDurationMs - sampledPosMs).coerceAtLeast(0L) / speed).toLong()
                    val preloadCheckWindowMs = maxOf(
                        host.currentSettings.effectivePreloadCrossfadeSec * 1_000L + PRE_HANDOFF_PRELOAD_MARGIN_MS,
                        MIN_PRE_HANDOFF_PRELOAD_WINDOW_MS,
                    )
                    if (remainingAtSpeedMs <= preloadCheckWindowMs) {
                        autoplayQueueFeeder.syncNextTrackPreload(
                            approachingTransition = true,
                            remainingMs = remainingAtSpeedMs,
                        )
                    }
                }
                val nowElapsed = elapsedRealtimeMsProvider()
                val foreground = host.uiStateValue.isConnected && isScreenInteractive()
                val needsBackgroundLinePolling = host.currentSettings.statusBarLyricsEnabled && !isOplusNativeLyricsPlatform
                if (foreground || needsBackgroundLinePolling) {
                    val refreshTelemetry = foreground && nowElapsed - lastTelemetryRefreshElapsedMs >= TELEMETRY_POLL_INTERVAL_MS
                    refreshUiState(forceSnapClock = false, progressOnly = !refreshTelemetry)
                }

                if (nowElapsed - lastPersistedPositionElapsedMs >= POSITION_PERSIST_INTERVAL_MS) {
                    lastPersistedPositionElapsedMs = nowElapsed
                    queueRestoreCoordinator.flushPositionAsync()
                }
                val progressDelayMs = when {
                    foreground -> PROGRESS_POLL_INTERVAL_MS
                    needsBackgroundLinePolling -> BACKGROUND_LYRICS_INTERVAL_MS
                    else -> POSITION_PERSIST_INTERVAL_MS
                }
                val persistDelayMs = (POSITION_PERSIST_INTERVAL_MS - (nowElapsed - lastPersistedPositionElapsedMs))
                    .coerceAtLeast(1L)
                val nextDelayMs = minOf(
                    progressDelayMs,
                    persistDelayMs,
                    crossfadeDelayMs ?: progressDelayMs,
                    scrobbleDelayMs ?: progressDelayMs,
                )
                withTimeoutOrNull(nextDelayMs) {
                    progressWakeups.receive()
                }
            }
        }
    }

    @MainThread
    fun wake() {
        if (progressTickerJob?.isActive == true) progressWakeups.trySend(Unit)
    }

    @MainThread
    fun stop() {
        progressTickerJob?.cancel()
        progressTickerJob = null
        progressWakeups.tryReceive()
    }

    @MainThread
    fun tryPromoteActiveCrossfade(
        targetQueueItemId: String,
        outgoingPositionMs: Long? = null,
        hasExplicitOutgoingPosition: Boolean = false,
        userSkip: Boolean = false,
        allowStandbyAtZero: Boolean = false,
        expectedTargetQueueIndex: Int? = null,
    ): Boolean {
        val activeTransition = host.effects.activeCrossfadeTransition ?: return false
        if (activeTransition.nextId != targetQueueItemId) return false
        val oldExo = host.player ?: return false
        val resolvedQueueIndex = resolveValidPromotionQueueIndex(
            oldExo = oldExo,
            transition = activeTransition,
            expectedTargetQueueIndex = expectedTargetQueueIndex,
        ) ?: return false

        val claimed = host.effects.claimCrossfadeForImmediatePromotion(
            targetNextId = targetQueueItemId,
            allowStandbyAtZero = allowStandbyAtZero,
        ) ?: return false

        val promoted = executeCrossfadePromotion(
            transition = claimed.transition,
            promotedChain = claimed.promotedChain,
            targetQueueIndex = resolvedQueueIndex,
            outgoingPositionMs = outgoingPositionMs,
            hasExplicitOutgoingPosition = hasExplicitOutgoingPosition,
            userSkip = userSkip,
        )
        if (!promoted) {
            oldExo.volume = claimed.restoredFullVolume
            host.effects.releaseUnacceptedPromotedPlayer(claimed.promotedChain)
        }
        return promoted
    }

    private fun isTransitionStillActiveForRamp(
        exo: ExoPlayer,
        transition: CrossfadeTransition,
    ): Boolean {
        if (host.player !== exo || !exo.isPlaying) return false
        val latest = host.queueManager.currentSnapshot
        if (latest.currentItem?.queueItemId != transition.currentId) return false
        if (exo.currentMediaItem?.mediaId != transition.currentId) return false
        val nextQueueIdx = PlaybackEffectsCoordinator.resolveNextCrossfadeQueueIndex(latest) ?: return false
        if (latest.items.getOrNull(nextQueueIdx)?.queueItemId != transition.nextId) return false
        return exo.indexOfMediaId(transition.nextId) >= 0
    }

    private fun resolveValidPromotionQueueIndex(
        oldExo: ExoPlayer,
        transition: CrossfadeTransition,
        expectedTargetQueueIndex: Int? = null,
    ): Int? {
        if (host.player !== oldExo) return null
        val latest = host.queueManager.currentSnapshot
        if (latest.currentItem?.queueItemId != transition.currentId) return null
        val activeMediaId = oldExo.currentMediaItem?.mediaId
        if (activeMediaId != transition.currentId && activeMediaId != transition.nextId) return null
        val resolvedQueueIndex = PlaybackEffectsCoordinator.resolveNextCrossfadeQueueIndex(latest) ?: return null
        if (expectedTargetQueueIndex != null && resolvedQueueIndex != expectedTargetQueueIndex) return null
        if (latest.items.getOrNull(resolvedQueueIndex)?.queueItemId != transition.nextId) return null
        if (oldExo.indexOfMediaId(transition.nextId) < 0) return null
        return resolvedQueueIndex
    }

    @MainThread
    private fun executeCrossfadePromotion(
        transition: CrossfadeTransition,
        promotedChain: PlayerAudioChain,
        targetQueueIndex: Int,
        outgoingPositionMs: Long?,
        hasExplicitOutgoingPosition: Boolean,
        userSkip: Boolean,
    ): Boolean {
        val oldChain = host.primaryChain ?: return false
        val oldExo = host.player?.takeIf { it === oldChain.player } ?: return false
        val promotedExo = promotedChain.player

        // 1. Settle outgoing podcast/scrobble state before detaching old player.
        queueRestoreCoordinator.flushPodcastPauseOrStop(
            clearTracking = false,
            endedNaturally = !userSkip,
        )
        val settledOutgoingPosMs = when {
            hasExplicitOutgoingPosition -> outgoingPositionMs
            oldExo.currentMediaItem?.mediaId == transition.currentId &&
                oldExo.playbackState != Player.STATE_IDLE -> oldExo.currentPosition.coerceAtLeast(0L)
            else -> null
        }
        host.scrobblePlaybackSync.settleOutgoingTrackBeforeHandoff(
            outgoingQueueItemId = transition.currentId,
            outgoingFinalPositionMs = settledOutgoingPosMs,
            userSkip = userSkip,
        )

        // 2. Detach listeners & analytics from the silent outgoing player.
        detachOutgoingPlayer(oldExo)

        // 3. Advance queue state to the already-playing promoted track (supports RepeatMode.ALL wrap).
        val handoffPositionMs = promotedExo.currentPosition.coerceAtLeast(0L)
        host.queueManager.skipToIndex(targetQueueIndex)
        val updated = host.queueManager.updatePositionMs(handoffPositionMs)

        // 4. Promote the live secondary chain to primary without seeking or re-preparing.
        val normalizedPromoted = promotedChain.copy(
            decoderRetry = promotedChain.decoderRetry ?: AudioDecoderRetryState(),
        )
        bindPromotedPrimary(normalizedPromoted)
        host.effects.promotePrimary(normalizedPromoted)

        // 5. Populate surrounding playlist windows around the live playing item at index 0.
        val profile = host.activeTranscodeProfile()
        val beforeItems = updated.items.subList(0, updated.currentIndex).map { item ->
            queueRestoreCoordinator.buildMediaItemForQueueItem(item, profile, null)
        }
        val afterItems = if (updated.currentIndex + 1 < updated.items.size) {
            updated.items.subList(updated.currentIndex + 1, updated.items.size).map { item ->
                queueRestoreCoordinator.buildMediaItemForQueueItem(item, profile, null)
            }
        } else {
            emptyList()
        }
        runPromotionPlaylistMutation(promotedExo) {
            promotedExo.repeatMode = updated.repeatMode.toMedia3RepeatMode()
            if (beforeItems.isNotEmpty()) {
                promotedExo.addMediaItems(0, beforeItems)
            }
            if (afterItems.isNotEmpty()) {
                promotedExo.addMediaItems(afterItems)
            }
        }

        // 6. Attach listeners and hand off service/session/audio-focus ownership.
        finalizePromotedPlayer(oldChain, normalizedPromoted)

        // 7. Notify track transition (metadata, lyrics, history, autoplay, next-track preload) & snap UI.
        host.onActiveTrackBecameCurrent(updated, true)
        queueRestoreCoordinator.persistSnapshotAsync(updated)
        refreshUiState(forceSnapClock = true, progressOnly = false)
        if (promotedExo.isPlaying) {
            start()
        }
        return true
    }

    private fun evaluateCrossfade(exo: ExoPlayer, snapshot: PlaybackQueueSnapshot): Long? {
        if (!host.effects.canEvaluateCrossfade) return null
        val periodIndex = exo.currentPeriodIndex
        val timeline = exo.currentTimeline
        if (periodIndex !in 0 until timeline.periodCount) return null
        val period = timeline.getPeriod(periodIndex, scratchPeriod)
        scratchWindow.durationUs = C.TIME_UNSET
        val window = timeline.getWindow(period.windowIndex, scratchWindow)
        if (window.lastPeriodIndex != periodIndex) return null
        val periodEndMs = when {
            period.durationUs != C.TIME_UNSET && period.durationUs > 0L ->
                (period.durationUs - period.positionInWindowUs) / 1_000L
            window.firstPeriodIndex == periodIndex &&
                window.durationUs != C.TIME_UNSET &&
                window.durationUs > 0L &&
                !audioOutputFallbackCoordinator.isCurrentItemPreview(exo) ->
                window.durationUs / 1_000L
            else -> return null
        }
        if (periodEndMs <= 0L) return null
        return host.effects.maybeCrossfade(
            snapshot = snapshot,
            remainingMs = periodEndMs - exo.currentPosition,
            trackDurationMs = periodEndMs,
            mediaItemForId = { id -> exo.indexOfMediaId(id).takeIf { it >= 0 }?.let(exo::getMediaItemAt) },
            isStillCurrent = { transition -> isTransitionStillActiveForRamp(exo, transition) },
            onComplete = handoff@{ transition, promotedChain ->
                val oldExo = host.player ?: return@handoff false
                val resolvedQueueIndex = resolveValidPromotionQueueIndex(oldExo, transition) ?: return@handoff false
                executeCrossfadePromotion(
                    transition = transition,
                    promotedChain = promotedChain,
                    targetQueueIndex = resolvedQueueIndex,
                    outgoingPositionMs = null,
                    hasExplicitOutgoingPosition = false,
                    userSkip = false,
                )
            },
            transcodeProfile = host.activeTranscodeProfile(),
            isCurrentItemPreview = audioOutputFallbackCoordinator.isCurrentItemPreview(exo),
        )
    }

    companion object {
        internal const val PROGRESS_POLL_INTERVAL_MS: Long = 250L
        internal const val BACKGROUND_LYRICS_INTERVAL_MS: Long = 1_000L
        internal const val TELEMETRY_POLL_INTERVAL_MS: Long = 2_000L
        internal const val POSITION_PERSIST_INTERVAL_MS: Long = 5_000L
        private const val PRE_HANDOFF_PRELOAD_MARGIN_MS: Long = 15_000L
        private const val MIN_PRE_HANDOFF_PRELOAD_WINDOW_MS: Long = 20_000L
    }
}
