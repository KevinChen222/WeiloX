package com.amplayer.navidrome.core.database.repository

import androidx.paging.ExperimentalPagingApi
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import androidx.room.withTransaction
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.LibraryDirectorySection
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.dao.AlbumDao
import com.amplayer.navidrome.core.database.dao.ArtistDao
import com.amplayer.navidrome.core.database.dao.CacheFreshnessLedgerDao
import com.amplayer.navidrome.core.database.dao.GenreDao
import com.amplayer.navidrome.core.database.dao.MusicFolderDao
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.database.entity.AlbumListEntryEntity
import com.amplayer.navidrome.core.database.entity.ArtistEntity
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.database.paging.AlbumReleaseYearRemoteMediator
import com.amplayer.navidrome.core.database.paging.AlbumRemoteMediator
import com.amplayer.navidrome.core.database.paging.cacheResourceKind
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncScope
import com.amplayer.navidrome.core.source.SourceRegistry
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates remote home album lists, album paging mediators, directory freshness refreshes,
 * and album/artist/genre/music-folder detail syncs with generation-fenced Room commits.
 */
internal class RemoteCatalogSyncDelegate(
    private val database: AmPlayerDatabase,
    private val albumDao: AlbumDao,
    private val songDao: SongDao,
    private val artistDao: ArtistDao,
    private val genreDao: GenreDao,
    private val musicFolderDao: MusicFolderDao,
    private val ledgerDao: CacheFreshnessLedgerDao,
    private val sourceRegistry: SourceRegistry?,
    private val canMirrorRemoteCatalog: (ServerId) -> Boolean,
    private val otherCacheRepository: OtherCacheRepository,
    private val effectiveFolder: suspend (ServerId, String?) -> String?,
    private val catalogGeneration: (ServerId) -> Long,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit,
    private val persistAlbums: suspend (ServerId, List<Album>, Boolean) -> Unit,
    private val persistSongs: suspend (ServerId, List<Song>, Boolean) -> Unit,
) {
    private data class DirectoryKey(val scope: LibraryBrowseScope, val section: LibraryDirectorySection)
    private data class HomeListKey(val serverId: ServerId, val type: AlbumListType, val musicFolderId: String?)

    // Pure in-flight coalescers; authoritative TTL persistence lives in OtherCacheRepository.
    private val directoryRefreshes = FreshRequestCache<DirectoryKey, Unit>(ttlMs = 0L)
    private val homeListRefreshes = FreshRequestCache<HomeListKey, Unit>(ttlMs = 0L)
    private val newestMediators = ConcurrentHashMap<LibraryBrowseScope, AlbumRemoteMediator>()

    fun invalidate(serverId: ServerId) {
        directoryRefreshes.invalidate { it.scope.serverId == serverId }
        homeListRefreshes.invalidate { it.serverId == serverId }
        newestMediators.keys.removeIf { it.serverId == serverId }
    }

    @OptIn(ExperimentalPagingApi::class)
    private fun newestMediator(scope: LibraryBrowseScope): AlbumRemoteMediator = newestMediators.computeIfAbsent(scope) {
        val registry = checkNotNull(sourceRegistry) { "SourceRegistry unavailable for ${scope.serverId.value}" }
        AlbumRemoteMediator(
            serverId = scope.serverId, listType = AlbumListType.NEWEST, genre = null,
            musicFolderId = scope.musicFolderId, database = database, sourceRegistry = registry,
            currentGeneration = otherCacheRepository::currentGeneration,
            currentCatalogGeneration = { catalogGeneration(scope.serverId) },
            onRefreshCommitted = { startGen, isEmpty ->
                otherCacheRepository.markValidated(
                    serverId = scope.serverId, kind = CacheResourceKind.HOME_DYNAMIC_FEED,
                    resourceId = homeListResourceId(AlbumListType.NEWEST), folderScope = scope.musicFolderId.orEmpty(),
                    completeness = if (isEmpty) CacheCompleteness.EMPTY_CONFIRMED else CacheCompleteness.FULL,
                    expectedGeneration = startGen,
                )
            },
        )
    }

    suspend fun loadNewestAlbumsForHome(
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

    suspend fun loadCachedHomeAlbums(
        serverId: ServerId,
        type: AlbumListType,
        musicFolderId: String?,
        limit: Int,
    ): ImmutableList<Album> {
        if (limit <= 0) return persistentListOf()
        val folder = if (!canMirrorRemoteCatalog(serverId)) null else musicFolderId?.takeIf { it.isNotBlank() }
        return albumDao.getAlbumsForList(
            serverId = serverId.value,
            listType = type.name,
            filterKey = AlbumRemoteMediator.buildFilterKey(genre = null, musicFolderId = folder),
            limit = limit,
        ).map { it.toDomain() }.toImmutableList()
    }

    @OptIn(ExperimentalPagingApi::class)
    suspend fun loadHomeAlbumsIfStale(
        serverId: ServerId,
        type: AlbumListType,
        musicFolderId: String?,
        limit: Int,
        force: Boolean,
    ): Result<ImmutableList<Album>> = runSuspendCatching {
        if (limit <= 0) return@runSuspendCatching persistentListOf()
        val folder = if (!canMirrorRemoteCatalog(serverId)) null else musicFolderId?.takeIf { it.isNotBlank() }
        val cachedBefore = loadCachedHomeAlbums(serverId, type, folder, limit)
        if (!canMirrorRemoteCatalog(serverId) || sourceRegistry == null) return@runSuspendCatching cachedBefore

        val kind = type.cacheResourceKind()
        val resourceId = homeListResourceId(type)
        val folderScope = folder.orEmpty()

        if (!force &&
            cachedBefore.isNotEmpty() &&
            otherCacheRepository.isFresh(serverId, kind, resourceId, folderScope)
        ) {
            otherCacheRepository.touchAccessed(serverId, kind, resourceId, folderScope)
            return@runSuspendCatching cachedBefore
        }

        val refreshed = runSuspendCatching {
            if (type == AlbumListType.NEWEST) {
                val mediator = newestMediator(LibraryBrowseScope(serverId, folder))
                if (force) mediator.forceRefreshFirstPage() else mediator.refreshFirstPageIfStale()
            } else {
                homeListRefreshes.load(HomeListKey(serverId, type, folder), force = true) {
                    val startGen = otherCacheRepository.currentGeneration()
                    val startCatalogGen = catalogGeneration(serverId)
                    val remoteAlbums = sourceRegistry.syncCatalogPage(
                        serverId = serverId,
                        request = CatalogSyncPageRequest(
                            scope = CatalogSyncScope.ALBUM_LIST, cursor = "0",
                            limit = maxOf(limit, HOME_SECTION_FETCH_MIN_SIZE),
                            musicFolderId = folder, albumListType = type,
                        ),
                    ).getOrThrow().albums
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
                            persistAlbums(serverId, normalized, true)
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
            otherCacheRepository.markAttemptFailed(serverId, kind, resourceId, folderScope)
        }
        val cachedAfter = loadCachedHomeAlbums(serverId, type, folder, limit)
        if (force && refreshed.isFailure) refreshed.getOrThrow()
        if (cachedAfter.isEmpty()) refreshed.getOrThrow()
        cachedAfter
    }

    suspend fun refreshDirectoryIfStale(
        serverId: ServerId,
        section: LibraryDirectorySection,
        musicFolderId: String?,
        executeRefresh: suspend (ServerId, LibraryDirectorySection, String?) -> Result<Unit>,
    ): Result<Unit> = runSuspendCatching {
        if (!canMirrorRemoteCatalog(serverId)) return@runSuspendCatching
        val folder = if (section == LibraryDirectorySection.ARTISTS) {
            effectiveFolder(serverId, musicFolderId)
        } else {
            null
        }
        val (kind, resourceId) = directoryLedgerTarget(section)
        val folderScope = folder.orEmpty()
        if (otherCacheRepository.isFresh(serverId, kind, resourceId, folderScope)) {
            otherCacheRepository.touchAccessed(serverId, kind, resourceId, folderScope)
            return@runSuspendCatching
        }
        directoryRefreshes.load(DirectoryKey(LibraryBrowseScope(serverId, folder), section), force = true) {
            // Re-check inside coalesced flight in case a previous caller just validated this section.
            if (otherCacheRepository.isFresh(serverId, kind, resourceId, folderScope)) return@load
            val result = executeRefresh(serverId, section, folder)
            if (result.isFailure) {
                otherCacheRepository.markAttemptFailed(serverId, kind, resourceId, folderScope)
            }
            result.getOrThrow()
        }
    }

    @OptIn(ExperimentalPagingApi::class)
    fun pagedAlbums(
        serverId: ServerId,
        type: AlbumListType,
        genre: String?,
        musicFolderId: String?,
    ): Flow<PagingData<Album>> {
        val remoteAllowed = canMirrorRemoteCatalog(serverId) && sourceRegistry != null
        val normalizedFolder = if (!remoteAllowed) null else musicFolderId?.takeIf { it.isNotBlank() }
        val filterKey = AlbumRemoteMediator.buildFilterKey(genre = genre, musicFolderId = normalizedFolder)
        return Pager(
            config = albumCatalogPagingConfig(),
            remoteMediator = if (!remoteAllowed) null
            else if (type == AlbumListType.NEWEST && genre == null) {
                newestMediator(LibraryBrowseScope(serverId, normalizedFolder)).forNewestPager()
            } else {
                AlbumRemoteMediator(
                    serverId = serverId, listType = type, genre = genre, musicFolderId = normalizedFolder,
                    database = database, sourceRegistry = sourceRegistry!!,
                    currentGeneration = otherCacheRepository::currentGeneration,
                    currentCatalogGeneration = { catalogGeneration(serverId) },
                    onRefreshCommitted = { startGen, isEmpty ->
                        otherCacheRepository.markValidated(
                            serverId = serverId, kind = type.cacheResourceKind(),
                            resourceId = if (genre == null) homeListResourceId(type) else "paged:${type.name}:$genre",
                            folderScope = normalizedFolder.orEmpty(),
                            completeness = if (isEmpty) CacheCompleteness.EMPTY_CONFIRMED else CacheCompleteness.FULL,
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
    fun pagedAlbumsByReleaseYear(
        serverId: ServerId,
        descending: Boolean,
        musicFolderId: String?,
    ): Flow<PagingData<Album>> {
        val remoteAllowed = canMirrorRemoteCatalog(serverId) && sourceRegistry != null
        val effectiveFolderId = if (!remoteAllowed) null else musicFolderId?.takeIf { it.isNotBlank() }
        return Pager(
            config = albumCatalogPagingConfig(),
            remoteMediator = if (!remoteAllowed) null else AlbumReleaseYearRemoteMediator(
                serverId = serverId, musicFolderId = effectiveFolderId, database = database,
                sourceRegistry = sourceRegistry!!, currentGeneration = otherCacheRepository::currentGeneration,
                currentCatalogGeneration = { catalogGeneration(serverId) },
                onRefreshCommitted = { startGen, isEmpty ->
                    otherCacheRepository.markValidated(
                        serverId = serverId, kind = CacheResourceKind.CATALOG_PAGED_LIST,
                        resourceId = "paged:${AlbumReleaseYearRemoteMediator.RELEASE_YEAR_SYNC_KEY}",
                        folderScope = effectiveFolderId.orEmpty(),
                        completeness = if (isEmpty) CacheCompleteness.EMPTY_CONFIRMED else CacheCompleteness.FULL,
                        expectedGeneration = startGen,
                    )
                },
            ),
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

    fun observeAlbumDetail(
        serverId: ServerId,
        albumId: String,
    ): Flow<AlbumWithSongs?> = combine(
        albumDao.observeAlbum(serverId = serverId.value, albumId = albumId).distinctUntilChanged(),
        songDao.observeSongsByAlbum(serverId = serverId.value, albumId = albumId).distinctUntilChanged(),
    ) { albumWithRelations, songRelations ->
        albumWithRelations?.let {
            AlbumWithSongs(
                album = it.toDomain(),
                songs = songRelations.map { song -> song.toDomain() }.toImmutableList(),
            )
        }
    }.distinctUntilChanged()

    suspend fun getAlbumDetail(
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

    suspend fun isAlbumDetailFresh(
        serverId: ServerId,
        albumId: String,
    ): Boolean {
        if (!canMirrorRemoteCatalog(serverId)) return true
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

    suspend fun refreshAlbumDetail(
        serverId: ServerId,
        albumId: String,
    ): Result<AlbumWithSongs> = runSuspendCatching {
        if (!canMirrorRemoteCatalog(serverId) || sourceRegistry == null) {
            val album = albumDao.getAlbum(serverId = serverId.value, albumId = albumId)?.toDomain()
                ?: throw NoSuchElementException("Local album not found: $albumId")
            val songs = songDao.getSongsByAlbum(serverId = serverId.value, albumId = albumId)
                .map { it.toDomain() }.toImmutableList()
            return@runSuspendCatching AlbumWithSongs(album = album, songs = songs)
        }
        val startGen = otherCacheRepository.currentGeneration()
        val startCatalogGen = catalogGeneration(serverId)
        val existingAlbum = albumDao.getAlbum(serverId = serverId.value, albumId = albumId)?.toDomain()
        val seedAlbum = existingAlbum ?: Album(id = albumId, serverId = serverId, title = albumId, displayArtist = "")
        val rawDetail = sourceRegistry.getAlbumDetail(serverId, seedAlbum, page = 1).getOrThrow().toAlbumWithSongs()
        currentCoroutineContext().ensureActive()
        check(rawDetail.album.serverId == serverId && rawDetail.songs.all { it.serverId == serverId }) {
            "Album detail does not match the requested server"
        }
        // Normalize album ID and every song's albumId to the requested albumId so Room's
        // observeSongsByAlbum(serverId, albumId) always finds returned tracks even if the server
        // omitted song.albumId or returned a whitespace/alias variant of the album ID.
        val normalizedSongs = rawDetail.songs.map { song ->
            val resolvedTitle = song.albumTitle ?: rawDetail.album.title
            if (song.albumId == albumId && song.albumTitle == resolvedTitle) song
            else song.copy(albumId = albumId, albumTitle = resolvedTitle)
        }.toImmutableList()
        val normalizedAlbum = mergeAlbumWithExisting(
            incoming = rawDetail.album.copy(
                id = albumId,
                songCount = maxOf(rawDetail.album.songCount, normalizedSongs.size),
            ),
            existing = existingAlbum,
        )
        val detail = AlbumWithSongs(album = normalizedAlbum, songs = normalizedSongs)
        val incomingSongIds = normalizedSongs.mapTo(HashSet(normalizedSongs.size)) { it.id }
        runInTransaction {
            if (catalogGeneration(serverId) != startCatalogGen) return@runInTransaction
            val previousSongIds = songDao.getSongsByAlbum(serverId = serverId.value, albumId = albumId)
                .map { it.song.id }
            persistAlbums(serverId, listOf(normalizedAlbum), true)
            persistSongs(serverId, normalizedSongs, false)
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

    suspend fun refreshArtists(
        serverId: ServerId,
        musicFolderId: String?,
    ): Result<Unit> = runSuspendCatching {
        if (!canMirrorRemoteCatalog(serverId) || sourceRegistry == null) return@runSuspendCatching
        val normalizedFolder = musicFolderId?.takeIf { it.isNotBlank() }
        val startGen = otherCacheRepository.currentGeneration()
        val startCatalogGen = catalogGeneration(serverId)
        val artists = sourceRegistry.syncCatalogPage(
            serverId, CatalogSyncPageRequest(scope = CatalogSyncScope.ARTISTS, musicFolderId = normalizedFolder),
        ).getOrThrow().artists
        currentCoroutineContext().ensureActive()
        check(artists.all { it.serverId == serverId }) { "Artists belong to a different server" }
        database.withTransaction {
            if (otherCacheRepository.currentGeneration() != startGen ||
                catalogGeneration(serverId) != startCatalogGen
            ) {
                return@withTransaction
            }
            if (artists.isNotEmpty()) {
                val existingById = HashMap<String, ArtistEntity>(artists.size)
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

    suspend fun isArtistDetailFresh(
        serverId: ServerId,
        artistId: String,
    ): Boolean {
        if (!canMirrorRemoteCatalog(serverId)) return true
        val fresh = otherCacheRepository.isFresh(
            serverId = serverId, kind = CacheResourceKind.ARTIST_ALBUMS, resourceId = artistId,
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

    suspend fun refreshArtistDetail(
        serverId: ServerId,
        artistId: String,
    ): Result<ArtistWithAlbums> = runSuspendCatching {
        if (!canMirrorRemoteCatalog(serverId) || sourceRegistry == null) {
            val artist = artistDao.getArtist(serverId = serverId.value, artistId = artistId)?.toDomain()
                ?: throw NoSuchElementException("Local artist not found: $artistId")
            val albums = albumDao.getAlbumsByArtist(serverId = serverId.value, artistId = artistId)
                .map { it.toDomain() }.toImmutableList()
            return@runSuspendCatching ArtistWithAlbums(artist = artist, albums = albums)
        }
        val startGen = otherCacheRepository.currentGeneration()
        val startCatalogGen = catalogGeneration(serverId)
        val artistDetail = sourceRegistry.getArtistDetail(
            serverId, Artist(id = artistId, serverId = serverId, name = artistId), page = 1,
        ).getOrThrow()
        val rawDetail = ArtistWithAlbums(artist = artistDetail.artist, albums = artistDetail.albums.items)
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
            persistAlbums(serverId, detail.albums, true)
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

    suspend fun refreshGenres(serverId: ServerId): Result<Unit> = runSuspendCatching {
        val registry = sourceRegistry ?: return@runSuspendCatching
        if (!canMirrorRemoteCatalog(serverId) || registry.capabilitiesFor(serverId)?.supportsGenres != true) {
            return@runSuspendCatching
        }
        val startGen = otherCacheRepository.currentGeneration()
        val startCatalogGen = catalogGeneration(serverId)
        val genres = registry.getGenres(serverId).getOrThrow()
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

    suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = runSuspendCatching {
        val registry = sourceRegistry ?: return@runSuspendCatching
        if (!canMirrorRemoteCatalog(serverId) || registry.capabilitiesFor(serverId)?.supportsMusicFolders != true) {
            return@runSuspendCatching
        }
        val startGen = otherCacheRepository.currentGeneration()
        val startCatalogGen = catalogGeneration(serverId)
        val folders = registry.getMusicFolders(serverId).getOrThrow()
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

    fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> =
        artistDao.observeArtists(serverId.value)
            .distinctUntilChanged()
            .map { entities ->
                entities.map { it.toDomain() }.toImmutableList()
            }

    fun observeArtistDetail(
        serverId: ServerId,
        artistId: String,
    ): Flow<ArtistWithAlbums?> = combine(
        artistDao.observeArtist(serverId = serverId.value, artistId = artistId).distinctUntilChanged(),
        albumDao.observeAlbumsByArtist(serverId = serverId.value, artistId = artistId).distinctUntilChanged(),
    ) { artistEntity, albumRelations ->
        artistEntity?.let {
            ArtistWithAlbums(
                artist = it.toDomain(),
                albums = albumRelations.map { album -> album.toDomain() }.toImmutableList(),
            )
        }
    }.distinctUntilChanged()

    suspend fun getArtistDetail(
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

    fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> =
        genreDao.observeGenres(serverId.value)
            .distinctUntilChanged()
            .map { entities ->
                entities.map { it.toDomain() }.toImmutableList()
            }

    fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> =
        musicFolderDao.observeMusicFolders(serverId.value)
            .distinctUntilChanged()
            .map { entities ->
                entities.map { it.toDomain() }.toImmutableList()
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

    private fun mergeAlbumWithExisting(incoming: Album, existing: Album?): Album {
        if (existing == null) return incoming
        val resolvedTitle = if (incoming.title.isNotBlank() && incoming.title != incoming.id) {
            incoming.title
        } else {
            existing.title.ifBlank { incoming.title }
        }
        return incoming.copy(
            title = resolvedTitle,
            displayArtist = incoming.displayArtist.ifBlank { existing.displayArtist },
            artistId = incoming.artistId?.takeIf { it.isNotBlank() } ?: existing.artistId,
            artists = incoming.artists.ifEmpty { existing.artists },
            albumArtists = incoming.albumArtists.ifEmpty { existing.albumArtists },
            coverArtId = incoming.coverArtId?.takeIf { it.isNotBlank() } ?: existing.coverArtId,
            year = incoming.year ?: existing.year,
            genres = incoming.genres.ifEmpty { existing.genres },
            durationSec = if (incoming.durationSec > 0) incoming.durationSec else existing.durationSec,
            isCompilation = incoming.isCompilation || existing.isCompilation,
            discTitles = incoming.discTitles.ifEmpty { existing.discTitles },
            musicFolderId = incoming.musicFolderId ?: existing.musicFolderId,
            copyright = incoming.copyright?.takeIf { it.isNotBlank() } ?: existing.copyright,
            recordLabel = incoming.recordLabel?.takeIf { it.isNotBlank() } ?: existing.recordLabel,
            catalogNumber = incoming.catalogNumber?.takeIf { it.isNotBlank() } ?: existing.catalogNumber,
            releaseVersion = incoming.releaseVersion?.takeIf { it.isNotBlank() } ?: existing.releaseVersion,
            originalReleaseDate = incoming.originalReleaseDate?.takeIf { it.isNotBlank() } ?: existing.originalReleaseDate,
            musicBrainzId = incoming.musicBrainzId?.takeIf { it.isNotBlank() } ?: existing.musicBrainzId,
            sourcePayloadJson = incoming.sourcePayloadJson?.takeIf { it.isNotBlank() } ?: existing.sourcePayloadJson,
            releaseTypes = incoming.releaseTypes.ifEmpty { existing.releaseTypes },
            description = incoming.description?.takeIf { it.isNotBlank() } ?: existing.description,
            isExplicit = incoming.isExplicit ?: existing.isExplicit,
        )
    }

    private fun homeListResourceId(type: AlbumListType): String = "home:${type.name}"

    internal companion object {
        const val HOME_SECTION_FETCH_MIN_SIZE = 12
        const val DIRECTORY_MUSIC_FOLDERS_RESOURCE_ID = "directory:MUSIC_FOLDERS"
        const val DIRECTORY_GENRES_RESOURCE_ID = "directory:GENRES"
        const val DIRECTORY_PLAYLISTS_RESOURCE_ID = "directory:PLAYLISTS"
        const val DIRECTORY_ARTISTS_RESOURCE_ID = "directory:ARTISTS"

        /**
         * Shared Paging 3 config for Room-backed album lists. Keeps `enablePlaceholders = true` so
         * Room invalidations (e.g. `refreshAlbumDetail` upserting album metadata when opening an
         * album) preserve exact item counts and list indices instead of collapsing `itemsBefore`
         * and clamping/jumping the scroll position.
         */
        internal fun albumCatalogPagingConfig(
            pageSize: Int = AlbumRemoteMediator.DEFAULT_PAGE_SIZE,
            prefetchDistance: Int = REPOSITORY_PREFETCH_DISTANCE,
        ): PagingConfig = PagingConfig(
            pageSize = pageSize,
            initialLoadSize = pageSize,
            prefetchDistance = prefetchDistance,
            enablePlaceholders = true,
        )
    }
}
