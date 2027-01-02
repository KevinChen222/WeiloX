package com.amplayer.navidrome.core.database.repository

import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.LocalCatalogCounts
import com.amplayer.navidrome.core.database.LocalCatalogRoot
import com.amplayer.navidrome.core.database.LocalRootCatalog
import com.amplayer.navidrome.core.database.LocalRootPlaylist
import com.amplayer.navidrome.core.database.LocalRootSnapshotStatus
import com.amplayer.navidrome.core.database.SCANNED_PLAYLIST_PREFIX
import com.amplayer.navidrome.core.database.entity.PlaylistSongCrossRef
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.database.paging.AlbumRemoteMediator
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LibraryTechFilter
import com.amplayer.navidrome.core.model.LocalDirectoryListing
import com.amplayer.navidrome.core.model.LocalTechFacets
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Handles local folder root catalog persistence, directory node browsing, and local tech facet
 * queries backed by Room.
 */
internal class LocalFolderCatalogStore(
    private val database: AmPlayerDatabase,
    private val persistAlbums: suspend (ServerId, List<Album>, Boolean) -> Unit,
    private val persistSongs: suspend (ServerId, List<Song>, Boolean) -> Unit,
) {
    private val albumDao = database.albumDao()
    private val songDao = database.songDao()
    private val artistDao = database.artistDao()
    private val playlistDao = database.playlistDao()
    private val genreDao = database.genreDao()
    private val remoteKeyDao = database.remoteKeyDao()
    private val localFolderBrowseDao = database.localFolderBrowseDao()
    private val localCatalog = RoomLocalRootCatalog(database)

    suspend fun localRootStatuses(
        serverId: ServerId,
        roots: List<LocalCatalogRoot>,
    ): List<LocalRootSnapshotStatus> = localCatalog.statuses(serverId, roots)

    suspend fun markLocalRootPendingReconnect(serverId: ServerId, root: LocalCatalogRoot) =
        localCatalog.pending(serverId, root)

    suspend fun publishLocalRoot(
        serverId: ServerId,
        root: LocalCatalogRoot,
        roots: List<LocalCatalogRoot>,
        catalog: LocalRootCatalog,
    ): Map<String, String> = localCatalog.publish(serverId, root, roots, catalog)

    suspend fun refreshLocalRootPlaylistLinks(
        serverId: ServerId,
        root: LocalCatalogRoot,
        playlists: List<LocalRootPlaylist>,
    ) = localCatalog.refreshPlaylistLinks(serverId, root, playlists)

    suspend fun reconcileLocalRoots(
        serverId: ServerId,
        roots: List<LocalCatalogRoot>,
    ): Boolean = localCatalog.reconcile(serverId, roots)

    suspend fun localCatalogCounts(serverId: ServerId): LocalCatalogCounts = localCatalog.counts(serverId)

    suspend fun replaceLocalFolderLibrary(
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
                        playedAtEpochMs = listOfNotNull(prev.playedAtEpochMs, song.playedAtEpochMs).maxOrNull(),
                        userRating = prev.userRating ?: song.userRating,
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
                persistAlbums(serverId, mergedAlbums, false)
            }
            if (mergedSongs.isNotEmpty()) {
                persistSongs(serverId, mergedSongs, false)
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

    suspend fun loadLocalAlbums(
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
    fun observeLocalDirectoryListing(
        serverId: ServerId,
        rootId: String?,
        relativePath: String,
    ): Flow<LocalDirectoryListing> {
        val normalizedPath = LocalFolderNodeBuilder.normalizeDirectoryPath(relativePath)
        val scopedRootId = rootId?.takeIf { it.isNotBlank() }
        if (scopedRootId != null) {
            return observeDirectoryForRoot(serverId, scopedRootId, normalizedPath)
        }
        return localFolderBrowseDao.observeRootNodes(serverId.value)
            .distinctUntilChanged()
            .flatMapLatest { rootNodes ->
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
            .distinctUntilChanged()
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
        ).distinctUntilChanged(),
        localFolderBrowseDao.observeSongsInDirectory(
            serverId = serverId.value,
            rootId = rootId,
            relativeDirectoryPath = normalizedPath,
        ).distinctUntilChanged(),
    ) { folders, songs ->
        LocalDirectoryListing(
            rootId = rootId,
            currentPath = normalizedPath,
            folders = folders.map { it.toSummary() }.toImmutableList(),
            songs = songs.map { it.toDomain() }.toImmutableList(),
        )
    }.distinctUntilChanged()

    suspend fun getLocalDirectorySongsRecursive(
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

    suspend fun findSongDirectoryLocation(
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

    fun observeLocalSongsFiltered(
        serverId: ServerId,
        filter: LibraryTechFilter,
    ): Flow<ImmutableList<Song>> = localFolderBrowseDao.observeSongsMatchingNumericTech(
        serverId = serverId.value,
        minSampleRateHz = filter.minSampleRateHz,
        minBitDepth = filter.minBitDepth,
        channels = filter.channels,
    ).distinctUntilChanged().map { relations ->
        relations
            .asSequence()
            .map { it.toDomain() }
            .filter { filter.matches(it) }
            .toImmutableList()
    }.distinctUntilChanged()

    fun observeAvailableLocalTechFacets(
        serverId: ServerId,
    ): Flow<LocalTechFacets> = localFolderBrowseDao.observeSongTechFacetRows(serverId.value)
        .distinctUntilChanged()
        .map(LocalFolderNodeBuilder::buildTechFacets)
        .distinctUntilChanged()
}
