package com.amplayer.navidrome.core.playback

import androidx.annotation.MainThread
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.playback.cache.NextTrackStreamPreloader
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamUri
import com.amplayer.navidrome.core.playback.download.OfflineDownloadManager
import com.amplayer.navidrome.core.playback.dsp.PlaybackEffectsCoordinator
import com.amplayer.navidrome.core.playback.media.MediaMetadataMapper
import com.amplayer.navidrome.core.playback.queue.DualTierQueueManager
import com.amplayer.navidrome.core.playback.stream.TranscodeOffsetSeekController
import com.amplayer.navidrome.core.playback.sync.PodcastResumeTracker
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.subsonic.ServerRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/**
 * Shared internal access bridge exposed by [PlaybackEngine] to its main-thread collaborators
 * so they can read live player/queue/settings state without duplicating callback boilerplate.
 */
@UnstableApi
internal interface PlaybackEngineHost {
    val mainScope: CoroutineScope
    val queueManager: DualTierQueueManager
    val seekController: TranscodeOffsetSeekController
    val effects: PlaybackEffectsCoordinator
    val lyricsMetadataPublisher: LyricsMetadataPublisher
    val scrobbleRecommendationSync: ScrobbleRecommendationSync
    val player: ExoPlayer?
    val primaryChain: PlayerAudioChain?
    val audioAnalytics: PlaybackAudioAnalytics?
    val decoderRetry: AudioDecoderRetryState?
    val activeServerId: ServerId?
    val serversById: Map<ServerId, ServerConfig>
    val currentSettings: PlaybackSettings
    val hasNetwork: Boolean
    val isInternalMutation: Boolean
    val uiStateValue: PlaybackUiState
    val hasPendingServiceActions: Boolean

    fun activeTranscodeProfile(): TranscodeProfile
    fun withInternalMutation(block: () -> Unit)
    fun refreshUiState(forceSnapClock: Boolean = false, progressOnly: Boolean = false)
    fun notifySessionCustomLayout(snapshot: PlaybackQueueSnapshot)
    fun onActiveTrackBecameCurrent(snapshot: PlaybackQueueSnapshot, recordHistory: Boolean)
    fun syncActiveTrackSpeed(snapshot: PlaybackQueueSnapshot)
    fun stopAndClearQueueOnMain()
    fun updateActiveServerId(serverId: ServerId?)
    fun clearErrorMessage()
    fun retryCurrentPlayback(autoPlay: Boolean = true)
    fun tryPromoteActiveCrossfade(
        targetQueueItemId: String,
        outgoingPositionMs: Long? = null,
        hasExplicitOutgoingPosition: Boolean = false,
        userSkip: Boolean = false,
        allowStandbyAtZero: Boolean = false,
        expectedTargetQueueIndex: Int? = null,
    ): Boolean
}

/**
 * Main-thread collaborator owned by [PlaybackEngine] that handles queue snapshot persistence,
 * cold-start/server-switch restore reconciliation, snapshot-to-player MediaItem synchronization,
 * resume-play hydration, and podcast episode resume bookkeeping.
 */
