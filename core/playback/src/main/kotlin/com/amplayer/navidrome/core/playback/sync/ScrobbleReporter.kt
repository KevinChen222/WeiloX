package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Persists qualified plays and wakes the network-constrained delivery worker. */
internal class ScrobbleReporter(
    private val repository: SyncMutationRepository,
    private val scheduler: OfflineSyncScheduler,
    private val diagnostics: ScrobbleDiagnostics = ScrobbleDiagnostics(),
    private val supportsScrobble: (ServerId) -> Boolean = { !it.isLocalFolderId },
    private val deliverOnlinePage: suspend (ServerId) -> Unit = {},
) : ScrobbleSubmissionSink {
    private val writeMutex = Mutex()
    private val recentlyAccepted = LinkedHashSet<Event>()

    override suspend fun submit(serverId: ServerId, songId: String, playedAtEpochMs: Long) {
        if (serverId.isLocalFolderId || !supportsScrobble(serverId)) return
        require(songId.isNotBlank())
        val event = Event(serverId, songId, playedAtEpochMs)
        var retryDelayMs = 1_000L
        while (true) {
            when (persist(event)) {
                Persistence.ACCEPTED -> {
                    attemptSync { deliverOnlinePage(serverId) }
                    return
                }
                Persistence.DUPLICATE -> return
                Persistence.RETRY -> {
                    delay(retryDelayMs)
                    retryDelayMs = (retryDelayMs * 2).coerceAtMost(30_000L)
                }
            }
        }
    }

    // Finish an in-progress write even if a playback lifecycle cancellation races with the commit.
    private suspend fun persist(event: Event): Persistence = withContext(NonCancellable) {
        writeMutex.withLock {
            if (event in recentlyAccepted) return@withLock Persistence.DUPLICATE
            if (!attemptSync { repository.enqueueScrobble(event.serverId, event.songId, event.playedAtEpochMs) }) {
                return@withLock Persistence.RETRY
            }
            // Room deduplicates pending rows. Keep recent IDs in memory to cover a racing worker ACK.
            if (recentlyAccepted.size == 512) recentlyAccepted.remove(recentlyAccepted.first())
            recentlyAccepted.add(event)
            diagnostics.queued()
            attemptSync { scheduler.scheduleSync() }
            Persistence.ACCEPTED
        }
    }

    private enum class Persistence { ACCEPTED, DUPLICATE, RETRY }

    private data class Event(val serverId: ServerId, val songId: String, val playedAtEpochMs: Long)
}

internal inline fun attemptSync(block: () -> Unit): Boolean = try {
    block()
    true
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    false
}
