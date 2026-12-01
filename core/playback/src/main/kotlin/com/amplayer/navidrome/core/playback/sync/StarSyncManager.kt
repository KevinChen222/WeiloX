package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.StarTargetType
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Optimistic favorite/star mutation coordinator and offline replay (M6.5).
 *
 * - Immediately writes local Room favorite state for songs, albums, and artists so UI updates
 *   in 0ms with zero perceived latency.
 * - Dispatches online `star`/`unstar` calls when connected; on offline mode or network failure,
 *   persists into `pending_star_mutations` and schedules [OfflineSyncScheduler].
 * - Replays bounded pages of star mutations for [OfflineSyncDelivery], then aligns with `getStarred2`.
 */
class StarSyncManager(
    private val persistenceRepository: PlaybackPersistenceRepository,
    private val syncMutationRepository: SyncMutationRepository,
    private val libraryRepository: LibraryRepository,
    private val subsonicApiClient: SubsonicApiClient,
    private val syncScheduler: OfflineSyncScheduler,
    private val isOfflineMode: () -> Boolean = { false },
    private val clockMs: () -> Long = System::currentTimeMillis,
) {

    suspend fun setStarred(
        serverId: ServerId,
        targetType: StarTargetType,
        targetId: String,
        isStarred: Boolean,
    ) {
        val now = clockMs()
        val starredAt = if (isStarred) now else null

        // 1. Optimistic local Room write first so UI refreshes instantaneously.
        when (targetType) {
            StarTargetType.SONG -> persistenceRepository.setSongStarredLocal(
                serverId = serverId,
                songId = targetId,
                isStarred = isStarred,
                starredAtEpochMs = starredAt,
            )

            StarTargetType.ALBUM -> syncMutationRepository.setAlbumStarredLocal(
                serverId = serverId,
                albumId = targetId,
                isStarred = isStarred,
                starredAtEpochMs = starredAt,
            )

            StarTargetType.ARTIST -> syncMutationRepository.setArtistStarredLocal(
                serverId = serverId,
                artistId = targetId,
                isStarred = isStarred,
                starredAtEpochMs = starredAt,
            )
        }

        // 2. Local folder libraries live exclusively in Room — never enqueue remote Subsonic sync.
        if (serverId.isLocalFolderId) {
            return
        }

        // 3. Online remote call or offline queue persistence.
        if (isOfflineMode()) {
            enqueueAndSchedule(serverId, targetType, targetId, isStarred, now)
            return
        }

        if (!attemptSync { executeRemoteStar(serverId, targetType, targetId, isStarred) }) {
            enqueueAndSchedule(serverId, targetType, targetId, isStarred, now)
        }
    }

    internal suspend fun replayStarPage(
        serverId: ServerId,
        canSend: suspend () -> Boolean,
    ): OfflineSyncDelivery.Outcome {
        val pending = syncMutationRepository.getPendingStarMutations(serverId, limit = STAR_PAGE_SIZE + 1)
        if (pending.isEmpty()) return OfflineSyncDelivery.Outcome.COMPLETE

        for (mutation in pending.take(STAR_PAGE_SIZE)) {
            if (!canSend()) return OfflineSyncDelivery.Outcome.COMPLETE
            val sent = attemptSync {
                executeRemoteStar(mutation.serverId, mutation.targetType, mutation.targetId, mutation.isStarred)
            }
            if (!sent) return OfflineSyncDelivery.Outcome.RETRY
            withContext(NonCancellable) { syncMutationRepository.deleteStarMutations(listOf(mutation.id)) }
        }
        if (pending.size > STAR_PAGE_SIZE) return OfflineSyncDelivery.Outcome.MORE
        // Reconcile only once the queue is clear so pending optimistic changes aren't overwritten.
        if (canSend() && syncMutationRepository.getPendingStarMutations(serverId, limit = 1).isEmpty()) {
            attemptSync { libraryRepository.refreshStarred(serverId) }
        }
        return OfflineSyncDelivery.Outcome.COMPLETE
    }

    private suspend fun executeRemoteStar(
        serverId: ServerId,
        targetType: StarTargetType,
        targetId: String,
        isStarred: Boolean,
    ) {
        val songId = targetId.takeIf { targetType == StarTargetType.SONG }
        val albumId = targetId.takeIf { targetType == StarTargetType.ALBUM }
        val artistId = targetId.takeIf { targetType == StarTargetType.ARTIST }
        if (isStarred) {
            subsonicApiClient.star(
                serverId = serverId,
                songId = songId,
                albumId = albumId,
                artistId = artistId,
            )
        } else {
            subsonicApiClient.unstar(
                serverId = serverId,
                songId = songId,
                albumId = albumId,
                artistId = artistId,
            )
        }
    }

    private suspend fun enqueueAndSchedule(
        serverId: ServerId,
        targetType: StarTargetType,
        targetId: String,
        isStarred: Boolean,
        createdAtEpochMs: Long,
    ) {
        syncMutationRepository.enqueueStarMutation(
            serverId = serverId,
            targetType = targetType,
            targetId = targetId,
            isStarred = isStarred,
            createdAtEpochMs = createdAtEpochMs,
        )
        syncScheduler.scheduleSync()
    }

    private companion object {
        const val STAR_PAGE_SIZE = 10
    }
}