@UnstableApi
internal class QueueRestoreCoordinator(
    private val host: PlaybackEngineHost,
    ioScope: CoroutineScope,
    persistenceRepository: PlaybackPersistenceRepository,
    queuePersistenceErrorLogger: ((operation: String, error: Throwable) -> Unit)?,
    private val serverRepository: ServerRepository,
    private val offlineDownloadManager: OfflineDownloadManager,
    private val mediaMetadataMapper: MediaMetadataMapper,
    private val podcastResumeTracker: PodcastResumeTracker?,
    private val nextTrackPreloader: NextTrackStreamPreloader?,
    private val mediaItemFactory: ((PlaybackQueueItem, TranscodeProfile, Int?) -> MediaItem)?,
    private val qualityAwareMediaItemFactory: ((PlaybackQueueItem, TranscodeProfile, Int?, AudioQualityTier?) -> MediaItem)?,
    private val onSourceSwitched: ((previousServerId: ServerId?) -> Unit)?,
    private val elapsedRealtimeMsProvider: () -> Long,
    private val currentEffectivePositionMs: (ExoPlayer?, Song?) -> Long,
    private val resolveDurationMs: (Player?, Song?) -> Long,
    private val cancelAutoplayFetch: () -> Unit,
    private val onLocalQueuePersisted: ((ServerId) -> Unit)? = null,
) {
    private data class QueueRestoreRequest(
        val serverId: ServerId,
        val sessionGeneration: Long,
        val queueMutationGeneration: Long,
    )

    private val queuePersistenceWriter = if (queuePersistenceErrorLogger != null) {
        QueuePersistenceWriter(
            repository = persistenceRepository,
            scope = ioScope,
            onError = queuePersistenceErrorLogger,
        )
    } else {
        QueuePersistenceWriter(
            repository = persistenceRepository,
            scope = ioScope,
        )
    }

    var sessionGeneration: Long = 0L
        private set
    private var queueMutationGeneration: Long = 0L
    private var restoreJob: Job? = null
    private var activeRestoreRequest: QueueRestoreRequest? = null

    @MainThread
    fun onActiveServerChanged(nextServerId: ServerId?) {
        val previous = host.activeServerId
        val serverChanged = previous != nextServerId
        host.updateActiveServerId(nextServerId)
        if (serverChanged) {
            sessionGeneration++
            cancelPendingRestore()
            cancelAutoplayFetch()
            onSourceSwitched?.invoke(previous)
        }
        if (previous != null && serverChanged) {
            val snapshot = host.queueManager.currentSnapshot
            val queueServerId = snapshot.currentItem?.song?.serverId
                ?: snapshot.items.firstOrNull()?.song?.serverId
            if (queueServerId != nextServerId || snapshot.items.any { it.song.serverId != nextServerId }) {
                host.stopAndClearQueueOnMain()
            }
        }
        offlineDownloadManager.bindCompletedIndex(nextServerId)
        if (nextServerId != null && serverChanged &&
            host.queueManager.currentSnapshot.items.isEmpty() && !host.hasPendingServiceActions
        ) {
            launchQueueRestoreIfNeeded(nextServerId)
        }
    }

    @MainThread
    suspend fun reconcileAfterServiceAttach(appliedPendingAction: Boolean, exoPlayer: ExoPlayer) {
        // Expired guarded actions do not replace the normal attach/restore path.
        if (!appliedPendingAction && host.queueManager.currentSnapshot.items.isNotEmpty()) {
            loadSnapshotIntoPlayer(
                snapshot = host.queueManager.currentSnapshot,
                autoPlay = false,
                prepareImmediately = false,
            )
            host.lyricsMetadataPublisher.syncExternalLyricsForCurrentTrack(forceRestart = true)
        } else if (!appliedPendingAction) {
            val targetServer = host.activeServerId ?: serverRepository.activeServer.firstOrNull()?.id
            if (targetServer != null && host.activeServerId == targetServer) {
                launchQueueRestoreIfNeeded(targetServer)
            }
        }
        if (exoPlayer.mediaItemCount > 0 && host.queueManager.currentSnapshot.currentItem != null) {
            host.lyricsMetadataPublisher.syncExternalLyricsForCurrentTrack()
        }
    }

    @MainThread
    suspend fun reconcileOnUiConnected() {
        if (host.queueManager.currentSnapshot.items.isEmpty() && !host.hasPendingServiceActions) {
            val serverId = host.activeServerId ?: serverRepository.activeServer.firstOrNull()?.id
            if (serverId != null && host.activeServerId == serverId) {
                launchQueueRestoreIfNeeded(serverId)
            }
        }
    }

    @MainThread
    fun cancelPendingRestore() {
        restoreJob?.cancel()
        restoreJob = null
        activeRestoreRequest = null
    }

    @MainThread
    fun markUserQueueMutation() {
        queueMutationGeneration++
        cancelPendingRestore()
    }

    @MainThread
    fun launchQueueRestoreIfNeeded(serverId: ServerId) {
        if (host.activeServerId != serverId) return
        if (host.queueManager.currentSnapshot.items.isNotEmpty() || host.hasPendingServiceActions) return
        val request = QueueRestoreRequest(
            serverId = serverId,
            sessionGeneration = sessionGeneration,
            queueMutationGeneration = queueMutationGeneration,
        )
        if (activeRestoreRequest == request && restoreJob?.let { !it.isCompleted && !it.isCancelled } == true) {
            return
        }
        cancelPendingRestore()
        activeRestoreRequest = request
        lateinit var launched: Job
        launched = host.mainScope.launch(start = CoroutineStart.LAZY) {
            try {
                restorePersistedQueue(request)
            } finally {
                if (restoreJob === launched) {
                    restoreJob = null
                    activeRestoreRequest = null
                }
            }
        }
        restoreJob = launched
        launched.start()
    }

    @MainThread
    fun playInternal(exo: ExoPlayer) {
        val snapshot = host.queueManager.currentSnapshot
        if (snapshot.items.isEmpty()) return
        if (exo.mediaItemCount == 0) {
            loadSnapshotIntoPlayer(snapshot = snapshot, autoPlay = true, prepareImmediately = true)
            snapshot.currentItem?.let { currentItem ->
                host.lyricsMetadataPublisher.fetchArtworkForCurrentTrack(currentItem)
                host.lyricsMetadataPublisher.syncExternalLyricsForCurrentTrack(forceRestart = true)
            }
            return
        }
        if (exo.playbackState == Player.STATE_IDLE) {
            host.clearErrorMessage()
            if (exo.playerError != null) {
                host.retryCurrentPlayback(autoPlay = true)
                return
            }
            val currentId = snapshot.currentItem?.queueItemId
            if (currentId != null && exo.currentMediaItem?.mediaId != currentId) {
                val targetIndex = exo.indexOfMediaId(currentId)
                if (targetIndex >= 0) {
                    host.withInternalMutation {
                        exo.seekTo(targetIndex, snapshot.positionMs.coerceAtLeast(0L))
                    }
                } else {
                    loadSnapshotIntoPlayer(snapshot = snapshot, autoPlay = true, prepareImmediately = true)
                    snapshot.currentItem?.let { currentItem ->
                        host.lyricsMetadataPublisher.fetchArtworkForCurrentTrack(currentItem)
                        host.lyricsMetadataPublisher.syncExternalLyricsForCurrentTrack(forceRestart = true)
                    }
                    return
                }
            }
            exo.prepare()
            host.lyricsMetadataPublisher.syncExternalLyricsForCurrentTrack()
        } else if (exo.playbackState == Player.STATE_ENDED) {
            val id = snapshot.currentItem?.queueItemId ?: return
            val index = exo.indexOfMediaId(id)
            if (index < 0) return
            host.effects.resetCrossfadeAttempt()
            host.withInternalMutation {
                if (restoreFullStream(exo, id)) host.seekController.onTrackChanged(id)
                exo.seekTo(index, 0L)
                if (exo.currentMediaItem?.mediaId == id && exo.playbackState != Player.STATE_ENDED) {
                    host.scrobbleRecommendationSync.finishRecommendationListen(replay = true)
                }
            }
        }
        exo.play()
    }

    @MainThread
    fun performSkipToQueueIndex(index: Int, userSkip: Boolean) {
        val before = host.queueManager.currentSnapshot
        if (index !in before.items.indices) return
        if (before.currentIndex != index) {
            flushPodcastPauseOrStop(clearTracking = false)
        }

        val currentExo = host.player
        val targetId = before.items[index].queueItemId
        val outgoingId = before.currentItem?.queueItemId
        if (currentExo != null && outgoingId != null && targetId != outgoingId) {
            val explicitDeparture = userSkip &&
                host.scrobbleRecommendationSync.isTrackingRecommendationItem(outgoingId) &&
                currentExo.currentMediaItem?.mediaId == outgoingId &&
                currentExo.playbackState != Player.STATE_IDLE &&
                currentExo.playbackState != Player.STATE_ENDED && currentExo.playerError == null
            val outgoingPosMs = if (currentExo.currentMediaItem?.mediaId == outgoingId &&
                currentExo.playbackState != Player.STATE_IDLE
            ) {
                currentExo.currentPosition.coerceAtLeast(0L)
            } else {
                null
            }
            if (host.tryPromoteActiveCrossfade(
                    targetQueueItemId = targetId,
                    outgoingPositionMs = outgoingPosMs,
                    hasExplicitOutgoingPosition = outgoingPosMs != null,
                    userSkip = explicitDeparture,
                    allowStandbyAtZero = true,
                    expectedTargetQueueIndex = index,
                )
            ) {
                return
            }
        }

        host.effects.cancelCrossfade()
        host.effects.resetCrossfadeAttempt()
        nextTrackPreloader?.cancel()
        val exo = currentExo ?: return
        val explicitDeparture = userSkip && outgoingId != null && targetId != outgoingId &&
            host.scrobbleRecommendationSync.isTrackingRecommendationItem(outgoingId) &&
            exo.currentMediaItem?.mediaId == outgoingId &&
            exo.playbackState != Player.STATE_IDLE &&
            exo.playbackState != Player.STATE_ENDED && exo.playerError == null
        val snapshot = host.queueManager.skipToIndex(index)
        host.withInternalMutation {
            var targetIndex = exo.indexOfMediaId(targetId)
            if (targetIndex < 0) {
                syncMediaItemsWithPlayer(snapshot, selectCurrent = false)
                targetIndex = exo.indexOfMediaId(targetId)
            }
            if (restoreFullStream(exo, targetId) && host.seekController.activeQueueItemId == targetId) {
                host.seekController.onTrackChanged(targetId)
            }
            if (targetIndex >= 0) exo.seekTo(targetIndex, 0L)
            syncMediaItemsWithPlayer(snapshot)
            // The outgoing position was settled by withInternalMutation. Only a confirmed
            // switch may turn that round into an EARLY_SKIP, before selecting the next one.
            if (explicitDeparture && exo.currentMediaItem?.mediaId == targetId) {
                host.scrobbleRecommendationSync.finishRecommendationListen(userSkip = true)
            }
            if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
            exo.play()
        }
        host.onActiveTrackBecameCurrent(snapshot, true)
        persistSnapshotAsync(snapshot)
        host.refreshUiState()
    }

    @MainThread
    fun handleMediaItemTransition(
        mediaItem: MediaItem?,
        reason: Int,
        onAutoTrackEnded: () -> Boolean,
    ) {
        host.decoderRetry?.onCurrentItem(mediaItem?.mediaId)
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
            host.scrobbleRecommendationSync.onRepeatTransition()
        }
        var autoTrackEndedStopped = false
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            autoTrackEndedStopped = onAutoTrackEnded()
            if (autoTrackEndedStopped) host.effects.cancelCrossfade()
        }
        val exo = host.player ?: return
        val id = mediaItem?.mediaId ?: return
        if (exo.currentMediaItem?.mediaId != id) return
        val snapshot = host.queueManager.currentSnapshot
        val newIndex = snapshot.items.indexOfFirst { it.queueItemId == id }
        if (newIndex < 0) return
        if (newIndex != snapshot.currentIndex) {
            val currentId = snapshot.currentItem?.queueItemId
            val canAttemptPromotion = !autoTrackEndedStopped && (
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
                )
            if (canAttemptPromotion) {
                val isSeekSkip = reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK &&
                    currentId != null &&
                    host.scrobbleRecommendationSync.isTrackingRecommendationItem(currentId)
                if (host.tryPromoteActiveCrossfade(
                        targetQueueItemId = id,
                        outgoingPositionMs = null,
                        hasExplicitOutgoingPosition = false,
                        userSkip = isSeekSkip,
                        allowStandbyAtZero = reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
                        expectedTargetQueueIndex = newIndex,
                    )
                ) {
                    return
                }
            }
            host.effects.cancelCrossfade()
            val updated = host.queueManager.skipToIndex(newIndex)
            syncMediaItemsWithPlayer(updated)
            host.onActiveTrackBecameCurrent(updated, true)
            persistSnapshotAsync(updated)
        } else {
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                host.effects.resetCrossfadeAttempt()
                host.seekController.cancelPendingSeek()
                if (restoreFullStream(exo, id)) host.seekController.onTrackChanged(id)
            }
            host.onActiveTrackBecameCurrent(snapshot, false)
        }
        host.refreshUiState(forceSnapClock = true)
    }

    @MainThread
    fun loadSnapshotIntoPlayer(
        snapshot: PlaybackQueueSnapshot,
        autoPlay: Boolean,
        prepareImmediately: Boolean,
    ) {
        val exo = host.player ?: return
        nextTrackPreloader?.cancel()
        host.effects.cancelCrossfade()
        host.effects.resetCrossfadeAttempt()
        host.seekController.onTrackChanged(snapshot.currentItem?.queueItemId)
        val profile = host.activeTranscodeProfile()
        val mediaItems = snapshot.items.map { item ->
            buildMediaItemForQueueItem(item = item, profile = profile, timeOffsetSec = null)
        }
        val currentItem = snapshot.currentItem
        val currentId = currentItem?.queueItemId
        host.lyricsMetadataPublisher.prepareOverlayForTrack(currentId)
        host.withInternalMutation {
            host.audioAnalytics?.clear()
            host.decoderRetry?.onCurrentItem(currentId)
            exo.repeatMode = snapshot.repeatMode.toMedia3RepeatMode()
            if (mediaItems.isEmpty()) {
                exo.stop()
                exo.clearMediaItems()
            } else {
                val safeIndex = snapshot.currentIndex.coerceIn(0, mediaItems.lastIndex)
                val safePos = snapshot.positionMs.coerceAtLeast(0L)
                exo.setMediaItems(mediaItems, safeIndex, safePos)
                if (prepareImmediately) {
                    exo.prepare()
                }
                exo.playWhenReady = autoPlay
            }
        }
        if (currentItem != null) {
            host.lyricsMetadataPublisher.reapplyOverlayIfPresent(currentItem)
        }
    }

    /** Reconcile by queue-entry ID and retain MediaItems that already exist. */
    @MainThread
    fun syncMediaItemsWithPlayer(snapshot: PlaybackQueueSnapshot, selectCurrent: Boolean = true) {
        val exo = host.player ?: return
        val currentId = snapshot.currentItem?.queueItemId
        val expectedNextIndex = PlaybackEffectsCoordinator.resolveNextCrossfadeQueueIndex(snapshot)
        val expectedNextId = expectedNextIndex?.let { snapshot.items.getOrNull(it)?.queueItemId }
        val activeTransition = host.effects.activeCrossfadeTransition
        val playerMatchesExpectedNext = expectedNextId != null && exo.indexOfMediaId(expectedNextId) >= 0
        if (exo.currentMediaItem?.mediaId != currentId ||
            (activeTransition != null && (
                activeTransition.currentId != currentId ||
                    activeTransition.nextId != expectedNextId ||
                    !playerMatchesExpectedNext
                ))
        ) {
            host.effects.cancelCrossfade()
        }
        val desiredIds = snapshot.items.map { it.queueItemId }
        val existingIds = MutableList(exo.mediaItemCount) { exo.getMediaItemAt(it).mediaId }
        if (existingIds == desiredIds && (!selectCurrent || exo.currentMediaItem?.mediaId == currentId)) return
        val desiredSet = desiredIds.toHashSet()
        val profile = host.activeTranscodeProfile()
        host.withInternalMutation {
            if (desiredIds.isEmpty()) {
                exo.stop()
                exo.clearMediaItems()
                return@withInternalMutation
            }
            val removedCurrent = exo.currentMediaItem?.mediaId?.let { it !in desiredSet } == true
            for (index in existingIds.indices.reversed()) {
                if (existingIds[index] !in desiredSet) {
                    exo.removeMediaItem(index)
                    existingIds.removeAt(index)
                }
            }
            snapshot.items.forEachIndexed { index, item ->
                if (existingIds.getOrNull(index) == item.queueItemId) return@forEachIndexed
                val existingIndex = existingIds.indexOf(item.queueItemId)
                if (existingIndex >= 0) {
                    exo.moveMediaItem(existingIndex, index)
                    existingIds.add(index, existingIds.removeAt(existingIndex))
                } else {
                    exo.addMediaItems(index, listOf(buildMediaItemForQueueItem(item, profile, null)))
                    existingIds.add(index, item.queueItemId)
                }
            }
            if (selectCurrent && (exo.currentMediaItem?.mediaId != currentId ||
                    (removedCurrent && exo.playbackState == Player.STATE_ENDED))
            ) {
                exo.seekTo(snapshot.currentIndex, snapshot.positionMs)
            }
        }
    }

    @MainThread
    fun restoreFullStream(exo: ExoPlayer, id: String?): Boolean {
        val index = id?.let { exo.indexOfMediaId(it) } ?: return false
        if (index < 0) return false
        val item = exo.getMediaItemAt(index)
        val request = item.localConfiguration?.uri?.toString()?.let(PlaybackStreamUri::decode) ?: return false
        if (!request.isOffsetStream) return false
        host.withInternalMutation { exo.replaceMediaItem(index, item.withStreamOffset(request, null)) }
        return true
    }

    fun buildMediaItemForQueueItem(
        item: PlaybackQueueItem,
        profile: TranscodeProfile,
        timeOffsetSec: Int?,
        qualityTierOverride: AudioQualityTier? = null,
    ): MediaItem {
        val song = item.song
        val pluginQualityTier = if (song.serverId.isPluginId) {
            qualityTierOverride ?: host.currentSettings.streamingQualityCeiling
        } else {
            null
        }
        qualityAwareMediaItemFactory?.let { return it(item, profile, timeOffsetSec, pluginQualityTier) }
        mediaItemFactory?.let { return it(item, profile, timeOffsetSec) }
        val supportsTranscodeOffset = host.serversById[song.serverId]
            ?.capabilities
            ?.supportsTranscodeOffset == true
        val isTranscoded = !profile.isOriginalStream
        val estimateContentLength = profile.estimateContentLength ||
            TranscodeOffsetSeekController.shouldEstimateContentLength(
                isTranscodedStream = isTranscoded,
                supportsTranscodeOffset = supportsTranscodeOffset,
            )

        return mediaMetadataMapper.buildMediaItem(
            queueItem = item,
            transcodeProfile = profile,
            timeOffsetSec = timeOffsetSec,
            estimateContentLength = estimateContentLength,
            qualityTier = pluginQualityTier,
        )
    }

    fun persistSnapshotAsync(
        snapshot: PlaybackQueueSnapshot,
        notifyRemoteSync: Boolean = true,
    ) {
        val serverId = snapshot.currentItem?.song?.serverId
            ?: snapshot.items.firstOrNull()?.song?.serverId
            ?: host.activeServerId
            ?: return
        queuePersistenceWriter.enqueueSnapshot(serverId = serverId, snapshot = snapshot)
        if (notifyRemoteSync) {
            onLocalQueuePersisted?.invoke(serverId)
        }
    }

    fun flushPositionAsync() {
        val snapshot = host.queueManager.currentSnapshot
        val currentSong = snapshot.currentItem?.song ?: return
        if (snapshot.currentIndex < 0) return
        val positionMs = currentEffectivePositionMs(host.player, currentSong)
        host.queueManager.updatePositionMs(positionMs)
        queuePersistenceWriter.enqueuePosition(
            serverId = currentSong.serverId,
            currentIndex = snapshot.currentIndex,
            positionMs = positionMs,
        )
    }

    fun onPodcastTrackTransition(
        incomingQueueItemId: String?,
        incomingSong: Song?,
        incomingPositionMs: Long,
    ) {
        podcastResumeTracker?.onTrackTransition(
            incomingQueueItemId = incomingQueueItemId,
            incomingSong = incomingSong,
            incomingPositionMs = incomingPositionMs,
            incomingDurationMs = resolveDurationMs(host.player, incomingSong),
        )
    }

    fun onPodcastPlaybackTick(
        queueItemId: String,
        song: Song,
        positionMs: Long,
        exo: ExoPlayer,
    ) {
        if (!song.serverId.isPluginId || !song.isPodcastEpisode) return
        podcastResumeTracker?.onActivePlaybackTick(
            queueItemId = queueItemId,
            song = song,
            positionMs = positionMs,
            durationMs = resolveDurationMs(exo, song),
            elapsedMs = elapsedRealtimeMsProvider(),
        )
    }

    fun flushPodcastPauseOrStop(
        clearTracking: Boolean,
        endedNaturally: Boolean = false,
    ) {
        val tracker = podcastResumeTracker ?: return
        val snapshot = host.queueManager.currentSnapshot
        val currentItem = snapshot.currentItem
        val currentSong = currentItem?.song
        if (currentSong == null || !currentSong.serverId.isPluginId || !currentSong.isPodcastEpisode) {
            if (clearTracking) {
                tracker.onPauseOrStop(
                    queueItemId = null,
                    song = null,
                    positionMs = 0L,
                    durationMs = 0L,
                    elapsedMs = elapsedRealtimeMsProvider(),
                    clearTracking = true,
                )
            }
            return
        }
        val exo = host.player
        val durationMs = resolveDurationMs(exo, currentSong)
        val rawPositionMs = currentEffectivePositionMs(exo, currentSong)
        val positionMs = if (endedNaturally && durationMs > 0L) {
            maxOf(rawPositionMs, durationMs)
        } else {
            rawPositionMs
        }
        tracker.onPauseOrStop(
            queueItemId = currentItem.queueItemId,
            song = currentSong,
            positionMs = positionMs,
            durationMs = durationMs,
            elapsedMs = elapsedRealtimeMsProvider(),
            clearTracking = clearTracking,
        )
    }

    fun notifyPodcastSeek(
        queueItemId: String,
        song: Song,
        targetPositionMs: Long,
        durationMs: Long,
    ) {
        if (!song.serverId.isPluginId || !song.isPodcastEpisode) return
        podcastResumeTracker?.onSeek(
            queueItemId = queueItemId,
            song = song,
            targetPositionMs = targetPositionMs,
            durationMs = durationMs,
            elapsedMs = elapsedRealtimeMsProvider(),
        )
    }

    private fun isRestoreRequestStillValid(request: QueueRestoreRequest): Boolean =
        host.activeServerId == request.serverId &&
            sessionGeneration == request.sessionGeneration &&
            queueMutationGeneration == request.queueMutationGeneration &&
            host.queueManager.currentSnapshot.items.isEmpty() &&
            !host.hasPendingServiceActions

    private suspend fun restorePersistedQueue(request: QueueRestoreRequest) {
        if (!isRestoreRequestStillValid(request)) return
        val restored = try {
            queuePersistenceWriter.loadQueueSnapshot(request.serverId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } ?: return

        if (restored.items.isEmpty() || !isRestoreRequestStillValid(request)) return
        if (restored.items.any { it.song.serverId != request.serverId }) return

        host.queueManager.restoreSnapshot(restored)
        host.seekController.onTrackChanged(restored.currentItem?.queueItemId)
        host.effects.applyReplayGain(restored)
        host.syncActiveTrackSpeed(restored)
        if (host.player != null) {
            loadSnapshotIntoPlayer(snapshot = restored, autoPlay = false, prepareImmediately = false)
            host.lyricsMetadataPublisher.syncExternalLyricsForCurrentTrack(forceRestart = true)
        }
        host.notifySessionCustomLayout(restored)
        host.refreshUiState()
    }
}

internal fun ExoPlayer.indexOfMediaId(id: String): Int =
    (0 until mediaItemCount).firstOrNull { getMediaItemAt(it).mediaId == id } ?: -1

internal fun MediaItem.withStreamOffset(request: PlaybackStreamRequest, offsetSec: Int?): MediaItem {
    val updated = request.copy(timeOffsetSec = offsetSec)
    return buildUpon()
        .setUri(PlaybackStreamUri.encode(updated))
        .setCustomCacheKey(updated.cacheKey.takeUnless { updated.isOffsetStream })
        .setTag(PlaybackAudioSourceObservation())
        .build()
}

internal fun RepeatMode.toMedia3RepeatMode(): Int = when (this) {
    RepeatMode.OFF -> Player.REPEAT_MODE_OFF
    RepeatMode.ALL -> Player.REPEAT_MODE_ALL
    RepeatMode.ONE -> Player.REPEAT_MODE_ONE
}

internal fun Int.toDomainRepeatMode(): RepeatMode = when (this) {
    Player.REPEAT_MODE_ALL -> RepeatMode.ALL
    Player.REPEAT_MODE_ONE -> RepeatMode.ONE
    else -> RepeatMode.OFF
}
