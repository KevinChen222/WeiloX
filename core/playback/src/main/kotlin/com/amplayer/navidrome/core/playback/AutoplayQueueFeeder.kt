package com.amplayer.navidrome.core.playback

import androidx.annotation.MainThread
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.playback.autoplay.AutoplayRadioController
import com.amplayer.navidrome.core.playback.cache.NextTrackPreloadContext
import com.amplayer.navidrome.core.playback.cache.NextTrackStreamPreloader
import com.amplayer.navidrome.core.playback.download.StreamCacheController
import com.amplayer.navidrome.core.playback.stream.TranscodeOffsetSeekController
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Main-thread collaborator owned by [PlaybackEngine] that handles autoplay radio seeding
 * (with podcast, local-folder, plugin, and offline exemptions) and next-track stream preload
 * context synchronization.
 */
@UnstableApi
internal class AutoplayQueueFeeder(
    private val host: PlaybackEngineHost,
    private val autoplayRadioController: AutoplayRadioController,
    private val queueRestoreCoordinator: QueueRestoreCoordinator,
    private val nextTrackPreloader: NextTrackStreamPreloader?,
    private val streamCacheController: StreamCacheController,
) {
    private var autoplayFetchJob: Job? = null
    private var autoplaySeedItemId: String? = null

    @MainThread
    fun cancel() {
        autoplayFetchJob?.cancel()
        autoplayFetchJob = null
        autoplaySeedItemId = null
    }

    fun cancelNextTrackPreload(
        clearPrefetch: Boolean = false,
        clearServerId: ServerId? = null,
    ) {
        nextTrackPreloader?.cancel()
        if (clearPrefetch) {
            nextTrackPreloader?.clearPrefetchCache(null)
        } else if (clearServerId != null) {
            nextTrackPreloader?.clearPrefetchCache(clearServerId)
        }
    }

    fun recordPlayedSongIfEligible(song: Song) {
        if (!song.isPodcastEpisode) {
            autoplayRadioController.recordPlayedSong(song.id)
        }
    }

    @MainThread
    fun maybeFetchAutoplayTracks(snapshot: PlaybackQueueSnapshot) {
        val exo = host.player ?: return
        val seed = snapshot.currentItem
        if (seed?.queueItemId != autoplaySeedItemId) cancel()
        if (seed == null ||
            (!seed.song.serverId.isLocalFolderId && host.currentSettings.offlineMode) ||
            !autoplayRadioController.supportsAutoplay(seed.song.serverId) ||
            seed.song.isPodcastEpisode ||
            snapshot.sourceContext?.type == QueueSourceType.PODCAST ||
            !autoplayRadioController.shouldFetchMore(snapshot)
        ) {
            cancel()
            return
        }
        if (autoplayFetchJob?.isActive == true) return
        autoplaySeedItemId = seed.queueItemId
        val generation = queueRestoreCoordinator.sessionGeneration

        autoplayFetchJob = host.mainScope.launch {
            val fetched = autoplayRadioController.fetchNextAutoplayTracks(
                snapshot = snapshot,
                count = AutoplayRadioController.DEFAULT_BATCH_SIZE,
            )
            ensureActive()
            val latest = host.queueManager.currentSnapshot
            if (host.player !== exo || queueRestoreCoordinator.sessionGeneration != generation ||
                (!seed.song.serverId.isLocalFolderId && host.currentSettings.offlineMode) ||
                latest.currentItem?.queueItemId != seed.queueItemId || exo.currentMediaItem?.mediaId != seed.queueItemId ||
                !autoplayRadioController.shouldFetchMore(latest) || exo.mediaItemCount != latest.items.size ||
                latest.items.indices.any { exo.getMediaItemAt(it).mediaId != latest.items[it].queueItemId }
            ) return@launch

            val existingIds = latest.items.mapTo(HashSet()) { it.song.serverId to it.song.id }
            val additions = fetched.filter { it.serverId == seed.song.serverId && existingIds.add(it.serverId to it.id) }
            if (additions.isEmpty()) return@launch
            val updated = host.queueManager.appendAutoplaySongs(additions)
            val profile = host.activeTranscodeProfile()
            val mediaItems = updated.items.drop(latest.items.size).map {
                queueRestoreCoordinator.buildMediaItemForQueueItem(it, profile, null)
            }
            host.withInternalMutation { exo.addMediaItems(mediaItems) }
            queueRestoreCoordinator.persistSnapshotAsync(updated)
            if (exo.playbackState == Player.STATE_ENDED && exo.playWhenReady && exo.playerError == null) {
                // Media3 can remain ENDED after appending to an exhausted playlist.
                exo.seekTo(exo.currentMediaItemIndex + 1, 0L)
            }
            host.refreshUiState()
        }
    }

    @MainThread
    fun syncNextTrackPreload(
        approachingTransition: Boolean = false,
        remainingMs: Long? = null,
    ) {
        val preloader = nextTrackPreloader ?: return
        val exo = host.player
        val snapshot = host.queueManager.currentSnapshot
        val currentItem = snapshot.currentItem
        val isReadyAndPlaying = exo != null &&
            exo.playbackState == Player.STATE_READY &&
            exo.isPlaying &&
            exo.playerError == null &&
            exo.currentMediaItem?.mediaId == currentItem?.queueItemId
        val nextItem = if (isReadyAndPlaying) {
            NextTrackStreamPreloader.resolveNextPlayableItem(snapshot)
        } else {
            null
        }
        val profile = host.activeTranscodeProfile()
        val nextSong = nextItem?.song
        val supportsTranscodeOffset = nextSong?.let {
            host.serversById[it.serverId]?.capabilities?.supportsTranscodeOffset == true
        } == true
        val estimateContentLength = profile.estimateContentLength ||
            TranscodeOffsetSeekController.shouldEstimateContentLength(
                isTranscodedStream = !profile.isOriginalStream,
                supportsTranscodeOffset = supportsTranscodeOffset,
            )
        val currentSettings = host.currentSettings
        preloader.updatePlaybackContext(
            NextTrackPreloadContext(
                isReadyAndPlaying = isReadyAndPlaying,
                currentQueueItemId = currentItem?.queueItemId,
                currentSong = currentItem?.song,
                nextQueueItemId = nextItem?.queueItemId,
                nextSong = nextSong,
                transcodeProfile = profile,
                estimateContentLength = estimateContentLength,
                isOfflineMode = currentSettings.offlineMode,
                hasNetwork = host.hasNetwork,
                isStreamCacheEnabled = currentSettings.cacheSizeLimitMb > 0 && streamCacheController.isStreamCacheEnabled,
                qualityTier = nextSong?.takeIf { it.serverId.isPluginId }?.let { currentSettings.streamingQualityCeiling },
                crossfadeDurationSec = currentSettings.effectivePreloadCrossfadeSec,
                approachingTransition = approachingTransition,
                currentTrackRemainingMs = remainingMs,
            ),
        )
    }
}
