package com.amplayer.navidrome.core.database.recommendations

import com.amplayer.navidrome.core.database.dao.AlbumSignalRow
import com.amplayer.navidrome.core.database.dao.AlbumSnapshotRow
import com.amplayer.navidrome.core.database.dao.DailyRecommendationDao
import com.amplayer.navidrome.core.database.dao.DailyRecommendationEventRow
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationSnapshotEntity
import com.amplayer.navidrome.core.database.entity.SongWithRelations
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.DailyRecommendationRollover
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.nio.charset.StandardCharsets
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Read-side collaborator for [DailyRecommendationStore]: snapshot observation/materialization,
 * bounded candidate/signal input assembly, targeted recall windows, and streaming snapshot export.
 */
internal class DailyRecommendationSnapshotReader(
    private val daoProvider: () -> DailyRecommendationDao,
    private val transactionRunner: suspend (suspend () -> Any?) -> Any?,
    private val invalidationFlow: (Array<String>) -> Flow<Unit>,
    private val isCurrentClaim: suspend (RecommendationClaim) -> Boolean,
    private val readTransactionRunner: suspend (suspend () -> Any?) -> Any? = { it() },
) {
    private val dao by lazy { daoProvider() }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> inTransaction(block: suspend () -> T): T = transactionRunner { block() } as T

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> inReadTransaction(block: suspend () -> T): T = readTransactionRunner { block() } as T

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

    suspend fun readInput(
        claim: RecommendationClaim,
        folderId: String?,
        enabledRootIds: List<String>,
        nowMs: Long,
        zoneId: ZoneId,
        accountScopeKey: String?,
    ): RecommendationInputs {
        val server = claim.serverId.value
        val normalizedRoots = enabledRootIds.filter { it.isNotBlank() }.distinct()
        if (!claim.serverId.matchesScope(claim.folderKey, folderId) ||
            claim.serverId.isLocalFolderId && normalizedRoots.isEmpty()
        ) return RecommendationInputs.EMPTY
        return inReadTransaction {
            if (!isCurrentClaim(claim)) return@inReadTransaction RecommendationInputs.EMPTY
            val cutoff = nowMs - DailyRecommendationStore.EVENT_RETENTION_MS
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
            if (!isCurrentClaim(claim)) return@inReadTransaction RecommendationInputs.EMPTY

            RecommendationInputs(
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
    }

    suspend fun readTargetedCandidates(
        claim: RecommendationClaim,
        folderId: String?,
        enabledRootIds: List<String>,
        requests: List<TargetedWindowRequest>,
    ): List<Song> {
        if (requests.isEmpty()) return emptyList()
        val server = claim.serverId.value
        val normalizedRoots = enabledRootIds.filter { it.isNotBlank() }.distinct()
        if (!claim.serverId.matchesScope(claim.folderKey, folderId) ||
            claim.serverId.isLocalFolderId && normalizedRoots.isEmpty()
        ) return emptyList()
        return inReadTransaction {
            if (!isCurrentClaim(claim)) return@inReadTransaction emptyList()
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
            if (ids.isEmpty() || !isCurrentClaim(claim)) return@inReadTransaction emptyList()
            readScopedSongs(server, ids.toList())
        }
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

    suspend fun readSongs(serverId: ServerId, ids: Collection<String>): List<Song> =
        if (ids.isEmpty()) emptyList() else readScopedSongs(serverId.value, ids.distinct())

    suspend fun genreCatalogCounts(serverId: ServerId, genreNames: Collection<String>): GenreCatalogCounts {
        val names = genreNames.filter(String::isNotBlank).distinct()
        if (names.isEmpty()) return GenreCatalogCounts(0, emptyMap())
        val server = serverId.value
        val counts = HashMap<String, Int>(names.size)
        names.chunked(DailyRecommendationStore.BIND_BATCH).forEach { chunk ->
            dao.genreSongCounts(server, chunk).forEach { counts[it.genreName] = it.songCount }
        }
        return GenreCatalogCounts(dao.songCount(server), counts)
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

    suspend fun readSnapshot(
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
            .take(MAX_HERO_ALBUMS + HERO_ALBUM_DEDUPE_BUFFER)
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

    suspend fun topAffinityGenres(
        serverId: ServerId,
        folderKey: String,
        limit: Int,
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

    suspend fun readSnapshotSignals(
        serverId: ServerId,
        folderKey: String,
        folderId: String?,
        enabledRootIds: List<String>,
        nowMs: Long,
        zoneId: ZoneId,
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
        val day = DailyRecommendationRollover.epochDay(safeNow, zoneId)
        val cutoff = (safeNow - DailyRecommendationStore.EVENT_RETENTION_MS).coerceAtLeast(0L)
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
                serverId.isLocalFolderId -> dao.listenEventsLocal(server, normalizedRoots, cutoff, safeNow, DailyRecommendationStore.MAX_STORED_EVENTS)
                folderId == null -> dao.listenEvents(server, cutoff, safeNow, DailyRecommendationStore.MAX_STORED_EVENTS)
                else -> dao.listenEventsFolder(server, folderId, cutoff, safeNow, DailyRecommendationStore.MAX_STORED_EVENTS)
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

    suspend fun forEachScopedSongBatch(
        serverId: ServerId,
        folderKey: String,
        folderId: String?,
        enabledRootIds: List<String>,
        batchSize: Int,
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

    suspend fun forEachAlbumSnapshotBatch(
        serverId: ServerId,
        batchSize: Int,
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

    suspend fun playableLocalIds(
        serverId: ServerId,
        enabledRootIds: List<String>,
        songIds: List<String>,
    ): Set<String> {
        if (!serverId.isLocalFolderId || enabledRootIds.isEmpty() || songIds.isEmpty()) return emptySet()
        return dao.playableLocalIds(
            serverId = serverId.value,
            enabledRootIds = enabledRootIds.filter { it.isNotBlank() }.distinct(),
            songIds = songIds.distinct().take(DailyRecommendationStore.MAX_SNAPSHOT_SONGS),
        ).toSet()
    }

    private suspend fun readScopedSongs(server: String, ids: List<String>): List<Song> =
        ids.chunked(DailyRecommendationStore.BIND_BATCH).flatMap { chunk ->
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
            albumIds.chunked(DailyRecommendationStore.BIND_BATCH).flatMap { chunk ->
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
            albumIds.chunked(DailyRecommendationStore.BIND_BATCH).forEach { chunk ->
                dao.scopedAlbumSignals(server, chunk).forEach { row ->
                    result[row.id] = row
                }
            }
            result
        }

    private fun countAcceptedPositiveEvents(
        events: List<DailyRecommendationEventRow>,
        nowMs: Long,
        zoneId: ZoneId,
    ): Int {
        val cutoff = nowMs - DailyRecommendationStore.EVENT_RETENTION_MS
        val perSongDayCount = HashMap<Pair<String, Long>, Int>()
        var accepted = 0
        for (event in events) {
            if (event.outcome !in POSITIVE_OUTCOMES) continue
            if (event.occurredAtMs < cutoff || event.occurredAtMs > nowMs) continue
            if (event.outcome in PLAYBACK_POSITIVE_OUTCOMES && event.heardMs <= 0L) continue
            val epochDay = DailyRecommendationRollover.epochDay(event.occurredAtMs, zoneId)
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

    internal fun deterministicSample(
        ids: List<String>,
        limit: Int,
        seed: Long,
    ): List<String> {
        if (ids.size <= limit) return ids
        if (limit <= 0) return ids.take(limit)
        val seedPrefixHash = fnvUpdatePart(FNV_OFFSET, seed.toString())
        val samples = Array(ids.size) { index ->
            val id = ids[index]
            SampledId(id = id, score = mixHash(fnvUpdatePart(seedPrefixHash, id)))
        }
        samples.sort()
        return List(limit) { index -> samples[index].id }
    }

    private fun stableHash(vararg parts: String): Long {
        var hash = FNV_OFFSET
        for (part in parts) {
            hash = fnvUpdatePart(hash, part)
        }
        return hash
    }

    private fun fnvUpdatePart(initialHash: Long, part: String): Long {
        var hash = initialHash
        if (isPureAscii(part)) {
            for (i in 0 until part.length) {
                hash = (hash xor part[i].code.toLong()) * FNV_PRIME
            }
        } else {
            for (byte in part.toByteArray(StandardCharsets.UTF_8)) {
                hash = (hash xor (byte.toLong() and 0xffL)) * FNV_PRIME
            }
        }
        return (hash xor 0xffL) * FNV_PRIME
    }

    private fun isPureAscii(text: String): Boolean {
        for (i in 0 until text.length) {
            if (text[i].code >= 0x80) return false
        }
        return true
    }

    private class SampledId(
        val id: String,
        val score: Long,
    ) : Comparable<SampledId> {
        override fun compareTo(other: SampledId): Int {
            val byScore = score.compareTo(other.score)
            return if (byScore != 0) byScore else id.compareTo(other.id)
        }
    }

    private fun mixHash(value: Long): Long {
        var mixed = (value xor (value ushr 30)) * -4658895280553007687L
        mixed = (mixed xor (mixed ushr 27)) * -7723592293110705685L
        return mixed xor (mixed ushr 31)
    }

    private companion object {
        const val CATALOG_SIGNAL_LIMIT = 8
        const val SAMPLE_SIZE = 256
        const val SIGNAL_SIZE = 64
        const val MAX_EVENTS = 4096
        const val MAX_EXPOSED_IDS = 2048
        const val MAX_STARRED_SIGNALS = 512
        const val MAX_PLAYLIST_SIGNALS = 512
        const val MAX_LEGACY_HISTORY = 256
        const val COLD_START_EVENT_THRESHOLD = 10
        const val MAX_POSITIVE_EVENTS_PER_SONG_DAY = 3
        const val MAX_HERO_ALBUMS = 8
        const val HERO_ALBUM_DEDUPE_BUFFER = 2
        const val EXPOSURE_DAYS = 45L
        const val SNAPSHOT_EXPORT_MAX_BATCH = 1000
        const val LEGACY_HISTORY_RETENTION_MS = 180L * DailyRecommendationStore.DAY_MS
        const val FNV_OFFSET = -3750763034362895579L
        const val FNV_PRIME = 1_099_511_628_211L

        val PLAYBACK_POSITIVE_OUTCOMES = setOf(
            DailyRecommendationListenEventEntity.QUALIFIED,
            DailyRecommendationListenEventEntity.COMPLETED,
            DailyRecommendationListenEventEntity.REPLAY,
        )

        val POSITIVE_OUTCOMES = setOf(
            DailyRecommendationListenEventEntity.QUALIFIED,
            DailyRecommendationListenEventEntity.COMPLETED,
            DailyRecommendationListenEventEntity.REPLAY,
            DailyRecommendationListenEventEntity.PLAY_NEXT,
            DailyRecommendationListenEventEntity.ADD_TO_PLAYLIST,
        )
    }
}
