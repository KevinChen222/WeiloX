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
import com.amplayer.navidrome.core.database.LocalCatalogRoot
import com.amplayer.navidrome.core.database.LocalRootCatalog
import com.amplayer.navidrome.core.database.LocalRootPlaylist
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.PlaylistAddResult
import com.amplayer.navidrome.core.database.SCANNED_PLAYLIST_PREFIX
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.database.entity.AlbumListEntryEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationFolderMembershipEntity
import com.amplayer.navidrome.core.database.recommendations.DailyRecommendationStore
import com.amplayer.navidrome.core.database.entity.PlaylistSongCrossRef
import com.amplayer.navidrome.core.database.isDevicePlaylistId
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.database.mapper.toGenreCrossRefs
import com.amplayer.navidrome.core.database.paging.AlbumReleaseYearRemoteMediator
import com.amplayer.navidrome.core.database.paging.AlbumRemoteMediator
import com.amplayer.navidrome.core.database.paging.cacheResourceKind
import com.amplayer.navidrome.core.database.search.FtsQuerySanitizer
import com.amplayer.navidrome.core.database.search.SearchCoordinator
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
import com.amplayer.navidrome.core.model.SearchResults
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OfflineFirstLibraryRepository internal constructor(
    private val database: AmPlayerDatabase,
    private val apiClient: SubsonicApiClient,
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
        apiClient: SubsonicApiClient,
        serverRepository: ServerRepository,
        otherCacheRepository: OtherCacheRepository,
    ) : this(
        database = database,
        apiClient = apiClient,
        servers = serverRepository.servers,
        otherCacheRepository = otherCacheRepository,
    )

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

    private data class BrowseScope(val serverId: ServerId, val musicFolderId: String?)
    private data class DirectoryKey(val scope: BrowseScope, val section: LibraryDirectorySection)
    private data class HomeListKey(val serverId: ServerId, val type: AlbumListType, val musicFolderId: String?)
    private class StarReconciliationDeferred : Exception()

    // Pure in-flight coalescers; authoritative TTL persistence lives in OtherCacheRepository.
    private val directoryRefreshes = FreshRequestCache<DirectoryKey, Unit>(ttlMs = 0L)
    private val starredRefreshes = FreshRequestCache<BrowseScope, Unit>(ttlMs = 0L)
    private val homeListRefreshes = FreshRequestCache<HomeListKey, Unit>(ttlMs = 0L)
    private val recoSignalRefreshLocks = ConcurrentHashMap<ServerId, Mutex>()
    private val recoSignalLastRefreshedAtMs = ConcurrentHashMap<ServerId, Long>()
    private val catalogResetGenerations = ConcurrentHashMap<ServerId, AtomicLong>()
    private val catalogFullSyncRunner = CatalogFullSyncRunner(
        remoteKeyDao = remoteKeyDao,
        catalogGeneration = ::catalogGeneration,
        runInTransaction = runInTransaction,
        nowMsProvider = nowMsProvider,
    )
    private val newestMediators = ConcurrentHashMap<BrowseScope, AlbumRemoteMediator>()
    private val searchCoordinator = SearchCoordinator(
        generationProvider = otherCacheRepository::currentGeneration,
    )
    private val localCatalog = RoomLocalRootCatalog(database)
    private val recommendations = DailyRecommendationStore(database)
    private val playlistStore = RoomPlaylistStore(database)
    private val playlistAuthorization = PlaylistAuthorization(servers, apiClient::getPlaylistUsername)
    private val onlinePlaylistSync = OnlinePlaylistSync(
        loadPlaylists = { apiClient.getPlaylists(it) },
        loadPlaylist = apiClient::getPlaylist,
        createPlaylist = apiClient::createPlaylist,
        appendMissingSongs = apiClient::appendMissingPlaylistSongs,
        removePlaylistSongIndex = { serverId, playlistId, songIndex ->
            apiClient.updatePlaylist(
                serverId = serverId,
                playlistId = playlistId,
                songIndexesToRemove = listOf(songIndex),
            )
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
            commitRemotePlaylistList(
                serverId = serverId,
                playlists = playlists,
                expectedGeneration = startGen,
                expectedCatalogGeneration = startCatalogGen,
            )
        },
        commitDetailWithGeneration = { detail, startGen, startCatalogGen ->
            commitRemotePlaylistDetail(
                detail = detail,
                expectedGeneration = startGen,
                expectedCatalogGeneration = startCatalogGen,
            )
        },
    )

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
                resourceId = DIRECTORY_PLAYLISTS_RESOURCE_ID,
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

    @OptIn(ExperimentalPagingApi::class)
    private fun newestMediator(scope: BrowseScope): AlbumRemoteMediator = newestMediators.computeIfAbsent(scope) {
        AlbumRemoteMediator(
            serverId = scope.serverId,
            listType = AlbumListType.NEWEST,
            genre = null,
            musicFolderId = scope.musicFolderId,
            database = database,
            apiClient = apiClient,
            currentGeneration = otherCacheRepository::currentGeneration,
            currentCatalogGeneration = { catalogGeneration(scope.serverId) },
            onRefreshCommitted = { startGen, isEmpty ->
                otherCacheRepository.markValidated(
                    serverId = scope.serverId,
                    kind = CacheResourceKind.HOME_DYNAMIC_FEED,
                    resourceId = homeListResourceId(AlbumListType.NEWEST),
                    folderScope = scope.musicFolderId.orEmpty(),
                    completeness = if (isEmpty) CacheCompleteness.EMPTY_CONFIRMED else CacheCompleteness.FULL,
                    expectedGeneration = startGen,
                )
            },
        )
    }

    override suspend fun loadNewestAlbumsForHome(
        serverId: ServerId,
        musicFolderId: String?,
        limit: Int,
    ): Result<ImmutableList<Album>> = loadHomeAlbumsIfStale(
        serverId = serverId,
        type = AlbumListType.NEWEST,
        musicFolderId = musicFolderId,
        limit = limit,
        force = false,
    )

    override suspend fun loadCachedHomeAlbums(
        serverId: ServerId,
        type: AlbumListType,
        musicFolderId: String?,
        limit: Int,
    ): ImmutableList<Album> {
        if (limit <= 0) return persistentListOf()
        val folder = if (!serverId.isSubsonicServerId) null else musicFolderId?.takeIf { it.isNotBlank() }
        return albumDao.getAlbumsForList(
            serverId = serverId.value,
            listType = type.name,
            filterKey = AlbumRemoteMediator.buildFilterKey(genre = null, musicFolderId = folder),
            limit = limit,
        ).map { it.toDomain() }.toImmutableList()
    }

    @OptIn(ExperimentalPagingApi::class)
    override suspend fun loadHomeAlbumsIfStale(
        serverId: ServerId,
        type: AlbumListType,
        musicFolderId: String?,
        limit: Int,
        force: Boolean,
    ): Result<ImmutableList<Album>> = runSuspendCatching {
        if (limit <= 0) return@runSuspendCatching persistentListOf()
        val folder = if (!serverId.isSubsonicServerId) null else musicFolderId?.takeIf { it.isNotBlank() }
        val cachedBefore = loadCachedHomeAlbums(serverId, type, folder, limit)
        if (!serverId.isSubsonicServerId) return@runSuspendCatching cachedBefore

        val kind = type.cacheResourceKind()
        val resourceId = homeListResourceId(type)
        val folderScope = folder.orEmpty()

        if (!force &&
            cachedBefore.isNotEmpty() &&
            otherCacheRepository.isFresh(
                serverId = serverId,
                kind = kind,
                resourceId = resourceId,
                folderScope = folderScope,
            )
        ) {
            otherCacheRepository.touchAccessed(
                serverId = serverId,
                kind = kind,
                resourceId = resourceId,
                folderScope = folderScope,
            )
            return@runSuspendCatching cachedBefore
        }

        val refreshed = runSuspendCatching {
            if (type == AlbumListType.NEWEST) {
                val mediator = newestMediator(BrowseScope(serverId, folder))
                if (force) mediator.forceRefreshFirstPage() else mediator.refreshFirstPageIfStale()
            } else {
                homeListRefreshes.load(HomeListKey(serverId, type, folder), force = true) {
                    val startGen = otherCacheRepository.currentGeneration()
                    val startCatalogGen = catalogGeneration(serverId)
                    val remoteAlbums = apiClient.getAlbumList2(
                        serverId = serverId,
                        type = type,
                        size = maxOf(limit, HOME_SECTION_FETCH_MIN_SIZE),
                        offset = 0,
                        musicFolderId = folder,
                    )
                    currentCoroutineContext().ensureActive()
                    check(remoteAlbums.all { it.serverId == serverId }) {
                        "Album list belongs to a different server"
                    }
                    val uniqueAlbums = remoteAlbums.distinctBy { it.id }
                    val normalized = if (folder != null) {
                        uniqueAlbums.map { album ->
                            if (album.musicFolderId == null) album.copy(musicFolderId = folder) else album
                        }
                    } else {
                        uniqueAlbums
                    }
                    val filterKey = AlbumRemoteMediator.buildFilterKey(genre = null, musicFolderId = folder)
                    val entries = normalized.mapIndexed { index, album ->
                        AlbumListEntryEntity(
                            serverId = serverId.value,
                            listType = type.name,
                            filterKey = filterKey,
                            albumId = album.id,
                            sortOrder = index,
                        )
                    }
                    database.withTransaction {
                        if (otherCacheRepository.currentGeneration() != startGen ||
                            catalogGeneration(serverId) != startCatalogGen
                        ) {
                            return@withTransaction
                        }
                        albumDao.clearListEntries(serverId.value, type.name, filterKey)
                        if (normalized.isNotEmpty()) {
                            persistAlbums(serverId = serverId, albums = normalized, preserveMissingCopyright = true)
                            albumDao.upsertListEntries(entries)
                        }
                        otherCacheRepository.markValidated(
                            serverId = serverId,
                            kind = kind,
                            resourceId = resourceId,
                            folderScope = folderScope,
                            completeness = if (normalized.isEmpty()) CacheCompleteness.EMPTY_CONFIRMED else CacheCompleteness.FULL,
                            expectedGeneration = startGen,
                        )
                    }
                }
            }
        }
        if (refreshed.isFailure) {
            otherCacheRepository.markAttemptFailed(
                serverId = serverId,
                kind = kind,
                resourceId = resourceId,
                folderScope = folderScope,
            )
        }
        val cachedAfter = loadCachedHomeAlbums(serverId, type, folder, limit)
        if (force && refreshed.isFailure) refreshed.getOrThrow()
        if (cachedAfter.isEmpty()) refreshed.getOrThrow()
        cachedAfter
    }

    override suspend fun refreshDirectoryIfStale(
        serverId: ServerId,
        section: LibraryDirectorySection,
        musicFolderId: String?,
    ): Result<Unit> = runSuspendCatching {
        if (!serverId.isSubsonicServerId) return@runSuspendCatching
        val folder = if (section == LibraryDirectorySection.ARTISTS) {
            effectiveFolder(serverId, musicFolderId)
        } else {
            null
        }
        val (kind, resourceId) = directoryLedgerTarget(section)
        val folderScope = folder.orEmpty()
        if (otherCacheRepository.isFresh(
                serverId = serverId,
                kind = kind,
                resourceId = resourceId,
                folderScope = folderScope,
            )
        ) {
            otherCacheRepository.touchAccessed(
                serverId = serverId,
                kind = kind,
                resourceId = resourceId,
                folderScope = folderScope,
            )
            return@runSuspendCatching
        }
        directoryRefreshes.load(DirectoryKey(BrowseScope(serverId, folder), section), force = true) {
            // Re-check inside coalesced flight in case a previous caller just validated this section.
            if (otherCacheRepository.isFresh(
                    serverId = serverId,
                    kind = kind,
                    resourceId = resourceId,
                    folderScope = folderScope,
                )
            ) {
                return@load
            }
            val result = super<LibraryRepository>.refreshDirectoryIfStale(serverId, section, folder)
            if (result.isFailure) {
                otherCacheRepository.markAttemptFailed(
                    serverId = serverId,
                    kind = kind,
                    resourceId = resourceId,
                    folderScope = folderScope,
                )
            }
            result.getOrThrow()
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
        val isSubsonic = serverId.isSubsonicServerId
        val normalizedFolder = if (!isSubsonic) null else musicFolderId?.takeIf { it.isNotBlank() }
        val filterKey = AlbumRemoteMediator.buildFilterKey(
            genre = genre,
            musicFolderId = normalizedFolder,
        )
        return Pager(
            config = PagingConfig(
                pageSize = AlbumRemoteMediator.DEFAULT_PAGE_SIZE,
                initialLoadSize = AlbumRemoteMediator.DEFAULT_PAGE_SIZE,
                prefetchDistance = PREFETCH_DISTANCE,
                enablePlaceholders = false,
            ),
            remoteMediator = if (!isSubsonic) {
                null
            } else if (type == AlbumListType.NEWEST && genre == null) {
                newestMediator(BrowseScope(serverId, normalizedFolder)).forNewestPager()
            } else {
                AlbumRemoteMediator(
                    serverId = serverId,
                    listType = type,
                    genre = genre,
                    musicFolderId = normalizedFolder,
                    database = database,
                    apiClient = apiClient,
                    currentGeneration = otherCacheRepository::currentGeneration,
                    currentCatalogGeneration = { catalogGeneration(serverId) },
                    onRefreshCommitted = { startGen, isEmpty ->
                        val completeness = if (isEmpty) CacheCompleteness.EMPTY_CONFIRMED else CacheCompleteness.FULL
                        val kind = type.cacheResourceKind()
                        otherCacheRepository.markValidated(
                            serverId = serverId,
                            kind = kind,
                            resourceId = if (genre == null) homeListResourceId(type) else "paged:${type.name}:$genre",
                            folderScope = normalizedFolder.orEmpty(),
                            completeness = completeness,
                            expectedGeneration = startGen,
                        )
                    },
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
        val isSubsonic = serverId.isSubsonicServerId
        val effectiveFolderId = if (!isSubsonic) null else musicFolderId?.takeIf { it.isNotBlank() }
        return Pager(
            config = PagingConfig(
                pageSize = AlbumRemoteMediator.DEFAULT_PAGE_SIZE,
                initialLoadSize = AlbumRemoteMediator.DEFAULT_PAGE_SIZE,
                prefetchDistance = PREFETCH_DISTANCE,
                enablePlaceholders = false,
            ),
            remoteMediator = if (!isSubsonic) {
                null
            } else {
                AlbumReleaseYearRemoteMediator(
                    serverId = serverId,
                    musicFolderId = effectiveFolderId,
                    database = database,
                    apiClient = apiClient,
                    currentGeneration = otherCacheRepository::currentGeneration,
                    currentCatalogGeneration = { catalogGeneration(serverId) },
                    onRefreshCommitted = { startGen, isEmpty ->
                        otherCacheRepository.markValidated(
                            serverId = serverId,
                            kind = CacheResourceKind.CATALOG_PAGED_LIST,
                            resourceId = "paged:${AlbumReleaseYearRemoteMediator.RELEASE_YEAR_SYNC_KEY}",
                            folderScope = effectiveFolderId.orEmpty(),
                            completeness = if (isEmpty) CacheCompleteness.EMPTY_CONFIRMED else CacheCompleteness.FULL,
                            expectedGeneration = startGen,
                        )
                    },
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

    override suspend fun getAlbumDetail(
        serverId: ServerId,
        albumId: String,
    ): AlbumWithSongs? {
        val albumWithRelations = albumDao.getAlbum(serverId = serverId.value, albumId = albumId) ?: return null
        val songRelations = songDao.getSongsByAlbum(serverId = serverId.value, albumId = albumId)
        return AlbumWithSongs(
            album = albumWithRelations.toDomain(),
            songs = songRelations.map { it.toDomain() }.toImmutableList(),
        )
    }

    override suspend fun isAlbumDetailFresh(
        serverId: ServerId,
        albumId: String,
    ): Boolean {
        if (!serverId.isSubsonicServerId) return true
        // Never treat a remote album with 0 cached tracks as fresh so opening it always fetches.
        if (songDao.getSongsByAlbum(serverId = serverId.value, albumId = albumId).isEmpty()) {
            return false
        }
        val fresh = otherCacheRepository.isFresh(
            serverId = serverId,
            kind = CacheResourceKind.ALBUM_TRACKS,
            resourceId = albumId,
        )
        if (fresh) {
            otherCacheRepository.touchAccessed(
                serverId = serverId,
                kind = CacheResourceKind.ALBUM_TRACKS,
                resourceId = albumId,
            )
        }
        return fresh
    }

    override suspend fun refreshAlbumDetail(
        serverId: ServerId,
        albumId: String,
    ): Result<AlbumWithSongs> = runSuspendCatching {
        if (!serverId.isSubsonicServerId) {
            val album = albumDao.getAlbum(serverId = serverId.value, albumId = albumId)?.toDomain()
                ?: throw NoSuchElementException("Local album not found: $albumId")
            val songs = songDao.getSongsByAlbum(serverId = serverId.value, albumId = albumId)
                .map { it.toDomain() }
                .toImmutableList()
            return@runSuspendCatching AlbumWithSongs(album = album, songs = songs)
        }
        val startGen = otherCacheRepository.currentGeneration()
        val startCatalogGen = catalogGeneration(serverId)
        val rawDetail = apiClient.getAlbum(serverId = serverId, albumId = albumId)
        currentCoroutineContext().ensureActive()
        check(rawDetail.album.serverId == serverId && rawDetail.songs.all { it.serverId == serverId }) {
            "Album detail does not match the requested server"
        }
        // Normalize album ID and every song's albumId to the requested albumId so Room's
        // observeSongsByAlbum(serverId, albumId) always finds returned tracks even if the server
        // omitted song.albumId or returned a whitespace/alias variant of the album ID.
        val normalizedSongs = rawDetail.songs.map { song ->
            val resolvedTitle = song.albumTitle ?: rawDetail.album.title
            if (song.albumId == albumId && song.albumTitle == resolvedTitle) {
                song
            } else {
                song.copy(albumId = albumId, albumTitle = resolvedTitle)
            }
        }.toImmutableList()
        val normalizedAlbum = rawDetail.album.copy(
            id = albumId,
            songCount = maxOf(rawDetail.album.songCount, normalizedSongs.size),
        )
        val detail = AlbumWithSongs(album = normalizedAlbum, songs = normalizedSongs)
        val incomingSongIds = normalizedSongs.mapTo(HashSet(normalizedSongs.size)) { it.id }
        runInTransaction {
            if (catalogGeneration(serverId) != startCatalogGen) return@runInTransaction
            val previousSongIds = songDao.getSongsByAlbum(serverId = serverId.value, albumId = albumId)
                .map { it.song.id }
            persistAlbums(serverId = serverId, albums = listOf(normalizedAlbum))
            persistSongs(serverId = serverId, songs = normalizedSongs)
            persistRecommendationMembership(serverId, rawDetail.songs)
            // Safely prune unprotected songs that were removed from this album on the server.
            // Never wipe previously cached tracks on a transiently empty song list unless the server
            // explicitly confirmed songCount == 0.
            val staleSongIds = if (incomingSongIds.isNotEmpty() || rawDetail.album.songCount == 0) {
                previousSongIds.filterNot { it in incomingSongIds }
            } else {
                emptyList()
            }
            if (staleSongIds.isNotEmpty()) {
                staleSongIds.chunked(SQLITE_SAFE_IN_CLAUSE_LIMIT).forEach { chunk ->
                    ledgerDao.deleteUnprotectedSongsByIds(serverId.value, chunk)
                }
            }
            if (otherCacheRepository.currentGeneration() == startGen) {
                otherCacheRepository.markValidated(
                    serverId = serverId,
                    kind = CacheResourceKind.ALBUM_TRACKS,
                    resourceId = albumId,
                    completeness = if (normalizedSongs.isEmpty()) CacheCompleteness.EMPTY_CONFIRMED else CacheCompleteness.FULL,
                    expectedGeneration = startGen,
                )
            }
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
        if (!serverId.isSubsonicServerId) return@runSuspendCatching
        val normalizedFolder = musicFolderId?.takeIf { it.isNotBlank() }
        val startGen = otherCacheRepository.currentGeneration()
        val startCatalogGen = catalogGeneration(serverId)
        val artists = apiClient.getArtists(serverId = serverId, musicFolderId = normalizedFolder)
        currentCoroutineContext().ensureActive()
        check(artists.all { it.serverId == serverId }) { "Artists belong to a different server" }
        database.withTransaction {
            if (otherCacheRepository.currentGeneration() != startGen ||
                catalogGeneration(serverId) != startCatalogGen
            ) {
                return@withTransaction
            }
            if (artists.isNotEmpty()) {
                val existingById = HashMap<String, com.amplayer.navidrome.core.database.entity.ArtistEntity>(artists.size)
                artists.map { it.id }.chunked(SQLITE_SAFE_IN_CLAUSE_LIMIT).forEach { chunk ->
                    artistDao.getArtistsByIds(serverId.value, chunk).forEach { existing ->
                        existingById[existing.id] = existing
                    }
                }
                val mergedEntities = artists.map { incoming ->
                    val entity = incoming.toEntity()
                    val existing = existingById[entity.id] ?: return@map entity
                    val mergedStarred = entity.isStarred || existing.isStarred
                    entity.copy(
                        isStarred = mergedStarred,
                        starredAtEpochMs = entity.starredAtEpochMs
                            ?: if (mergedStarred) existing.starredAtEpochMs else null,
                        artistImageUrl = entity.artistImageUrl?.takeIf { it.isNotBlank() }
                            ?: existing.artistImageUrl,
                        sourcePayloadJson = entity.sourcePayloadJson?.takeIf { it.isNotBlank() }
                            ?: existing.sourcePayloadJson,
                    )
                }
                artistDao.upsertArtists(mergedEntities)
                if (normalizedFolder == null) {
                    val incomingIds = artists.mapTo(HashSet(artists.size)) { it.id }
                    val staleIds = artistDao.getAllIdsByServer(serverId.value).filterNot { it in incomingIds }
                    staleIds.chunked(SQLITE_SAFE_IN_CLAUSE_LIMIT).forEach { chunk ->
                        artistDao.deleteByIds(serverId.value, chunk)
                    }
                }
            }
            otherCacheRepository.markValidated(
                serverId = serverId,
                kind = CacheResourceKind.ARTIST_ALBUMS,
                resourceId = DIRECTORY_ARTISTS_RESOURCE_ID,
                folderScope = normalizedFolder.orEmpty(),
                completeness = if (artists.isEmpty()) CacheCompleteness.EMPTY_CONFIRMED else CacheCompleteness.FULL,
                expectedGeneration = startGen,
            )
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

    override suspend fun getArtistDetail(
        serverId: ServerId,
        artistId: String,
    ): ArtistWithAlbums? {
        val artistEntity = artistDao.getArtist(serverId = serverId.value, artistId = artistId) ?: return null
        val albumRelations = albumDao.getAlbumsByArtist(serverId = serverId.value, artistId = artistId)
        return ArtistWithAlbums(
            artist = artistEntity.toDomain(),
            albums = albumRelations.map { it.toDomain() }.toImmutableList(),
        )
    }

    override suspend fun isArtistDetailFresh(
        serverId: ServerId,
        artistId: String,
    ): Boolean {
        if (!serverId.isSubsonicServerId) return true
        val fresh = otherCacheRepository.isFresh(
            serverId = serverId,
            kind = CacheResourceKind.ARTIST_ALBUMS,
            resourceId = artistId,
        )
        if (fresh) {
            otherCacheRepository.touchAccessed(
                serverId = serverId,
                kind = CacheResourceKind.ARTIST_ALBUMS,
                resourceId = artistId,
            )
        }
        return fresh
    }

    override suspend fun refreshArtistDetail(
        serverId: ServerId,
        artistId: String,
    ): Result<ArtistWithAlbums> = runSuspendCatching {
        if (!serverId.isSubsonicServerId) {
            val artist = artistDao.getArtist(serverId = serverId.value, artistId = artistId)?.toDomain()
                ?: throw NoSuchElementException("Local artist not found: $artistId")
            val albums = albumDao.getAlbumsByArtist(serverId = serverId.value, artistId = artistId)
                .map { it.toDomain() }
                .toImmutableList()
            return@runSuspendCatching ArtistWithAlbums(artist = artist, albums = albums)
        }
        val startGen = otherCacheRepository.currentGeneration()
        val startCatalogGen = catalogGeneration(serverId)
        val rawDetail = apiClient.getArtist(serverId = serverId, artistId = artistId)
        currentCoroutineContext().ensureActive()
        check(rawDetail.artist.serverId == serverId && rawDetail.albums.all { it.serverId == serverId }) {
            "Artist detail does not match the requested server"
        }
        val normalizedArtist = if (rawDetail.artist.id == artistId) {
            rawDetail.artist
        } else {
            rawDetail.artist.copy(id = artistId)
        }
        val detail = rawDetail.copy(artist = normalizedArtist)
        database.withTransaction {
            if (otherCacheRepository.currentGeneration() != startGen ||
                catalogGeneration(serverId) != startCatalogGen
            ) {
                return@withTransaction
            }
            val existingArtist = artistDao.getArtist(serverId = serverId.value, artistId = artistId)
            val entityToUpsert = normalizedArtist.toEntity().let { incoming ->
                if (existingArtist == null) {
                    incoming
                } else {
                    val mergedStarred = incoming.isStarred || existingArtist.isStarred
                    incoming.copy(
                        isStarred = mergedStarred,
                        starredAtEpochMs = incoming.starredAtEpochMs
                            ?: if (mergedStarred) existingArtist.starredAtEpochMs else null,
                        artistImageUrl = incoming.artistImageUrl?.takeIf { it.isNotBlank() }
                            ?: existingArtist.artistImageUrl,
                        sourcePayloadJson = incoming.sourcePayloadJson?.takeIf { it.isNotBlank() }
                            ?: existingArtist.sourcePayloadJson,
                    )
                }
            }
            artistDao.upsertArtist(entityToUpsert)
            persistAlbums(serverId = serverId, albums = detail.albums, preserveMissingCopyright = true)
            otherCacheRepository.markValidated(
                serverId = serverId,
                kind = CacheResourceKind.ARTIST_ALBUMS,
                resourceId = artistId,
                completeness = if (detail.albums.isEmpty()) CacheCompleteness.EMPTY_CONFIRMED else CacheCompleteness.FULL,
                expectedGeneration = startGen,
            )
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
        if (serverId.isSubsonicServerId) onlinePlaylistSync.refreshList(serverId)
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
        if (!serverId.isSubsonicServerId || playlistId.isDevicePlaylistId()) return true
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
        if (!serverId.isSubsonicServerId || playlistId.isDevicePlaylistId()) {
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

    override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> =
        genreDao.observeGenres(serverId.value).map { entities ->
            entities.map { it.toDomain() }.toImmutableList()
        }

    override suspend fun refreshGenres(serverId: ServerId): Result<Unit> = runSuspendCatching {
        if (!serverId.isSubsonicServerId) return@runSuspendCatching
        val startGen = otherCacheRepository.currentGeneration()
        val startCatalogGen = catalogGeneration(serverId)
        val genres = apiClient.getGenres(serverId = serverId)
        currentCoroutineContext().ensureActive()
        check(genres.all { it.serverId == serverId }) { "Genres belong to a different server" }
        database.withTransaction {
            if (otherCacheRepository.currentGeneration() != startGen ||
                catalogGeneration(serverId) != startCatalogGen
            ) {
                return@withTransaction
            }
            if (genres.isNotEmpty()) {
                genreDao.deleteByServer(serverId.value)
                genreDao.upsertGenres(genres.map { it.toEntity() })
            }
            otherCacheRepository.markValidated(
                serverId = serverId,
                kind = CacheResourceKind.STATIC_DETAILS,
                resourceId = DIRECTORY_GENRES_RESOURCE_ID,
                completeness = if (genres.isEmpty()) CacheCompleteness.EMPTY_CONFIRMED else CacheCompleteness.FULL,
                expectedGeneration = startGen,
            )
        }
    }

    override fun observeStarred(serverId: ServerId): Flow<StarredItems> = combine(
        observeStarredArtists(serverId),
        observeStarredAlbums(serverId),
        observeStarredSongs(serverId),
    ) { artists, albums, songs ->
        StarredItems(
            artists = artists,
            albums = albums,
            songs = songs,
        )
    }

    override fun observeStarredSongs(serverId: ServerId): Flow<ImmutableList<Song>> =
        songDao.observeStarredSongs(serverId.value)
            .map { songs -> songs.map { it.toDomain() }.toImmutableList() }
            .distinctUntilChanged()

    override fun observeStarredAlbums(serverId: ServerId): Flow<ImmutableList<Album>> =
        albumDao.observeStarredAlbums(serverId.value)
            .map { albums -> albums.map { it.toDomain() }.toImmutableList() }
            .distinctUntilChanged()

    override fun observeStarredArtists(serverId: ServerId): Flow<ImmutableList<Artist>> =
        artistDao.observeStarredArtists(serverId.value)
            .map { artists -> artists.map { it.toDomain() }.toImmutableList() }
            .distinctUntilChanged()

    override suspend fun refreshStarred(
        serverId: ServerId,
        musicFolderId: String?,
    ): Result<Unit> = runStarReconciliation(serverId, musicFolderId, force = true, afterQueueDrain = false)

    override suspend fun reconcileStarred(
        serverId: ServerId,
        musicFolderId: String?,
        afterQueueDrain: Boolean,
    ): Result<Unit> = runStarReconciliation(
        serverId = serverId,
        musicFolderId = musicFolderId,
        force = afterQueueDrain,
        afterQueueDrain = afterQueueDrain,
    )

    private suspend fun runStarReconciliation(
        serverId: ServerId,
        musicFolderId: String?,
        force: Boolean,
        afterQueueDrain: Boolean,
    ): Result<Unit> = runSuspendCatching {
        if (!serverId.isSubsonicServerId) return@runSuspendCatching
        val folder = effectiveFolder(serverId, musicFolderId)
        val folderScope = folder.orEmpty()
        val scope = BrowseScope(serverId, folder)
        if (afterQueueDrain) {
            starredRefreshes.invalidateInFlight(scope)
            otherCacheRepository.invalidate(
                serverId = serverId,
                kind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
                resourceId = STARRED_RESOURCE_ID,
            )
        } else if (!force &&
            otherCacheRepository.isFresh(
                serverId = serverId,
                kind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
                resourceId = STARRED_RESOURCE_ID,
                folderScope = folderScope,
            )
        ) {
            otherCacheRepository.touchAccessed(
                serverId = serverId,
                kind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
                resourceId = STARRED_RESOURCE_ID,
                folderScope = folderScope,
            )
            return@runSuspendCatching
        }
        try {
            starredRefreshes.loadChecked(scope, force = true) { isCurrent ->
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
        val startGen = otherCacheRepository.currentGeneration()
        val startCatalogGen = catalogGeneration(serverId)
        // The HTTP client treats null as “use the configured folder”. Pin the already resolved scope.
        val starred = apiClient.getStarred2(serverId = serverId, musicFolderId = musicFolderId.orEmpty())
        currentCoroutineContext().ensureActive()
        check(
            starred.artists.all { it.serverId == serverId } &&
                starred.albums.all { it.serverId == serverId } &&
                starred.songs.all { it.serverId == serverId },
        ) { "Favorites belong to a different server" }
        runInTransaction {
            if (syncMutationDao.getPendingStarMutations(serverId.value, limit = 1).isNotEmpty() || !isCurrent()) {
                throw StarReconciliationDeferred()
            }
            if (otherCacheRepository.currentGeneration() != startGen ||
                catalogGeneration(serverId) != startCatalogGen
            ) {
                return@runInTransaction
            }
            val existingArtistsById = if (starred.artists.isNotEmpty()) {
                HashMap<String, com.amplayer.navidrome.core.database.entity.ArtistEntity>(starred.artists.size).apply {
                    starred.artists.map { it.id }.chunked(SQLITE_SAFE_IN_CLAUSE_LIMIT).forEach { chunk ->
                        artistDao.getArtistsByIds(serverId.value, chunk).forEach { existing ->
                            put(existing.id, existing)
                        }
                    }
                }
            } else {
                emptyMap()
            }
            if (musicFolderId == null) {
                artistDao.clearStarredFlags(serverId.value)
                albumDao.clearStarredFlags(serverId.value)
                songDao.clearStarredFlags(serverId.value)
            } else {
                albumDao.clearStarredFlagsForFolder(serverId.value, musicFolderId)
                songDao.clearStarredFlagsForFolder(serverId.value, musicFolderId)
            }
            if (starred.artists.isNotEmpty()) {
                val mergedStarredArtists = starred.artists.map { incoming ->
                    val entity = incoming.copy(isStarred = true).toEntity()
                    val existing = existingArtistsById[entity.id] ?: return@map entity
                    entity.copy(
                        sortName = entity.sortName?.takeIf { it.isNotBlank() } ?: existing.sortName,
                        coverArtId = entity.coverArtId?.takeIf { it.isNotBlank() } ?: existing.coverArtId,
                        artistImageUrl = entity.artistImageUrl?.takeIf { it.isNotBlank() } ?: existing.artistImageUrl,
                        albumCount = if (entity.albumCount > 0) entity.albumCount else existing.albumCount,
                        starredAtEpochMs = entity.starredAtEpochMs ?: existing.starredAtEpochMs,
                        sourcePayloadJson = entity.sourcePayloadJson?.takeIf { it.isNotBlank() }
                            ?: existing.sourcePayloadJson,
                    )
                }
                artistDao.upsertArtists(mergedStarredArtists)
            }
            if (starred.albums.isNotEmpty()) {
                val starredAlbums = normalizeAlbumsFolder(
                    starred.albums.map { it.copy(isStarred = true) },
                    musicFolderId,
                )
                persistAlbums(
                    serverId = serverId,
                    albums = starredAlbums,
                    preserveMissingCopyright = true,
                )
            }
            if (starred.songs.isNotEmpty()) {
                val starredSongs = normalizeSongsFolder(
                    starred.songs.map { it.copy(isStarred = true) },
                    musicFolderId,
                )
                persistSongs(
                    serverId = serverId,
                    songs = starredSongs,
                    preserveExistingMetadata = true,
                )
                persistRecommendationMembership(serverId, starred.songs)
            }
            if (!isCurrent()) throw StarReconciliationDeferred()
            otherCacheRepository.markValidated(
                serverId = serverId,
                kind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
                resourceId = STARRED_RESOURCE_ID,
                folderScope = musicFolderId.orEmpty(),
                completeness = CacheCompleteness.FULL,
                expectedGeneration = startGen,
            )
        }
    }

    override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> =
        musicFolderDao.observeMusicFolders(serverId.value).map { entities ->
            entities.map { it.toDomain() }.toImmutableList()
        }

    override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = runSuspendCatching {
        if (!serverId.isSubsonicServerId) return@runSuspendCatching
        val startGen = otherCacheRepository.currentGeneration()
        val startCatalogGen = catalogGeneration(serverId)
        val folders = apiClient.getMusicFolders(serverId = serverId)
        currentCoroutineContext().ensureActive()
        check(folders.all { it.serverId == serverId }) { "Music folders belong to a different server" }
        database.withTransaction {
            if (otherCacheRepository.currentGeneration() != startGen ||
                catalogGeneration(serverId) != startCatalogGen
            ) {
                return@withTransaction
            }
            if (folders.isNotEmpty()) {
                musicFolderDao.deleteByServer(serverId.value)
                musicFolderDao.upsertMusicFolders(folders.map { it.toEntity() })
            }
            otherCacheRepository.markValidated(
                serverId = serverId,
                kind = CacheResourceKind.STATIC_DETAILS,
                resourceId = DIRECTORY_MUSIC_FOLDERS_RESOURCE_ID,
                completeness = if (folders.isEmpty()) CacheCompleteness.EMPTY_CONFIRMED else CacheCompleteness.FULL,
                expectedGeneration = startGen,
            )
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

    override fun invalidateSearch(serverId: ServerId) = searchCoordinator.invalidate(serverId)

    override suspend fun clearServerData(serverId: ServerId) {
        bumpCatalogGeneration(serverId)
        searchCoordinator.invalidate(serverId)
        directoryRefreshes.invalidate { it.scope.serverId == serverId }
        starredRefreshes.invalidate { it.serverId == serverId }
        homeListRefreshes.invalidate { it.serverId == serverId }
        recoSignalLastRefreshedAtMs.remove(serverId)
        newestMediators.keys.removeIf { it.serverId == serverId }
        if (serverId.isSubsonicServerId) {
            onlinePlaylistSync.withServerLock(serverId) { clearServerDataInRoom(serverId) }
        } else {
            clearServerDataInRoom(serverId)
        }
    }

    override suspend fun rebuildServerCatalogIndex(serverId: ServerId): Result<Unit> = runSuspendCatching {
        if (!serverId.isSubsonicServerId) return@runSuspendCatching
        bumpCatalogGeneration(serverId)
        searchCoordinator.invalidate(serverId)
        directoryRefreshes.invalidate { it.scope.serverId == serverId }
        starredRefreshes.invalidate { it.serverId == serverId }
        homeListRefreshes.invalidate { it.serverId == serverId }
        recoSignalLastRefreshedAtMs.remove(serverId)
        newestMediators.keys.removeIf { it.serverId == serverId }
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

    override suspend fun localRootStatuses(serverId: ServerId, roots: List<LocalCatalogRoot>) =
        localCatalog.statuses(serverId, roots)

    override suspend fun markLocalRootPendingReconnect(serverId: ServerId, root: LocalCatalogRoot) =
        localCatalog.pending(serverId, root)

    override suspend fun publishLocalRoot(
        serverId: ServerId,
        root: LocalCatalogRoot,
        roots: List<LocalCatalogRoot>,
        catalog: LocalRootCatalog,
    ) = localCatalog.publish(serverId, root, roots, catalog)

    override suspend fun refreshLocalRootPlaylistLinks(
        serverId: ServerId,
        root: LocalCatalogRoot,
        playlists: List<LocalRootPlaylist>,
    ) = localCatalog.refreshPlaylistLinks(serverId, root, playlists)

    override suspend fun reconcileLocalRoots(serverId: ServerId, roots: List<LocalCatalogRoot>) =
        localCatalog.reconcile(serverId, roots)

    override suspend fun localCatalogCounts(serverId: ServerId) = localCatalog.counts(serverId)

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
            localFolderBrowseDao.deleteNodesByServer(srv)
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

            albumDao.rebuildLocalAlbumLists(srv, mergedAlbums, mergedSongs, genres.map { it.name })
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

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeLocalDirectoryListing(
        serverId: ServerId,
        rootId: String?,
        relativePath: String,
    ): Flow<LocalDirectoryListing> {
        val normalizedPath = LocalFolderNodeBuilder.normalizeDirectoryPath(relativePath)
        val scopedRootId = rootId?.takeIf { it.isNotBlank() }
        if (scopedRootId != null) {
            return observeDirectoryForRoot(serverId, scopedRootId, normalizedPath)
        }
        return localFolderBrowseDao.observeRootNodes(serverId.value).flatMapLatest { rootNodes ->
            when {
                rootNodes.isEmpty() -> flowOf(
                    LocalDirectoryListing(
                        rootId = null,
                        currentPath = normalizedPath,
                        folders = persistentListOf(),
                        songs = persistentListOf(),
                    ),
                )
                rootNodes.size == 1 -> observeDirectoryForRoot(
                    serverId = serverId,
                    rootId = rootNodes.single().rootId,
                    normalizedPath = normalizedPath,
                )
                normalizedPath.isEmpty() -> flowOf(
                    LocalDirectoryListing(
                        rootId = null,
                        currentPath = "",
                        folders = rootNodes.map { it.toSummary() }.toImmutableList(),
                        songs = persistentListOf(),
                    ),
                )
                else -> flowOf(
                    LocalDirectoryListing(
                        rootId = null,
                        currentPath = normalizedPath,
                        folders = persistentListOf(),
                        songs = persistentListOf(),
                    ),
                )
            }
        }
    }

    private fun observeDirectoryForRoot(
        serverId: ServerId,
        rootId: String,
        normalizedPath: String,
    ): Flow<LocalDirectoryListing> = combine(
        localFolderBrowseDao.observeChildNodes(
            serverId = serverId.value,
            rootId = rootId,
            parentPath = normalizedPath,
        ),
        localFolderBrowseDao.observeSongsInDirectory(
            serverId = serverId.value,
            rootId = rootId,
            relativeDirectoryPath = normalizedPath,
        ),
    ) { folders, songs ->
        LocalDirectoryListing(
            rootId = rootId,
            currentPath = normalizedPath,
            folders = folders.map { it.toSummary() }.toImmutableList(),
            songs = songs.map { it.toDomain() }.toImmutableList(),
        )
    }

    override suspend fun getLocalDirectorySongsRecursive(
        serverId: ServerId,
        rootId: String?,
        relativePath: String,
    ): ImmutableList<Song> {
        val normalizedPath = LocalFolderNodeBuilder.normalizeDirectoryPath(relativePath)
        val scopedRootId = rootId?.takeIf { it.isNotBlank() }
        val prefixPattern = LocalFolderNodeBuilder.prefixLikePattern(normalizedPath)
        return localFolderBrowseDao.getSongsRecursive(
            serverId = serverId.value,
            rootId = scopedRootId,
            relativeDirectoryPath = normalizedPath,
            prefixLikePattern = prefixPattern,
        ).map { it.toDomain() }.toImmutableList()
    }

    override suspend fun findSongDirectoryLocation(
        serverId: ServerId,
        songId: String,
    ): Pair<String, String>? {
        val row = localFolderBrowseDao.findSongDirectoryLocation(
            serverId = serverId.value,
            songId = songId,
        ) ?: return null
        val normalizedDir = LocalFolderNodeBuilder.normalizeDirectoryPath(row.relativeDirectoryPath)
        val resolvedRootId = row.rootId?.takeIf { it.isNotBlank() }
            ?: localFolderBrowseDao.listRootNodes(serverId.value).singleOrNull()?.rootId
            ?: return null
        return resolvedRootId to normalizedDir
    }

    override fun observeLocalSongsFiltered(
        serverId: ServerId,
        filter: LibraryTechFilter,
    ): Flow<ImmutableList<Song>> = localFolderBrowseDao.observeSongsMatchingNumericTech(
        serverId = serverId.value,
        minSampleRateHz = filter.minSampleRateHz,
        minBitDepth = filter.minBitDepth,
        channels = filter.channels,
    ).map { relations ->
        relations
            .asSequence()
            .map { it.toDomain() }
            .filter { filter.matches(it) }
            .toImmutableList()
    }

    override fun observeAvailableLocalTechFacets(
        serverId: ServerId,
    ): Flow<LocalTechFacets> = localFolderBrowseDao.observeSongTechFacetRows(serverId.value)
        .map(LocalFolderNodeBuilder::buildTechFacets)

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
        return source.map { relations -> relations.map { it.toDomain() }.toImmutableList() }
    }

    override fun pagedAllSongs(
        serverId: ServerId,
        sortOrder: LibrarySongSortOrder,
    ): Flow<PagingData<Song>> {
        val srv = serverId.value
        return Pager(
            config = PagingConfig(
                pageSize = 60,
                prefetchDistance = PREFETCH_DISTANCE,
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
        songDao.observeSongCountByServer(serverId.value)

    override fun observeArtistCount(serverId: ServerId): Flow<Int> =
        artistDao.observeCountByServer(serverId.value)

    override fun observePlaylistCount(serverId: ServerId): Flow<Int> =
        playlistDao.observeCountByServer(serverId.value)

    override fun observeGenreCount(serverId: ServerId): Flow<Int> =
        genreDao.observeCountByServer(serverId.value)

    override fun observeStarredCount(serverId: ServerId): Flow<Int> = combine(
        artistDao.observeStarredCountByServer(serverId.value),
        albumDao.observeStarredCountByServer(serverId.value),
        songDao.observeStarredCountByServer(serverId.value),
    ) { artists, albums, songs -> artists + albums + songs }.distinctUntilChanged()

    override fun observeMusicFolderCount(serverId: ServerId): Flow<Int> =
        musicFolderDao.observeCountByServer(serverId.value)

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeAlbumCount(serverId: ServerId, musicFolderId: String?): Flow<Int> {
        if (!serverId.isSubsonicServerId) return albumDao.observeCountByServer(serverId.value, null)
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
        if (!serverId.isSubsonicServerId) {
            return@runSuspendCatching songDao.countByServer(serverId.value)
        }
        val folder = effectiveFolder(serverId, musicFolderId)
        catalogFullSyncRunner.paginatedFullSync(
            serverId = serverId,
            listType = FULL_SONG_SYNC_LIST_TYPE,
            filterKey = folder.orEmpty(),
            maxItems = maxSongs,
            resetProgress = resetProgress,
            countPersisted = { songDao.countByServer(serverId.value) },
            fetchPage = { offset, limit ->
                apiClient.search3Background(
                    serverId = serverId,
                    query = "",
                    artistCount = 0,
                    albumCount = 0,
                    songCount = limit,
                    songOffset = offset,
                    musicFolderId = folder,
                )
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
                if (result.artists.isNotEmpty()) {
                    artistDao.upsertArtists(result.artists.map { it.toEntity() })
                }
                if (normalizedAlbums.isNotEmpty()) {
                    persistAlbums(serverId, normalizedAlbums, preserveMissingCopyright = true)
                }
                persistSongs(serverId, normalizedSongs, preserveExistingMetadata = true)
                persistRecommendationMembership(serverId, batch)
            },
            onFirstPageFallback = { limit ->
                val fallback = apiClient.getRandomSongs(
                    serverId = serverId,
                    size = limit,
                    musicFolderId = folder,
                )
                check(fallback.all { it.serverId == serverId }) {
                    "Fallback random songs belong to a different server"
                }
                FallbackPage(
                    itemCount = fallback.size,
                    persistInTx = {
                        if (fallback.isNotEmpty()) {
                            persistSongs(
                                serverId = serverId,
                                songs = normalizeSongsFolder(fallback, folder),
                                preserveExistingMetadata = true,
                            )
                            persistRecommendationMembership(serverId, fallback)
                        }
                    },
                )
            },
        )
    }

    override suspend fun refreshAllAlbums(
        serverId: ServerId,
        musicFolderId: String?,
        maxAlbums: Int,
    ): Result<Int> = runSuspendCatching {
        if (!serverId.isSubsonicServerId) {
            return@runSuspendCatching albumDao.countByServer(serverId.value)
        }
        val folder = effectiveFolder(serverId, musicFolderId)
        catalogFullSyncRunner.paginatedFullSync(
            serverId = serverId,
            listType = FULL_ALBUM_SYNC_LIST_TYPE,
            filterKey = folder.orEmpty(),
            maxItems = maxAlbums,
            countPersisted = { albumDao.countByServer(serverId.value) },
            fetchPage = { offset, limit ->
                apiClient.getAlbumList2Background(
                    serverId = serverId,
                    type = AlbumListType.ALPHABETICAL_BY_NAME,
                    size = limit,
                    offset = offset,
                    musicFolderId = folder,
                )
            },
            validatePage = { batch ->
                check(batch.all { it.serverId == serverId }) {
                    "Full album results belong to a different server"
                }
            },
            extractPageItemIds = { batch -> batch.map { it.id } },
            persistPageInTx = { batch ->
                val normalizedAlbums = normalizeAlbumsFolder(batch.distinctBy { it.id }, folder)
                persistAlbums(serverId, normalizedAlbums, preserveMissingCopyright = true)
            },
        )
    }

    private fun catalogGeneration(serverId: ServerId): Long =
        catalogResetGenerations[serverId]?.get() ?: 0L

    private fun bumpCatalogGeneration(serverId: ServerId): Long =
        catalogResetGenerations.computeIfAbsent(serverId) { AtomicLong(0L) }.incrementAndGet()

    private fun normalizeSongsFolder(songs: List<Song>, folder: String?): List<Song> =
        if (folder == null) {
            songs
        } else {
            songs.map { song -> if (song.musicFolderId == null) song.copy(musicFolderId = folder) else song }
        }

    private fun normalizeAlbumsFolder(albums: List<Album>, folder: String?): List<Album> =
        if (folder == null) {
            albums
        } else {
            albums.map { album -> if (album.musicFolderId == null) album.copy(musicFolderId = folder) else album }
        }

    internal suspend fun searchOfflineLocal(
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
                persistAlbums(serverId = serverId, albums = results.albums, preserveMissingCopyright = true)
            }
            if (results.songs.isNotEmpty()) {
                persistSongs(serverId = serverId, songs = results.songs, preserveExistingMetadata = true)
                persistRecommendationMembership(serverId, results.songs)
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

    private suspend fun persistSongs(
        serverId: ServerId,
        songs: List<Song>,
        preserveExistingMetadata: Boolean = false,
    ) = songDao.persistSongs(serverId, songs, preserveExistingMetadata = preserveExistingMetadata)

    private suspend fun persistRecommendationMembership(serverId: ServerId, rawSongs: List<Song>) {
        if (!serverId.isSubsonicServerId) return
        // Use the raw response, never the catalog copy with a synthesized request folder.
        val membership = rawSongs.asSequence().filter { it.serverId == serverId }.mapNotNull { song ->
            song.musicFolderId?.takeIf(String::isNotBlank)?.let {
                DailyRecommendationFolderMembershipEntity(serverId.value, song.id, it)
            }
        }.distinctBy { it.songId }.toList()
        if (membership.isNotEmpty()) database.dailyRecommendationDao().upsertFolderMembership(membership)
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

    private inline fun <T> runSuspendCatching(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    override suspend fun refreshRecommendationServerSignals(
        serverId: ServerId,
        force: Boolean,
    ): Int {
        if (!serverId.isSubsonicServerId) return 0
        val lock = recoSignalRefreshLocks.computeIfAbsent(serverId) { Mutex() }
        return lock.withLock {
            val nowMs = nowMsProvider()
            val lastRefreshedAt = recoSignalLastRefreshedAtMs[serverId]
            if (!force && lastRefreshedAt != null && nowMs - lastRefreshedAt < RECO_SIGNAL_REFRESH_COOLDOWN_MS) {
                return@withLock 0
            }
            val startCatalogGen = catalogGeneration(serverId)
            val recentResult = runSuspendCatching {
                apiClient.getAlbumList2(
                    serverId = serverId,
                    type = AlbumListType.RECENT,
                    size = RECO_SIGNAL_ALBUM_LIST_SIZE,
                )
            }
            val frequentResult = runSuspendCatching {
                apiClient.getAlbumList2(
                    serverId = serverId,
                    type = AlbumListType.FREQUENT,
                    size = RECO_SIGNAL_ALBUM_LIST_SIZE,
                )
            }
            if (recentResult.isFailure && frequentResult.isFailure) {
                return@withLock 0
            }
            val candidateAlbumIds = LinkedHashSet<String>()
            for (album in recentResult.getOrNull().orEmpty()) {
                if (album.serverId == serverId && album.id.isNotBlank()) {
                    candidateAlbumIds.add(album.id)
                }
            }
            for (album in frequentResult.getOrNull().orEmpty()) {
                if (album.serverId == serverId && album.id.isNotBlank()) {
                    candidateAlbumIds.add(album.id)
                }
            }
            val targetAlbumIds = candidateAlbumIds.take(RECO_SIGNAL_MAX_ALBUMS)
            if (targetAlbumIds.isEmpty()) {
                recoSignalLastRefreshedAtMs[serverId] = nowMsProvider()
                return@withLock 0
            }
            val albumsById = LinkedHashMap<String, Album>(targetAlbumIds.size)
            val songsById = LinkedHashMap<String, Song>()
            var succeededAlbums = 0
            for (albumId in targetAlbumIds) {
                currentCoroutineContext().ensureActive()
                val detail = try {
                    apiClient.getAlbum(serverId = serverId, albumId = albumId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    continue
                }
                if (detail.album.serverId != serverId) continue
                succeededAlbums++
                val normalizedSongs = detail.songs
                    .filter { it.serverId == serverId && it.id.isNotBlank() }
                    .map { song ->
                        val resolvedTitle = song.albumTitle ?: detail.album.title
                        if (song.albumId == albumId && song.albumTitle == resolvedTitle) {
                            song
                        } else {
                            song.copy(albumId = albumId, albumTitle = resolvedTitle)
                        }
                    }
                albumsById[albumId] = detail.album.copy(
                    id = albumId,
                    songCount = maxOf(detail.album.songCount, normalizedSongs.size),
                )
                for (song in normalizedSongs) {
                    songsById[song.id] = song
                }
            }
            if (succeededAlbums == 0) {
                return@withLock 0
            }
            val fetchedSongs = songsById.values.toList()
            val fetchedAlbums = albumsById.values.toList()
            var committedCount = 0
            if (fetchedSongs.isNotEmpty() || fetchedAlbums.isNotEmpty()) {
                runInTransaction {
                    if (catalogGeneration(serverId) != startCatalogGen) return@runInTransaction
                    if (fetchedAlbums.isNotEmpty()) {
                        persistAlbums(
                            serverId = serverId,
                            albums = fetchedAlbums,
                            preserveMissingCopyright = true,
                        )
                    }
                    if (fetchedSongs.isNotEmpty()) {
                        // Server values overwrite playCount / playedAtEpochMs / userRating directly without max().
                        persistSongs(
                            serverId = serverId,
                            songs = fetchedSongs,
                            preserveExistingMetadata = true,
                        )
                        persistRecommendationMembership(serverId, fetchedSongs)
                        committedCount = fetchedSongs.size
                    }
                }
            }
            if (catalogGeneration(serverId) == startCatalogGen) {
                recoSignalLastRefreshedAtMs[serverId] = nowMsProvider()
            }
            committedCount
        }
    }

    override suspend fun ensureSongStubs(songs: List<Song>) {
        if (songs.isEmpty()) return
        val groupedByServer = songs.groupBy { it.serverId }
        database.withTransaction {
            groupedByServer.forEach { (serverId, serverSongs) ->
                val uniqueSongs = serverSongs
                    .distinctBy { it.id }
                    .map { com.amplayer.navidrome.core.model.PluginPayloadSanitizer.sanitizePluginSongStub(it) }
                songDao.insertMissingSongsWithRefs(
                    serverId = serverId.value,
                    songs = uniqueSongs.map { it.toEntity() },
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

    private fun directoryLedgerTarget(section: LibraryDirectorySection): Pair<CacheResourceKind, String> =
        when (section) {
            LibraryDirectorySection.MUSIC_FOLDERS ->
                CacheResourceKind.STATIC_DETAILS to DIRECTORY_MUSIC_FOLDERS_RESOURCE_ID
            LibraryDirectorySection.GENRES ->
                CacheResourceKind.STATIC_DETAILS to DIRECTORY_GENRES_RESOURCE_ID
            LibraryDirectorySection.PLAYLISTS ->
                CacheResourceKind.FAVORITES_AND_PLAYLISTS to DIRECTORY_PLAYLISTS_RESOURCE_ID
            LibraryDirectorySection.ARTISTS ->
                CacheResourceKind.ARTIST_ALBUMS to DIRECTORY_ARTISTS_RESOURCE_ID
        }

    private fun homeListResourceId(type: AlbumListType): String = "home:${type.name}"

    private companion object {
        const val PREFETCH_DISTANCE = 15
        const val HOME_SECTION_FETCH_MIN_SIZE = 12
        const val SEARCH_ARTIST_LIMIT = 20
        const val SEARCH_ALBUM_LIMIT = 20
        const val SEARCH_SONG_LIMIT = 50
        const val SQLITE_SAFE_IN_CLAUSE_LIMIT = 500
        const val DIRECTORY_MUSIC_FOLDERS_RESOURCE_ID = "directory:MUSIC_FOLDERS"
        const val DIRECTORY_GENRES_RESOURCE_ID = "directory:GENRES"
        const val DIRECTORY_PLAYLISTS_RESOURCE_ID = "directory:PLAYLISTS"
        const val DIRECTORY_ARTISTS_RESOURCE_ID = "directory:ARTISTS"
        const val STARRED_RESOURCE_ID = "starred"
        const val FULL_SONG_SYNC_LIST_TYPE = "FULL_LIBRARY_SEARCH3_SONGS"
        const val FULL_ALBUM_SYNC_LIST_TYPE = "FULL_LIBRARY_ALBUMS"
        const val RECO_SIGNAL_REFRESH_COOLDOWN_MS = 6L * 60L * 60L * 1_000L
        const val RECO_SIGNAL_ALBUM_LIST_SIZE = 20
        const val RECO_SIGNAL_MAX_ALBUMS = 16
    }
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
