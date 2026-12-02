package com.amplayer.navidrome.core.database.repository

import androidx.paging.ExperimentalPagingApi
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.LibraryDirectorySection
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.PlaylistAddResult
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.database.SCANNED_PLAYLIST_PREFIX
import com.amplayer.navidrome.core.database.entity.AlbumListEntryEntity
import com.amplayer.navidrome.core.database.entity.PlaylistSongCrossRef
import com.amplayer.navidrome.core.database.isDevicePlaylistId
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.database.paging.AlbumReleaseYearRemoteMediator
import com.amplayer.navidrome.core.database.paging.AlbumRemoteMediator
import com.amplayer.navidrome.core.database.search.FtsQuerySanitizer
import com.amplayer.navidrome.core.database.search.SearchCoordinator
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OfflineFirstLibraryRepository internal constructor(
    private val database: AmPlayerDatabase,
    private val apiClient: SubsonicApiClient,
    private val servers: Flow<ImmutableList<ServerConfig>>,
) : LibraryRepository {
    @Inject
    constructor(database: AmPlayerDatabase, apiClient: SubsonicApiClient, serverRepository: ServerRepository) :
        this(database, apiClient, serverRepository.servers)

    private val albumDao = database.albumDao()
    private val songDao = database.songDao()
    private val artistDao = database.artistDao()
    private val playlistDao = database.playlistDao()
    private val genreDao = database.genreDao()
    private val musicFolderDao = database.musicFolderDao()
    private val remoteKeyDao = database.remoteKeyDao()
    private val lyricsCacheDao = database.lyricsCacheDao()
    private val searchDao = database.searchDao()
    private val playbackPersistenceDao = database.playbackPersistenceDao()
    private val offlineDownloadDao = database.offlineDownloadDao()
    private val syncMutationDao = database.syncMutationDao()

    private data class BrowseScope(val serverId: ServerId, val musicFolderId: String?)
    private data class DirectoryKey(val scope: BrowseScope, val section: LibraryDirectorySection)
    private class StarReconciliationDeferred : Exception()

    private val directoryRefreshes = FreshRequestCache<DirectoryKey, Unit>(ttlMs = 5 * 60_000L)
    private val starredRefreshes = FreshRequestCache<BrowseScope, Unit>(ttlMs = 5 * 60_000L)
    private val newestMediators = ConcurrentHashMap<BrowseScope, AlbumRemoteMediator>()
    private val searchCoordinator = SearchCoordinator()
    private val playlistStore = RoomPlaylistStore(database)
    private val playlistAuthorization = PlaylistAuthorization(servers, apiClient::getPlaylistUsername)
    private val onlinePlaylistSync = OnlinePlaylistSync(
        loadPlaylists = { apiClient.getPlaylists(it) },
        loadPlaylist = apiClient::getPlaylist,
        createPlaylist = apiClient::createPlaylist,
        appendMissingSongs = apiClient::appendMissingPlaylistSongs,
        replaceList = playlistStore::replaceRemoteList,
        replaceDetail = playlistStore::replaceRemoteDetail,
    )

    @OptIn(ExperimentalPagingApi::class)
    private fun newestMediator(scope: BrowseScope): AlbumRemoteMediator = newestMediators.computeIfAbsent(scope) {
        AlbumRemoteMediator(scope.serverId, AlbumListType.NEWEST, null, scope.musicFolderId, database, apiClient)
    }

    @OptIn(ExperimentalPagingApi::class)
    override suspend fun loadNewestAlbumsForHome(
        serverId: ServerId,
        musicFolderId: String?,
        limit: Int,
    ): Result<ImmutableList<Album>> = runSuspendCatching {
        val folder = if (serverId.isLocalFolderId) null else musicFolderId
        val refreshed = runSuspendCatching {
            if (!serverId.isLocalFolderId) newestMediator(BrowseScope(serverId, folder)).refreshFirstPageIfStale()
        }
        val cached = albumDao.getAlbumsForList(
            serverId = serverId.value,
            listType = AlbumListType.NEWEST.name,
            filterKey = AlbumRemoteMediator.buildFilterKey(genre = null, musicFolderId = folder),
            limit = limit,
        )
        if (cached.isEmpty()) refreshed.getOrThrow()
        cached.map { it.toDomain() }.toImmutableList()
    }

    override suspend fun refreshDirectoryIfStale(
        serverId: ServerId,
        section: LibraryDirectorySection,
        musicFolderId: String?,
    ): Result<Unit> = runSuspendCatching {
        if (serverId.isLocalFolderId) return@runSuspendCatching
        val folder = effectiveFolder(serverId, musicFolderId)
        directoryRefreshes.load(DirectoryKey(BrowseScope(serverId, folder), section)) {
            super<LibraryRepository>.refreshDirectoryIfStale(serverId, section, folder).getOrThrow()
        }
    }

    private suspend fun effectiveFolder(serverId: ServerId, requested: String?): String? =
        (requested ?: servers.first().firstOrNull { it.id == serverId }?.musicFolderId)?.takeIf { it.isNotBlank() }

    @OptIn(ExperimentalPagingApi::class)
    override fun pagedAlbums(
        serverId: ServerId,
        type: AlbumListType,
        genre: String?,
        musicFolderId: String?,
    ): Flow<PagingData<Album>> {
        val isLocal = serverId.isLocalFolderId
        val filterKey = AlbumRemoteMediator.buildFilterKey(
            genre = genre,
            musicFolderId = if (isLocal) null else musicFolderId,
        )
        return Pager(
            config = PagingConfig(
                pageSize = AlbumRemoteMediator.DEFAULT_PAGE_SIZE,
                initialLoadSize = AlbumRemoteMediator.DEFAULT_PAGE_SIZE,
                prefetchDistance = PREFETCH_DISTANCE,
                enablePlaceholders = false,
            ),
            remoteMediator = if (isLocal) {
                null
            } else if (type == AlbumListType.NEWEST && genre == null) {
                newestMediator(BrowseScope(serverId, musicFolderId)).forNewestPager()
            } else {
                AlbumRemoteMediator(
                    serverId = serverId,
                    listType = type,
                    genre = genre,
                    musicFolderId = musicFolderId,
                    database = database,
                    apiClient = apiClient,
                )
            },
            pagingSourceFactory = {
                albumDao.pagingSourceForList(
                    serverId = serverId.value,
                    listType = type.name,
                    filterKey = filterKey,
                )
            },
        ).flow.map { pagingData ->
            pagingData.map { albumWithRelations -> albumWithRelations.toDomain() }
        }
    }

    @OptIn(ExperimentalPagingApi::class)
    override fun pagedAlbumsByReleaseYear(
        serverId: ServerId,
        descending: Boolean,
        musicFolderId: String?,
    ): Flow<PagingData<Album>> {
        val isLocal = serverId.isLocalFolderId
        val effectiveFolderId = if (isLocal) null else musicFolderId
        return Pager(
            config = PagingConfig(
                pageSize = AlbumRemoteMediator.DEFAULT_PAGE_SIZE,
                initialLoadSize = AlbumRemoteMediator.DEFAULT_PAGE_SIZE,
                prefetchDistance = PREFETCH_DISTANCE,
                enablePlaceholders = false,
            ),
            remoteMediator = if (isLocal) {
                null
            } else {
                AlbumReleaseYearRemoteMediator(
                    serverId = serverId,
                    musicFolderId = effectiveFolderId,
                    database = database,
                    apiClient = apiClient,
                )
            },
            pagingSourceFactory = {
                if (descending) {
                    albumDao.pagingSourceByReleaseYearDesc(
                        serverId = serverId.value,
                        musicFolderId = effectiveFolderId,
                    )
                } else {
                    albumDao.pagingSourceByReleaseYearAsc(
                        serverId = serverId.value,
                        musicFolderId = effectiveFolderId,
                    )
                }
            },
        ).flow.map { pagingData ->
            pagingData.map { albumWithRelations -> albumWithRelations.toDomain() }
        }
    }

    override fun observeAlbumDetail(
        serverId: ServerId,
        albumId: String,
    ): Flow<AlbumWithSongs?> = combine(
        albumDao.observeAlbum(serverId = serverId.value, albumId = albumId),
        songDao.observeSongsByAlbum(serverId = serverId.value, albumId = albumId),
    ) { albumWithRelations, songRelations ->
        albumWithRelations?.let {
            AlbumWithSongs(
                album = it.toDomain(),
                songs = songRelations.map { song -> song.toDomain() }.toImmutableList(),
            )
        }
    }

    override suspend fun refreshAlbumDetail(
        serverId: ServerId,
        albumId: String,
    ): Result<AlbumWithSongs> = runSuspendCatching {
        if (serverId.isLocalFolderId) {
            val album = albumDao.getAlbum(serverId = serverId.value, albumId = albumId)?.toDomain()
                ?: throw NoSuchElementException("Local album not found: $albumId")
            val songs = songDao.getSongsByAlbum(serverId = serverId.value, albumId = albumId)
                .map { it.toDomain() }
                .toImmutableList()
            return@runSuspendCatching AlbumWithSongs(album = album, songs = songs)
        }
        val detail = apiClient.getAlbum(serverId = serverId, albumId = albumId)
        currentCoroutineContext().ensureActive()
        check(detail.album.serverId == serverId && detail.album.id == albumId && detail.songs.all { it.serverId == serverId }) {
            "Album detail does not match the requested server and ID"
        }
        database.withTransaction {
            persistAlbums(serverId = serverId, albums = listOf(detail.album))
            persistSongs(serverId = serverId, songs = detail.songs)
        }
        detail
    }

    override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> =
        artistDao.observeArtists(serverId.value).map { entities ->
            entities.map { it.toDomain() }.toImmutableList()
        }

    override suspend fun refreshArtists(
        serverId: ServerId,
        musicFolderId: String?,
    ): Result<Unit> = runSuspendCatching {
        if (serverId.isLocalFolderId) return@runSuspendCatching
        val artists = apiClient.getArtists(serverId = serverId, musicFolderId = musicFolderId)
        currentCoroutineContext().ensureActive()
        check(artists.all { it.serverId == serverId }) { "Artists belong to a different server" }
        database.withTransaction {
            if (musicFolderId == null) {
                artistDao.deleteByServer(serverId.value)
            }
            if (artists.isNotEmpty()) {
                artistDao.upsertArtists(artists.map { it.toEntity() })
            }
        }
    }

    override fun observeArtistDetail(
        serverId: ServerId,
        artistId: String,
    ): Flow<ArtistWithAlbums?> = combine(
        artistDao.observeArtist(serverId = serverId.value, artistId = artistId),
        albumDao.observeAlbumsByArtist(serverId = serverId.value, artistId = artistId),
    ) { artistEntity, albumRelations ->
        artistEntity?.let {
            ArtistWithAlbums(
                artist = it.toDomain(),
                albums = albumRelations.map { album -> album.toDomain() }.toImmutableList(),
            )
        }
    }

    override suspend fun refreshArtistDetail(
        serverId: ServerId,
        artistId: String,
    ): Result<ArtistWithAlbums> = runSuspendCatching {
        if (serverId.isLocalFolderId) {
            val artist = artistDao.getArtist(serverId = serverId.value, artistId = artistId)?.toDomain()
                ?: throw NoSuchElementException("Local artist not found: $artistId")
            val albums = albumDao.getAlbumsByArtist(serverId = serverId.value, artistId = artistId)
                .map { it.toDomain() }
                .toImmutableList()
            return@runSuspendCatching ArtistWithAlbums(artist = artist, albums = albums)
        }
        val detail = apiClient.getArtist(serverId = serverId, artistId = artistId)
        currentCoroutineContext().ensureActive()
        check(detail.artist.serverId == serverId && detail.artist.id == artistId && detail.albums.all { it.serverId == serverId }) {
            "Artist detail does not match the requested server and ID"
        }
        database.withTransaction {
            artistDao.upsertArtist(detail.artist.toEntity())
            persistAlbums(serverId = serverId, albums = detail.albums, preserveMissingCopyright = true)
        }
        detail
    }

    override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> =
        playlistDao.observePlaylists(serverId.value).map { entities ->
            entities.map { it.toDomain() }.toImmutableList()
        }

    override fun observeWritablePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> =
        playlistAuthorization.observeWritablePlaylists(serverId, observePlaylists(serverId))
            .map { it.toImmutableList() }

    override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> = runSuspendCatching {
        if (!serverId.isLocalFolderId) onlinePlaylistSync.refreshList(serverId)
    }

    override fun observePlaylistDetail(
        serverId: ServerId,
        playlistId: String,
    ): Flow<PlaylistWithSongs?> = playlistStore.observeDetail(serverId, playlistId)

    override suspend fun refreshPlaylistDetail(
        serverId: ServerId,
        playlistId: String,
    ): Result<PlaylistWithSongs> = runSuspendCatching {
        if (serverId.isLocalFolderId || playlistId.isDevicePlaylistId()) {
            playlistStore.getDetail(serverId, playlistId)
                ?: throw NoSuchElementException("Playlist not found: $playlistId")
        } else {
            onlinePlaylistSync.refreshDetail(serverId, playlistId)
        }
    }

    override suspend fun createOnlinePlaylist(
        serverId: ServerId,
        name: String,
        songs: List<Song>,
    ): Result<PlaylistWithSongs> = runSuspendCatching { onlinePlaylistSync.create(serverId, name, songs) }

    override suspend fun addSongsToOnlinePlaylist(
        serverId: ServerId,
        playlistId: String,
        songs: List<Song>,
    ): Result<PlaylistAddResult> = runSuspendCatching { onlinePlaylistSync.add(serverId, playlistId, songs) }

    override suspend fun createDevicePlaylist(
        serverId: ServerId,
        name: String,
        songs: List<Song>,
    ): Result<PlaylistWithSongs> = runSuspendCatching { playlistStore.createDevice(serverId, name, songs) }

    override suspend fun addSongsToDevicePlaylist(
        serverId: ServerId,
        playlistId: String,
        songs: List<Song>,
    ): Result<PlaylistAddResult> = runSuspendCatching { playlistStore.addToDevice(serverId, playlistId, songs) }

    override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> =
        genreDao.observeGenres(serverId.value).map { entities ->
            entities.map { it.toDomain() }.toImmutableList()
        }

    override suspend fun refreshGenres(serverId: ServerId): Result<Unit> = runSuspendCatching {
        if (serverId.isLocalFolderId) return@runSuspendCatching
        val genres = apiClient.getGenres(serverId = serverId)
        currentCoroutineContext().ensureActive()
        check(genres.all { it.serverId == serverId }) { "Genres belong to a different server" }
        database.withTransaction {
            genreDao.deleteByServer(serverId.value)
            if (genres.isNotEmpty()) {
                genreDao.upsertGenres(genres.map { it.toEntity() })
            }
        }
    }

    override fun observeStarred(serverId: ServerId): Flow<StarredItems> = combine(
        artistDao.observeStarredArtists(serverId.value),
        albumDao.observeStarredAlbums(serverId.value),
        songDao.observeStarredSongs(serverId.value),
    ) { artists, albums, songs ->
        StarredItems(
            artists = artists.map { it.toDomain() }.toImmutableList(),
            albums = albums.map { it.toDomain() }.toImmutableList(),
            songs = songs.map { it.toDomain() }.toImmutableList(),
        )
    }

    override suspend fun refreshStarred(
        serverId: ServerId,
        musicFolderId: String?,
    ): Result<Unit> = runStarReconciliation(serverId, musicFolderId, force = true, afterQueueDrain = false)

    override suspend fun reconcileStarred(
        serverId: ServerId,
        musicFolderId: String?,
        afterQueueDrain: Boolean,
    ): Result<Unit> = runStarReconciliation(serverId, musicFolderId, force = false, afterQueueDrain = afterQueueDrain)

    private suspend fun runStarReconciliation(
        serverId: ServerId,
        musicFolderId: String?,
        force: Boolean,
        afterQueueDrain: Boolean,
    ): Result<Unit> = runSuspendCatching {
        if (serverId.isLocalFolderId) return@runSuspendCatching
        val folder = effectiveFolder(serverId, musicFolderId)
        val scope = BrowseScope(serverId, folder)
        if (afterQueueDrain) starredRefreshes.invalidateInFlight(scope)
        try {
            starredRefreshes.loadChecked(scope, force = force) { isCurrent ->
                reconcileStarredInRoom(serverId, folder, isCurrent)
            }
        } catch (_: StarReconciliationDeferred) {
            // Pending optimistic mutations take precedence; this attempt earns no freshness.
        }
    }

    private suspend fun reconcileStarredInRoom(
        serverId: ServerId,
        musicFolderId: String?,
        isCurrent: () -> Boolean,
    ) {
        if (syncMutationDao.getPendingStarMutations(serverId.value, limit = 1).isNotEmpty()) {
            throw StarReconciliationDeferred()
        }
        // The HTTP client treats null as “use the configured folder”. Pin the already resolved scope.
        val starred = apiClient.getStarred2(serverId = serverId, musicFolderId = musicFolderId.orEmpty())
        currentCoroutineContext().ensureActive()
        check(starred.artists.all { it.serverId == serverId } && starred.albums.all { it.serverId == serverId } &&
            starred.songs.all { it.serverId == serverId }
        ) { "Favorites belong to a different server" }
        database.withTransaction {
            if (syncMutationDao.getPendingStarMutations(serverId.value, limit = 1).isNotEmpty() || !isCurrent()) {
                throw StarReconciliationDeferred()
            }
            if (musicFolderId == null) {
                artistDao.clearStarredFlags(serverId.value)
                albumDao.clearStarredFlags(serverId.value)
                songDao.clearStarredFlags(serverId.value)
            }
            if (starred.artists.isNotEmpty()) {
                artistDao.upsertArtists(starred.artists.map { it.copy(isStarred = true).toEntity() })
            }
            if (starred.albums.isNotEmpty()) {
                persistAlbums(
                    serverId = serverId,
                    albums = starred.albums.map { it.copy(isStarred = true) },
                    preserveMissingCopyright = true,
                )
            }
            if (starred.songs.isNotEmpty()) {
                persistSongs(
                    serverId = serverId,
                    songs = starred.songs.map { it.copy(isStarred = true) },
                )
            }
            if (!isCurrent()) throw StarReconciliationDeferred()
        }
    }

    override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> =
        musicFolderDao.observeMusicFolders(serverId.value).map { entities ->
            entities.map { it.toDomain() }.toImmutableList()
        }

    override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = runSuspendCatching {
        if (serverId.isLocalFolderId) return@runSuspendCatching
        val folders = apiClient.getMusicFolders(serverId = serverId)
        currentCoroutineContext().ensureActive()
        check(folders.all { it.serverId == serverId }) { "Music folders belong to a different server" }
        database.withTransaction {
            musicFolderDao.deleteByServer(serverId.value)
            if (folders.isNotEmpty()) {
                musicFolderDao.upsertMusicFolders(folders.map { it.toEntity() })
            }
        }
    }

    override fun search(
        serverId: ServerId,
        queryFlow: Flow<String>,
        offlineOnly: Boolean,
        musicFolderId: String?,
    ): Flow<SearchUiResult> = searchCoordinator.search(
        queryFlow = queryFlow,
        scope = SearchCoordinator.Scope(serverId, musicFolderId),
        offlineOnly = offlineOnly || serverId.isLocalFolderId,
        onlineSearch = { query ->
            apiClient.search3(
                serverId = serverId,
                query = query,
                artistCount = SEARCH_ARTIST_LIMIT,
                albumCount = SEARCH_ALBUM_LIMIT,
                songCount = SEARCH_SONG_LIMIT,
                musicFolderId = musicFolderId,
            ).also { results ->
                check(results.artists.all { it.serverId == serverId } && results.albums.all { it.serverId == serverId } &&
                    results.songs.all { it.serverId == serverId }
                ) { "Search results belong to a different server" }
            }
        },
        offlineSearch = { query ->
            searchOfflineLocal(
                serverId = serverId,
                rawQuery = query,
                musicFolderId = if (serverId.isLocalFolderId) null else musicFolderId,
            )
        },
        onOnlineResultsPersisted = { onlineResults ->
            persistSearchResults(serverId = serverId, results = onlineResults)
        },
    )

    override fun invalidateSearch(serverId: ServerId) = searchCoordinator.invalidate(serverId)

    override suspend fun clearServerData(serverId: ServerId) {
        searchCoordinator.invalidate(serverId)
        directoryRefreshes.invalidate { it.scope.serverId == serverId }
        starredRefreshes.invalidate { it.serverId == serverId }
        if (serverId.isLocalFolderId) {
            clearServerDataInRoom(serverId)
        } else {
            onlinePlaylistSync.withServerLock(serverId) { clearServerDataInRoom(serverId) }
        }
    }

    private suspend fun clearServerDataInRoom(serverId: ServerId) {
        val id = serverId.value
        database.withTransaction {
            playbackPersistenceDao.deleteQueueItemsByServer(id)
            playbackPersistenceDao.deleteQueueStateByServer(id)
            playbackPersistenceDao.deleteHistoryByServer(id)
            offlineDownloadDao.deleteAllByServer(id)
            syncMutationDao.deleteScrobblesByServer(id)
            syncMutationDao.deleteStarMutationsByServer(id)
            playlistDao.deleteByServer(id)
            songDao.deleteByServer(id)
            albumDao.deleteByServer(id)
            artistDao.deleteByServer(id)
            genreDao.deleteByServer(id)
            musicFolderDao.deleteByServer(id)
            remoteKeyDao.deleteByServer(id)
            lyricsCacheDao.deleteByServer(id)
        }
    }

    override suspend fun replaceLocalFolderLibrary(
        serverId: ServerId,
        songs: List<Song>,
        albums: List<Album>,
        artists: List<Artist>,
        genres: List<Genre>,
        playlists: List<PlaylistWithSongs>,
    ) {
        require(serverId.isLocalFolderId)
        require(playlists.all { it.playlist.serverId == serverId && it.playlist.id.startsWith(SCANNED_PLAYLIST_PREFIX) }) {
            "Only scanned playlists from the current local library can be replaced"
        }
        val srv = serverId.value
        database.withTransaction {
            // Deleting songs cascades to ordered playlist entries. Snapshot device memberships first.
            val devicePlaylistTracks = database.snapshotLocalDevicePlaylistTracks(srv)
            // 1. Snapshot user-owned metadata (starred status & play counts) before replacing catalog
            val existingSongsById = songDao.getAllByServer(srv).associateBy { it.id }
            val existingAlbumsById = albumDao.getAllByServer(srv).associateBy { it.id }
            val existingArtistsById = artistDao.getAllByServer(srv).associateBy { it.id }

            val mergedArtists = artists.distinctBy { it.id }.map { artist ->
                val prev = existingArtistsById[artist.id]
                if (prev != null) {
                    artist.copy(
                        isStarred = prev.isStarred,
                        starredAtEpochMs = prev.starredAtEpochMs,
                    )
                } else {
                    artist
                }
            }
            val mergedAlbums = albums.distinctBy { it.id }.map { album ->
                val prev = existingAlbumsById[album.id]
                if (prev != null) {
                    album.copy(
                        isStarred = prev.isStarred,
                        starredAtEpochMs = prev.starredAtEpochMs,
                        playCount = maxOf(prev.playCount, album.playCount),
                    )
                } else {
                    album
                }
            }
            val mergedSongs = songs.distinctBy { it.id }.map { song ->
                val prev = existingSongsById[song.id]
                if (prev != null) {
                    song.copy(
                        isStarred = prev.isStarred,
                        starredAtEpochMs = prev.starredAtEpochMs,
                        playCount = maxOf(prev.playCount, song.playCount),
                    )
                } else {
                    song
                }
            }

            // 2. Clear catalog tables and their dependent references.
            albumDao.deleteAllListEntriesByServer(srv)
            remoteKeyDao.deleteByServer(srv)
            songDao.deleteByServer(srv)
            albumDao.deleteByServer(srv)
            artistDao.deleteByServer(srv)
            genreDao.deleteByServer(srv)

            // 3. Upsert refreshed catalog with artist & genre cross-references
            if (mergedArtists.isNotEmpty()) {
                artistDao.upsertArtists(mergedArtists.map { it.toEntity() })
            }
            if (mergedAlbums.isNotEmpty()) {
                persistAlbums(serverId = serverId, albums = mergedAlbums)
            }
            if (mergedSongs.isNotEmpty()) {
                persistSongs(serverId = serverId, songs = mergedSongs)
            }
            if (genres.isNotEmpty()) {
                genreDao.upsertGenres(genres.distinctBy { it.name }.map { it.toEntity() })
            }

            playlistDao.restoreLocalDevicePlaylistTracks(srv, devicePlaylistTracks, mergedSongs)
            playlistDao.deleteScannedPlaylists(srv)
            if (playlists.isNotEmpty()) {
                playlistDao.upsertPlaylists(playlists.map { it.playlist.toEntity() })
                for ((playlist, tracks) in playlists) {
                    playlistDao.upsertPlaylistSongs(tracks.mapIndexed { position, song ->
                        PlaylistSongCrossRef(srv, playlist.id, song.id, position)
                    })
                }
            }

            // 4. Populate album_list_entries so Paging 3 Library Albums and Genre Albums work immediately
            if (mergedAlbums.isNotEmpty()) {
                val defaultFilterKey = AlbumRemoteMediator.buildFilterKey(
                    genre = null,
                    musicFolderId = null,
                )
                val entries = ArrayList<AlbumListEntryEntity>(mergedAlbums.size * 6)

                fun appendEntries(
                    listType: AlbumListType,
                    filterKey: String,
                    ordered: List<Album>,
                ) {
                    ordered.forEachIndexed { index, album ->
                        entries.add(
                            AlbumListEntryEntity(
                                serverId = srv,
                                listType = listType.name,
                                filterKey = filterKey,
                                albumId = album.id,
                                sortOrder = index,
                            ),
                        )
                    }
                }

                val newest = mergedAlbums.sortedWith(
                    compareByDescending<Album> { it.createdAtEpochMs ?: 0L }
                        .thenBy { it.title.lowercase() },
                )
                val frequent = mergedAlbums.sortedWith(
                    compareByDescending<Album> { it.playCount }
                        .thenByDescending { it.createdAtEpochMs ?: 0L }
                        .thenBy { it.title.lowercase() },
                )
                val alphabetical = mergedAlbums.sortedWith(
                    compareBy<Album> { (it.sortName ?: it.title).lowercase() }
                        .thenBy { it.title.lowercase() },
                )
                val randomized = mergedAlbums.shuffled(
                    Random(srv.hashCode() xor mergedAlbums.size),
                )
                val starred = mergedAlbums
                    .filter { it.isStarred }
                    .sortedWith(
                        compareByDescending<Album> { it.starredAtEpochMs ?: 0L }
                            .thenBy { it.title.lowercase() },
                    )

                appendEntries(AlbumListType.NEWEST, defaultFilterKey, newest)
                appendEntries(AlbumListType.RECENT, defaultFilterKey, newest)
                appendEntries(AlbumListType.FREQUENT, defaultFilterKey, frequent)
                appendEntries(AlbumListType.ALPHABETICAL_BY_NAME, defaultFilterKey, alphabetical)
                appendEntries(AlbumListType.RANDOM, defaultFilterKey, randomized)
                if (starred.isNotEmpty()) {
                    appendEntries(AlbumListType.STARRED, defaultFilterKey, starred)
                }

                val songGenresByAlbumId = mergedSongs
                    .filter { !it.albumId.isNullOrBlank() }
                    .groupBy { it.albumId!! }
                    .mapValues { (_, albumSongs) ->
                        albumSongs.flatMap { it.genres }.map { it.trim().lowercase() }.toSet()
                    }
                val distinctGenreNames = buildSet {
                    genres.forEach { g -> g.name.trim().takeIf { it.isNotEmpty() }?.let(::add) }
                    mergedAlbums.forEach { a -> a.genres.forEach { g -> g.trim().takeIf { it.isNotEmpty() }?.let(::add) } }
                }
                for (genreName in distinctGenreNames) {
                    val needle = genreName.lowercase()
                    val genreAlbums = alphabetical.filter { album ->
                        album.genres.any { it.trim().lowercase() == needle } ||
                            songGenresByAlbumId[album.id]?.contains(needle) == true
                    }
                    if (genreAlbums.isNotEmpty()) {
                        appendEntries(
                            listType = AlbumListType.BY_GENRE,
                            filterKey = AlbumRemoteMediator.buildFilterKey(
                                genre = genreName,
                                musicFolderId = null,
                            ),
                            ordered = genreAlbums,
                        )
                    }
                }

                if (entries.isNotEmpty()) {
                    entries.chunked(SQLITE_SAFE_IN_CLAUSE_LIMIT).forEach { chunk ->
                        albumDao.upsertListEntries(chunk)
                    }
                }
            }
        }
    }

    override suspend fun loadLocalAlbums(
        serverId: ServerId,
        listType: AlbumListType,
        limit: Int,
    ): ImmutableList<Album> {
        if (limit <= 0) return persistentListOf()
        val defaultFilterKey = AlbumRemoteMediator.buildFilterKey(
            genre = null,
            musicFolderId = null,
        )
        return albumDao.getAlbumsForList(
            serverId = serverId.value,
            listType = listType.name,
            filterKey = defaultFilterKey,
            limit = limit,
        ).map { it.toDomain() }.toImmutableList()
    }

    internal suspend fun searchOfflineLocal(
        serverId: ServerId,
        rawQuery: String,
        musicFolderId: String? = null,
    ): SearchResults {
        val ftsQuery = FtsQuerySanitizer.toFtsMatchQuery(rawQuery)
        val likePattern = FtsQuerySanitizer.toLikePattern(rawQuery)
        val needsLikeAugmentation = ftsQuery == null || FtsQuerySanitizer.containsCjk(rawQuery)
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
        database.withTransaction {
            if (results.artists.isNotEmpty()) {
                artistDao.upsertArtists(results.artists.map { it.toEntity() })
            }
            if (results.albums.isNotEmpty()) {
                persistAlbums(serverId = serverId, albums = results.albums, preserveMissingCopyright = true)
            }
            if (results.songs.isNotEmpty()) {
                persistSongs(serverId = serverId, songs = results.songs)
            }
        }
    }

    private suspend fun persistAlbums(
        serverId: ServerId,
        albums: List<Album>,
        preserveMissingCopyright: Boolean = false,
    ) {
        if (albums.isEmpty()) return
        albumDao.upsertAlbumsWithRefs(
            serverId = serverId.value,
            albums = albums.map { it.toEntity() },
            artistRefs = albums.flatMap { it.toArtistCrossRefs() },
            preserveMissingCopyright = preserveMissingCopyright,
        )
    }

    private suspend fun persistSongs(serverId: ServerId, songs: List<Song>) = songDao.persistSongs(serverId, songs)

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

    private inline fun <T> runSuspendCatching(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private companion object {
        const val PREFETCH_DISTANCE = 15
        const val SEARCH_ARTIST_LIMIT = 20
        const val SEARCH_ALBUM_LIMIT = 20
        const val SEARCH_SONG_LIMIT = 50
        const val SQLITE_SAFE_IN_CLAUSE_LIMIT = 500
    }
}
