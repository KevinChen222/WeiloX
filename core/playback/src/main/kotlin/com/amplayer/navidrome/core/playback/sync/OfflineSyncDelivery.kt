package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.PendingScrobbleRecord
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginScrobbleItem
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.ScrobbleEndReason
import com.amplayer.navidrome.core.source.ScrobbleEventType
import com.amplayer.navidrome.core.source.ScrobbleMediaType
import com.amplayer.navidrome.core.source.ScrobbleSongSnapshotCodec
import com.amplayer.navidrome.core.source.SourceRegistry
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Shares the read, send, throttling, backoff, and ACK path between WorkManager and in-process
 * submissions, preserving full song metadata snapshots and protecting against rate-limit/auth storms.
 */
internal class OfflineSyncDelivery internal constructor(
    private val repository: SyncMutationRepository,
    private val sourceRegistry: SourceRegistry?,
    private val starSyncManager: StarSyncManager,
    private val diagnostics: ScrobbleDiagnostics = ScrobbleDiagnostics(),
    private val isHistorySyncEnabled: (ServerId) -> Boolean = { true },
    private val isAuthenticated: (ServerId) -> Boolean = { true },
    private val authRevisionProvider: () -> Long = { 0L },
    private val activeDraftSessionKeysProvider: () -> Set<String> = { emptySet() },
    private val epochClockMs: () -> Long = System::currentTimeMillis,
    private val elapsedClockMs: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    private val delayFn: suspend (Long) -> Unit = { ms -> delay(ms) },
    private val maxPendingPerServer: Int = SyncMutationRepository.DEFAULT_MAX_PENDING_SCROBBLES_PER_SERVER,
    private val pendingTtlMs: Long = SyncMutationRepository.DEFAULT_PENDING_SCROBBLE_TTL_MS,
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
) {
    private val drainMutex = Mutex()
    private val serverScrobbleLocks = ConcurrentHashMap<ServerId, Mutex>()
    private val isolateScrobbles = ConcurrentHashMap.newKeySet<ServerId>()
    private val lastAuthRevisionByServer = ConcurrentHashMap<ServerId, Long>()
    private val lastRequestElapsedByServer = ConcurrentHashMap<ServerId, Long>()
    private val budget get() = starSyncManager.deliveryBudget

    enum class Outcome { COMPLETE, MORE, RETRY }

    suspend fun drain(serverIds: List<ServerId>, canSend: suspend () -> Boolean = { true }): Outcome =
        drainMutex.withLock {
            val promoted = runSuspendCatching {
                repository.promoteOrphanScrobbleDrafts(activeDraftSessionKeysProvider())
            }.getOrDefault(0)
            if (promoted > 0) {
                ScrobbleDiagnosticLogBridge.onDraftPromoted(
                    logger = diagnosticLogger,
                    serverId = serverIds.singleOrNull(),
                    count = promoted,
                    reason = "orphan_draft_recovery",
                )
            }
            val cutoff = (epochClockMs() - pendingTtlMs).coerceAtLeast(0L)
            for (serverId in serverIds.distinct()) {
                runSuspendCatching {
                    repository.pruneScrobbles(
                        serverId = serverId,
                        maxEntries = maxPendingPerServer,
                        minTimestampEpochMs = cutoff,
                    )
                }
            }
            drainRoundRobin(serverIds, canSend)
        }

    private fun supportsScrobble(serverId: ServerId): Boolean =
        sourceRegistry?.capabilitiesFor(serverId)?.supportsScrobble == true

    suspend fun sendOnlinePage(serverId: ServerId, canSend: suspend () -> Boolean) {
        if (!supportsScrobble(serverId) || !isHistorySyncEnabled(serverId) || !canSend()) return
        val promoted = runSuspendCatching {
            repository.promoteOrphanScrobbleDrafts(activeDraftSessionKeysProvider())
        }.getOrDefault(0)
        if (promoted > 0) {
            ScrobbleDiagnosticLogBridge.onDraftPromoted(
                logger = diagnosticLogger,
                serverId = serverId,
                count = promoted,
                reason = "orphan_draft_recovery",
            )
        }
        val delivered = sendScrobblePage(serverId, canSend)
        if (delivered.deliveredItems > 0) {
            diagnostics.delivered(batches = 1, items = delivered.deliveredItems)
        }
    }

    private suspend fun drainRoundRobin(
        serverIds: List<ServerId>,
        canSend: suspend () -> Boolean,
    ): Outcome {
        val servers = serverIds.filter {
            supportsScrobble(it) || starSyncManager.supportsAnyRemoteStar(it)
        }.distinct()
        val scrobbleServers = servers.filter(::supportsScrobble).toMutableSet()
        val starServers = servers.filter(starSyncManager::supportsAnyRemoteStar).toMutableSet()
        var failed = false
        var deliveredBatches = 0
        var deliveredItems = 0

        try {
            // Give every server and both queues a turn before taking another page on any server.
            repeat(MAX_ROUNDS) {
                for (serverId in servers) {
                    if (serverId in scrobbleServers) {
                        if (!canSend()) return Outcome.COMPLETE
                        val pageResult = sendScrobblePage(serverId, canSend)
                        if (pageResult.deliveredItems > 0) {
                            deliveredBatches++
                            deliveredItems += pageResult.deliveredItems
                        }
                        if (pageResult.outcome != Outcome.MORE) scrobbleServers.remove(serverId)
                        if (pageResult.outcome == Outcome.RETRY) failed = true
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
        } finally {
            diagnostics.delivered(deliveredBatches, deliveredItems)
        }
    }

    private data class PageResult(
        val outcome: Outcome,
        val deliveredItems: Int = 0,
    )

    private suspend fun sendScrobblePage(
        serverId: ServerId,
        canSend: suspend () -> Boolean,
    ): PageResult = try {
        serverScrobbleLocks.computeIfAbsent(serverId) { Mutex() }.withLock {
            sendLockedScrobblePage(serverId, canSend)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        PageResult(Outcome.RETRY)
    }

    private suspend fun sendLockedScrobblePage(
        serverId: ServerId,
        canSend: suspend () -> Boolean,
    ): PageResult {
        if (!isHistorySyncEnabled(serverId)) return PageResult(Outcome.COMPLETE)

        val policy = sourceRegistry?.scrobblePolicyFor(serverId) ?: PluginScrobblePolicy.DEFAULT
        val currentAuthRevision = authRevisionProvider()
        val prevAuthRev = lastAuthRevisionByServer.put(serverId, currentAuthRevision)
        if (prevAuthRev != null && prevAuthRev != currentAuthRevision) {
            diagnostics.clearPause(serverId)
            budget.clearCooldown(serverId)
        }
        if (policy.requiresAuth && !isAuthenticated(serverId)) {
            diagnostics.pausedForUnauthenticated(serverId)
            ScrobbleDiagnosticLogBridge.onBackoff(
                logger = diagnosticLogger,
                serverId = serverId,
                reason = "unauthenticated",
            )
            return PageResult(Outcome.COMPLETE)
        }

        val pageSize = if (serverId in isolateScrobbles) 1 else policy.effectiveMaxBatchSize
        val page = repository.getPendingScrobbles(serverId, limit = pageSize + 1)
        if (page.isEmpty()) {
            isolateScrobbles.remove(serverId)
            return PageResult(Outcome.COMPLETE)
        }
        if (!canSend()) return PageResult(Outcome.COMPLETE)
        if (!budget.tryAcquire(serverId)) return PageResult(Outcome.RETRY)

        enforceMinRequestInterval(serverId)
        val batch = page.take(pageSize)
        val ids = batch.map { it.id }
        try {
            val registry = sourceRegistry ?: return PageResult(Outcome.COMPLETE)
            val accepted = registry.scrobble(
                serverId = serverId,
                request = PluginScrobbleRequest(
                    items = batch.map { record -> record.toPluginScrobbleItem(serverId) },
                    submission = true,
                ),
            ).getOrThrow()
            if (!accepted) {
                throw ScrobbleRejectedFalseException()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return PageResult(
                handleDeliveryFailure(
                    serverId = serverId,
                    batch = batch,
                    ids = ids,
                    hasMore = page.size > pageSize,
                    error = e,
                ),
            )
        }

        withContext(NonCancellable) {
            repository.deleteScrobbles(ids)
            for (record in batch) {
                if (record.eventType == ScrobbleEventType.PROGRESS.wireKey) continue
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
        diagnostics.recordServerDelivered(serverId = serverId, items = batch.size)
        ScrobbleDiagnosticLogBridge.onDeliveredOk(
            logger = diagnosticLogger,
            serverId = serverId,
            items = batch.size,
            hasMore = page.size > pageSize,
        )
        if (page.size > pageSize) return PageResult(Outcome.MORE, deliveredItems = batch.size)
        isolateScrobbles.remove(serverId)
        return PageResult(Outcome.COMPLETE, deliveredItems = batch.size)
    }

    private suspend fun enforceMinRequestInterval(serverId: ServerId) {
        val minIntervalMs = sourceRegistry?.requestPolicyFor(serverId)?.effectiveStrictMinRequestIntervalMs ?: 0L
        if (minIntervalMs > 0L) {
            val lastElapsed = lastRequestElapsedByServer[serverId]
            if (lastElapsed != null) {
                val waitMs = minIntervalMs - (elapsedClockMs() - lastElapsed)
                if (waitMs > 0L) delayFn(waitMs)
            }
        }
        lastRequestElapsedByServer[serverId] = elapsedClockMs()
    }

    private suspend fun handleDeliveryFailure(
        serverId: ServerId,
        batch: List<PendingScrobbleRecord>,
        ids: List<Long>,
        hasMore: Boolean,
        error: Exception,
    ): Outcome {
        if (error is PluginSourceException) {
            when (error.code) {
                PluginErrorCode.AUTH_EXPIRED,
                PluginErrorCode.AUTH_REQUIRED,
                -> {
                    budget.failed(serverId, error)
                    val cooldownUntil = budget.cooldownUntilMs(serverId)
                    diagnostics.paused(
                        serverId = serverId,
                        items = batch.size,
                        error = error,
                        isAuthPause = true,
                        cooldownUntilElapsedMs = cooldownUntil,
                    )
                    ScrobbleDiagnosticLogBridge.onBackoff(
                        logger = diagnosticLogger,
                        serverId = serverId,
                        reason = "auth_pause",
                        error = error,
                        items = batch.size,
                        cooldownMs = cooldownUntil?.let { (it - elapsedClockMs()).coerceAtLeast(0L) },
                    )
                    return Outcome.RETRY
                }
                PluginErrorCode.RATE_LIMITED -> {
                    budget.failed(serverId, error)
                    val cooldownUntil = budget.cooldownUntilMs(serverId)
                    diagnostics.paused(
                        serverId = serverId,
                        items = batch.size,
                        error = error,
                        isAuthPause = false,
                        cooldownUntilElapsedMs = cooldownUntil,
                    )
                    ScrobbleDiagnosticLogBridge.onBackoff(
                        logger = diagnosticLogger,
                        serverId = serverId,
                        reason = "rate_limited",
                        error = error,
                        items = batch.size,
                        cooldownMs = cooldownUntil?.let { (it - elapsedClockMs()).coerceAtLeast(0L) },
                    )
                    return Outcome.RETRY
                }
                else -> Unit
            }
        }
        if (error is ScrobbleRejectedFalseException) {
            if (batch.size != 1) {
                diagnostics.retained(batch.size, error, serverId)
                ScrobbleDiagnosticLogBridge.onReturnedFalse(
                    logger = diagnosticLogger,
                    serverId = serverId,
                    phase = "delivery",
                    items = batch.size,
                    action = "isolate",
                )
                isolateScrobbles.add(serverId)
                return Outcome.MORE
            }
            val single = batch.single()
            if (single.retryCount >= MAX_FALSE_REJECTION_RETRIES) {
                withContext(NonCancellable) { repository.quarantineScrobble(single.id) }
                diagnostics.quarantined(error, serverId)
                ScrobbleDiagnosticLogBridge.onReturnedFalse(
                    logger = diagnosticLogger,
                    serverId = serverId,
                    phase = "delivery",
                    items = 1,
                    action = "quarantine",
                    retryCount = single.retryCount,
                )
                ScrobbleDiagnosticLogBridge.onQuarantined(
                    logger = diagnosticLogger,
                    serverId = serverId,
                    reason = "returned_false",
                    error = error,
                    retryCount = single.retryCount,
                )
                budget.succeeded(serverId)
                if (hasMore) return Outcome.MORE
                isolateScrobbles.remove(serverId)
                return Outcome.COMPLETE
            }
            budget.failed(serverId, error)
            diagnostics.retained(batch.size, error, serverId)
            repository.incrementScrobbleRetry(ids)
            val nextRetry = single.retryCount + 1
            ScrobbleDiagnosticLogBridge.onReturnedFalse(
                logger = diagnosticLogger,
                serverId = serverId,
                phase = "delivery",
                items = 1,
                action = "backoff",
                retryCount = nextRetry,
            )
            ScrobbleDiagnosticLogBridge.onBackoff(
                logger = diagnosticLogger,
                serverId = serverId,
                reason = "returned_false",
                error = error,
                items = 1,
                nextRetryCount = nextRetry,
                cooldownMs = budget.cooldownUntilMs(serverId)?.let { (it - elapsedClockMs()).coerceAtLeast(0L) },
            )
            return Outcome.RETRY
        }
        if (error.isDefinitiveItemRejection()) {
            // A rejected batch does not identify a row. Probe individually, at the same request rate.
            if (batch.size != 1) {
                isolateScrobbles.add(serverId)
                return Outcome.MORE
            }
            val single = batch.single()
            withContext(NonCancellable) { repository.quarantineScrobble(single.id) }
            diagnostics.quarantined(error, serverId)
            ScrobbleDiagnosticLogBridge.onQuarantined(
                logger = diagnosticLogger,
                serverId = serverId,
                reason = "definitive_rejection",
                error = error,
                retryCount = single.retryCount,
            )
            budget.succeeded(serverId)
            if (hasMore) return Outcome.MORE
            isolateScrobbles.remove(serverId)
            return Outcome.COMPLETE
        }
        budget.failed(serverId, error)
        diagnostics.retained(batch.size, error, serverId)
        repository.incrementScrobbleRetry(ids)
        ScrobbleDiagnosticLogBridge.onBackoff(
            logger = diagnosticLogger,
            serverId = serverId,
            reason = "retry_backoff",
            error = error,
            items = batch.size,
            nextRetryCount = batch.minOf { it.retryCount } + 1,
            cooldownMs = budget.cooldownUntilMs(serverId)?.let { (it - elapsedClockMs()).coerceAtLeast(0L) },
        )
        return Outcome.RETRY
    }

    private fun PendingScrobbleRecord.toPluginScrobbleItem(serverId: ServerId): PluginScrobbleItem {
        val reconstructedSong = ScrobbleSongSnapshotCodec.decodeSongSnapshot(
            serverId = serverId,
            fallbackSongId = songId,
            snapshotJson = songSnapshotJson,
        )
        return PluginScrobbleItem(
            song = reconstructedSong,
            playedAtEpochMs = playedAtEpochMs,
            startedAtEpochMs = startedAtEpochMs,
            endedAtEpochMs = endedAtEpochMs,
            playedDurationMs = playedDurationMs,
            durationMs = durationMs ?: reconstructedSong.durationMs.takeIf { it > 0L },
            startPositionMs = startPositionMs,
            endPositionMs = endPositionMs,
            playbackSpeed = playbackSpeed,
            endReason = ScrobbleEndReason.fromWireKey(endReason),
            eventType = ScrobbleEventType.fromWireKey(eventType),
            mediaType = ScrobbleMediaType.fromWireKey(mediaType),
            sourceContext = ScrobbleSongSnapshotCodec.decodeSourceContext(sourceContextJson),
            isOfflinePlayback = isOfflinePlayback,
        )
    }

    private suspend inline fun syncPage(block: () -> Outcome): Outcome = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Outcome.RETRY
    }

    private companion object {
        const val MAX_ROUNDS = 8
        const val MAX_FALSE_REJECTION_RETRIES = 2
    }
}
