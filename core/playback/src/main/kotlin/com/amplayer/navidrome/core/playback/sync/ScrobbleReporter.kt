package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.database.PendingScrobbleRecord
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.ScrobbleEventType
import com.amplayer.navidrome.core.source.ScrobbleSongSnapshotCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Persists qualified plays, crash-safe drafts, and podcast progress, waking the delivery worker. */
internal class ScrobbleReporter(
    private val repository: SyncMutationRepository,
    private val scheduler: OfflineSyncScheduler,
    private val diagnostics: ScrobbleDiagnostics = ScrobbleDiagnostics(),
    private val supportsScrobble: (ServerId) -> Boolean = { !it.isLocalFolderId },
    private val isHistorySyncEnabled: (ServerId) -> Boolean = { true },
    private val scrobblePolicyFor: (ServerId) -> PluginScrobblePolicy = { PluginScrobblePolicy.DEFAULT },
    private val isAuthenticated: (ServerId) -> Boolean = { true },
    private val epochClockMs: () -> Long = System::currentTimeMillis,
    private val maxPendingPerServer: Int = SyncMutationRepository.DEFAULT_MAX_PENDING_SCROBBLES_PER_SERVER,
    private val pendingTtlMs: Long = SyncMutationRepository.DEFAULT_PENDING_SCROBBLE_TTL_MS,
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
    private val deliverOnlinePage: suspend (ServerId) -> Unit = {},
) : ScrobbleSubmissionSink {
    private val writeMutex = Mutex()
    private val recentlyAccepted = LinkedHashSet<DedupKey>()

    override suspend fun submit(serverId: ServerId, songId: String, playedAtEpochMs: Long) {
        if (!canAcceptFor(serverId)) return
        require(songId.isNotBlank())
        val record = PendingScrobbleRecord(
            serverId = serverId,
            songId = songId,
            playedAtEpochMs = playedAtEpochMs,
            retryCount = 0,
        )
        persistAndDeliver(record, allowInMemoryDedup = true)
    }

    override suspend fun submitEvent(event: ScrobbleSubmissionEvent) {
        val serverId = event.song.serverId
        if (!canAcceptFor(serverId)) return
        require(event.song.id.isNotBlank())
        val record = event.toPendingRecord(isDraft = false)
        val allowDedup = event.eventType != ScrobbleEventType.PROGRESS
        persistAndDeliver(record, allowInMemoryDedup = allowDedup)
    }

    override suspend fun upsertDraft(event: ScrobbleSubmissionEvent) {
        val serverId = event.song.serverId
        if (!canAcceptFor(serverId)) return
        if (event.song.id.isBlank()) return
        val record = event.toPendingRecord(isDraft = true)
        withContext(NonCancellable) {
            writeMutex.withLock {
                attemptSync { repository.enqueueScrobble(record) }
            }
        }
    }

    override suspend fun deleteDraft(serverId: ServerId, sessionKey: String) {
        if (sessionKey.isBlank()) return
        withContext(NonCancellable) {
            writeMutex.withLock {
                attemptSync { repository.deleteScrobbleDraft(serverId, sessionKey) }
            }
        }
    }

    private fun canAcceptFor(serverId: ServerId): Boolean {
        if (serverId.isLocalFolderId || !supportsScrobble(serverId)) return false
        if (!isHistorySyncEnabled(serverId)) return false
        val policy = scrobblePolicyFor(serverId)
        if (policy.requiresAuth && !isAuthenticated(serverId)) return false
        return true
    }

    private suspend fun persistAndDeliver(
        record: PendingScrobbleRecord,
        allowInMemoryDedup: Boolean,
    ) {
        var retryDelayMs = 1_000L
        while (true) {
            when (persist(record, allowInMemoryDedup)) {
                Persistence.ACCEPTED -> {
                    attemptSync { deliverOnlinePage(record.serverId) }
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
    private suspend fun persist(
        record: PendingScrobbleRecord,
        allowInMemoryDedup: Boolean,
    ): Persistence = withContext(NonCancellable) {
        writeMutex.withLock {
            val dedupKey = DedupKey(
                serverId = record.serverId,
                identity = record.sessionKey ?: "${record.songId}:${record.playedAtEpochMs}",
            )
            if (allowInMemoryDedup && dedupKey in recentlyAccepted) return@withLock Persistence.DUPLICATE
            val isLegacyMinimal = record.songSnapshotJson == null &&
                record.startedAtEpochMs == null &&
                record.endedAtEpochMs == null &&
                record.playedDurationMs == null &&
                record.durationMs == null &&
                record.startPositionMs == null &&
                record.endPositionMs == null &&
                record.playbackSpeed == null &&
                record.endReason == null &&
                record.eventType == null &&
                record.mediaType == null &&
                record.sourceContextJson == null &&
                record.isOfflinePlayback == null &&
                record.sessionKey == null &&
                !record.isDraft
            if (!attemptSync {
                    if (isLegacyMinimal) {
                        repository.enqueueScrobble(record.serverId, record.songId, record.playedAtEpochMs)
                    } else {
                        repository.enqueueScrobble(record)
                    }
                }
            ) {
                return@withLock Persistence.RETRY
            }
            attemptSync {
                val cutoff = (epochClockMs() - pendingTtlMs).coerceAtLeast(0L)
                repository.pruneScrobbles(
                    serverId = record.serverId,
                    maxEntries = maxPendingPerServer,
                    minTimestampEpochMs = cutoff,
                )
            }
            if (allowInMemoryDedup) {
                if (recentlyAccepted.size == 512) recentlyAccepted.remove(recentlyAccepted.first())
                recentlyAccepted.add(dedupKey)
            }
            diagnostics.queued(record.serverId)
            ScrobbleDiagnosticLogBridge.onEnqueued(
                logger = diagnosticLogger,
                serverId = record.serverId,
                eventType = record.eventType,
                mediaType = record.mediaType,
                endReason = record.endReason,
                isOffline = record.isOfflinePlayback,
            )
            attemptSync { scheduler.scheduleSync() }
            Persistence.ACCEPTED
        }
    }

    private fun ScrobbleSubmissionEvent.toPendingRecord(isDraft: Boolean): PendingScrobbleRecord =
        PendingScrobbleRecord(
            serverId = song.serverId,
            songId = song.id,
            playedAtEpochMs = playedAtEpochMs,
            retryCount = 0,
            songSnapshotJson = ScrobbleSongSnapshotCodec.encodeSongSnapshot(song),
            startedAtEpochMs = startedAtEpochMs,
            endedAtEpochMs = endedAtEpochMs,
            playedDurationMs = playedDurationMs,
            durationMs = durationMs,
            startPositionMs = startPositionMs,
            endPositionMs = endPositionMs,
            playbackSpeed = playbackSpeed,
            endReason = endReason?.wireKey,
            eventType = eventType.wireKey,
            mediaType = mediaType.wireKey,
            sourceContextJson = ScrobbleSongSnapshotCodec.encodeSourceContext(sourceContext),
            isOfflinePlayback = isOfflinePlayback,
            sessionKey = sessionKey,
            isDraft = isDraft,
        )

    private enum class Persistence { ACCEPTED, DUPLICATE, RETRY }

    private data class DedupKey(val serverId: ServerId, val identity: String)
}

internal inline fun attemptSync(block: () -> Unit): Boolean = try {
    block()
    true
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    false
}
