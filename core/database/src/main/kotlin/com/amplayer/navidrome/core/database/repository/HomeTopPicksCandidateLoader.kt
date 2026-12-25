package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.HomeTopPickAlbumCandidate
import com.amplayer.navidrome.core.database.dao.AlbumDao
import com.amplayer.navidrome.core.database.dao.TopPickAlbumHistoryAggregateRow
import com.amplayer.navidrome.core.database.dao.TopPickAlbumSongAggregateRow
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Pure Room loader that gathers up to [MAX_CANDIDATES] candidate albums and their aggregated
 * song-rating, favorite, play-count, and listening-history signals on [Dispatchers.IO].
 */
internal class HomeTopPicksCandidateLoader(
    private val albumDao: AlbumDao,
    private val supportsCatalogMirror: (ServerId) -> Boolean,
    private val effectiveFolder: suspend (ServerId, String?) -> String?,
) {
    suspend fun loadCandidates(
        serverId: ServerId,
        musicFolderId: String?,
        nowEpochMs: Long,
        dailySeed: Long,
        maxCandidates: Int,
    ): ImmutableList<HomeTopPickAlbumCandidate> = withContext(Dispatchers.IO) {
        val cappedLimit = maxCandidates.coerceIn(1, MAX_CANDIDATES)
        if (!supportsCatalogMirror(serverId)) return@withContext persistentListOf()
        val folder = if (serverId.isLocalFolderId) null else effectiveFolder(serverId, musicFolderId)
        val since30dMs = (nowEpochMs - WINDOW_30D_MS).coerceAtLeast(0L)
        val since24hMs = (nowEpochMs - WINDOW_24H_MS).coerceAtLeast(0L)
        val srv = serverId.value
        val candidateIds = albumDao.getTopPickCandidateAlbumIds(
            serverId = srv,
            musicFolderId = folder,
            since30dMs = since30dMs,
            dailySeed = dailySeed,
            maxCandidates = cappedLimit,
        )
        if (candidateIds.isEmpty()) return@withContext persistentListOf()

        val albumsById = LinkedHashMap<String, Album>(candidateIds.size)
        val songStatsById = HashMap<String, TopPickAlbumSongAggregateRow>(candidateIds.size)
        val historyStatsById = HashMap<String, TopPickAlbumHistoryAggregateRow>(candidateIds.size)
        candidateIds.chunked(SQLITE_SAFE_IN_CLAUSE_LIMIT).forEach { chunk ->
            albumDao.getAlbumsWithRelationsByIds(srv, chunk).forEach { rel ->
                val domain = rel.toDomain()
                albumsById[domain.id] = domain
            }
            albumDao.getTopPickSongAggregatesByAlbumIds(srv, chunk).forEach { row ->
                songStatsById[row.albumId] = row
            }
            albumDao.getTopPickHistoryAggregatesByAlbumIds(srv, chunk, since30dMs, since24hMs).forEach { row ->
                historyStatsById[row.albumId] = row
            }
        }
        candidateIds.mapNotNull { id ->
            val album = albumsById[id] ?: return@mapNotNull null
            val songAgg = songStatsById[id]
            val histAgg = historyStatsById[id]
            val lastPlayed = listOfNotNull(
                songAgg?.maxSongPlayedAtEpochMs,
                histAgg?.maxHistoryPlayedAtEpochMs,
            ).maxOrNull()
            HomeTopPickAlbumCandidate(
                album = album,
                ratedSongCount = songAgg?.ratedSongCount ?: 0,
                ratingSum = songAgg?.ratingSum ?: 0,
                highRatedSongCount = songAgg?.highRatedSongCount ?: 0,
                lowRatedSongCount = songAgg?.lowRatedSongCount ?: 0,
                starredSongCount = songAgg?.starredSongCount ?: 0,
                trackedSongCount = songAgg?.trackedSongCount ?: 0,
                songPlayCountSum = songAgg?.songPlayCountSum ?: 0L,
                recent30dEffectivePlays = histAgg?.recent30dEffectivePlays ?: 0,
                recent24hPlays = histAgg?.recent24hPlays ?: 0,
                lastPlayedAtEpochMs = lastPlayed,
            )
        }.toImmutableList()
    }

    private companion object {
        const val MAX_CANDIDATES = 200
        const val WINDOW_30D_MS = 30L * 24L * 60L * 60L * 1_000L
        const val WINDOW_24H_MS = 24L * 60L * 60L * 1_000L
    }
}
