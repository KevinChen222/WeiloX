package com.amplayer.navidrome.core.database.recommendations

import androidx.room.deferredTransaction
import androidx.room.useReaderConnection
import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.dao.AlbumSnapshotRow
import com.amplayer.navidrome.core.database.dao.DailyRecommendationDao
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.database.entity.DailyRecommendationAffinityEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationItemEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationScopeStateEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationSnapshotEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationSourceEntity
import com.amplayer.navidrome.core.model.DailyRecommendationRollover
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.time.DateTimeException
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Room-backed storage boundary for daily recommendations. Every write is guarded by the
 * source lifecycle token and the scope request sequence captured by [prepare].
 */
@Singleton
class DailyRecommendationStore private constructor(
    private val daoProvider: () -> DailyRecommendationDao,
    private val songDaoProvider: () -> SongDao,
    private val transactionRunner: suspend (suspend () -> Any?) -> Any?,
    private val readTransactionRunner: suspend (suspend () -> Any?) -> Any?,
    private val invalidationFlow: (Array<String>) -> Flow<Unit>,
) {
    @Inject
    constructor(database: AmPlayerDatabase) : this(
        daoProvider = { database.dailyRecommendationDao() },
        songDaoProvider = { database.songDao() },
        transactionRunner = { block -> database.withTransaction { block() } },
        readTransactionRunner = { block ->
            database.useReaderConnection { transactor ->
                transactor.deferredTransaction { block() }
            }
        },
        invalidationFlow = { tables -> database.invalidationTracker.createFlow(*tables).map { Unit } },
    )

    internal constructor(
        dao: DailyRecommendationDao,
        songDao: SongDao,
        transactionRunner: suspend (suspend () -> Any?) -> Any? = { it() },
        invalidationFlow: (Array<String>) -> Flow<Unit> = { flowOf(Unit) },
        readTransactionRunner: suspend (suspend () -> Any?) -> Any? = { it() },
    ) : this(
        daoProvider = { dao },
        songDaoProvider = { songDao },
        transactionRunner = transactionRunner,
        readTransactionRunner = readTransactionRunner,
        invalidationFlow = invalidationFlow,
    )

    private val dao by lazy { daoProvider() }

    private val snapshotReader = DailyRecommendationSnapshotReader(
        daoProvider = daoProvider,
        transactionRunner = transactionRunner,
        invalidationFlow = invalidationFlow,
        isCurrentClaim = ::isCurrentClaim,
        readTransactionRunner = readTransactionRunner,
    )

    private val eventLedger = DailyRecommendationEventLedger(
        daoProvider = daoProvider,
        transactionRunner = transactionRunner,
        sourceRow = ::sourceRow,
        newToken = ::newToken,
    )

    private val remoteSyncStore = DailyRecommendationRemoteSyncStore(
        daoProvider = daoProvider,
        songDaoProvider = songDaoProvider,
        transactionRunner = transactionRunner,
        guardedWrite = ::guardedWrite,
        isCurrentClaim = ::isCurrentClaim,
        ensureToken = { serverId -> tokenFor(serverId) ?: activate(serverId) },
        prepareClaim = ::prepare,
        readSnapshot = snapshotReader::readSnapshot,
        sourceRow = ::sourceRow,
        newToken = ::newToken,
    )

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> inTransaction(block: suspend () -> T): T = transactionRunner { block() } as T

    suspend fun activate(serverId: ServerId): String? = inTransaction {
        val existing = dao.source(serverId.value)
        if (existing != null) {
            return@inTransaction existing.takeIf { it.state == DailyRecommendationSourceEntity.ACTIVE }?.lifecycleToken
        }
        val token = newToken()
        dao.upsertSource(sourceRow(serverId, token, DailyRecommendationSourceEntity.ACTIVE))
        token
    }

    suspend fun tokenFor(serverId: ServerId): String? = dao.source(serverId.value)
        ?.takeIf { it.state == DailyRecommendationSourceEntity.ACTIVE }
        ?.lifecycleToken

    fun observeToken(serverId: ServerId): Flow<String?> = invalidationFlow(arrayOf("daily_reco_sources"))
        .map { tokenFor(serverId) }.distinctUntilChanged()

    fun observeCatalogCount(
        serverId: ServerId,
        folderKey: String,
        folderId: String?,
        enabledRootIds: List<String>,
    ): Flow<Int> = snapshotReader.observeCatalogCount(serverId, folderKey, folderId, enabledRootIds)

    suspend fun revoke(serverId: ServerId) {
        inTransaction {
            revokeInTransaction(serverId)
        }
    }

    suspend fun prepare(
        serverId: ServerId,
        folderKey: String,
        day: Long,
        token: String,
    ): RecommendationClaim? {
        requireValidFolderKey(folderKey)
        if (!serverId.matchesScope(folderKey, folderKey.folderIdOrNull())) return null
        val now = System.currentTimeMillis()
        return inTransaction {
            val source = dao.source(serverId.value)
            if (!source.isActiveWith(token)) return@inTransaction null
            val existing = dao.scope(serverId.value, folderKey)
            if (existing == null) {
                dao.upsertScope(
                    DailyRecommendationScopeStateEntity(
                        serverId = serverId.value,
                        folderKey = folderKey,
                        lastAccessAtMs = now,
                        algorithmVersion = DEFAULT_ALGORITHM_VERSION,
                        requestSeq = 1L,
                        catalogEpoch = 0L,
                    ),
                )
            } else {
                dao.advanceScopeRequest(
                    serverId = serverId.value,
                    folderKey = folderKey,
                    lastAccessAtMs = now,
                    algorithmVersion = existing.algorithmVersion,
                )
            }
            val current = dao.scope(serverId.value, folderKey) ?: return@inTransaction null
            RecommendationClaim(
                serverId = serverId,
                folderKey = folderKey,
                day = day,
                token = token,
                revision = current.requestSeq,
                catalogEpoch = current.catalogEpoch,
            )
        }
    }

    suspend fun readInput(
        claim: RecommendationClaim,
        folderId: String?,
        enabledRootIds: List<String>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneOffset.UTC,
        accountScopeKey: String? = null,
    ): RecommendationInputs = snapshotReader.readInput(
        claim = claim,
        folderId = folderId,
        enabledRootIds = enabledRootIds,
        nowMs = nowMs,
        zoneId = zoneId,
        accountScopeKey = accountScopeKey,
    )

    /**
     * Reads targeted-recall candidates: for each [requests] entry, short windows of songs sharing
     * the artist or genre key, each starting at the requested fraction of the key's index range.
     * Results are scoped like [readInput]; callers merge and dedupe them with the base pool.
     */
    suspend fun readTargetedCandidates(
        claim: RecommendationClaim,
        folderId: String?,
        enabledRootIds: List<String>,
        requests: List<TargetedWindowRequest>,
    ): List<Song> = snapshotReader.readTargetedCandidates(claim, folderId, enabledRootIds, requests)

    /** Reads song metadata by id for [serverId], skipping ids that are no longer stored. */
    suspend fun readSongs(serverId: ServerId, ids: Collection<String>): List<Song> =
        snapshotReader.readSongs(serverId, ids)

    /**
     * Server-wide song counts for the given raw genre names plus the server's total song count,
     * used to estimate how broad each genre is in the catalog.
     */
    suspend fun genreCatalogCounts(serverId: ServerId, genreNames: Collection<String>): GenreCatalogCounts =
        snapshotReader.genreCatalogCounts(serverId, genreNames)

    suspend fun publish(
        claim: RecommendationClaim,
        generatedAtMs: Long,
        zoneId: String,
        manualOrdinal: Int,
        algorithmVersion: Int,
        provisional: Boolean,
        songIds: List<String>,
        folderId: String?,
        enabledRootIds: List<String>,
        nextCursor: String? = null,
        coldUpgradeUsed: Boolean = false,
        repairUsed: Boolean = false,
        artistAffinity: Map<String, Double> = emptyMap(),
        genreAffinity: Map<String, Double> = emptyMap(),
        isCurrent: () -> Boolean = { true },
    ): Boolean = publishItems(
        claim = claim,
        generatedAtMs = generatedAtMs,
        zoneId = zoneId,
        manualOrdinal = manualOrdinal,
        algorithmVersion = algorithmVersion,
        provisional = provisional,
        items = songIds.map { PublishedDailyItem(songId = it) },
        folderId = folderId,
        enabledRootIds = enabledRootIds,
        nextCursor = nextCursor,
        coldUpgradeUsed = coldUpgradeUsed,
        repairUsed = repairUsed,
        artistAffinity = artistAffinity,
        genreAffinity = genreAffinity,
        isCurrent = isCurrent,
    )

    suspend fun publishItems(
        claim: RecommendationClaim,
        generatedAtMs: Long,
        zoneId: String,
        manualOrdinal: Int,
        algorithmVersion: Int,
        provisional: Boolean,
        items: List<PublishedDailyItem>,
        folderId: String?,
        enabledRootIds: List<String>,
        nextCursor: String? = null,
        coldUpgradeUsed: Boolean = false,
        repairUsed: Boolean = false,
        artistAffinity: Map<String, Double> = emptyMap(),
        genreAffinity: Map<String, Double> = emptyMap(),
        isCurrent: () -> Boolean = { true },
    ): Boolean {
        val songIds = items.map { it.songId }
        if (songIds.isEmpty() || songIds.size > MAX_SNAPSHOT_SONGS || songIds.any { it.isBlank() } ||
            songIds.distinct().size != songIds.size
        ) {
            return false
        }
        if (manualOrdinal !in 0..MAX_MANUAL_ORDINAL || algorithmVersion < 1) return false
        val generatedDay = try {
            DailyRecommendationRollover.epochDay(generatedAtMs, ZoneId.of(zoneId))
        } catch (_: DateTimeException) {
            return false
        }
        if (generatedDay != claim.day) return false
        if (!claim.serverId.matchesScope(claim.folderKey, folderId)) return false
        val roots = enabledRootIds.filter { it.isNotBlank() }.distinct()
        if (!isCurrent()) return false
        return guardedWrite(isCurrent) {
            if (!isCurrentClaim(claim)) return@guardedWrite false
            val server = claim.serverId.value
            val eligible = when {
                claim.serverId.isLocalFolderId -> {
                    if (folderId != null || roots.isEmpty()) {
                        false
                    } else if (songIds.size + roots.size <= BIND_BATCH * 4) {
                        dao.countExistingLocalMemberships(server, songIds, roots) == songIds.size
                    } else {
                        songIds.all { songId -> dao.localMembershipExists(server, songId, roots) }
                    }
                }
                folderId == null ->
                    songIds.chunked(BIND_BATCH).sumOf { chunk ->
                        dao.countExistingSongs(server, chunk)
                    } == songIds.size
                claim.folderKey.matchesFolder(folderId) ->
                    songIds.chunked(BIND_BATCH).sumOf { chunk ->
                        dao.countExistingFolderMemberships(server, folderId, chunk)
                    } == songIds.size
                else -> false
            }
            if (!eligible) return@guardedWrite false
            val previous = dao.snapshotForDay(server, claim.folderKey, claim.day)
            if (previous != null && previous.revision >= claim.revision) return@guardedWrite false
            val previousOrdinal = previous?.manualOrdinal ?: 0
            if (manualOrdinal > previousOrdinal + 1) return@guardedWrite false
            val ordinal = maxOf(previousOrdinal, manualOrdinal)
            val state = if (provisional) {
                DailyRecommendationSnapshotEntity.PROVISIONAL
            } else {
                DailyRecommendationSnapshotEntity.READY
            }
            val updated = dao.updateSnapshot(
                serverId = server,
                folderKey = claim.folderKey,
                day = claim.day,
                revision = claim.revision,
                state = state,
                algorithmVersion = algorithmVersion,
                generatedAtMs = generatedAtMs,
                zoneId = zoneId,
                manualOrdinal = ordinal,
                itemCount = items.size,
                coldUpgradeUsed = coldUpgradeUsed || previous?.coldUpgradeUsed == true,
                repairUsed = repairUsed || previous?.repairUsed == true,
                catalogEpoch = claim.catalogEpoch,
            )
            if (updated == 0) {
                dao.insertSnapshot(
                    DailyRecommendationSnapshotEntity(
                        serverId = server,
                        folderKey = claim.folderKey,
                        day = claim.day,
                        revision = claim.revision,
                        state = state,
                        algorithmVersion = algorithmVersion,
                        generatedAtMs = generatedAtMs,
                        zoneId = zoneId,
                        manualOrdinal = manualOrdinal,
                        itemCount = items.size,
                        coldUpgradeUsed = coldUpgradeUsed,
                        repairUsed = repairUsed,
                        catalogEpoch = claim.catalogEpoch,
                    ),
                )
            }
            dao.deleteItems(server, claim.folderKey, claim.day)
            if (items.isNotEmpty()) {
                dao.insertItems(
                    items.mapIndexed { position, item ->
                        DailyRecommendationItemEntity(
                            serverId = server,
                            folderKey = claim.folderKey,
                            day = claim.day,
                            position = position,
                            songId = item.songId,
                            lane = item.lane,
                            reasonCode = item.reasonCode,
                        )
                    },
                )
            }
            fun rows(dimension: String, weights: Map<String, Double>, limit: Int) = weights.entries
                .asSequence()
                .filter { (key, weight) -> key.isNotBlank() && weight in 0.0..1.0 }
                .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
                .take(limit)
                .map { (key, weight) ->
                    DailyRecommendationAffinityEntity(
                        server,
                        claim.folderKey,
                        dimension,
                        key,
                        weight,
                        generatedAtMs,
                        algorithmVersion,
                    )
                }.toList()
            val affinities = rows("artist", artistAffinity, 64) + rows("genre", genreAffinity, 32)
            dao.clearScopeAffinity(server, claim.folderKey)
            if (affinities.isNotEmpty()) dao.insertAffinities(affinities)
            dao.updateAfterPublish(server, claim.folderKey, nextCursor, generatedAtMs, ordinal > previousOrdinal, algorithmVersion)
            true
        }
    }

    fun observe(
        serverId: ServerId,
        folderKey: String,
        day: Long,
        folderId: String?,
        enabledRootIds: List<String>,
    ): Flow<RecommendationSnapshot?> = snapshotReader.observe(serverId, folderKey, day, folderId, enabledRootIds)

    internal suspend fun readSnapshot(
        serverId: ServerId,
        folderKey: String,
        day: Long,
        folderId: String?,
        roots: List<String>,
    ): RecommendationSnapshot? = snapshotReader.readSnapshot(serverId, folderKey, day, folderId, roots)

    suspend fun recordListen(
        serverId: ServerId,
        token: String,
        eventId: String,
        songId: String,
        occurredAtMs: Long,
        heardMs: Long,
        earlySkip: Boolean,
    ) = eventLedger.recordListen(serverId, token, eventId, songId, occurredAtMs, heardMs, earlySkip)

    suspend fun recordListen(
        serverId: ServerId,
        token: String,
        eventId: String,
        songId: String,
        occurredAtMs: Long,
        heardMs: Long,
        outcome: String,
    ) = eventLedger.recordListen(serverId, token, eventId, songId, occurredAtMs, heardMs, outcome)

    suspend fun recordIntentEvent(
        serverId: ServerId,
        songId: String,
        outcome: String,
        occurredAtMs: Long = System.currentTimeMillis(),
        token: String? = null,
    ): Boolean = eventLedger.recordIntentEvent(serverId, songId, outcome, occurredAtMs, token)

    suspend fun recordIntents(
        serverId: ServerId,
        songIds: Collection<String>,
        outcome: String,
        occurredAtMs: Long = System.currentTimeMillis(),
        token: String? = null,
    ): Boolean = eventLedger.recordIntents(serverId, songIds, outcome, occurredAtMs, token)

    suspend fun dislikeAndRemoveFromSnapshot(
        serverId: ServerId,
        folderKey: String,
        day: Long,
        token: String,
        songId: String,
        occurredAtMs: Long = System.currentTimeMillis(),
    ): Boolean = eventLedger.dislikeAndRemoveFromSnapshot(serverId, folderKey, day, token, songId, occurredAtMs)

    suspend fun topAffinityGenres(
        serverId: ServerId,
        folderKey: String,
        limit: Int = 2,
    ): List<String> = snapshotReader.topAffinityGenres(serverId, folderKey, limit)

    suspend fun admitSupplement(
        claim: RecommendationClaim,
        songs: List<Song>,
        isCurrent: () -> Boolean = { true },
    ): Boolean = remoteSyncStore.admitSupplement(claim, songs, isCurrent)

    /**
     * Adopts a cross-device daily recommendation snapshot fetched from the server playlist.
     * Reuses [admitSupplement] so missing songs are inserted without overwriting existing catalog
     * rows, then persists the snapshot header and ordered items under the standard claim fence.
     */
    suspend fun adoptRemoteSnapshot(
        serverId: ServerId,
        folderKey: String,
        calendarDay: Int,
        manualOrdinal: Int,
        algorithmVersion: Int,
        songs: List<Song>,
        nowMs: Long,
        zoneId: ZoneId = ZoneOffset.UTC,
    ): RecommendationSnapshot? = remoteSyncStore.adoptRemoteSnapshot(
        serverId = serverId,
        folderKey = folderKey,
        calendarDay = calendarDay,
        manualOrdinal = manualOrdinal,
        algorithmVersion = algorithmVersion,
        songs = songs,
        nowMs = nowMs,
        zoneId = zoneId,
    )

    /**
     * Idempotently merges remote disliked song IDs into local permanent `DISLIKE` events,
     * returning the number of newly inserted dislike records.
     */
    suspend fun mergeRemoteDislikes(
        serverId: ServerId,
        songIds: Collection<String>,
        nowMs: Long,
    ): Int = remoteSyncStore.mergeRemoteDislikes(serverId, songIds, nowMs)

    /** Returns all permanently disliked song IDs recorded for [serverId]. */
    suspend fun listDislikedSongIds(serverId: ServerId): Set<String> =
        remoteSyncStore.listDislikedSongIds(serverId)

    /**
     * Exports bounded local listening behavior for backup: 90-day non-DISLIKE events (capped at
     * [MAX_STORED_EVENTS]) plus all permanent `DISLIKE` records, without requiring catalog rows
     * to be present locally.
     */
    suspend fun exportListeningEvents(
        serverId: ServerId,
        nowMs: Long = System.currentTimeMillis(),
    ): List<RecommendationListenEvent> = eventLedger.exportListeningEvents(serverId, nowMs)

    /**
     * Idempotently imports listening behavior events from a backup into [serverId]. Activates
     * the recommendation source if missing or previously revoked, preserves existing records, and
     * deduplicates by `eventId`. Returns the number of upserted events.
     */
    suspend fun importListeningEvents(
        serverId: ServerId,
        events: List<RecommendationListenEvent>,
    ): Int = eventLedger.importListeningEvents(serverId, events)

    /**
     * Reads all non-catalog recommendation signals for diagnostic snapshot export (cursor,
     * starred artists, user playlists, 90-day + permanent DISLIKE listen events, 180-day legacy
     * history, and 45-day exposure history) strictly scoped to `(serverId, folderKey)`.
     */
    suspend fun readSnapshotSignals(
        serverId: ServerId,
        folderKey: String,
        folderId: String?,
        enabledRootIds: List<String>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneOffset.UTC,
    ): RecommendationSnapshotSignals = snapshotReader.readSnapshotSignals(
        serverId = serverId,
        folderKey = folderKey,
        folderId = folderId,
        enabledRootIds = enabledRootIds,
        nowMs = nowMs,
        zoneId = zoneId,
    )

    /**
     * Streams all scoped songs for [serverId] in keyset-paginated chunks so large libraries can be
     * exported to `.json.gz` without holding the full catalog in memory. Returns total songs visited.
     */
    suspend fun forEachScopedSongBatch(
        serverId: ServerId,
        folderKey: String,
        folderId: String?,
        enabledRootIds: List<String>,
        batchSize: Int = SNAPSHOT_EXPORT_BATCH,
        consumer: suspend (List<Song>) -> Unit,
    ): Int = snapshotReader.forEachScopedSongBatch(serverId, folderKey, folderId, enabledRootIds, batchSize, consumer)

    /**
     * Streams all album metadata rows for [serverId] in keyset-paginated chunks. Returns total
     * albums visited.
     */
    suspend fun forEachAlbumSnapshotBatch(
        serverId: ServerId,
        batchSize: Int = SNAPSHOT_EXPORT_BATCH,
        consumer: suspend (List<AlbumSnapshotRow>) -> Unit,
    ): Int = snapshotReader.forEachAlbumSnapshotBatch(serverId, batchSize, consumer)

    private suspend fun guardedWrite(isCurrent: () -> Boolean, write: suspend () -> Boolean): Boolean = try {
        inTransaction {
            if (!isCurrent()) return@inTransaction false
            val written = write()
            if (written && !isCurrent()) throw StaleWrite()
            written
        }
    } catch (_: StaleWrite) {
        false
    }

    private class StaleWrite : RuntimeException()

    suspend fun prune(serverId: ServerId, day: Long, nowMs: Long) = eventLedger.prune(serverId, day, nowMs)

    suspend fun remoteNotBefore(serverId: ServerId): Long? = remoteSyncStore.remoteNotBefore(serverId)

    suspend fun deferRemote(serverId: ServerId, token: String, notBeforeMs: Long): Boolean =
        remoteSyncStore.deferRemote(serverId, token, notBeforeMs)

    suspend fun playableLocalIds(
        serverId: ServerId,
        enabledRootIds: List<String>,
        songIds: List<String>,
    ): Set<String> = snapshotReader.playableLocalIds(serverId, enabledRootIds, songIds)

    suspend fun invalidateCatalog(serverId: ServerId) {
        inTransaction { invalidateCatalogInTransaction(serverId) }
    }

    internal suspend fun invalidateCatalogInTransaction(serverId: ServerId) {
        dao.deleteFolderMembership(serverId.value)
        dao.deleteAffinity(serverId.value)
        dao.invalidateCatalog(serverId.value)
    }

    suspend fun deleteSource(serverId: ServerId) {
        inTransaction { deleteSourceInTransaction(serverId) }
    }

    internal suspend fun deleteSourceInTransaction(serverId: ServerId) {
        dao.deleteFolderMembership(serverId.value)
        dao.deleteSource(serverId.value)
        revokeInTransaction(serverId)
    }

    private suspend fun revokeInTransaction(serverId: ServerId) {
        val token = newToken()
        if (dao.revokeSource(serverId.value, DailyRecommendationSourceEntity.REVOKED, token) == 0) {
            dao.upsertSource(sourceRow(serverId, token, DailyRecommendationSourceEntity.REVOKED))
        }
    }

    private fun sourceRow(serverId: ServerId, token: String, state: String) = DailyRecommendationSourceEntity(
        serverId = serverId.value,
        kind = if (serverId.isLocalFolderId) DailyRecommendationSourceEntity.LOCAL else DailyRecommendationSourceEntity.REMOTE,
        lifecycleToken = token,
        state = state,
    )

    private suspend fun isCurrentClaim(claim: RecommendationClaim): Boolean {
        val source = dao.source(claim.serverId.value)
        val scope = dao.scope(claim.serverId.value, claim.folderKey)
        return source.isActiveWith(claim.token) &&
            scope?.requestSeq == claim.revision && scope.catalogEpoch == claim.catalogEpoch
    }

    private fun newToken(): String = UUID.randomUUID().toString()

    companion object {
        const val DAILY_RECO_PLAYLIST_NAME = "WeiloX·每日推荐"
        const val DAILY_RECO_DISLIKE_PLAYLIST_NAME = "WeiloX·不推荐"

        private const val DEFAULT_ALGORITHM_VERSION = 1
        internal const val SNAPSHOT_RETENTION_DAYS = 45
        internal const val MAX_SNAPSHOT_SONGS = 24
        internal const val MAX_MANUAL_ORDINAL = 3
        internal const val MAX_STORED_EVENTS = 20_000
        internal const val BIND_BATCH = 200
        private const val SNAPSHOT_EXPORT_BATCH = 500
        internal const val DAY_MS = 24L * 60L * 60L * 1_000L
        internal const val EVENT_RETENTION_MS = 90L * DAY_MS
    }
}
