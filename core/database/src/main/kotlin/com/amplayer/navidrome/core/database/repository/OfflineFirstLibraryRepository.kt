package com.amplayer.navidrome.core.database.repository

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import androidx.room.withTransaction
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.LibraryDirectorySection
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.LocalCatalogCounts
import com.amplayer.navidrome.core.database.LocalCatalogRoot
import com.amplayer.navidrome.core.database.LocalRootCatalog
import com.amplayer.navidrome.core.database.LocalRootPlaylist
import com.amplayer.navidrome.core.database.LocalRootSnapshotStatus
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.PlaylistAddResult
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.database.isDevicePlaylistId
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.database.mapper.toGenreCrossRefs
import com.amplayer.navidrome.core.database.recommendations.DailyRecommendationStore
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.LibraryTechFilter
import com.amplayer.navidrome.core.model.LocalDirectoryListing
import com.amplayer.navidrome.core.model.LocalTechFacets
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.PluginPayloadSanitizer
import com.amplayer.navidrome.core.model.SearchResults
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncScope
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginRandomSongsRequest
import com.amplayer.navidrome.core.source.SourceRegistry
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OfflineFirstLibraryRepository internal constructor(
    private val database: AmPlayerDatabase,
    private val sourceRegistry: SourceRegistry?,
    private val servers: Flow<ImmutableList<ServerConfig>>,
    private val otherCacheRepository: OtherCacheRepository = RoomOtherCacheRepository(database),
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit = { block ->
        database.withTransaction { block() }
    },
    private val nowMsProvider: () -> Long = System::currentTimeMillis,
) : LibraryRepository {
    @Inject
    constructor(
        database: AmPlayerDatabase,
        sourceRegistry: SourceRegistry,
        serverRepository: ServerRepository,
        otherCacheRepository: OtherCacheRepository,
    ) : this(
        database = database,
        sourceRegistry = sourceRegistry,
        servers = serverRepository.servers,
        otherCacheRepository = otherCacheRepository,
    )

    internal fun supportsCatalogMirror(serverId: ServerId): Boolean =
        serverId.isLocalFolderId || sourceRegistry?.capabilitiesFor(serverId)?.supportsFullCatalogSync == true

    internal fun canMirrorRemoteCatalog(serverId: ServerId): Boolean =
        !serverId.isLocalFolderId && sourceRegistry?.capabilitiesFor(serverId)?.supportsFullCatalogSync == true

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
    private val ledgerDao = database.cacheFreshnessLedgerDao()
    private val userOffsetDao = database.songLyricsUserOffsetDao()
    private val remoteTrackProbeDao = database.remoteTrackProbeDao()
    private val localFolderBrowseDao = database.localFolderBrowseDao()

    private val catalogResetGenerations = ConcurrentHashMap<ServerId, AtomicLong>()
    private val catalogFullSyncRunner = CatalogFullSyncRunner(
        remoteKeyDao = remoteKeyDao,
        catalogGeneration = ::catalogGeneration,
        runInTransaction = runInTransaction,
        nowMsProvider = nowMsProvider,
    )
    private val recommendations = DailyRecommendationStore(database)
    private val playlistStore = RoomPlaylistStore(database)
    private val playlistAuthorization = PlaylistAuthorization(servers, ::canMirrorRemoteCatalog) { null }
    private val recommendationSignalSync = RecommendationSignalSyncDelegate(
        database = database, sourceRegistry = sourceRegistry, canMirrorRemoteCatalog = ::canMirrorRemoteCatalog,
        catalogGeneration = ::catalogGeneration, runInTransaction = runInTransaction, nowMsProvider = nowMsProvider,
        persistAlbums = ::persistAlbums, persistSongs = ::persistSongs,
    )
    private val localFolderCatalogStore = LocalFolderCatalogStore(
        database = database, persistAlbums = ::persistAlbums, persistSongs = ::persistSongs,
    )
    private val offlineCatalogSearch = OfflineCatalogSearchDelegate(
        database = database, searchDao = searchDao, artistDao = artistDao, sourceRegistry = sourceRegistry,
        canMirrorRemoteCatalog = ::canMirrorRemoteCatalog, otherCacheRepository = otherCacheRepository,
        catalogGeneration = ::catalogGeneration, persistAlbums = ::persistAlbums, persistSongs = ::persistSongs,
        persistRecommendationMembership = recommendationSignalSync::persistRecommendationMembership,
    )
    private val starredCoordinator = StarredReconciliationCoordinator(
        songDao = songDao, albumDao = albumDao, artistDao = artistDao, syncMutationDao = syncMutationDao,
        sourceRegistry = sourceRegistry, canMirrorRemoteCatalog = ::canMirrorRemoteCatalog,
        otherCacheRepository = otherCacheRepository, effectiveFolder = ::effectiveFolder,
        catalogGeneration = ::catalogGeneration, runInTransaction = runInTransaction,
        persistAlbums = ::persistAlbums, persistSongs = ::persistSongs,
        persistRecommendationMembership = recommendationSignalSync::persistRecommendationMembership,
    )
    private val remoteCatalogSync = RemoteCatalogSyncDelegate(
        database = database, albumDao = albumDao, songDao = songDao, artistDao = artistDao, genreDao = genreDao,
        musicFolderDao = musicFolderDao, ledgerDao = ledgerDao, sourceRegistry = sourceRegistry,
        canMirrorRemoteCatalog = ::canMirrorRemoteCatalog, otherCacheRepository = otherCacheRepository,
        effectiveFolder = ::effectiveFolder, catalogGeneration = ::catalogGeneration,
        runInTransaction = runInTransaction, persistAlbums = ::persistAlbums, persistSongs = ::persistSongs,
        persistRecommendationMembership = recommendationSignalSync::persistRecommendationMembership,
    )
    private val onlinePlaylistSync = OnlinePlaylistSync(
        loadPlaylists = { id ->
            requireSourceRegistry(id).syncCatalogPage(id, CatalogSyncPageRequest(scope = CatalogSyncScope.PLAYLISTS)).getOrThrow().playlists
        },
        loadPlaylist = { id, playlistId ->
            requireSourceRegistry(id).getPlaylistDetail(id, Playlist(id = playlistId, serverId = id, name = playlistId), page = 1)
                .getOrThrow().toPlaylistWithSongs()
        },
        createPlaylist = { id, name, songIds ->
            val registry = requireSourceRegistry(id)
            val created = registry.createPlaylist(
                id, PluginPlaylistCreateRequest(title = name, isPrivate = true, initialSongs = songIds.map { Song(id = it, serverId = id, title = it, displayArtist = "") }),
            ).getOrThrow()
            registry.getPlaylistDetail(id, created, page = 1).getOrNull()?.toPlaylistWithSongs() ?: PlaylistWithSongs(created)
        },
        appendMissingSongs = { id, playlistId, songIds ->
            val registry = requireSourceRegistry(id)
            val current = registry.getPlaylistDetail(id, Playlist(id = playlistId, serverId = id, name = playlistId), page = 1)
                .getOrThrow().toPlaylistWithSongs()
            val existingIds = current.songs.mapTo(HashSet()) { it.id }
            val missing = songIds.filter(existingIds::add)
            if (missing.isNotEmpty()) {
                registry.addSongsToPlaylist(id, current.playlist, missing.map { Song(id = it, serverId = id, title = it, displayArtist = "") }).getOrThrow()
            }
            PlaylistAppendSnapshot(current, missing)
        },
        removePlaylistSongIndex = { id, playlistId, songIndex ->
            requireSourceRegistry(id).removeSongsFromPlaylist(
                id, Playlist(id = playlistId, serverId = id, name = playlistId), emptyList(), listOf(songIndex),
            ).getOrThrow()
        },
        removePlaylistSongIndexes = { id, playlistId, songIndexes ->
            requireSourceRegistry(id).removeSongsFromPlaylist(
                id, Playlist(id = playlistId, serverId = id, name = playlistId), emptyList(), songIndexes,
            ).getOrThrow()
        },
        replaceList = { serverId, playlists ->
            commitRemotePlaylistList(serverId, playlists, expectedGeneration = null, expectedCatalogGeneration = null)
        },
        replaceDetail = { detail ->
            commitRemotePlaylistDetail(detail, expectedGeneration = null, expectedCatalogGeneration = null)
        },
        currentGeneration = otherCacheRepository::currentGeneration,
        currentCatalogGeneration = ::catalogGeneration,
        commitListWithGeneration = { serverId, playlists, startGen, startCatalogGen ->
            commitRemotePlaylistList(serverId, playlists, startGen, startCatalogGen)
        },
        commitDetailWithGeneration = { detail, startGen, startCatalogGen ->
            commitRemotePlaylistDetail(detail, startGen, startCatalogGen)
        },
        canSyncRemote = ::canMirrorRemoteCatalog,
    )

    private fun requireSourceRegistry(serverId: ServerId): SourceRegistry =
        checkNotNull(sourceRegistry) { "SourceRegistry unavailable for ${serverId.value}" }

    private suspend fun commitRemotePlaylistList(
        serverId: ServerId,
        playlists: List<Playlist>,
        expectedGeneration: Long?,
        expectedCatalogGeneration: Long?,
    ) {
        database.withTransaction {
            if (expectedGeneration != null && otherCacheRepository.currentGeneration() != expectedGeneration) {
                return@withTransaction
            }
            if (expectedCatalogGeneration != null && catalogGeneration(serverId) != expectedCatalogGeneration) {
                return@withTransaction
            }
            playlistDao.replaceRemotePlaylistList(serverId, playlists)
            otherCacheRepository.markValidated(
                serverId = serverId,
                kind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
                resourceId = RemoteCatalogSyncDelegate.DIRECTORY_PLAYLISTS_RESOURCE_ID,
                completeness = if (playlists.isEmpty()) CacheCompleteness.EMPTY_CONFIRMED else CacheCompleteness.FULL,
                expectedGeneration = expectedGeneration,
            )
        }
    }

    private suspend fun commitRemotePlaylistDetail(
        detail: PlaylistWithSongs,
        expectedGeneration: Long?,
        expectedCatalogGeneration: Long?,
    ) {
        database.withTransaction {
            if (expectedGeneration != null && otherCacheRepository.currentGeneration() != expectedGeneration) {
                return@withTransaction
            }
            if (expectedCatalogGeneration != null &&
                catalogGeneration(detail.playlist.serverId) != expectedCatalogGeneration
            ) {
                return@withTransaction
            }
            playlistStore.replaceRemoteDetailInTx(detail)
            otherCacheRepository.markValidated(
                serverId = detail.playlist.serverId,
                kind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
                resourceId = detail.playlist.id,
                completeness = if (detail.songs.isEmpty()) CacheCompleteness.EMPTY_CONFIRMED else CacheCompleteness.FULL,
                expectedGeneration = expectedGeneration,
            )
        }
    }

    override suspend fun loadNewestAlbumsForHome(
        serverId: ServerId,
        musicFolderId: String?,
        limit: Int,
    ): Result<ImmutableList<Album>> = remoteCatalogSync.loadNewestAlbumsForHome(serverId, musicFolderId, limit)

    override suspend fun loadCachedHomeAlbums(
        serverId: ServerId,
        type: AlbumListType,
        musicFolderId: String?,
        limit: Int,
    ): ImmutableList<Album> = remoteCatalogSync.loadCachedHomeAlbums(serverId, type, musicFolderId, limit)

    override suspend fun loadHomeAlbumsIfStale(
        serverId: ServerId,
        type: AlbumListType,
        musicFolderId: String?,
        limit: Int,
        force: Boolean,
    ): Result<ImmutableList<Album>> = remoteCatalogSync.loadHomeAlbumsIfStale(serverId, type, musicFolderId, limit, force)

    override suspend fun refreshDirectoryIfStale(
        serverId: ServerId,
        section: LibraryDirectorySection,
        musicFolderId: String?,
    ): Result<Unit> = remoteCatalogSync.refreshDirectoryIfStale(
        serverId = serverId,
        section = section,
        musicFolderId = musicFolderId,
        executeRefresh = ::executeDirectorySectionRefresh,
    )

    private suspend fun executeDirectorySectionRefresh(
        serverId: ServerId,
        section: LibraryDirectorySection,
        musicFolderId: String?,
    ): Result<Unit> = super<LibraryRepository>.refreshDirectoryIfStale(serverId, section, musicFolderId)

    private suspend fun effectiveFolder(serverId: ServerId, requested: String?): String? =
        (requested ?: servers.first().firstOrNull { it.id == serverId }?.musicFolderId)?.takeIf { it.isNotBlank() }

    override fun pagedAlbums(
        serverId: ServerId,
        type: AlbumListType,
        genre: String?,
        musicFolderId: String?,
    ): Flow<PagingData<Album>> = remoteCatalogSync.pagedAlbums(serverId, type, genre, musicFolderId)

    override fun pagedAlbumsByReleaseYear(
        serverId: ServerId,
        descending: Boolean,
        musicFolderId: String?,
    ): Flow<PagingData<Album>> = remoteCatalogSync.pagedAlbumsByReleaseYear(serverId, descending, musicFolderId)

    override fun observeAlbumDetail(
        serverId: ServerId,
        albumId: String,
    ): Flow<AlbumWithSongs?> = remoteCatalogSync.observeAlbumDetail(serverId, albumId)

    override suspend fun getAlbumDetail(
        serverId: ServerId,
        albumId: String,
    ): AlbumWithSongs? = remoteCatalogSync.getAlbumDetail(serverId, albumId)

    override suspend fun isAlbumDetailFresh(
        serverId: ServerId,
        albumId: String,
    ): Boolean = remoteCatalogSync.isAlbumDetailFresh(serverId, albumId)

    override suspend fun refreshAlbumDetail(
        serverId: ServerId,
        albumId: String,
    ): Result<AlbumWithSongs> = remoteCatalogSync.refreshAlbumDetail(serverId, albumId)

    override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> =
        remoteCatalogSync.observeArtists(serverId)

    override suspend fun refreshArtists(
        serverId: ServerId,
        musicFolderId: String?,
    ): Result<Unit> = remoteCatalogSync.refreshArtists(serverId, musicFolderId)

    override fun observeArtistDetail(
        serverId: ServerId,
        artistId: String,
    ): Flow<ArtistWithAlbums?> = remoteCatalogSync.observeArtistDetail(serverId, artistId)

    override suspend fun getArtistDetail(
        serverId: ServerId,
        artistId: String,
    ): ArtistWithAlbums? = remoteCatalogSync.getArtistDetail(serverId, artistId)

    override suspend fun isArtistDetailFresh(
        serverId: ServerId,
        artistId: String,
    ): Boolean = remoteCatalogSync.isArtistDetailFresh(serverId, artistId)

    override suspend fun refreshArtistDetail(
        serverId: ServerId,
        artistId: String,
    ): Result<ArtistWithAlbums> = remoteCatalogSync.refreshArtistDetail(serverId, artistId)

    override fun observeAppearsOnAlbumsByArtist(
        serverId: ServerId,
        artistId: String,
    ): Flow<ImmutableList<Album>> {
        if (artistId.isBlank()) return flowOf(persistentListOf())
        return albumDao.observeAppearsOnAlbumsByArtist(serverId = serverId.value, artistId = artistId)
            .distinctUntilChanged()
            .map { relations -> relations.map { it.toDomain() }.toImmutableList() }
    }

    override suspend fun getTopSongsByArtist(
        serverId: ServerId,
        artistId: String,
        limit: Int,
    ): ImmutableList<Song> {
        if (artistId.isBlank() || limit <= 0) return persistentListOf()
        return songDao.getTopSongsByArtist(
            serverId = serverId.value,
            artistId = artistId,
            limit = limit,
        ).map { it.toDomain() }.toImmutableList()
    }

    override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> =
        playlistDao.observePlaylists(serverId.value)
            .distinctUntilChanged()
            .map { entities ->
                entities.map { it.toDomain() }.toImmutableList()
            }

    override fun observeWritablePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> =
        playlistAuthorization.observeWritablePlaylists(serverId, observePlaylists(serverId))
            .map { it.toImmutableList() }

    override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> = runSuspendCatching {
        if (canMirrorRemoteCatalog(serverId) && sourceRegistry != null) onlinePlaylistSync.refreshList(serverId)
    }

    override fun observePlaylistDetail(
        serverId: ServerId,
        playlistId: String,
    ): Flow<PlaylistWithSongs?> = playlistStore.observeDetail(serverId, playlistId)

    override suspend fun getPlaylistDetail(
        serverId: ServerId,
        playlistId: String,
    ): PlaylistWithSongs? = playlistStore.getDetail(serverId, playlistId)

    override suspend fun isPlaylistDetailFresh(
        serverId: ServerId,
        playlistId: String,
    ): Boolean {
        if (!canMirrorRemoteCatalog(serverId) || playlistId.isDevicePlaylistId()) return true
        val fresh = otherCacheRepository.isFresh(
            serverId = serverId,
            kind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
            resourceId = playlistId,
        )
        if (fresh) {
            otherCacheRepository.touchAccessed(
                serverId = serverId,
                kind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
                resourceId = playlistId,
            )
        }
        return fresh
    }

    override suspend fun refreshPlaylistDetail(
        serverId: ServerId,
        playlistId: String,
    ): Result<PlaylistWithSongs> = runSuspendCatching {
        if (!canMirrorRemoteCatalog(serverId) || sourceRegistry == null || playlistId.isDevicePlaylistId()) {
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

    override suspend fun removeSongFromOnlinePlaylist(
        serverId: ServerId,
        playlistId: String,
        songId: String,
        songIndex: Int,
    ): Result<Boolean> = runSuspendCatching {
        onlinePlaylistSync.remove(serverId, playlistId, songId, songIndex)
    }

    override suspend fun removeSongsFromOnlinePlaylist(
        serverId: ServerId,
        playlistId: String,
        songIds: List<String>,
    ): Result<Int> = runSuspendCatching {
        onlinePlaylistSync.removeSongs(serverId, playlistId, songIds)
    }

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

    override suspend fun removeSongFromDevicePlaylist(
        serverId: ServerId,
        playlistId: String,
        songId: String,
        songIndex: Int,
    ): Result<Boolean> = runSuspendCatching {
        playlistStore.removeFromDevice(serverId, playlistId, songId, songIndex)
    }

    override suspend fun removeSongsFromDevicePlaylist(
        serverId: ServerId,
        playlistId: String,
        songIds: List<String>,
    ): Result<Int> = runSuspendCatching {
        playlistStore.removeSongsFromDevice(serverId, playlistId, songIds)
    }

    override suspend fun getPlaylistIdsContainingAllSongs(
        serverId: ServerId,
        songIds: List<String>,
    ): Set<String> = playlistStore.getPlaylistIdsContainingAllSongs(serverId, songIds)

    override suspend fun getCachedPlaylistSongCounts(
        serverId: ServerId,
        playlistIds: List<String>,
    ): Map<String, Int> = playlistStore.getCachedPlaylistSongCounts(serverId, playlistIds)

    override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> =
        remoteCatalogSync.observeGenres(serverId)

    override suspend fun refreshGenres(serverId: ServerId): Result<Unit> =
        remoteCatalogSync.refreshGenres(serverId)

    override fun observeStarred(serverId: ServerId): Flow<StarredItems> =
        starredCoordinator.observeStarred(serverId)

    override fun observeStarredSongs(serverId: ServerId): Flow<ImmutableList<Song>> =
        starredCoordinator.observeStarredSongs(serverId)

    override fun observeStarredAlbums(serverId: ServerId): Flow<ImmutableList<Album>> =
        starredCoordinator.observeStarredAlbums(serverId)

    override fun observeStarredArtists(serverId: ServerId): Flow<ImmutableList<Artist>> =
        starredCoordinator.observeStarredArtists(serverId)

    override suspend fun refreshStarred(
        serverId: ServerId,
        musicFolderId: String?,
    ): Result<Unit> = starredCoordinator.refreshStarred(serverId, musicFolderId)

    override suspend fun reconcileStarred(
        serverId: ServerId,
        musicFolderId: String?,
        afterQueueDrain: Boolean,
    ): Result<Unit> = starredCoordinator.reconcileStarred(serverId, musicFolderId, afterQueueDrain)

    override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> =
        remoteCatalogSync.observeMusicFolders(serverId)

    override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> =
        remoteCatalogSync.refreshMusicFolders(serverId)

    override fun search(
        serverId: ServerId,
        queryFlow: Flow<String>,
        offlineOnly: Boolean,
        musicFolderId: String?,
    ): Flow<SearchUiResult> = offlineCatalogSearch.search(serverId, queryFlow, offlineOnly, musicFolderId)

    override fun invalidateSearch(serverId: ServerId) = offlineCatalogSearch.invalidateSearch(serverId)

    override suspend fun clearServerData(serverId: ServerId) {
        bumpCatalogGeneration(serverId)
        offlineCatalogSearch.invalidateSearch(serverId)
        remoteCatalogSync.invalidate(serverId)
        starredCoordinator.invalidate(serverId)
        recommendationSignalSync.invalidate(serverId)
        if (canMirrorRemoteCatalog(serverId)) {
            onlinePlaylistSync.withServerLock(serverId) { clearServerDataInRoom(serverId) }
        } else {
            clearServerDataInRoom(serverId)
        }
    }

    override suspend fun rebuildServerCatalogIndex(serverId: ServerId): Result<Unit> = runSuspendCatching {
        if (!canMirrorRemoteCatalog(serverId)) return@runSuspendCatching
        bumpCatalogGeneration(serverId)
        offlineCatalogSearch.invalidateSearch(serverId)
        remoteCatalogSync.invalidate(serverId)
        starredCoordinator.invalidate(serverId)
        recommendationSignalSync.invalidate(serverId)
        onlinePlaylistSync.withServerLock(serverId) {
            val srv = serverId.value
            runInTransaction {
                recommendations.invalidateCatalogInTransaction(serverId)
                ledgerDao.deleteRemote(srv)
                ledgerDao.deleteRemoteKeys(srv)
                ledgerDao.deleteRemoteAlbumListEntries(srv)
                ledgerDao.deleteRemoteGenres(srv)
                ledgerDao.deleteRemoteMusicFolders(srv)
                ledgerDao.deleteRemoteNonDevicePlaylists(srv)
                ledgerDao.deleteUnprotectedRemoteSongs(srv)
                ledgerDao.deleteUnprotectedRemoteAlbums(srv)
                ledgerDao.deleteUnprotectedRemoteArtists(srv)
            }
        }
    }

    override suspend fun localRootStatuses(
        serverId: ServerId,
        roots: List<LocalCatalogRoot>,
    ): List<LocalRootSnapshotStatus> = localFolderCatalogStore.localRootStatuses(serverId, roots)

    override suspend fun markLocalRootPendingReconnect(serverId: ServerId, root: LocalCatalogRoot) =
        localFolderCatalogStore.markLocalRootPendingReconnect(serverId, root)

    override suspend fun publishLocalRoot(
        serverId: ServerId,
        root: LocalCatalogRoot,
        roots: List<LocalCatalogRoot>,
        catalog: LocalRootCatalog,
    ): Map<String, String> = localFolderCatalogStore.publishLocalRoot(serverId, root, roots, catalog)

    override suspend fun refreshLocalRootPlaylistLinks(
        serverId: ServerId,
        root: LocalCatalogRoot,
        playlists: List<LocalRootPlaylist>,
    ) = localFolderCatalogStore.refreshLocalRootPlaylistLinks(serverId, root, playlists)

    override suspend fun reconcileLocalRoots(
        serverId: ServerId,
        roots: List<LocalCatalogRoot>,
    ): Boolean = localFolderCatalogStore.reconcileLocalRoots(serverId, roots)

    override suspend fun localCatalogCounts(serverId: ServerId): LocalCatalogCounts =
        localFolderCatalogStore.localCatalogCounts(serverId)

    private suspend fun clearServerDataInRoom(serverId: ServerId) {
        val id = serverId.value
        runInTransaction {
            recommendations.deleteSourceInTransaction(serverId)
            playbackPersistenceDao.deleteQueueItemsByServer(id)
            localFolderBrowseDao.deleteNodesByServer(id)
            database.localRootDao().deleteEntries(id)
            database.localRootDao().deleteSnapshots(id)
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
            userOffsetDao.deleteByServer(id)
            ledgerDao.deleteByServer(id)
            remoteTrackProbeDao.deleteByServer(id)
        }
    }

    override suspend fun replaceLocalFolderLibrary(
        serverId: ServerId,
        songs: List<Song>,
        albums: List<Album>,
        artists: List<Artist>,
        genres: List<Genre>,
        playlists: List<PlaylistWithSongs>,
    ) = localFolderCatalogStore.replaceLocalFolderLibrary(serverId, songs, albums, artists, genres, playlists)

    override suspend fun loadLocalAlbums(
        serverId: ServerId,
        listType: AlbumListType,
        limit: Int,
    ): ImmutableList<Album> = localFolderCatalogStore.loadLocalAlbums(serverId, listType, limit)

    override fun observeLocalDirectoryListing(
        serverId: ServerId,
        rootId: String?,
        relativePath: String,
    ): Flow<LocalDirectoryListing> = localFolderCatalogStore.observeLocalDirectoryListing(serverId, rootId, relativePath)

    override suspend fun getLocalDirectorySongsRecursive(
        serverId: ServerId,
        rootId: String?,
        relativePath: String,
    ): ImmutableList<Song> = localFolderCatalogStore.getLocalDirectorySongsRecursive(serverId, rootId, relativePath)

    override suspend fun findSongDirectoryLocation(
        serverId: ServerId,
        songId: String,
    ): Pair<String, String>? = localFolderCatalogStore.findSongDirectoryLocation(serverId, songId)

    override fun observeLocalSongsFiltered(
        serverId: ServerId,
        filter: LibraryTechFilter,
    ): Flow<ImmutableList<Song>> = localFolderCatalogStore.observeLocalSongsFiltered(serverId, filter)

    override fun observeAvailableLocalTechFacets(
        serverId: ServerId,
    ): Flow<LocalTechFacets> = localFolderCatalogStore.observeAvailableLocalTechFacets(serverId)

    override fun observeAllSongs(
        serverId: ServerId,
        sortOrder: LibrarySongSortOrder,
    ): Flow<ImmutableList<Song>> {
        val srv = serverId.value
        val source = when (sortOrder) {
            LibrarySongSortOrder.TITLE_ASC -> songDao.observeAllSongsByTitle(srv)
            LibrarySongSortOrder.ARTIST_ASC -> songDao.observeAllSongsByArtist(srv)
            LibrarySongSortOrder.RECENTLY_ADDED -> songDao.observeAllSongsByRecentlyAdded(srv)
            LibrarySongSortOrder.RELEASE_YEAR_DESC -> songDao.observeAllSongsByReleaseYear(srv)
            LibrarySongSortOrder.DURATION_DESC -> songDao.observeAllSongsByDuration(srv)
        }
        return source
            .distinctUntilChanged()
            .map { relations -> relations.map { it.toDomain() }.toImmutableList() }
    }

    override fun pagedAllSongs(
        serverId: ServerId,
        sortOrder: LibrarySongSortOrder,
    ): Flow<PagingData<Song>> {
        val srv = serverId.value
        return Pager(
            config = PagingConfig(
                pageSize = 60,
                prefetchDistance = REPOSITORY_PREFETCH_DISTANCE,
                enablePlaceholders = true,
                maxSize = 360,
                jumpThreshold = 180,
            ),
            pagingSourceFactory = {
                when (sortOrder) {
                    LibrarySongSortOrder.TITLE_ASC -> songDao.pagingSourceAllSongsByTitle(srv)
                    LibrarySongSortOrder.ARTIST_ASC -> songDao.pagingSourceAllSongsByArtist(srv)
                    LibrarySongSortOrder.RECENTLY_ADDED -> songDao.pagingSourceAllSongsByRecentlyAdded(srv)
                    LibrarySongSortOrder.RELEASE_YEAR_DESC -> songDao.pagingSourceAllSongsByReleaseYear(srv)
                    LibrarySongSortOrder.DURATION_DESC -> songDao.pagingSourceAllSongsByDuration(srv)
                }
            },
        ).flow.map { pagingData -> pagingData.map { it.toDomain() } }
    }

    override suspend fun findSongIndexOffsetForInitial(
        serverId: ServerId,
        sortOrder: LibrarySongSortOrder,
        initial: String,
    ): Int? {
        val srv = serverId.value
        val countBefore: suspend (String) -> Int = when (sortOrder) {
            LibrarySongSortOrder.TITLE_ASC -> { prefix ->
                songDao.countSongsBeforeTitlePrefix(serverId = srv, prefix = prefix)
            }
            LibrarySongSortOrder.ARTIST_ASC -> { prefix ->
                songDao.countSongsBeforeArtistPrefix(serverId = srv, prefix = prefix)
            }
            else -> return null
        }
        return resolveSongInitialOffset(
            sortOrder = sortOrder,
            initial = initial,
            totalCount = { songDao.countByServer(srv) },
            countBeforePrefix = countBefore,
        )
    }

    override fun observeSongCount(serverId: ServerId): Flow<Int> =
        songDao.observeSongCountByServer(serverId.value).distinctUntilChanged()

    override fun observeArtistCount(serverId: ServerId): Flow<Int> =
        artistDao.observeCountByServer(serverId.value).distinctUntilChanged()

    override fun observePlaylistCount(serverId: ServerId): Flow<Int> =
        playlistDao.observeCountByServer(serverId.value).distinctUntilChanged()

    override fun observeGenreCount(serverId: ServerId): Flow<Int> =
        genreDao.observeCountByServer(serverId.value).distinctUntilChanged()

    override fun observeStarredCount(serverId: ServerId): Flow<Int> =
        starredCoordinator.observeStarredCount(serverId)

    override fun observeMusicFolderCount(serverId: ServerId): Flow<Int> =
        musicFolderDao.observeCountByServer(serverId.value).distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeAlbumCount(serverId: ServerId, musicFolderId: String?): Flow<Int> {
        if (serverId.isLocalFolderId) {
            return albumDao.observeCountByServer(serverId.value, null).distinctUntilChanged()
        }
        if (!canMirrorRemoteCatalog(serverId)) return flowOf(0)
        val folder = musicFolderId?.takeIf { it.isNotBlank() }.orEmpty()
        return remoteKeyDao.observeKey(
            serverId = serverId.value,
            listType = FULL_ALBUM_SYNC_LIST_TYPE,
            filterKey = folder,
        )
            .map { it?.endOfPaginationReached == true }
            .distinctUntilChanged()
            .flatMapLatest { isComplete ->
                if (isComplete) {
                    albumDao.observeCountByServer(serverId.value, folder.ifBlank { null })
                } else {
                    flowOf(0)
                }
            }
            .distinctUntilChanged()
    }

    override suspend fun refreshAllSongs(
        serverId: ServerId,
        musicFolderId: String?,
        maxSongs: Int,
        resetProgress: Boolean,
    ): Result<Int> = runSuspendCatching {
        if (!canMirrorRemoteCatalog(serverId) || sourceRegistry == null) {
            return@runSuspendCatching if (serverId.isLocalFolderId) songDao.countByServer(serverId.value) else 0
        }
        val folder = effectiveFolder(serverId, musicFolderId)
        val registry = sourceRegistry
        val fallbackLoader: (suspend (Int) -> FallbackPage)? =
            if (registry.capabilitiesFor(serverId)?.supportsRandomSongs == true) {
                { limit ->
                    val fallback = registry.getRandomSongs(
                        serverId, PluginRandomSongsRequest(size = limit, musicFolderId = folder),
                    ).getOrThrow()
                    check(fallback.all { it.serverId == serverId }) { "Fallback random songs belong to a different server" }
                    FallbackPage(fallback.size) {
                        if (fallback.isNotEmpty()) {
                            persistSongs(serverId, normalizeSongsFolder(fallback, folder), preserveExistingMetadata = true)
                            recommendationSignalSync.persistRecommendationMembership(serverId, fallback)
                        }
                    }
                }
            } else {
                null
            }
        catalogFullSyncRunner.paginatedFullSync(
            serverId = serverId, listType = FULL_SONG_SYNC_LIST_TYPE, filterKey = folder.orEmpty(),
            maxItems = maxSongs, resetProgress = resetProgress,
            countPersisted = { songDao.countByServer(serverId.value) },
            fetchPage = { offset, limit ->
                registry.syncCatalogPage(
                    serverId,
                    CatalogSyncPageRequest(
                        scope = CatalogSyncScope.SONGS, cursor = offset.toString(),
                        limit = limit, musicFolderId = folder, background = true,
                    ),
                ).getOrThrow()
            },
            validatePage = { result ->
                check(
                    result.songs.all { it.serverId == serverId } &&
                        result.albums.all { it.serverId == serverId } &&
                        result.artists.all { it.serverId == serverId },
                ) { "Full search results belong to a different server" }
            },
            extractPageItemIds = { result -> result.songs.map { it.id } },
            persistPageInTx = { result ->
                val batch = result.songs
                val normalizedSongs = normalizeSongsFolder(batch, folder)
                val normalizedAlbums = normalizeAlbumsFolder(result.albums.distinctBy { it.id }, folder)
                if (result.artists.isNotEmpty()) artistDao.upsertArtists(result.artists.map { it.toEntity() })
                if (normalizedAlbums.isNotEmpty()) persistAlbums(serverId, normalizedAlbums, preserveMissingCopyright = true)
                persistSongs(serverId, normalizedSongs, preserveExistingMetadata = true)
                recommendationSignalSync.persistRecommendationMembership(serverId, batch)
            },
            onFirstPageFallback = fallbackLoader,
        )
    }

    override suspend fun refreshAllAlbums(
        serverId: ServerId,
        musicFolderId: String?,
        maxAlbums: Int,
    ): Result<Int> = runSuspendCatching {
        if (!canMirrorRemoteCatalog(serverId) || sourceRegistry == null) {
            return@runSuspendCatching if (serverId.isLocalFolderId) albumDao.countByServer(serverId.value) else 0
        }
        val folder = effectiveFolder(serverId, musicFolderId)
        catalogFullSyncRunner.paginatedFullSync(
            serverId = serverId, listType = FULL_ALBUM_SYNC_LIST_TYPE, filterKey = folder.orEmpty(),
            maxItems = maxAlbums, countPersisted = { albumDao.countByServer(serverId.value) },
            fetchPage = { offset, limit ->
                sourceRegistry.syncCatalogPage(
                    serverId,
                    CatalogSyncPageRequest(
                        scope = CatalogSyncScope.ALBUM_LIST, cursor = offset.toString(), limit = limit,
                        musicFolderId = folder, albumListType = AlbumListType.ALPHABETICAL_BY_NAME, background = true,
                    ),
                ).getOrThrow().albums
            },
            validatePage = { batch ->
                check(batch.all { it.serverId == serverId }) { "Full album results belong to a different server" }
            },
            extractPageItemIds = { batch -> batch.map { it.id } },
            persistPageInTx = { batch ->
                persistAlbums(serverId, normalizeAlbumsFolder(batch.distinctBy { it.id }, folder), preserveMissingCopyright = true)
            },
        )
    }

    private fun catalogGeneration(serverId: ServerId): Long =
        catalogResetGenerations[serverId]?.get() ?: 0L

    private fun bumpCatalogGeneration(serverId: ServerId): Long =
        catalogResetGenerations.computeIfAbsent(serverId) { AtomicLong(0L) }.incrementAndGet()

    internal suspend fun searchOfflineLocal(
        serverId: ServerId,
        rawQuery: String,
        musicFolderId: String? = null,
        allowLikeFallback: Boolean = true,
    ): SearchResults = offlineCatalogSearch.searchOfflineLocal(
        serverId = serverId,
        rawQuery = rawQuery,
        musicFolderId = musicFolderId,
        allowLikeFallback = allowLikeFallback,
    )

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

    private suspend fun persistSongs(
        serverId: ServerId,
        songs: List<Song>,
        preserveExistingMetadata: Boolean = false,
    ) = songDao.persistSongs(serverId, songs, preserveExistingMetadata = preserveExistingMetadata)

    override suspend fun refreshRecommendationServerSignals(
        serverId: ServerId,
        force: Boolean,
    ): Int = recommendationSignalSync.refreshRecommendationServerSignals(serverId, force)

    override suspend fun ensureSongStubs(songs: List<Song>) {
        if (songs.isEmpty()) return
        val groupedByServer = songs.groupBy { it.serverId }
        database.withTransaction {
            groupedByServer.forEach { (serverId, serverSongs) ->
                val uniqueSongs = serverSongs
                    .distinctBy { it.id }
                    .map { PluginPayloadSanitizer.sanitizePluginSongStub(it) }
                songDao.insertMissingSongsWithRefs(
                    serverId = serverId.value,
                    songs = uniqueSongs.map { it.toEntity(payloadAlreadySanitized = true) },
                    artistRefs = uniqueSongs.flatMap { it.toArtistCrossRefs() },
                    genreRefs = uniqueSongs.flatMap { it.toGenreCrossRefs() },
                )
            }
        }
    }

    override suspend fun getSong(serverId: ServerId, songId: String): Song? {
        if (songId.isBlank()) return null
        return songDao.getSong(serverId = serverId.value, songId = songId)?.toDomain()
    }

    override suspend fun setSongRating(
        serverId: ServerId,
        songId: String,
        rating: Int?,
    ) {
        if (songId.isBlank()) return
        songDao.setSongRating(
            serverId = serverId.value,
            songId = songId,
            rating = normalizeSongUserRating(rating),
        )
    }

    override suspend fun getCachedSongsByAlbumIds(
        serverId: ServerId,
        albumIds: List<String>,
    ): Map<String, ImmutableList<Song>> {
        val uniqueIds = albumIds.filter { it.isNotBlank() }.distinct()
        if (uniqueIds.isEmpty()) return emptyMap()
        val grouped = LinkedHashMap<String, MutableList<Song>>(uniqueIds.size)
        uniqueIds.chunked(SQLITE_SAFE_IN_CLAUSE_LIMIT).forEach { chunk ->
            songDao.getSongsByAlbumIds(serverId = serverId.value, albumIds = chunk).forEach { row ->
                val song = row.toDomain()
                val albumId = song.albumId ?: return@forEach
                grouped.getOrPut(albumId, ::ArrayList).add(song)
            }
        }
        return grouped.mapValues { (_, songs) -> songs.toImmutableList() }
    }

    override suspend fun getCachedSongsByArtist(
        serverId: ServerId,
        artistId: String,
    ): ImmutableList<Song> {
        if (artistId.isBlank()) return persistentListOf()
        return songDao.getSongsByArtist(serverId = serverId.value, artistId = artistId)
            .map { it.toDomain() }
            .toImmutableList()
    }

    override suspend fun getCachedGenreCoverArtIds(
        serverId: ServerId,
        musicFolderId: String?,
    ): Map<String, String> {
        val folder = if (canMirrorRemoteCatalog(serverId)) effectiveFolder(serverId, musicFolderId) else null
        val byGenreRows = albumDao.getByGenreListCoverSamples(
            serverId = serverId.value,
            listType = AlbumListType.BY_GENRE.name,
        )
        val albumGenreRows = albumDao.getAlbumGenreCoverSamples(
            serverId = serverId.value,
            musicFolderId = folder,
        )
        val songGenreRows = songDao.getSongGenreCoverSamples(
            serverId = serverId.value,
            musicFolderId = folder,
        )
        return mergeCachedGenreCoverArtIds(
            expectedFolder = folder,
            byGenreListRows = byGenreRows,
            albumGenreRows = albumGenreRows,
            songGenreRows = songGenreRows,
        )
    }

    override suspend fun fetchRemoteGenreCoverArtId(
        serverId: ServerId,
        genre: String,
        musicFolderId: String?,
    ): String? {
        val trimmedGenre = genre.trim()
        val registry = sourceRegistry ?: return null
        if (!canMirrorRemoteCatalog(serverId) || trimmedGenre.isEmpty()) return null
        val folder = effectiveFolder(serverId, musicFolderId)
        val startCatalogGen = catalogGeneration(serverId)
        val albumCover = runSuspendCatching {
            registry.syncCatalogPage(
                serverId,
                CatalogSyncPageRequest(
                    scope = CatalogSyncScope.ALBUM_LIST, cursor = "0", limit = 1,
                    musicFolderId = folder, albumListType = AlbumListType.BY_GENRE,
                    genre = trimmedGenre, background = true,
                ),
            ).getOrThrow().albums
        }.getOrNull()
            ?.firstOrNull { it.serverId == serverId && !it.coverArtId.isNullOrBlank() }
        if (albumCover != null) {
            val coverArtId = albumCover.coverArtId!!.trim()
            val albumWithGenre = if (albumCover.genres.any { it.trim().equals(trimmedGenre, ignoreCase = true) }) {
                albumCover
            } else {
                albumCover.copy(genres = (albumCover.genres + trimmedGenre).toImmutableList())
            }
            val normalized = normalizeAlbumsFolder(listOf(albumWithGenre), folder)
            runSuspendCatching {
                runInTransaction {
                    if (catalogGeneration(serverId) == startCatalogGen) persistAlbums(serverId, normalized, true)
                }
            }
            return coverArtId
        }
        if (registry.capabilitiesFor(serverId)?.supportsRandomSongs != true) return null
        val songCover = runSuspendCatching {
            registry.getRandomSongs(
                serverId, PluginRandomSongsRequest(size = 1, genre = trimmedGenre, musicFolderId = folder),
            ).getOrThrow()
        }.getOrNull()
            ?.firstOrNull { it.serverId == serverId && !it.coverArtId.isNullOrBlank() }
        return songCover?.coverArtId?.trim()?.takeIf { it.isNotEmpty() }
    }

    override suspend fun getRandomArtists(
        serverId: ServerId,
        limit: Int,
    ): ImmutableList<Artist> {
        if (limit <= 0) return persistentListOf()
        return artistDao.getRandomArtists(serverId = serverId.value, limit = limit)
            .map { it.toDomain() }
            .toImmutableList()
    }

    override suspend fun getRandomSongs(
        serverId: ServerId,
        limit: Int,
    ): ImmutableList<Song> {
        if (limit <= 0) return persistentListOf()
        return songDao.getRandomSongs(serverId = serverId.value, limit = limit)
            .map { it.toDomain() }
            .toImmutableList()
    }

    private companion object {
        const val FULL_SONG_SYNC_LIST_TYPE = "FULL_LIBRARY_SEARCH3_SONGS"
        const val FULL_ALBUM_SYNC_LIST_TYPE = "FULL_LIBRARY_ALBUMS"
    }
}

internal fun normalizeSongUserRating(rating: Int?): Int? = when {
    rating == null || rating <= 0 -> null
    else -> rating.coerceIn(1, 5)
}

internal data class LibraryBrowseScope(val serverId: ServerId, val musicFolderId: String?)

internal const val REPOSITORY_PREFETCH_DISTANCE = 15
internal const val SQLITE_SAFE_IN_CLAUSE_LIMIT = 500

internal fun normalizeSongsFolder(songs: List<Song>, folder: String?): List<Song> =
    if (folder == null) {
        songs
    } else {
        songs.map { song -> if (song.musicFolderId == null) song.copy(musicFolderId = folder) else song }
    }

internal fun normalizeAlbumsFolder(albums: List<Album>, folder: String?): List<Album> =
    if (folder == null) {
        albums
    } else {
        albums.map { album -> if (album.musicFolderId == null) album.copy(musicFolderId = folder) else album }
    }

internal fun parseByGenreFilterKey(filterKey: String): Pair<String, String>? {
    if (!filterKey.startsWith("genre=")) return null
    val markerIdx = filterKey.lastIndexOf("|folder=")
    if (markerIdx < "genre=".length) return null
    val genre = filterKey.substring("genre=".length, markerIdx).trim()
    if (genre.isEmpty()) return null
    val folder = filterKey.substring(markerIdx + "|folder=".length).trim()
    return genre to folder
}

internal fun mergeCachedGenreCoverArtIds(
    expectedFolder: String?,
    byGenreListRows: List<com.amplayer.navidrome.core.database.dao.ByGenreListCoverRow>,
    albumGenreRows: List<com.amplayer.navidrome.core.database.dao.AlbumGenreCoverRow>,
    songGenreRows: List<com.amplayer.navidrome.core.database.dao.SongGenreCoverRow>,
): Map<String, String> {
    val targetFolder = expectedFolder.orEmpty()
    val result = LinkedHashMap<String, String>()
    byGenreListRows.forEach { row ->
        val coverArtId = row.coverArtId.trim()
        if (coverArtId.isEmpty()) return@forEach
        val (genre, folder) = parseByGenreFilterKey(row.filterKey) ?: return@forEach
        if (folder != targetFolder) return@forEach
        val key = genre.lowercase(Locale.ROOT)
        result.putIfAbsent(key, coverArtId)
    }
    albumGenreRows.forEach { row ->
        val coverArtId = row.coverArtId.trim()
        if (coverArtId.isEmpty()) return@forEach
        row.genres.forEach { rawGenre ->
            val key = rawGenre.trim().lowercase(Locale.ROOT)
            if (key.isNotEmpty()) {
                result.putIfAbsent(key, coverArtId)
            }
        }
    }
    songGenreRows.forEach { row ->
        val coverArtId = row.coverArtId.trim()
        val key = row.genreName.trim().lowercase(Locale.ROOT)
        if (key.isNotEmpty() && coverArtId.isNotEmpty()) {
            result.putIfAbsent(key, coverArtId)
        }
    }
    return result
}

/**
 * Pure SQLite `COLLATE NOCASE` initial-letter offset mapper for alphabetical song paging.
 *
 * Under SQLite `COLLATE NOCASE`, ASCII `'A'..'Z'` fold to `'a'..'z'` (`0x61..0x7A`).
 * Digits and ASCII punctuation sort before `'A'`, while `'{'` (`0x7B`) and all non-ASCII UTF-8
 * text (including CJK) sort immediately after `'Z'`.
 */
internal suspend fun resolveSongInitialOffset(
    sortOrder: LibrarySongSortOrder,
    initial: String,
    totalCount: suspend () -> Int,
    countBeforePrefix: suspend (String) -> Int,
): Int? {
    if (sortOrder != LibrarySongSortOrder.TITLE_ASC && sortOrder != LibrarySongSortOrder.ARTIST_ASC) {
        return null
    }
    val total = totalCount()
    if (total <= 0) return null
    val normalized = initial.trim().uppercase(Locale.ROOT)
    val firstChar = normalized.firstOrNull() ?: return null
    val rawOffset = when {
        firstChar in 'A'..'Z' -> countBeforePrefix(firstChar.toString())
        firstChar == '#' -> {
            val afterZ = countBeforePrefix("{")
            if (afterZ < total) {
                afterZ
            } else if (countBeforePrefix("A") > 0) {
                0
            } else {
                total - 1
            }
        }
        else -> return null
    }
    return rawOffset.coerceIn(0, total - 1)
}
