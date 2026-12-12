package com.amplayer.navidrome.core.database.recommendations

import com.amplayer.navidrome.core.database.dao.DailyRecommendationDao
import com.amplayer.navidrome.core.database.dao.DailyRecommendationEventRow
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationSourceEntity
import com.amplayer.navidrome.core.model.ServerId
import java.util.UUID

/**
 * Event ledger collaborator for [DailyRecommendationStore]: records playback, intent, and dislike
 * events (including snapshot compaction on dislike), handles backup export/import, and prunes
 * expired snapshots and listen events.
 */
internal class DailyRecommendationEventLedger(
    private val daoProvider: () -> DailyRecommendationDao,
    private val transactionRunner: suspend (suspend () -> Any?) -> Any?,
    private val sourceRow: (ServerId, String, String) -> DailyRecommendationSourceEntity,
    private val newToken: () -> String,
) {
    private val dao by lazy { daoProvider() }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> inTransaction(block: suspend () -> T): T = transactionRunner { block() } as T

    suspend fun recordListen(
        serverId: ServerId,
        token: String,
        eventId: String,
        songId: String,
        occurredAtMs: Long,
        heardMs: Long,
        earlySkip: Boolean,
    ) = recordListen(
        serverId = serverId,
        token = token,
        eventId = eventId,
        songId = songId,
        occurredAtMs = occurredAtMs,
        heardMs = heardMs,
        outcome = if (earlySkip) {
            DailyRecommendationListenEventEntity.EARLY_SKIP
        } else {
            DailyRecommendationListenEventEntity.QUALIFIED
        },
    )

    suspend fun recordListen(
        serverId: ServerId,
        token: String,
        eventId: String,
        songId: String,
        occurredAtMs: Long,
        heardMs: Long,
        outcome: String,
    ) {
        if (eventId.isBlank() || songId.isBlank() || occurredAtMs < 0L || heardMs < 0L || outcome !in ALL_OUTCOMES) return
        inTransaction {
            val source = dao.source(serverId.value)
            if (!source.isActiveWith(token)) return@inTransaction
            dao.upsertListenEvent(
                DailyRecommendationListenEventEntity(
                    serverId = serverId.value,
                    eventId = eventId,
                    songId = songId,
                    occurredAtMs = occurredAtMs,
                    outcome = outcome,
                    heardMs = heardMs,
                ),
            )
        }
    }

    suspend fun recordIntentEvent(
        serverId: ServerId,
        songId: String,
        outcome: String,
        occurredAtMs: Long,
        token: String?,
    ): Boolean {
        if (songId.isBlank() || occurredAtMs < 0L || outcome !in INTENT_OUTCOMES) return false
        return inTransaction {
            val source = dao.source(serverId.value)
            val authorized = if (token != null) {
                source.isActiveWith(token)
            } else {
                source?.state == DailyRecommendationSourceEntity.ACTIVE && source.lifecycleToken.isNotBlank()
            }
            if (!authorized) return@inTransaction false
            dao.upsertListenEvent(
                DailyRecommendationListenEventEntity(
                    serverId = serverId.value,
                    eventId = UUID.randomUUID().toString(),
                    songId = songId,
                    occurredAtMs = occurredAtMs,
                    outcome = outcome,
                    heardMs = 0L,
                ),
            )
            true
        }
    }

    suspend fun recordIntents(
        serverId: ServerId,
        songIds: Collection<String>,
        outcome: String,
        occurredAtMs: Long,
        token: String?,
    ): Boolean {
        if (occurredAtMs < 0L || outcome !in INTENT_OUTCOMES) return false
        val distinctSongIds = songIds.asSequence().filter(String::isNotBlank).distinct().toList()
        if (distinctSongIds.isEmpty()) return false
        return inTransaction {
            val source = dao.source(serverId.value)
            val authorized = if (token != null) {
                source.isActiveWith(token)
            } else {
                source?.state == DailyRecommendationSourceEntity.ACTIVE && source.lifecycleToken.isNotBlank()
            }
            if (!authorized) return@inTransaction false
            dao.upsertListenEvents(
                distinctSongIds.map { songId ->
                    DailyRecommendationListenEventEntity(
                        serverId = serverId.value,
                        eventId = UUID.randomUUID().toString(),
                        songId = songId,
                        occurredAtMs = occurredAtMs,
                        outcome = outcome,
                        heardMs = 0L,
                    )
                },
            )
            true
        }
    }

    suspend fun dislikeAndRemoveFromSnapshot(
        serverId: ServerId,
        folderKey: String,
        day: Long,
        token: String,
        songId: String,
        occurredAtMs: Long,
    ): Boolean {
        requireValidFolderKey(folderKey)
        if (songId.isBlank() || occurredAtMs < 0L) return false
        val server = serverId.value
        return inTransaction {
            val source = dao.source(server)
            if (!source.isActiveWith(token)) return@inTransaction false
            dao.upsertListenEvent(
                DailyRecommendationListenEventEntity(
                    serverId = server,
                    eventId = UUID.randomUUID().toString(),
                    songId = songId,
                    occurredAtMs = occurredAtMs,
                    outcome = DailyRecommendationListenEventEntity.DISLIKE,
                    heardMs = 0L,
                ),
            )
            val snapshot = dao.snapshotForDay(server, folderKey, day)
            val scope = dao.scope(server, folderKey)
            if (snapshot != null && scope != null && snapshot.catalogEpoch == scope.catalogEpoch) {
                val existingItems = dao.rawSnapshotItems(server, folderKey, day)
                if (existingItems.any { it.songId == songId }) {
                    val compacted = existingItems
                        .filterNot { it.songId == songId }
                        .mapIndexed { position, item -> item.copy(position = position) }
                    dao.deleteItems(server, folderKey, day)
                    if (compacted.isNotEmpty()) {
                        dao.insertItems(compacted)
                    }
                    dao.advanceScopeRequest(server, folderKey, occurredAtMs, scope.algorithmVersion)
                    val newRevision = dao.scope(server, folderKey)?.requestSeq ?: (snapshot.revision + 1L)
                    dao.updateSnapshotRevisionAndCount(
                        serverId = server,
                        folderKey = folderKey,
                        day = day,
                        revision = newRevision,
                        itemCount = compacted.size,
                    )
                }
            }
            true
        }
    }

    suspend fun exportListeningEvents(
        serverId: ServerId,
        nowMs: Long,
    ): List<RecommendationListenEvent> = inTransaction {
        val server = serverId.value
        val safeNow = nowMs.coerceAtLeast(0L)
        val cutoff = (safeNow - DailyRecommendationStore.EVENT_RETENTION_MS).coerceAtLeast(0L)
        val nonDislike = dao.exportNonDislikeEvents(server, cutoff, safeNow, DailyRecommendationStore.MAX_STORED_EVENTS)
        val dislikes = dao.exportDislikeEvents(server)
        (nonDislike + dislikes).map(DailyRecommendationEventRow::toModel)
    }

    suspend fun importListeningEvents(
        serverId: ServerId,
        events: List<RecommendationListenEvent>,
    ): Int {
        if (events.isEmpty()) return 0
        val deduplicated = LinkedHashMap<String, RecommendationListenEvent>(events.size)
        for (event in events) {
            val cleanId = event.eventId.trim()
            val cleanSongId = event.songId.trim()
            if (cleanId.isEmpty() || cleanSongId.isEmpty() || event.occurredAtMs < 0L || event.heardMs < 0L) continue
            if (event.outcome !in ALL_OUTCOMES) continue
            deduplicated[cleanId] = event.copy(eventId = cleanId, songId = cleanSongId)
        }
        if (deduplicated.isEmpty()) return 0
        val (dislikes, nonDislikes) = deduplicated.values.partition {
            it.outcome == DailyRecommendationListenEventEntity.DISLIKE
        }
        val boundedNonDislikes = if (nonDislikes.size <= DailyRecommendationStore.MAX_STORED_EVENTS) {
            nonDislikes
        } else {
            nonDislikes
                .sortedWith(compareByDescending<RecommendationListenEvent> { it.occurredAtMs }.thenByDescending { it.eventId })
                .take(DailyRecommendationStore.MAX_STORED_EVENTS)
        }
        val toWrite = boundedNonDislikes + dislikes
        if (toWrite.isEmpty()) return 0
        return inTransaction {
            val server = serverId.value
            val existingSource = dao.source(server)
            if (existingSource == null || existingSource.state != DailyRecommendationSourceEntity.ACTIVE) {
                dao.upsertSource(sourceRow(serverId, newToken(), DailyRecommendationSourceEntity.ACTIVE))
            }
            toWrite.chunked(DailyRecommendationStore.BIND_BATCH).forEach { chunk ->
                dao.upsertListenEvents(
                    chunk.map { ev ->
                        DailyRecommendationListenEventEntity(
                            serverId = server,
                            eventId = ev.eventId,
                            songId = ev.songId,
                            occurredAtMs = ev.occurredAtMs,
                            outcome = ev.outcome,
                            heardMs = ev.heardMs,
                        )
                    },
                )
            }
            toWrite.size
        }
    }

    suspend fun prune(serverId: ServerId, day: Long, nowMs: Long) {
        inTransaction {
            val server = serverId.value
            dao.deleteOldSnapshots(
                server,
                day - DailyRecommendationStore.SNAPSHOT_RETENTION_DAYS + 1,
                nowMs - DailyRecommendationStore.SNAPSHOT_RETENTION_DAYS * DailyRecommendationStore.DAY_MS,
            )
            dao.folderKeys(server).forEach {
                dao.trimSnapshots(server, it, day, DailyRecommendationStore.SNAPSHOT_RETENTION_DAYS)
            }
            val expired = dao.deleteExpiredListenEvents(
                server,
                nowMs - DailyRecommendationStore.EVENT_RETENTION_MS,
                EVENT_PRUNE_BATCH,
            )
            if (expired < EVENT_PRUNE_BATCH) {
                dao.trimListenEvents(server, DailyRecommendationStore.MAX_STORED_EVENTS, EVENT_PRUNE_BATCH - expired)
            }
        }
    }

    private companion object {
        const val EVENT_PRUNE_BATCH = 512

        val INTENT_OUTCOMES = setOf(
            DailyRecommendationListenEventEntity.PLAY_NEXT,
            DailyRecommendationListenEventEntity.ADD_TO_PLAYLIST,
            DailyRecommendationListenEventEntity.DISLIKE,
        )

        val ALL_OUTCOMES = setOf(
            DailyRecommendationListenEventEntity.QUALIFIED,
            DailyRecommendationListenEventEntity.COMPLETED,
            DailyRecommendationListenEventEntity.REPLAY,
            DailyRecommendationListenEventEntity.PLAY_NEXT,
            DailyRecommendationListenEventEntity.ADD_TO_PLAYLIST,
            DailyRecommendationListenEventEntity.MID_ABANDON,
            DailyRecommendationListenEventEntity.EARLY_SKIP,
            DailyRecommendationListenEventEntity.DISLIKE,
        )
    }
}
