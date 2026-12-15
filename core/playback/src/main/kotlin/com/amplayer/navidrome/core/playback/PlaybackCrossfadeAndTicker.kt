package com.amplayer.navidrome.core.playback

import androidx.annotation.MainThread
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.playback.crossfade.CrossfadeTransition
import com.amplayer.navidrome.core.playback.dsp.AudioEffectsManager
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.playback.timer.SleepTimerController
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
        val isPlayingNow = exo?.isPlaying == true
        val isBufferingNow = exo?.playbackState == Player.STATE_BUFFERING
        updateInterpolatorAnchor(
            positionMs = positionMs,
            nowNanos = nowNanos,
            isPlaying = isPlayingNow,
            isBuffering = isBufferingNow,
            playbackSpeed = host.effects.effectiveSpeed,
            durationMs = durationMs,
            trackKey = "${snapshot.currentItem?.queueItemId.orEmpty()}_${currentSong?.serverId?.value.orEmpty()}_${currentSong?.id.orEmpty()}",
            forceSnap = forceSnapClock,
        )

        if (progressOnly) {
            uiState.update { it.copy(positionMs = positionMs, durationMs = durationMs, queueSnapshot = snapshot) }
            return
        }
        lastTelemetryRefreshElapsedMs = elapsedRealtimeMsProvider()
        val profile = host.activeTranscodeProfile()
        val audioTelemetry = exo?.let { host.audioAnalytics?.snapshot(it, snapshot.currentItem?.queueItemId) }
        val isSeekableNow = audioOutputFallbackCoordinator.resolveCurrentItemSeekable(exo, currentSong)
        val currentSettings = host.currentSettings

        uiState.update { prev ->
            prev.copy(
                currentSong = currentSong,
                isPlaying = isPlayingNow,
                isBuffering = isBufferingNow,
                positionMs = positionMs,
                durationMs = durationMs,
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
                streamingQualityCeiling = currentSettings.streamingQualityCeiling,
                isCurrentItemSeekable = isSeekableNow,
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
                val scrobbleDelayMs = host.scrobbleRecommendationSync.onProgressTick(
                    exo = exo,
                    isInternalMutation = host.isInternalMutation,
                    song = snapshot.currentItem?.song,
                    minPollIntervalMs = PROGRESS_POLL_INTERVAL_MS,
                )
                val crossfadeDelayMs = evaluateCrossfade(exo, snapshot)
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

    private fun evaluateCrossfade(exo: ExoPlayer, snapshot: PlaybackQueueSnapshot): Long? {
        if (!host.effects.canEvaluateCrossfade) return null
        val periodIndex = exo.currentPeriodIndex
        val timeline = exo.currentTimeline
        if (periodIndex !in 0 until timeline.periodCount) return null
        val period = timeline.getPeriod(periodIndex, Timeline.Period())
        if (period.durationUs == C.TIME_UNSET ||
            timeline.getWindow(period.windowIndex, Timeline.Window()).lastPeriodIndex != periodIndex
        ) return null
        val periodEndMs = (period.durationUs - period.positionInWindowUs) / 1_000L
        fun targetIndex(transition: CrossfadeTransition): Int? {
            val latest = host.queueManager.currentSnapshot
            val index = exo.currentMediaItemIndex + 1
            return index.takeIf {
                host.player === exo && exo.isPlaying && latest.currentItem?.queueItemId == transition.currentId &&
                    exo.currentMediaItem?.mediaId == transition.currentId &&
                    latest.items.getOrNull(latest.currentIndex + 1)?.queueItemId == transition.nextId &&
                    it in 0 until exo.mediaItemCount && exo.getMediaItemAt(it).mediaId == transition.nextId
            }
        }
        return host.effects.maybeCrossfade(
            snapshot = snapshot,
            remainingMs = periodEndMs - exo.currentPosition,
            mediaItemForId = { id -> exo.indexOfMediaId(id).takeIf { it >= 0 }?.let(exo::getMediaItemAt) },
            isStillCurrent = { targetIndex(it) != null },
            onComplete = handoff@{ transition, promotedChain ->
                val oldChain = host.primaryChain ?: return@handoff false
                val oldExo = host.player?.takeIf { it === oldChain.player } ?: return@handoff false
                if (targetIndex(transition) == null) return@handoff false
                val promotedExo = promotedChain.player
                val latest = host.queueManager.currentSnapshot

                // 1. Settle outgoing track scrobble/recommendation before detaching old player.
                host.scrobbleRecommendationSync.onPlayerStoppedOrEnded(oldExo)

                // 2. Detach listeners & analytics from the silent outgoing player.
                detachOutgoingPlayer(oldExo)

                // 3. Advance queue state to the already-playing promoted track.
                val handoffPositionMs = promotedExo.currentPosition.coerceAtLeast(0L)
                host.queueManager.skipToIndex(latest.currentIndex + 1)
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
                true
            },
        )
    }

    companion object {
        internal const val PROGRESS_POLL_INTERVAL_MS: Long = 250L
        internal const val BACKGROUND_LYRICS_INTERVAL_MS: Long = 1_000L
        internal const val TELEMETRY_POLL_INTERVAL_MS: Long = 2_000L
        internal const val POSITION_PERSIST_INTERVAL_MS: Long = 5_000L
    }
}
