package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Shares the read, send and ACK path between WorkManager and in-process submissions. */
@Singleton
internal class OfflineSyncDelivery @Inject constructor(
    private val repository: SyncMutationRepository,
    private val api: SubsonicApiClient,
    private val starSyncManager: StarSyncManager,
    private val diagnostics: ScrobbleDiagnostics = ScrobbleDiagnostics(),
) {
    private val drainMutex = Mutex()
    private val serverScrobbleLocks = ConcurrentHashMap<ServerId, Mutex>()

    enum class Outcome { COMPLETE, MORE, RETRY }

    suspend fun drain(serverIds: List<ServerId>, canSend: suspend () -> Boolean = { true }): Outcome =
        drainMutex.withLock {
            val stats = DeliveryStats()
            try {
                drainRoundRobin(serverIds, canSend, stats)
            } finally {
                diagnostics.delivered(stats.batches, stats.items)
            }
        }

    suspend fun sendOnlinePage(serverId: ServerId, canSend: suspend () -> Boolean) {
        if (serverId.isLocalFolderId || !canSend()) return
        val stats = DeliveryStats()
        try {
            sendScrobblePage(serverId, stats, canSend)
        } finally {
            diagnostics.delivered(stats.batches, stats.items)
        }
    }

    private suspend fun drainRoundRobin(
        serverIds: List<ServerId>,
        canSend: suspend () -> Boolean,
        stats: DeliveryStats,
    ): Outcome {
        val servers = serverIds.filterNot { it.isLocalFolderId }.distinct()
        val scrobbleServers = servers.toMutableSet()
        val starServers = servers.toMutableSet()
        var failed = false

        // Give every server and both queues a turn before taking another page on any server.
        repeat(MAX_ROUNDS) {
            for (serverId in servers) {
                if (serverId in scrobbleServers) {
                    if (!canSend()) return Outcome.COMPLETE
                    val result = sendScrobblePage(serverId, stats, canSend)
                    if (result != Outcome.MORE) scrobbleServers.remove(serverId)
                    if (result == Outcome.RETRY) failed = true
                }
                if (serverId in starServers) {
                    if (!canSend()) return Outcome.COMPLETE
                    val result = syncPage { starSyncManager.replayStarPage(serverId, canSend) }
                    if (result != Outcome.MORE) starServers.remove(serverId)
                    if (result == Outcome.RETRY) failed = true
                }
            }
            if (scrobbleServers.isEmpty() && starServers.isEmpty()) {
                return if (failed) Outcome.RETRY else Outcome.COMPLETE
            }
        }
        return Outcome.MORE
    }

    private suspend fun sendScrobblePage(
        serverId: ServerId,
        stats: DeliveryStats,
        canSend: suspend () -> Boolean,
    ): Outcome = syncPage {
        serverScrobbleLocks.computeIfAbsent(serverId) { Mutex() }.withLock {
            sendLockedScrobblePage(serverId, stats, canSend)
        }
    }

    private suspend fun sendLockedScrobblePage(
        serverId: ServerId,
        stats: DeliveryStats,
        canSend: suspend () -> Boolean,
    ): Outcome {
        val page = repository.getPendingScrobbles(serverId, limit = SCROBBLE_PAGE + 1)
        if (page.isEmpty() || !canSend()) return Outcome.COMPLETE
        val batch = page.take(SCROBBLE_PAGE)
        val ids = batch.map { it.id }
        try {
            api.scrobble(
                serverId = serverId,
                songIds = batch.map { it.songId },
                timesEpochMs = batch.map { it.playedAtEpochMs },
                submission = true,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            diagnostics.retained(batch.size, e)
            repository.incrementScrobbleRetry(ids)
            return Outcome.RETRY
        }
        withContext(NonCancellable) { repository.deleteScrobbles(ids) }
        stats.batches++
        stats.items += batch.size
        return if (page.size > SCROBBLE_PAGE) Outcome.MORE else Outcome.COMPLETE
    }

    private class DeliveryStats(var batches: Int = 0, var items: Int = 0)

    private suspend inline fun syncPage(block: () -> Outcome): Outcome = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Outcome.RETRY
    }

    private companion object {
        const val SCROBBLE_PAGE = 50
        const val MAX_ROUNDS = 8
    }
}
