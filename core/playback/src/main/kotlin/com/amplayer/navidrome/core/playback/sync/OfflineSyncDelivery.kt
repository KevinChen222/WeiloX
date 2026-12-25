package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginScrobbleItem
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.SourceRegistry
import java.util.Optional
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
internal class OfflineSyncDelivery internal constructor(
    private val repository: SyncMutationRepository,
    private val sourceRegistry: SourceRegistry?,
    private val starSyncManager: StarSyncManager,
    private val diagnostics: ScrobbleDiagnostics = ScrobbleDiagnostics(),
) {
    @Inject
    constructor(
        repository: SyncMutationRepository,
        sourceRegistry: Optional<SourceRegistry>,
        starSyncManager: StarSyncManager,
        diagnostics: ScrobbleDiagnostics,
    ) : this(
        repository = repository,
        sourceRegistry = sourceRegistry.orElse(null),
        starSyncManager = starSyncManager,
        diagnostics = diagnostics,
    )
    private val drainMutex = Mutex()
    private val serverScrobbleLocks = ConcurrentHashMap<ServerId, Mutex>()
    private val isolateScrobbles = ConcurrentHashMap.newKeySet<ServerId>()
    private val budget get() = starSyncManager.deliveryBudget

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

    private fun supportsScrobble(serverId: ServerId): Boolean =
        sourceRegistry?.capabilitiesFor(serverId)?.supportsScrobble == true

    suspend fun sendOnlinePage(serverId: ServerId, canSend: suspend () -> Boolean) {
        if (!supportsScrobble(serverId) || !canSend()) return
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
        val servers = serverIds.filter {
            supportsScrobble(it) || starSyncManager.supportsAnyRemoteStar(it)
        }.distinct()
        val scrobbleServers = servers.filter(::supportsScrobble).toMutableSet()
        val starServers = servers.filter(starSyncManager::supportsAnyRemoteStar).toMutableSet()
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
        val pageSize = if (serverId in isolateScrobbles) 1 else SCROBBLE_PAGE
        val page = repository.getPendingScrobbles(serverId, limit = pageSize + 1)
        if (page.isEmpty()) {
            isolateScrobbles.remove(serverId)
            return Outcome.COMPLETE
        }
        if (!canSend()) return Outcome.COMPLETE
        if (!budget.tryAcquire(serverId)) return Outcome.RETRY
        val batch = page.take(pageSize)
        val ids = batch.map { it.id }
        try {
            val registry = sourceRegistry ?: return Outcome.COMPLETE
            registry.scrobble(
                serverId = serverId,
                request = PluginScrobbleRequest(
                    items = batch.map { record ->
                        PluginScrobbleItem(
                            song = Song(id = record.songId, serverId = serverId, title = record.songId, displayArtist = ""),
                            playedAtEpochMs = record.playedAtEpochMs,
                        )
                    },
                    submission = true,
                ),
            ).getOrThrow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.isDefinitiveItemRejection()) {
                // A rejected batch does not identify a row. Probe individually, at the same request rate.
                if (batch.size != 1) {
                    isolateScrobbles.add(serverId)
                    return Outcome.MORE
                }
                withContext(NonCancellable) { repository.quarantineScrobble(batch.single().id) }
                diagnostics.quarantined(e)
                budget.succeeded(serverId)
                if (page.size > pageSize) return Outcome.MORE
                isolateScrobbles.remove(serverId)
                return Outcome.COMPLETE
            }
            budget.failed(serverId, e)
            diagnostics.retained(batch.size, e)
            repository.incrementScrobbleRetry(ids)
            return Outcome.RETRY
        }
        withContext(NonCancellable) {
            repository.deleteScrobbles(ids)
            for (record in batch) {
                runSuspendCatching {
                    repository.recordScrobblePlayLocal(
                        serverId = serverId,
                        songId = record.songId,
                        playedAtEpochMs = record.playedAtEpochMs,
                    )
                }
            }
        }
        budget.succeeded(serverId)
        stats.batches++
        stats.items += batch.size
        if (page.size > pageSize) return Outcome.MORE
        isolateScrobbles.remove(serverId)
        return Outcome.COMPLETE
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
