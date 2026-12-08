package com.amplayer.navidrome.core.database.recommendations

import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.dao.AlbumSignalRow
import com.amplayer.navidrome.core.database.dao.AlbumSnapshotRow
import com.amplayer.navidrome.core.database.dao.DailyRecommendationDao
import com.amplayer.navidrome.core.database.dao.DailyRecommendationEventRow
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import com.amplayer.navidrome.core.database.entity.DailyRecommendationAffinityEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationFolderMembershipEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationItemEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationScopeStateEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationSnapshotEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationSourceEntity
import com.amplayer.navidrome.core.database.entity.SongWithRelations
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.database.mapper.toGenreCrossRefs
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.nio.charset.StandardCharsets
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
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
    private val invalidationFlow: (Array<String>) -> Flow<Unit>,
) {
    @Inject
    constructor(database: AmPlayerDatabase) : this(
        daoProvider = { database.dailyRecommendationDao() },
        songDaoProvider = { database.songDao() },
        transactionRunner = { block -> database.withTransaction { block() } },
        invalidationFlow = { tables -> database.invalidationTracker.createFlow(*tables).map { Unit } },
    )

    internal constructor(
        dao: DailyRecommendationDao,
        songDao: SongDao,
        transactionRunner: suspend (suspend () -> Any?) -> Any? = { it() },
        invalidationFlow: (Array<String>) -> Flow<Unit> = { flowOf(Unit) },
    ) : this(
        daoProvider = { dao },
        songDaoProvider = { songDao },
        transactionRunner = transactionRunner,
        invalidationFlow = invalidationFlow,
    )

    private val dao by lazy { daoProvider() }
    private val songs by lazy { songDaoProvider() }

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
    ): Flow<Int> {
        if (!serverId.matchesScope(folderKey, folderId)) return flowOf(0)
        val roots = enabledRootIds.filter(String::isNotBlank).distinct()
        if (serverId.isLocalFolderId && roots.isEmpty()) return flowOf(0)
        val tables = when {
            serverId.isLocalFolderId -> arrayOf("songs", "local_root_entries", "local_root_snapshots")
            folderId != null -> arrayOf("daily_reco_folder_membership")
            else -> arrayOf("songs")
        }
        return invalidationFlow(tables).map {
            val server = serverId.value
            when {
                serverId.isLocalFolderId -> dao.candidateIdsLocal(server, roots, "", CATALOG_SIGNAL_LIMIT)
                folderId != null -> dao.candidateIdsFolder(server, folderId, "", CATALOG_SIGNAL_LIMIT)
                else -> dao.candidateIdsAll(server, "", CATALOG_SIGNAL_LIMIT)
            }.size
        }.distinctUntilChanged()
    }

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
    ): RecommendationInputs {
        if (!isCurrentClaim(claim)) return RecommendationInputs.EMPTY
        val server = claim.serverId.value
        val normalizedRoots = enabledRootIds.filter { it.isNotBlank() }.distinct()
        if (!claim.serverId.matchesScope(claim.folderKey, folderId) ||
            claim.serverId.isLocalFolderId && normalizedRoots.isEmpty()
        ) return RecommendationInputs.EMPTY
        val cutoff = nowMs - EVENT_RETENTION_MS
        val nonDislikeEvents = when {
            claim.serverId.isLocalFolderId -> dao.listenEventsLocal(server, normalizedRoots, cutoff, nowMs, MAX_EVENTS)
            folderId == null -> dao.listenEvents(server, cutoff, nowMs, MAX_EVENTS)
            else -> dao.listenEventsFolder(server, folderId, cutoff, nowMs, MAX_EVENTS)
        }
        val dislikeEvents = when {
            claim.serverId.isLocalFolderId -> dao.dislikeEventsLocal(server, normalizedRoots, nowMs)
            folderId == null -> dao.dislikeEvents(server, nowMs)
            else -> dao.dislikeEventsFolder(server, folderId, nowMs)
        }
        val positiveEventCount = countAcceptedPositiveEvents(nonDislikeEvents, nowMs, zoneId)
        val legacyHistory = if (positiveEventCount < COLD_START_EVENT_THRESHOLD) {
            val legacyCutoff = nowMs - LEGACY_HISTORY_RETENTION_MS
            val rows = when {
                claim.serverId.isLocalFolderId -> dao.legacyHistoryLocal(server, normalizedRoots, legacyCutoff, nowMs, MAX_LEGACY_HISTORY)
                folderId == null -> dao.legacyHistoryAll(server, legacyCutoff, nowMs, MAX_LEGACY_HISTORY)
                else -> dao.legacyHistoryFolder(server, folderId, legacyCutoff, nowMs, MAX_LEGACY_HISTORY)
            }
            rows.associate { it.songId to it.playedAtEpochMs }
        } else {
            emptyMap()
        }
        val exposedRows = when {
            claim.serverId.isLocalFolderId -> {
                if (folderId != null || normalizedRoots.isEmpty()) emptyList()
                else dao.exposedSongDaysLocal(server, claim.folderKey, normalizedRoots, claim.day, claim.day - EXPOSURE_DAYS, MAX_EXPOSED_IDS)
            }
            folderId == null -> dao.exposedSongDaysAll(
                server, claim.folderKey, claim.day, claim.day - EXPOSURE_DAYS, MAX_EXPOSED_IDS,
            )
            !claim.folderKey.matchesFolder(folderId) -> emptyList()
            else -> dao.exposedSongDaysFolder(
                server, claim.folderKey, folderId, claim.day, claim.day - EXPOSURE_DAYS, MAX_EXPOSED_IDS,
            )
        }
        val recentExposureDaysAgo = buildMap<String, Int>(exposedRows.size) {
            for (row in exposedRows) {
                val daysAgo = claim.day - row.lastDay
                if (daysAgo in 1L..EXPOSURE_DAYS) {
                    put(row.songId, daysAgo.toInt())
                }
            }
        }
        val userPlaylistIds = when {
            claim.serverId.isLocalFolderId -> dao.userPlaylistSongIdsLocal(server, normalizedRoots, MAX_PLAYLIST_SIGNALS)
            folderId == null -> dao.userPlaylistSongIdsAll(server, MAX_PLAYLIST_SIGNALS)
            else -> dao.userPlaylistSongIdsFolder(server, folderId, MAX_PLAYLIST_SIGNALS)
        }
        val cursor = dao.scope(server, claim.folderKey)?.samplingCursor.orEmpty()
        suspend fun sample(after: String, limit: Int) = when {
            claim.serverId.isLocalFolderId -> dao.candidateIdsLocal(server, normalizedRoots, after, limit)
            folderId == null -> dao.candidateIdsAll(server, after, limit)
            else -> dao.candidateIdsFolder(server, folderId, after, limit)
        }
        val tail = sample(cursor, SAMPLE_SIZE)
        val sampled = if (tail.size == SAMPLE_SIZE || cursor.isEmpty()) tail
            else (tail + sample("", SAMPLE_SIZE - tail.size)).distinct()
        val dislikedSongIds = dislikeEvents.mapTo(HashSet(dislikeEvents.size)) { it.songId }
        val recent = nonDislikeEvents.asSequence()
            .map { it.songId }
            .filter { it !in dislikedSongIds }
            .distinct()
            .take(SIGNAL_SIZE)
            .toList()
        val legacyCandidates = legacyHistory.keys.take(SIGNAL_SIZE)
        val starredPool = when {
            claim.serverId.isLocalFolderId -> dao.starredCandidatesLocal(server, normalizedRoots, MAX_STARRED_SIGNALS)
            folderId == null -> dao.starredCandidates(server, MAX_STARRED_SIGNALS)
            else -> dao.starredCandidatesFolder(server, folderId, MAX_STARRED_SIGNALS)
        }
        val starredSeed = stableHash(server, claim.folderKey, claim.day.toString(), "starred")
        val playlistSeed = stableHash(server, claim.folderKey, claim.day.toString(), "playlist")
        val starredCandidates = sampleStarredCandidates(starredPool, SIGNAL_SIZE, starredSeed)
        val playlistCandidates = deterministicSample(userPlaylistIds, SIGNAL_SIZE, playlistSeed)
        val signals = when {
            claim.serverId.isLocalFolderId -> recent +
                starredCandidates +
                dao.newestCandidatesLocal(server, normalizedRoots, SIGNAL_SIZE) +
                playlistCandidates +
                legacyCandidates
            folderId == null -> recent +
                starredCandidates +
                dao.frequentCandidates(server, SIGNAL_SIZE) +
                dao.newestCandidates(server, SIGNAL_SIZE) +
                playlistCandidates +
                legacyCandidates
            else -> recent +
                starredCandidates +
                dao.frequentCandidatesFolder(server, folderId, SIGNAL_SIZE) +
                dao.newestCandidatesFolder(server, folderId, SIGNAL_SIZE) +
                playlistCandidates +
                legacyCandidates
        }
        val candidateIds = (signals + sampled).distinct()
        val candidateIdSet = candidateIds.toHashSet()
        val extraSignalIds = buildList {
            val seen = HashSet<String>()
            fun addExtra(songId: String) {
                if (songId !in candidateIdSet && seen.add(songId)) add(songId)
            }
            nonDislikeEvents.forEach { addExtra(it.songId) }
            dislikeEvents.forEach { addExtra(it.songId) }
            legacyHistory.keys.forEach { addExtra(it) }
        }
        val candidateSongs = readScopedSongs(server, candidateIds)
        val signalSongs = if (extraSignalIds.isEmpty()) emptyList() else readScopedSongs(server, extraSignalIds)
        val albumIds = (candidateSongs.asSequence() + signalSongs.asSequence())
            .mapNotNull { it.albumId?.takeIf(String::isNotBlank) }
            .distinct()
            .toList()
        val albumSignals = readScopedAlbumSignals(server, albumIds)
        val starredArtistIds = dao.starredArtistIds(server).toSet()
        if (!isCurrentClaim(claim)) return RecommendationInputs.EMPTY

        return RecommendationInputs(
            songs = candidateSongs,
            events = (nonDislikeEvents + dislikeEvents).map(DailyRecommendationEventRow::toModel),
            exposedIds = recentExposureDaysAgo.keys,
            nextCursor = sampled.lastOrNull(),
            albumSignals = albumSignals,
            starredArtistIds = starredArtistIds,
            userPlaylistSongIds = userPlaylistIds.toSet(),
            legacyHistoryTimestamps = legacyHistory,
            signalSongs = signalSongs,
            accountScopeKey = accountScopeKey?.takeUnless(String::isBlank),
            recentExposureDaysAgo = recentExposureDaysAgo,
        )
    }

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
    ): List<Song> {
        if (requests.isEmpty() || !isCurrentClaim(claim)) return emptyList()
        val server = claim.serverId.value
        val normalizedRoots = enabledRootIds.filter { it.isNotBlank() }.distinct()
        if (!claim.serverId.matchesScope(claim.folderKey, folderId) ||
            claim.serverId.isLocalFolderId && normalizedRoots.isEmpty()
        ) return emptyList()
        val ids = LinkedHashSet<String>()
        for (request in requests) {
            val range = when (request.kind) {
                TargetedWindowRequest.Kind.ARTIST -> dao.artistRowIdRange(server, request.key)
                TargetedWindowRequest.Kind.GENRE -> dao.genreRowIdRange(server, request.key)
            }
            val min = range.minRowId ?: continue
            val max = range.maxRowId ?: continue
            for (fraction in request.windowStarts) {
                val from = min + ((max - min + 1) * fraction.coerceIn(0.0, 1.0)).toLong().coerceAtMost(max - min)
                var window = readWindow(claim, folderId, normalizedRoots, request, from, request.windowSize)
                // A window starting near the end of the range wraps to its beginning.
                if (window.size < request.windowSize && from > min) {
                    window = window + readWindow(claim, folderId, normalizedRoots, request, min, request.windowSize - window.size)
                }
                ids += window
            }
        }
        if (ids.isEmpty() || !isCurrentClaim(claim)) return emptyList()
        return readScopedSongs(server, ids.toList())
    }

    private suspend fun readWindow(
        claim: RecommendationClaim,
        folderId: String?,
        roots: List<String>,
        request: TargetedWindowRequest,
        fromRowId: Long,
        limit: Int,
    ): List<String> {
        val server = claim.serverId.value
        return when (request.kind) {
            TargetedWindowRequest.Kind.ARTIST -> when {
                claim.serverId.isLocalFolderId -> dao.artistWindowLocal(server, roots, request.key, fromRowId, limit)
                folderId == null -> dao.artistWindowAll(server, request.key, fromRowId, limit)
                else -> dao.artistWindowFolder(server, folderId, request.key, fromRowId, limit)
            }
            TargetedWindowRequest.Kind.GENRE -> when {
                claim.serverId.isLocalFolderId -> dao.genreWindowLocal(server, roots, request.key, fromRowId, limit)
                folderId == null -> dao.genreWindowAll(server, request.key, fromRowId, limit)
                else -> dao.genreWindowFolder(server, folderId, request.key, fromRowId, limit)
            }
        }
    }

    /** Reads song metadata by id for [serverId], skipping ids that are no longer stored. */
    suspend fun readSongs(serverId: ServerId, ids: Collection<String>): List<Song> =
        if (ids.isEmpty()) emptyList() else readScopedSongs(serverId.value, ids.distinct())

    /**
     * Server-wide song counts for the given raw genre names plus the server's total song count,
     * used to estimate how broad each genre is in the catalog.
     */
    suspend fun genreCatalogCounts(serverId: ServerId, genreNames: Collection<String>): GenreCatalogCounts {
        val names = genreNames.filter(String::isNotBlank).distinct()
        if (names.isEmpty()) return GenreCatalogCounts(0, emptyMap())
        val server = serverId.value
        val counts = HashMap<String, Int>(names.size)
        names.chunked(BIND_BATCH).forEach { chunk ->
            dao.genreSongCounts(server, chunk).forEach { counts[it.genreName] = it.songCount }
        }
        return GenreCatalogCounts(dao.songCount(server), counts)
    }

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
            Instant.ofEpochMilli(generatedAtMs).atZone(ZoneId.of(zoneId)).toLocalDate().toEpochDay()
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
            val eligible = songIds.all { songId ->
                when {
                    claim.serverId.isLocalFolderId -> folderId == null && roots.isNotEmpty() &&
                        dao.localMembershipExists(server, songId, roots)
                    folderId == null -> dao.songExists(server, songId)
                    claim.folderKey.matchesFolder(folderId) ->
                        dao.folderMembershipExists(server, songId, folderId)
                    else -> false
                }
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
                    DailyRecommendationAffinityEntity(server, claim.folderKey, dimension, key, weight,
                        generatedAtMs, algorithmVersion)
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
    ): Flow<RecommendationSnapshot?> {
        requireValidFolderKey(folderKey)
        val roots = enabledRootIds.filter { it.isNotBlank() }.distinct()
        if (serverId.isLocalFolderId && (folderId != null || roots.isEmpty())) return flowOf(null)
        if (!serverId.matchesScope(folderKey, folderId)) return flowOf(null)
        val server = serverId.value
        return invalidationFlow(
            arrayOf(
                "daily_reco_sources", "daily_reco_scope_state", "daily_reco_snapshots", "daily_reco_items",
                "daily_reco_folder_membership", "songs", "song_artist_cross_ref", "song_genre_cross_ref",
                "albums", "album_artist_cross_ref",
                "local_root_entries", "local_root_snapshots",
            ),
        ).map {
            readSnapshot(serverId, folderKey, day, folderId, roots)
        }.distinctUntilChanged()
    }

    internal suspend fun readSnapshot(
        serverId: ServerId,
        folderKey: String,
        day: Long,
        folderId: String?,
        roots: List<String>,
    ): RecommendationSnapshot? = inTransaction {
        val server = serverId.value
        val header = dao.validSnapshot(server, folderKey, day) ?: return@inTransaction null
        val itemKeys = when {
            serverId.isLocalFolderId -> dao.localItemIds(server, folderKey, header.day, roots)
            folderId == null -> dao.allItemIds(server, folderKey, header.day)
            else -> dao.folderItemIds(server, folderKey, header.day, folderId)
        }
        val resolvedSongs = readScopedSongs(server, itemKeys.map { it.songId })
        val heroAlbumIds = resolvedSongs
            .mapNotNull { it.albumId?.takeIf(String::isNotBlank) }
            .distinct()
            .take(MAX_HERO_ALBUMS)
        val resolvedAlbums = readScopedAlbums(server, heroAlbumIds)
        val itemLanes = itemKeys.associate { it.songId to it.lane }.filterValues { it.isNotBlank() }
        val itemReasonCodes = itemKeys.mapNotNull { key ->
            key.reasonCode?.takeIf(String::isNotBlank)?.let { key.songId to it }
        }.toMap()
        RecommendationSnapshot(
            serverId = serverId,
            folderKey = folderKey,
            day = header.day,
            revision = header.revision,
            generatedAtMs = header.generatedAtMs,
            manualOrdinal = header.manualOrdinal,
            provisional = header.state == DailyRecommendationSnapshotEntity.PROVISIONAL,
            songs = resolvedSongs,
            coldUpgradeUsed = header.coldUpgradeUsed,
            repairUsed = header.repairUsed,
            itemCount = header.itemCount,
            albums = resolvedAlbums,
            itemLanes = itemLanes,
            itemReasonCodes = itemReasonCodes,
            algorithmVersion = header.algorithmVersion,
        )
    }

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
        occurredAtMs: Long = System.currentTimeMillis(),
        token: String? = null,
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
        occurredAtMs: Long = System.currentTimeMillis(),
        token: String? = null,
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
        occurredAtMs: Long = System.currentTimeMillis(),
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

    suspend fun topAffinityGenres(
        serverId: ServerId,
        folderKey: String,
        limit: Int = 2,
    ): List<String> {
        requireValidFolderKey(folderKey)
        if (limit <= 0) return emptyList()
        val server = serverId.value
        return inTransaction {
            val result = LinkedHashSet<String>()
            val affinityKeys = dao.topAffinityGenreKeys(server, folderKey, limit)
            for (rawKey in affinityKeys) {
                val stripped = rawKey.removePrefix("genre:").trim()
                if (stripped.isEmpty()) continue
                val resolved = dao.canonicalGenreName(server, stripped.lowercase()) ?: stripped
                result += resolved
                if (result.size >= limit) return@inTransaction result.toList()
            }
            val folderId = folderKey.folderIdOrNull()
            val fallback = if (folderId != null) {
                dao.topFallbackGenresFolder(server, folderId, limit * 2)
            } else {
                dao.topFallbackGenresAll(server, limit * 2)
            }
            for (genre in fallback) {
                if (result.none { it.equals(genre, ignoreCase = true) }) {
                    result += genre
                    if (result.size >= limit) break
                }
            }
            result.toList()
        }
    }

    suspend fun admitSupplement(
        claim: RecommendationClaim,
        songs: List<Song>,
        isCurrent: () -> Boolean = { true },
    ): Boolean {
        if (songs.isEmpty() || songs.size > MAX_SUPPLEMENT || claim.serverId.isLocalFolderId) return false
        val folderId = claim.folderKey.folderIdOrNull()
        if (folderId != null && songs.any { it.serverId != claim.serverId || it.musicFolderId != folderId }) return false
        if (!claim.serverId.matchesScope(claim.folderKey, folderId) ||
            songs.any { it.serverId != claim.serverId || it.id.isBlank() }
        ) return false
        if (!isCurrent()) return false
        return guardedWrite(isCurrent) {
            if (!isCurrentClaim(claim)) return@guardedWrite false
            val entities = songs.distinctBy { it.id }
            this@DailyRecommendationStore.songs.insertMissingSongsWithRefs(
                serverId = claim.serverId.value,
                songs = entities.map { it.toEntity() },
                artistRefs = entities.flatMap { it.toArtistCrossRefs() },
                genreRefs = entities.flatMap { it.toGenreCrossRefs() },
            )
            val membership = entities.mapNotNull { song ->
                song.musicFolderId?.takeIf(String::isNotBlank)?.let {
                    DailyRecommendationFolderMembershipEntity(claim.serverId.value, song.id, it)
                }
            }
            // A supplemental list must not overwrite a newer catalog membership.
            if (membership.isNotEmpty()) dao.insertMissingFolderMembership(membership)
            true
        }
    }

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
    ): RecommendationSnapshot? {
        if (serverId.isLocalFolderId || songs.isEmpty() || manualOrdinal !in 0..MAX_MANUAL_ORDINAL || algorithmVersion < 1) {
            return null
        }
        val day = normalizeCalendarDayToEpochDay(calendarDay) ?: return null
        val folderId = folderKey.folderIdOrNull()
        if (!isValidFolderKey(folderKey) || !serverId.matchesScope(folderKey, folderId)) return null
        val scopedSongs = songs.asSequence()
            .filter { it.serverId == serverId && it.id.isNotBlank() }
            .distinctBy { it.id }
            .take(MAX_SNAPSHOT_SONGS)
            .map { song ->
                if (folderId != null && song.musicFolderId.isNullOrBlank()) {
                    song.copy(musicFolderId = folderId)
                } else {
                    song
                }
            }
            .toList()
        if (scopedSongs.isEmpty()) return null

        val token = tokenFor(serverId) ?: activate(serverId) ?: return null
        val claim = prepare(serverId, folderKey, day, token) ?: return null
        if (!admitSupplement(claim, scopedSongs)) return null

        val committed = inTransaction {
            if (!isCurrentClaim(claim)) return@inTransaction false
            val server = serverId.value
            val eligible = scopedSongs.all { song ->
                if (folderId == null) {
                    dao.songExists(server, song.id)
                } else {
                    dao.folderMembershipExists(server, song.id, folderId)
                }
            }
            if (!eligible) return@inTransaction false
            val previous = dao.snapshotForDay(server, folderKey, day)
            if (previous != null && previous.revision >= claim.revision) return@inTransaction false
            val previousOrdinal = previous?.manualOrdinal ?: 0
            if (manualOrdinal < previousOrdinal) return@inTransaction false
            val state = DailyRecommendationSnapshotEntity.READY
            val updated = dao.updateSnapshot(
                serverId = server,
                folderKey = folderKey,
                day = day,
                revision = claim.revision,
                state = state,
                algorithmVersion = algorithmVersion,
                generatedAtMs = nowMs,
                zoneId = zoneId.id,
                manualOrdinal = manualOrdinal,
                itemCount = scopedSongs.size,
                coldUpgradeUsed = previous?.coldUpgradeUsed == true,
                repairUsed = previous?.repairUsed == true,
                catalogEpoch = claim.catalogEpoch,
            )
            if (updated == 0) {
                dao.insertSnapshot(
                    DailyRecommendationSnapshotEntity(
                        serverId = server,
                        folderKey = folderKey,
                        day = day,
                        revision = claim.revision,
                        state = state,
                        algorithmVersion = algorithmVersion,
                        generatedAtMs = nowMs,
                        zoneId = zoneId.id,
                        manualOrdinal = manualOrdinal,
                        itemCount = scopedSongs.size,
                        coldUpgradeUsed = false,
                        repairUsed = false,
                        catalogEpoch = claim.catalogEpoch,
                    ),
                )
            }
            dao.deleteItems(server, folderKey, day)
            dao.insertItems(
                scopedSongs.mapIndexed { position, song ->
                    DailyRecommendationItemEntity(
                        serverId = server,
                        folderKey = folderKey,
                        day = day,
                        position = position,
                        songId = song.id,
                        lane = "REMOTE",
                        reasonCode = null,
                    )
                },
            )
            dao.updateAfterPublish(
                serverId = server,
                folderKey = folderKey,
                cursor = null,
                now = nowMs,
                manual = manualOrdinal > previousOrdinal,
                algorithmVersion = algorithmVersion,
            )
            true
        }
        if (!committed) return null
        return readSnapshot(serverId, folderKey, day, folderId, emptyList())
    }

    /**
     * Idempotently merges remote disliked song IDs into local permanent `DISLIKE` events,
     * returning the number of newly inserted dislike records.
     */
    suspend fun mergeRemoteDislikes(
        serverId: ServerId,
        songIds: Collection<String>,
        nowMs: Long,
    ): Int {
        if (nowMs < 0L) return 0
        val normalized = songIds.asSequence()
            .map(String::trim)
            .filter(String::isNotBlank)
            .distinct()
            .toList()
        if (normalized.isEmpty()) return 0
        return inTransaction {
            val server = serverId.value
            val existingSource = dao.source(server)
            if (existingSource == null) {
                dao.upsertSource(sourceRow(serverId, newToken(), DailyRecommendationSourceEntity.ACTIVE))
            } else if (existingSource.state != DailyRecommendationSourceEntity.ACTIVE) {
                return@inTransaction 0
            }
            val existingDislikes = dao.allDislikedSongIds(server).toHashSet()
            var inserted = 0
            for (songId in normalized) {
                if (existingDislikes.add(songId)) {
                    dao.upsertListenEvent(
                        DailyRecommendationListenEventEntity(
                            serverId = server,
                            eventId = "$REMOTE_DISLIKE_EVENT_PREFIX$songId",
                            songId = songId,
                            occurredAtMs = nowMs,
                            outcome = DailyRecommendationListenEventEntity.DISLIKE,
                            heardMs = 0L,
                        ),
                    )
                    inserted++
                }
            }
            inserted
        }
    }

    /** Returns all permanently disliked song IDs recorded for [serverId]. */
    suspend fun listDislikedSongIds(serverId: ServerId): Set<String> =
        dao.allDislikedSongIds(serverId.value).toSet()

    /**
     * Exports bounded local listening behavior for backup: 90-day non-DISLIKE events (capped at
     * [MAX_STORED_EVENTS]) plus all permanent `DISLIKE` records, without requiring catalog rows
     * to be present locally.
     */
    suspend fun exportListeningEvents(
        serverId: ServerId,
        nowMs: Long = System.currentTimeMillis(),
    ): List<RecommendationListenEvent> = inTransaction {
        val server = serverId.value
        val safeNow = nowMs.coerceAtLeast(0L)
        val cutoff = (safeNow - EVENT_RETENTION_MS).coerceAtLeast(0L)
        val nonDislike = dao.exportNonDislikeEvents(server, cutoff, safeNow, MAX_STORED_EVENTS)
        val dislikes = dao.exportDislikeEvents(server)
        (nonDislike + dislikes).map(DailyRecommendationEventRow::toModel)
    }

    /**
     * Idempotently imports listening behavior events from a backup into [serverId]. Activates
     * the recommendation source if missing or previously revoked, preserves existing records, and
     * deduplicates by `eventId`. Returns the number of upserted events.
     */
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
        val boundedNonDislikes = if (nonDislikes.size <= MAX_STORED_EVENTS) {
            nonDislikes
        } else {
            nonDislikes
                .sortedWith(compareByDescending<RecommendationListenEvent> { it.occurredAtMs }.thenByDescending { it.eventId })
                .take(MAX_STORED_EVENTS)
        }
        val toWrite = boundedNonDislikes + dislikes
        if (toWrite.isEmpty()) return 0
        return inTransaction {
            val server = serverId.value
            val existingSource = dao.source(server)
            if (existingSource == null || existingSource.state != DailyRecommendationSourceEntity.ACTIVE) {
                dao.upsertSource(sourceRow(serverId, newToken(), DailyRecommendationSourceEntity.ACTIVE))
            }
            toWrite.chunked(BIND_BATCH).forEach { chunk ->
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
    ): RecommendationSnapshotSignals {
        requireValidFolderKey(folderKey)
        val normalizedRoots = enabledRootIds.filter { it.isNotBlank() }.distinct()
        if (!serverId.matchesScope(folderKey, folderId) ||
            (serverId.isLocalFolderId && normalizedRoots.isEmpty())
        ) {
            return RecommendationSnapshotSignals.EMPTY
        }
        val server = serverId.value
        val safeNow = nowMs.coerceAtLeast(0L)
        val day = Instant.ofEpochMilli(safeNow).atZone(zoneId).toLocalDate().toEpochDay()
        val cutoff = (safeNow - EVENT_RETENTION_MS).coerceAtLeast(0L)
        val legacyCutoff = (safeNow - LEGACY_HISTORY_RETENTION_MS).coerceAtLeast(0L)

        return inTransaction {
            val samplingCursor = dao.scope(server, folderKey)?.samplingCursor
            val starredArtistIds = dao.starredArtistIds(server)
            val userPlaylistSongIds = when {
                serverId.isLocalFolderId -> dao.userPlaylistSongIdsLocal(server, normalizedRoots, MAX_PLAYLIST_SIGNALS)
                folderId == null -> dao.userPlaylistSongIdsAll(server, MAX_PLAYLIST_SIGNALS)
                else -> dao.userPlaylistSongIdsFolder(server, folderId, MAX_PLAYLIST_SIGNALS)
            }
            val nonDislikeEvents = when {
                serverId.isLocalFolderId -> dao.listenEventsLocal(server, normalizedRoots, cutoff, safeNow, MAX_STORED_EVENTS)
                folderId == null -> dao.listenEvents(server, cutoff, safeNow, MAX_STORED_EVENTS)
                else -> dao.listenEventsFolder(server, folderId, cutoff, safeNow, MAX_STORED_EVENTS)
            }
            val dislikeEvents = when {
                serverId.isLocalFolderId -> dao.dislikeEventsLocal(server, normalizedRoots, safeNow)
                folderId == null -> dao.dislikeEvents(server, safeNow)
                else -> dao.dislikeEventsFolder(server, folderId, safeNow)
            }
            val legacyRows = when {
                serverId.isLocalFolderId -> dao.legacyHistoryLocal(server, normalizedRoots, legacyCutoff, safeNow, MAX_LEGACY_HISTORY)
                folderId == null -> dao.legacyHistoryAll(server, legacyCutoff, safeNow, MAX_LEGACY_HISTORY)
                else -> dao.legacyHistoryFolder(server, folderId, legacyCutoff, safeNow, MAX_LEGACY_HISTORY)
            }
            val exposedRows = when {
                serverId.isLocalFolderId -> dao.exposedSongDaysLocal(server, folderKey, normalizedRoots, day, day - EXPOSURE_DAYS, MAX_EXPOSED_IDS)
                folderId == null -> dao.exposedSongDaysAll(server, folderKey, day, day - EXPOSURE_DAYS, MAX_EXPOSED_IDS)
                else -> dao.exposedSongDaysFolder(server, folderKey, folderId, day, day - EXPOSURE_DAYS, MAX_EXPOSED_IDS)
            }
            val recentExposureDaysAgo = buildMap<String, Int>(exposedRows.size) {
                for (row in exposedRows) {
                    val daysAgo = day - row.lastDay
                    if (daysAgo in 1L..EXPOSURE_DAYS) {
                        put(row.songId, daysAgo.toInt())
                    }
                }
            }

            RecommendationSnapshotSignals(
                samplingCursor = samplingCursor,
                starredArtistIds = starredArtistIds,
                userPlaylistSongIds = userPlaylistSongIds,
                listenEvents = (nonDislikeEvents + dislikeEvents).map(DailyRecommendationEventRow::toModel),
                legacyHistory = legacyRows.associate { it.songId to it.playedAtEpochMs },
                recentExposureDaysAgo = recentExposureDaysAgo,
            )
        }
    }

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
    ): Int {
        requireValidFolderKey(folderKey)
        val normalizedRoots = enabledRootIds.filter { it.isNotBlank() }.distinct()
        if (!serverId.matchesScope(folderKey, folderId) ||
            (serverId.isLocalFolderId && normalizedRoots.isEmpty())
        ) {
            return 0
        }
        val server = serverId.value
        val pageSize = batchSize.coerceIn(1, SNAPSHOT_EXPORT_MAX_BATCH)
        if (!serverId.isLocalFolderId && folderId == null) {
            return forEachServerSongPage(server, pageSize, consumer)
        }
        var after = ""
        var total = 0
        while (true) {
            val ids = when {
                serverId.isLocalFolderId -> dao.candidateIdsLocal(server, normalizedRoots, after, pageSize)
                folderId == null -> dao.candidateIdsAll(server, after, pageSize)
                else -> dao.candidateIdsFolder(server, folderId, after, pageSize)
            }
            if (ids.isEmpty()) break
            val batch = readScopedSongs(server, ids)
            if (batch.isNotEmpty()) {
                consumer(batch)
                total += batch.size
            }
            val nextAfter = ids.last()
            if (ids.size < pageSize || nextAfter <= after) break
            after = nextAfter
        }
        return total
    }

    // Whole-server export: one keyset page of songs plus their artist and genre rows by id range,
    // three indexed range queries per page instead of per-id IN lists.
    private suspend fun forEachServerSongPage(
        server: String,
        pageSize: Int,
        consumer: suspend (List<Song>) -> Unit,
    ): Int {
        var after = ""
        var total = 0
        while (true) {
            val entities = dao.songPageAll(server, after, pageSize)
            if (entities.isEmpty()) break
            val last = entities.last().id
            val artists = dao.artistRefsInRange(server, after, last).groupBy { it.songId }
            val genres = dao.genreRefsInRange(server, after, last).groupBy { it.songId }
            consumer(entities.map { SongWithRelations(it, artists[it.id].orEmpty(), genres[it.id].orEmpty()).toDomain() })
            total += entities.size
            if (entities.size < pageSize || last <= after) break
            after = last
        }
        return total
    }

    /**
     * Streams all album metadata rows for [serverId] in keyset-paginated chunks. Returns total
     * albums visited.
     */
    suspend fun forEachAlbumSnapshotBatch(
        serverId: ServerId,
        batchSize: Int = SNAPSHOT_EXPORT_BATCH,
        consumer: suspend (List<AlbumSnapshotRow>) -> Unit,
    ): Int {
        val server = serverId.value
        val pageSize = batchSize.coerceIn(1, SNAPSHOT_EXPORT_MAX_BATCH)
        var after = ""
        var total = 0
        while (true) {
            val rows = dao.albumSnapshotBatch(server, after, pageSize)
            if (rows.isEmpty()) break
            consumer(rows)
            total += rows.size
            val nextAfter = rows.last().id
            if (rows.size < pageSize || nextAfter <= after) break
            after = nextAfter
        }
        return total
    }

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

    suspend fun prune(serverId: ServerId, day: Long, nowMs: Long) {
        inTransaction {
            val server = serverId.value
            dao.deleteOldSnapshots(server, day - SNAPSHOT_RETENTION_DAYS + 1, nowMs - SNAPSHOT_RETENTION_DAYS * DAY_MS)
            dao.folderKeys(server).forEach { dao.trimSnapshots(server, it, day, SNAPSHOT_RETENTION_DAYS) }
            val expired = dao.deleteExpiredListenEvents(server, nowMs - EVENT_RETENTION_MS, EVENT_PRUNE_BATCH)
            if (expired < EVENT_PRUNE_BATCH) {
                dao.trimListenEvents(server, MAX_STORED_EVENTS, EVENT_PRUNE_BATCH - expired)
            }
        }
    }

    suspend fun remoteNotBefore(serverId: ServerId): Long? = dao.source(serverId.value)?.remoteNotBeforeMs

    suspend fun deferRemote(serverId: ServerId, token: String, notBeforeMs: Long): Boolean =
        dao.setRemoteNotBefore(serverId.value, token, notBeforeMs) > 0

    suspend fun playableLocalIds(
        serverId: ServerId,
        enabledRootIds: List<String>,
        songIds: List<String>,
    ): Set<String> {
        if (!serverId.isLocalFolderId || enabledRootIds.isEmpty() || songIds.isEmpty()) return emptySet()
        return dao.playableLocalIds(
            serverId = serverId.value,
            enabledRootIds = enabledRootIds.filter { it.isNotBlank() }.distinct(),
            songIds = songIds.distinct().take(MAX_SNAPSHOT_SONGS),
        ).toSet()
    }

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

    private suspend fun readScopedSongs(server: String, ids: List<String>): List<Song> =
        ids.chunked(BIND_BATCH).flatMap { chunk ->
            val entities = dao.scopedSongs(server, chunk).associateBy { it.id }
            val artists = dao.scopedArtists(server, chunk).groupBy { it.songId }
            val genres = dao.scopedGenres(server, chunk).groupBy { it.songId }
            chunk.mapNotNull { id ->
                entities[id]?.let { SongWithRelations(it, artists[id].orEmpty(), genres[id].orEmpty()).toDomain() }
            }
        }

    private suspend fun readScopedAlbums(server: String, albumIds: List<String>): List<Album> =
        if (albumIds.isEmpty()) {
            emptyList()
        } else {
            albumIds.chunked(BIND_BATCH).flatMap { chunk ->
                val entities = dao.scopedAlbums(server, chunk).associateBy { it.id }
                val artists = dao.scopedAlbumArtists(server, chunk).groupBy { it.albumId }
                chunk.mapNotNull { id ->
                    entities[id]?.let { AlbumWithRelations(it, artists[id].orEmpty()).toDomain() }
                }
            }
        }

    private suspend fun readScopedAlbumSignals(server: String, albumIds: List<String>): Map<String, AlbumSignalRow> =
        if (albumIds.isEmpty()) {
            emptyMap()
        } else {
            val result = LinkedHashMap<String, AlbumSignalRow>(albumIds.size)
            albumIds.chunked(BIND_BATCH).forEach { chunk ->
                dao.scopedAlbumSignals(server, chunk).forEach { row ->
                    result[row.id] = row
                }
            }
            result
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

    private fun countAcceptedPositiveEvents(
        events: List<DailyRecommendationEventRow>,
        nowMs: Long,
        zoneId: ZoneId,
    ): Int {
        val cutoff = nowMs - EVENT_RETENTION_MS
        val perSongDayCount = HashMap<Pair<String, Long>, Int>()
        var accepted = 0
        for (event in events) {
            if (event.outcome !in POSITIVE_OUTCOMES) continue
            if (event.occurredAtMs < cutoff || event.occurredAtMs > nowMs) continue
            if (event.outcome in PLAYBACK_POSITIVE_OUTCOMES && event.heardMs <= 0L) continue
            val epochDay = Instant.ofEpochMilli(event.occurredAtMs).atZone(zoneId).toLocalDate().toEpochDay()
            val bucket = event.songId to epochDay
            val used = perSongDayCount[bucket] ?: 0
            if (used >= MAX_POSITIVE_EVENTS_PER_SONG_DAY) continue
            perSongDayCount[bucket] = used + 1
            accepted += 1
            if (accepted >= COLD_START_EVENT_THRESHOLD) return accepted
        }
        return accepted
    }

    private fun sampleStarredCandidates(
        orderedStarredIds: List<String>,
        limit: Int,
        seed: Long,
    ): List<String> {
        if (orderedStarredIds.size <= limit) return orderedStarredIds
        val recentCount = (limit / 2).coerceAtMost(orderedStarredIds.size)
        val recent = orderedStarredIds.take(recentCount)
        val remaining = orderedStarredIds.drop(recentCount)
        return recent + deterministicSample(remaining, limit - recentCount, seed)
    }

    private fun deterministicSample(
        ids: List<String>,
        limit: Int,
        seed: Long,
    ): List<String> {
        if (ids.size <= limit) return ids
        val seedText = seed.toString()
        return ids
            .sortedWith(compareBy<String> { mixHash(stableHash(seedText, it)) }.thenBy { it })
            .take(limit)
    }

    private fun stableHash(vararg parts: String): Long {
        var hash = FNV_OFFSET
        for (part in parts) {
            for (byte in part.toByteArray(StandardCharsets.UTF_8)) {
                hash = (hash xor (byte.toLong() and 0xffL)) * FNV_PRIME
            }
            hash = (hash xor 0xffL) * FNV_PRIME
        }
        return hash
    }

    private fun mixHash(value: Long): Long {
        var mixed = (value xor (value ushr 30)) * -4658895280553007687L
        mixed = (mixed xor (mixed ushr 27)) * -7723592293110705685L
        return mixed xor (mixed ushr 31)
    }

    private fun newToken(): String = UUID.randomUUID().toString()

    companion object {
        const val DAILY_RECO_PLAYLIST_NAME = "WeiloX·每日推荐"
        const val DAILY_RECO_DISLIKE_PLAYLIST_NAME = "WeiloX·不推荐"

        private const val REMOTE_DISLIKE_EVENT_PREFIX = "remote-dislike:"
        private const val DEFAULT_ALGORITHM_VERSION = 1
        private const val CATALOG_SIGNAL_LIMIT = 8
        private const val SAMPLE_SIZE = 256
        private const val SIGNAL_SIZE = 64
        internal const val SNAPSHOT_RETENTION_DAYS = 45
        private const val MAX_EVENTS = 4096
        private const val MAX_EXPOSED_IDS = 2048
        private const val MAX_STARRED_SIGNALS = 512
        private const val MAX_PLAYLIST_SIGNALS = 512
        private const val MAX_LEGACY_HISTORY = 256
        private const val COLD_START_EVENT_THRESHOLD = 10
        private const val MAX_POSITIVE_EVENTS_PER_SONG_DAY = 3
        private const val MAX_SNAPSHOT_SONGS = 24
        private const val MAX_HERO_ALBUMS = 8
        private const val MAX_SUPPLEMENT = 40
        private const val MAX_MANUAL_ORDINAL = 3
        private const val EXPOSURE_DAYS = 45L
        private const val MAX_STORED_EVENTS = 20_000
        private const val EVENT_PRUNE_BATCH = 512
        private const val BIND_BATCH = 200
        private const val SNAPSHOT_EXPORT_BATCH = 500
        private const val SNAPSHOT_EXPORT_MAX_BATCH = 1000
        private const val DAY_MS = 24L * 60L * 60L * 1_000L
        private const val EVENT_RETENTION_MS = 90L * DAY_MS
        private const val LEGACY_HISTORY_RETENTION_MS = 180L * DAY_MS
        private const val FNV_OFFSET = -3750763034362895579L
        private const val FNV_PRIME = 1_099_511_628_211L

        private val PLAYBACK_POSITIVE_OUTCOMES = setOf(
            DailyRecommendationListenEventEntity.QUALIFIED,
            DailyRecommendationListenEventEntity.COMPLETED,
            DailyRecommendationListenEventEntity.REPLAY,
        )

        private val POSITIVE_OUTCOMES = setOf(
            DailyRecommendationListenEventEntity.QUALIFIED,
            DailyRecommendationListenEventEntity.COMPLETED,
            DailyRecommendationListenEventEntity.REPLAY,
            DailyRecommendationListenEventEntity.PLAY_NEXT,
            DailyRecommendationListenEventEntity.ADD_TO_PLAYLIST,
        )

        private val INTENT_OUTCOMES = setOf(
            DailyRecommendationListenEventEntity.PLAY_NEXT,
            DailyRecommendationListenEventEntity.ADD_TO_PLAYLIST,
            DailyRecommendationListenEventEntity.DISLIKE,
        )

        private val ALL_OUTCOMES = setOf(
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

data class RecommendationClaim(
    val serverId: ServerId,
    val folderKey: String,
    val day: Long,
    val token: String,
    val revision: Long,
    val catalogEpoch: Long,
)

data class PublishedDailyItem(
    val songId: String,
    val lane: String = "",
    val reasonCode: String? = null,
)

data class RecommendationListenEvent(
    val eventId: String,
    val songId: String,
    val occurredAtMs: Long,
    val heardMs: Long,
    val earlySkip: Boolean,
    val outcome: String = if (earlySkip) {
        DailyRecommendationListenEventEntity.EARLY_SKIP
    } else {
        DailyRecommendationListenEventEntity.QUALIFIED
    },
)

data class RecommendationInputs(
    val songs: List<Song>,
    val events: List<RecommendationListenEvent>,
    val exposedIds: Set<String>,
    val nextCursor: String? = null,
    val albumSignals: Map<String, AlbumSignalRow> = emptyMap(),
    val starredArtistIds: Set<String> = emptySet(),
    val userPlaylistSongIds: Set<String> = emptySet(),
    val legacyHistoryTimestamps: Map<String, Long> = emptyMap(),
    val signalSongs: List<Song> = emptyList(),
    val accountScopeKey: String? = null,
    val recentExposureDaysAgo: Map<String, Int> = emptyMap(),
    /** Metadata of recently exposed songs, for cross-day artist rotation. */
    val recentExposedSongs: List<Song> = emptyList(),
    /** Catalog share per ranker genre key, for genre specificity weighting. */
    val genreCatalogShare: Map<String, Double> = emptyMap(),
) {
    companion object {
        val EMPTY = RecommendationInputs(emptyList(), emptyList(), emptySet())
    }
}

/** One targeted-recall seed: read [windowStarts].size windows of [windowSize] songs sharing [key]. */
data class TargetedWindowRequest(
    val kind: Kind,
    val key: String,
    val windowStarts: List<Double>,
    val windowSize: Int,
) {
    enum class Kind { ARTIST, GENRE }
}

data class GenreCatalogCounts(
    val totalSongs: Int,
    val songsByGenreName: Map<String, Int>,
)

data class RecommendationSnapshotSignals(
    val samplingCursor: String?,
    val starredArtistIds: List<String>,
    val userPlaylistSongIds: List<String>,
    val listenEvents: List<RecommendationListenEvent>,
    val legacyHistory: Map<String, Long>,
    val recentExposureDaysAgo: Map<String, Int>,
) {
    companion object {
        val EMPTY = RecommendationSnapshotSignals(
            samplingCursor = null,
            starredArtistIds = emptyList(),
            userPlaylistSongIds = emptyList(),
            listenEvents = emptyList(),
            legacyHistory = emptyMap(),
            recentExposureDaysAgo = emptyMap(),
        )
    }
}

typealias DailyRecommendationSnapshot = RecommendationSnapshot

data class RecommendationSnapshot(
    val serverId: ServerId,
    val folderKey: String,
    val day: Long,
    val revision: Long,
    val generatedAtMs: Long,
    val manualOrdinal: Int,
    val provisional: Boolean,
    val songs: List<Song>,
    val coldUpgradeUsed: Boolean = false,
    val repairUsed: Boolean = false,
    val itemCount: Int = songs.size,
    val albums: List<Album> = emptyList(),
    val itemLanes: Map<String, String> = emptyMap(),
    val itemReasonCodes: Map<String, String> = emptyMap(),
    val algorithmVersion: Int = 1,
)

private fun DailyRecommendationSourceEntity?.isActiveWith(token: String): Boolean =
    this?.state == DailyRecommendationSourceEntity.ACTIVE && lifecycleToken == token

private fun isValidFolderKey(folderKey: String): Boolean =
    folderKey in setOf("all", "local") || folderKey.startsWith("folder:") && folderKey.removePrefix("folder:").isNotBlank()

private fun requireValidFolderKey(folderKey: String) {
    require(isValidFolderKey(folderKey)) {
        "folderKey must be all, local, or folder:<opaque-id>"
    }
}

private fun normalizeCalendarDayToEpochDay(calendarDay: Int): Long? = when {
    calendarDay >= 19_000_000 -> {
        val year = calendarDay / 10_000
        val month = (calendarDay / 100) % 100
        val dayOfMonth = calendarDay % 100
        try {
            LocalDate.of(year, month, dayOfMonth).toEpochDay()
        } catch (_: DateTimeException) {
            null
        }
    }
    calendarDay >= 0 -> calendarDay.toLong()
    else -> null
}

private fun ServerId.matchesScope(key: String, folderId: String?) = when {
    isLocalFolderId -> key == "local" && folderId == null
    folderId == null -> key == "all"
    else -> key.matchesFolder(folderId)
}

private fun String.matchesFolder(folderId: String?): Boolean = folderId != null && this == "folder:$folderId"

private fun String.folderIdOrNull(): String? = removePrefix("folder:").takeIf { startsWith("folder:") && it.isNotBlank() }

private fun DailyRecommendationEventRow.toModel(): RecommendationListenEvent = RecommendationListenEvent(
    eventId = eventId,
    songId = songId,
    occurredAtMs = occurredAtMs,
    heardMs = heardMs,
    earlySkip = outcome == DailyRecommendationListenEventEntity.EARLY_SKIP,
    outcome = outcome,
)
