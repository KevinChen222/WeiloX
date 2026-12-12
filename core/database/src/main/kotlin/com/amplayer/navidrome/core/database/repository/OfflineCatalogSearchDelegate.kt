package com.amplayer.navidrome.core.database.repository

import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.database.dao.ArtistDao
import com.amplayer.navidrome.core.database.dao.SearchDao
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.database.search.FtsQuerySanitizer
import com.amplayer.navidrome.core.database.search.SearchCoordinator
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.SearchResults
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow

/**
 * Orchestrates debounced `search3` online search, Room FTS4 + LIKE offline catalog fallback, and
 * generation-fenced persistence of online search hits.
 */
internal class OfflineCatalogSearchDelegate(
    private val database: AmPlayerDatabase,
    private val searchDao: SearchDao,
    private val artistDao: ArtistDao,
    private val apiClient: SubsonicApiClient,
    private val otherCacheRepository: OtherCacheRepository,
    private val catalogGeneration: (ServerId) -> Long,
    private val persistAlbums: suspend (ServerId, List<Album>, Boolean) -> Unit,
    private val persistSongs: suspend (ServerId, List<Song>, Boolean) -> Unit,
    private val persistRecommendationMembership: suspend (ServerId, List<Song>) -> Unit,
) {
    private val searchCoordinator = SearchCoordinator(
        generationProvider = otherCacheRepository::currentGeneration,
    )

    fun search(
        serverId: ServerId,
        queryFlow: Flow<String>,
        offlineOnly: Boolean,
        musicFolderId: String?,
    ): Flow<SearchUiResult> = searchCoordinator.search(
        queryFlow = queryFlow,
        scope = SearchCoordinator.Scope(serverId, musicFolderId),
        offlineOnly = offlineOnly || !serverId.isSubsonicServerId,
        onlineSearch = { query ->
            apiClient.search3(
                serverId = serverId,
                query = query,
                artistCount = SEARCH_ARTIST_LIMIT,
                albumCount = SEARCH_ALBUM_LIMIT,
                songCount = SEARCH_SONG_LIMIT,
                musicFolderId = musicFolderId,
            ).also { results ->
                check(
                    results.artists.all { it.serverId == serverId } &&
                        results.albums.all { it.serverId == serverId } &&
                        results.songs.all { it.serverId == serverId },
                ) { "Search results belong to a different server" }
            }
        },
        offlineSearch = { query ->
            searchOfflineLocal(
                serverId = serverId,
                rawQuery = query,
                musicFolderId = if (!serverId.isSubsonicServerId) null else musicFolderId,
                allowLikeFallback = true,
            )
        },
        onlineFusionSearch = { query ->
            searchOfflineLocal(
                serverId = serverId,
                rawQuery = query,
                musicFolderId = if (!serverId.isSubsonicServerId) null else musicFolderId,
                allowLikeFallback = false,
            )
        },
        onOnlineResultsPersisted = { onlineResults ->
            persistSearchResults(serverId = serverId, results = onlineResults)
        },
    )

    fun invalidateSearch(serverId: ServerId) = searchCoordinator.invalidate(serverId)

    suspend fun searchOfflineLocal(
        serverId: ServerId,
        rawQuery: String,
        musicFolderId: String? = null,
        allowLikeFallback: Boolean = true,
    ): SearchResults {
        val ftsQuery = FtsQuerySanitizer.toFtsMatchQuery(rawQuery)
        val likePattern = if (allowLikeFallback) FtsQuerySanitizer.toLikePattern(rawQuery) else null
        val needsLikeAugmentation = allowLikeFallback && (ftsQuery == null || FtsQuerySanitizer.containsCjk(rawQuery))
        val srv = serverId.value

        val ftsArtists = if (ftsQuery != null) {
            searchDao.searchArtistsFts(serverId = srv, ftsQuery = ftsQuery, limit = SEARCH_ARTIST_LIMIT)
                .map { it.toDomain() }
        } else {
            emptyList()
        }
        val artists = mergeWithFallback(
            primary = ftsArtists,
            limit = SEARCH_ARTIST_LIMIT,
            keySelector = Artist::id,
            shouldFallback = likePattern != null && (needsLikeAugmentation || ftsArtists.size < SEARCH_ARTIST_LIMIT),
        ) {
            searchDao.searchArtistsLike(
                serverId = srv,
                likePattern = likePattern!!,
                limit = SEARCH_ARTIST_LIMIT,
            ).map { it.toDomain() }
        }

        val ftsAlbums = if (ftsQuery != null) {
            searchDao.searchAlbumsFts(
                serverId = srv,
                ftsQuery = ftsQuery,
                musicFolderId = musicFolderId,
                limit = SEARCH_ALBUM_LIMIT,
            ).map { it.toDomain() }
        } else {
            emptyList()
        }
        val albums = mergeWithFallback(
            primary = ftsAlbums,
            limit = SEARCH_ALBUM_LIMIT,
            keySelector = Album::id,
            shouldFallback = likePattern != null && (needsLikeAugmentation || ftsAlbums.size < SEARCH_ALBUM_LIMIT),
        ) {
            searchDao.searchAlbumsLike(
                serverId = srv,
                likePattern = likePattern!!,
                musicFolderId = musicFolderId,
                limit = SEARCH_ALBUM_LIMIT,
            ).map { it.toDomain() }
        }

        val ftsSongs = if (ftsQuery != null) {
            searchDao.searchSongsFts(
                serverId = srv,
                ftsQuery = ftsQuery,
                musicFolderId = musicFolderId,
                limit = SEARCH_SONG_LIMIT,
            ).map { it.toDomain() }
        } else {
            emptyList()
        }
        val songs = mergeWithFallback(
            primary = ftsSongs,
            limit = SEARCH_SONG_LIMIT,
            keySelector = Song::id,
            shouldFallback = likePattern != null && (needsLikeAugmentation || ftsSongs.size < SEARCH_SONG_LIMIT),
        ) {
            searchDao.searchSongsLike(
                serverId = srv,
                likePattern = likePattern!!,
                musicFolderId = musicFolderId,
                limit = SEARCH_SONG_LIMIT,
            ).map { it.toDomain() }
        }

        return SearchResults(
            artists = artists.toImmutableList(),
            albums = albums.toImmutableList(),
            songs = songs.toImmutableList(),
        )
    }

    private suspend fun persistSearchResults(serverId: ServerId, results: SearchResults) {
        if (results.isEmpty) return
        val startGen = otherCacheRepository.currentGeneration()
        val startCatalogGen = catalogGeneration(serverId)
        database.withTransaction {
            if (otherCacheRepository.currentGeneration() != startGen ||
                catalogGeneration(serverId) != startCatalogGen
            ) {
                return@withTransaction
            }
            if (results.artists.isNotEmpty()) {
                artistDao.upsertArtists(results.artists.map { it.toEntity() })
            }
            if (results.albums.isNotEmpty()) {
                persistAlbums(serverId, results.albums, true)
            }
            if (results.songs.isNotEmpty()) {
                persistSongs(serverId, results.songs, true)
                persistRecommendationMembership(serverId, results.songs)
            }
        }
    }

    private inline fun <T, K> mergeWithFallback(
        primary: List<T>,
        limit: Int,
        keySelector: (T) -> K,
        shouldFallback: Boolean,
        fallbackLoader: () -> List<T>,
    ): List<T> {
        if (!shouldFallback) return primary
        val merged = LinkedHashMap<K, T>(limit)
        for (item in primary) {
            merged.putIfAbsent(keySelector(item), item)
        }
        if (merged.size < limit) {
            for (item in fallbackLoader()) {
                merged.putIfAbsent(keySelector(item), item)
                if (merged.size >= limit) break
            }
        }
        return merged.values.toList()
    }

    private companion object {
        const val SEARCH_ARTIST_LIMIT = 20
        const val SEARCH_ALBUM_LIMIT = 20
        const val SEARCH_SONG_LIMIT = 50
    }
}
