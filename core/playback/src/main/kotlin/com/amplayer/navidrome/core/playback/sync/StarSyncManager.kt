package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.StarTargetType
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.sync.OfflineSyncDelivery.Outcome
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.SourceRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** Persists optimistic favorites and serializes each server's local/online writes and queue replay. */
class StarSyncManager(
    private val persistenceRepository: PlaybackPersistenceRepository,
    private val syncMutationRepository: SyncMutationRepository,
    private val libraryRepository: LibraryRepository,
    private val sourceRegistry: SourceRegistry?,
    private val syncScheduler: OfflineSyncScheduler,
    private val isOfflineMode: () -> Boolean = { false },
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    internal var deliveryBudget = SyncRequestBudget()
    private val servers = ConcurrentHashMap<ServerId, ServerState>()

    private class ServerState {
        val queue = Mutex()
        val replay = Mutex()
        var inFlightId: Long? = null // guarded by queue
        var needsReconciliation = false // guarded by replay
        var compacted = false // guarded by queue, reset by an interrupted send
    }

    suspend fun setStarred(serverId: ServerId, targetType: StarTargetType, targetId: String, isStarred: Boolean) {
        val state = servers.computeIfAbsent(serverId) { ServerState() }
        if (!supportsRemoteStar(serverId, targetType)) {
            state.queue.withLock {
                if (supportsLocalCatalog(serverId)) {
                    setLocalStarred(serverId, targetType, targetId, isStarred, clockMs())
                }
            }
            return
        }
        state.queue.withLock {
            withContext(NonCancellable) {
                val now = clockMs()
                // Register the intent before changing local flags so library reconciliation sees it.
                syncMutationRepository.enqueueStarMutation(serverId, targetType, targetId, isStarred, now, state.inFlightId)
                try {
                    if (supportsLocalCatalog(serverId)) {
                        setLocalStarred(serverId, targetType, targetId, isStarred, now)
                    }
                } finally {
                    attemptSync { syncScheduler.scheduleSync() }
                }
            }
        }
        if (!isOfflineMode() && state.replay.tryLock()) {
            try {
                attemptSync { replayLocked(serverId, state, limit = 1) { !isOfflineMode() } }
            } finally {
                state.replay.unlock()
            }
        }
    }

    internal suspend fun replayStarPage(serverId: ServerId, canSend: suspend () -> Boolean): Outcome {
        if (!supportsAnyRemoteStar(serverId)) return Outcome.COMPLETE
        val state = servers.computeIfAbsent(serverId) { ServerState() }
        return state.replay.withLock { replayLocked(serverId, state, STAR_PAGE_SIZE, canSend) }
    }

    private suspend fun replayLocked(
        serverId: ServerId,
        state: ServerState,
        limit: Int,
        canSend: suspend () -> Boolean,
    ): Outcome {
        repeat(limit) {
            if (isOfflineMode() || !canSend()) return Outcome.COMPLETE
            val mutation = state.queue.withLock {
                if (!state.compacted) {
                    syncMutationRepository.compactStarMutations(serverId)
                    state.compacted = true
                }
                syncMutationRepository.getPendingStarMutations(serverId, limit = 1).firstOrNull()?.also {
                    state.inFlightId = it.id
                }
            } ?: return reconcileIfNeeded(serverId, state, canSend)

            var settled = false
            try {
                if (isOfflineMode() || !canSend()) return Outcome.COMPLETE
                if (!deliveryBudget.tryAcquire(serverId)) return Outcome.RETRY
                val rejected = try {
                    executeRemoteStar(serverId, mutation.targetType, mutation.targetId, mutation.isStarred)
                    false
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!e.isDefinitiveItemRejection()) {
                        deliveryBudget.failed(serverId, e)
                        return Outcome.RETRY
                    }
                    true
                }
                withContext(NonCancellable) {
                    if (rejected) syncMutationRepository.quarantineStarMutation(mutation.id)
                    else syncMutationRepository.deleteStarMutations(listOf(mutation.id))
                    state.needsReconciliation = true
                    settled = true
                }
                deliveryBudget.succeeded(serverId)
            } finally {
                withContext(NonCancellable) {
                    state.queue.withLock {
                        state.inFlightId = null
                        if (!settled) state.compacted = false
                    }
                }
            }
        }
        return if (syncMutationRepository.getPendingStarMutations(serverId, limit = 1).isNotEmpty()) Outcome.MORE
        else reconcileIfNeeded(serverId, state, canSend)
    }

    private suspend fun reconcileIfNeeded(serverId: ServerId, state: ServerState, canSend: suspend () -> Boolean): Outcome {
        if (!state.needsReconciliation || isOfflineMode() || !canSend()) return Outcome.COMPLETE
        if (!supportsLocalCatalog(serverId)) {
            state.needsReconciliation = false
            return Outcome.COMPLETE
        }
        if (!deliveryBudget.tryAcquire(serverId)) return Outcome.RETRY
        try {
            libraryRepository.reconcileStarred(serverId, afterQueueDrain = true).getOrThrow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            deliveryBudget.failed(serverId, e)
            return Outcome.RETRY
        }
        state.needsReconciliation = false
        deliveryBudget.succeeded(serverId)
        return Outcome.COMPLETE
    }

    private suspend fun setLocalStarred(serverId: ServerId, targetType: StarTargetType, targetId: String, starred: Boolean, now: Long) {
        val starredAt = now.takeIf { starred }
        when (targetType) {
            StarTargetType.SONG -> persistenceRepository.setSongStarredLocal(serverId, targetId, starred, starredAt)
            StarTargetType.ALBUM -> syncMutationRepository.setAlbumStarredLocal(serverId, targetId, starred, starredAt)
            StarTargetType.ARTIST -> syncMutationRepository.setArtistStarredLocal(serverId, targetId, starred, starredAt)
        }
    }

    private fun supportsLocalCatalog(serverId: ServerId): Boolean =
        serverId.isLocalFolderId || sourceRegistry?.capabilitiesFor(serverId)?.supportsFullCatalogSync == true

    internal fun supportsRemoteStar(serverId: ServerId, targetType: StarTargetType): Boolean {
        val caps = sourceRegistry?.capabilitiesFor(serverId) ?: return false
        return when (targetType) {
            StarTargetType.SONG -> caps.supportsSongLikeMutation
            StarTargetType.ALBUM, StarTargetType.ARTIST -> caps.supportsCollectionSaveMutation
        }
    }

    internal fun supportsAnyRemoteStar(serverId: ServerId): Boolean {
        val caps = sourceRegistry?.capabilitiesFor(serverId) ?: return false
        return caps.supportsSongLikeMutation || caps.supportsCollectionSaveMutation
    }

    private suspend fun executeRemoteStar(serverId: ServerId, targetType: StarTargetType, targetId: String, isStarred: Boolean) {
        val registry = sourceRegistry ?: error("No SourceRegistry available for ${serverId.value}")
        when (targetType) {
            StarTargetType.SONG -> registry.setSongLiked(
                serverId = serverId,
                song = Song(id = targetId, serverId = serverId, title = targetId, displayArtist = ""),
                liked = isStarred,
            ).getOrThrow()
            StarTargetType.ALBUM -> registry.setCollectionSaved(
                serverId = serverId,
                type = PluginCollectionType.ALBUM,
                targetId = targetId,
                saved = isStarred,
            ).getOrThrow()
            StarTargetType.ARTIST -> registry.setCollectionSaved(
                serverId = serverId,
                type = PluginCollectionType.ARTIST,
                targetId = targetId,
                saved = isStarred,
            ).getOrThrow()
        }
    }

    private companion object {
        const val STAR_PAGE_SIZE = 10
    }
}
