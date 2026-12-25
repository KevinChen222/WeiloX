package com.amplayer.navidrome.core.database.repository

import androidx.room.withTransaction
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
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
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.SourceRegistry
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow

/**
 * Orchestrates debounced online search via [SourceRegistry], Room FTS4 + LIKE offline catalog
 * fallback, and generation-fenced persistence of online search hits for mirror-eligible sources.
 */
internal class OfflineCatalogSearchDelegate(
    private val database: AmPlayerDatabase,
    private val searchDao: SearchDao,
    private val artistDao: ArtistDao,
    private val sourceRegistry: SourceRegistry?,
    private val canMirrorRemoteCatalog: (ServerId) -> Boolean,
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
    ): Flow<SearchUiResult> {
        val remoteAllowed = canMirrorRemoteCatalog(serverId) &&
            sourceRegistry?.capabilitiesFor(serverId)?.supportsSearch == true
        return searchCoordinator.search(
            queryFlow = queryFlow,
            scope = SearchCoordinator.Scope(serverId, musicFolderId),
            offlineOnly = offlineOnly || !remoteAllowed,
            onlineSearch = { query ->
                val registry = checkNotNull(sourceRegistry) { "SourceRegistry unavailable for ${serverId.value}" }
                searchViaSourceRegistry(registry, serverId, query)
            },
            offlineSearch = { query ->
                searchOfflineLocal(
                    serverId = serverId,
                    rawQuery = query,
                    musicFolderId = if (!canMirrorRemoteCatalog(serverId)) null else musicFolderId,
                    allowLikeFallback = true,
                )
            },
            onlineFusionSearch = { query ->
                searchOfflineLocal(
                    serverId = serverId,
                    rawQuery = query,
                    musicFolderId = if (!canMirrorRemoteCatalog(serverId)) null else musicFolderId,
                    allowLikeFallback = false,
                )
            },
            onOnlineResultsPersisted = { onlineResults ->
                persistSearchResults(serverId = serverId, results = onlineResults)
            },
        )
    }

    private suspend fun searchViaSourceRegistry(
        registry: SourceRegistry,
        serverId: ServerId,
        query: String,
    ): SearchResults = coroutineScope {
        val artistsDeferred = async {
            runSuspendCatching { registry.search(serverId, query, PluginSearchType.ARTIST, page = 1).getOrThrow().artists }
        }
        val albumsDeferred = async {
            runSuspendCatching { registry.search(serverId, query, PluginSearchType.ALBUM, page = 1).getOrThrow().albums }
        }
        val songsDeferred = async {
            runSuspendCatching { registry.search(serverId, query, PluginSearchType.SONG, page = 1).getOrThrow().songs }
        }
        val artistsRes = artistsDeferred.await()
        val albumsRes = albumsDeferred.await()
        val songsRes = songsDeferred.await()
        if (artistsRes.isFailure && albumsRes.isFailure && songsRes.isFailure) {
            throw (songsRes.exceptionOrNull() ?: albumsRes.exceptionOrNull() ?: artistsRes.exceptionOrNull()!!)
        }
        val artists = artistsRes.getOrNull().orEmpty().take(SEARCH_ARTIST_LIMIT).toImmutableList()
        val albums = albumsRes.getOrNull().orEmpty().take(SEARCH_ALBUM_LIMIT).toImmutableList()
        val songs = songsRes.getOrNull().orEmpty().take(SEARCH_SONG_LIMIT).toImmutableList()
        check(
            artists.all { it.serverId == serverId } &&
                albums.all { it.serverId == serverId } &&
                songs.all { it.serverId == serverId },
        ) { "Search results belong to a different server" }
        SearchResults(artists = artists, albums = albums, songs = songs)
    }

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
        if (results.isEmpty || !canMirrorRemoteCatalog(serverId)) return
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
