package com.amplayer.navidrome.ui.browse

import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.network.CoverArtworkAlbum
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.ui.ActiveTrackIndicator
import com.amplayer.navidrome.ui.LibraryArtistsState
import com.amplayer.navidrome.ui.LibraryCountsState
import com.amplayer.navidrome.ui.LibraryOverviewState
import com.amplayer.navidrome.ui.MiniPlayerSnapshot
import com.amplayer.navidrome.ui.buildLibraryArtistsState
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.resolveMiniPlayerHasNext
import com.amplayer.navidrome.ui.withoutTickingPosition
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

internal fun applyPluginLikedOverlay(
    state: PlaybackUiState,
    pluginServerId: ServerId?,
    likedSongIds: Set<String>,
    hasAuthoritativeLikes: Boolean,
): PlaybackUiState {
    val current = state.currentSong
    return if (current != null &&
        current.serverId.isPluginId &&
        current.serverId == pluginServerId &&
        (hasAuthoritativeLikes || current.id in likedSongIds)
    ) {
        val liked = current.id in likedSongIds
        if (current.isStarred != liked) state.copy(currentSong = current.copy(isStarred = liked)) else state
    } else {
        state
    }
}

internal fun resolveNowPlayingPlaybackStateSnapshot(
    playbackState: PlaybackUiState,
    pluginLibraryState: PluginLibraryState,
): PlaybackUiState = applyPluginLikedOverlay(
    state = playbackState.withoutTickingPosition(),
    pluginServerId = pluginLibraryState.serverId,
    likedSongIds = pluginLibraryState.likedSongIds,
    hasAuthoritativeLikes = pluginLibraryState.hasLoadedLikedSongIds || pluginLibraryState.likedSongsPage > 0,
)

/**
 * Cohesive builder for Room catalog/Paging 3 streams (strictly short-circuited on plugins with
 * `supportsFullCatalogSync == false` except lightweight `observeDevicePlaylists`) and non-ticking
 * derived playback UI slices.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class CatalogBrowseFlows(
    scope: CoroutineScope,
    activeServer: StateFlow<ServerConfig?>,
    playbackState: StateFlow<PlaybackUiState>,
    pluginLibraryState: StateFlow<PluginLibraryState>,
    selectedAlbumSortOrder: StateFlow<LibraryAlbumSortOrder>,
    selectedSongSortOrder: StateFlow<LibrarySongSortOrder>,
    selectedGenre: StateFlow<String?>,
    private val libraryRepository: LibraryRepository,
    playbackPersistenceRepository: PlaybackPersistenceRepository,
    private val sourceRegistry: SourceRegistry? = null,
) {
    private val roomCatalogServer: StateFlow<ServerConfig?> = combine(
        activeServer,
        pluginLibraryState.map { it.serverId to it.capabilities.supportsFullCatalogSync }.distinctUntilChanged(),
        sourceRegistry?.sources
            ?.map { list -> list.associate { it.serverId to it.capabilities.supportsFullCatalogSync } }
            ?.distinctUntilChanged()
            ?: flowOf(emptyMap()),
    ) { server, (pluginSid, pluginSync), registrySyncMap ->
        val syncedPluginCaps = if (server != null && server.isPlugin) {
            val regSync = registrySyncMap[server.id] ?: sourceRegistry?.capabilitiesFor(server.id)?.supportsFullCatalogSync
            val effectiveSync = regSync ?: (pluginSid == server.id && pluginSync)
            SourceCapabilities(supportsFullCatalogSync = effectiveSync)
        } else {
            null
        }
        server?.takeIf { it.usesRoomCatalogMirror(sourceRegistry, syncedPluginCaps) }
    }.distinctUntilChanged().stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = activeServer.value?.takeIf { it.usesRoomCatalogMirror(sourceRegistry) },
    )

    val activeSupportsFullCatalogSync: StateFlow<Boolean> = roomCatalogServer
        .map { it != null }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = roomCatalogServer.value != null,
        )
    val nowPlayingPlaybackState: StateFlow<PlaybackUiState> = combine(
        playbackState.map { it.withoutTickingPosition() }.distinctUntilChanged(),
        pluginLibraryState
            .map { Triple(it.serverId, it.likedSongIds, it.hasLoadedLikedSongIds || it.likedSongsPage > 0) }
            .distinctUntilChanged(),
    ) { state, (pluginServerId, likedSongIds, hasAuthoritativeLikes) ->
        applyPluginLikedOverlay(
            state = state,
            pluginServerId = pluginServerId,
            likedSongIds = likedSongIds,
            hasAuthoritativeLikes = hasAuthoritativeLikes,
        )
    }.distinctUntilChanged().stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = resolveNowPlayingPlaybackStateSnapshot(
            playbackState = playbackState.value,
            pluginLibraryState = pluginLibraryState.value,
        ),
    )

    val playbackPositionMs: StateFlow<Long> = playbackState
        .map { it.positionMs }
        .distinctUntilChanged()
        .stateIn(scope = scope, started = SharingStarted.WhileSubscribed(5_000L), initialValue = playbackState.value.positionMs)

    val hasCurrentSong: StateFlow<Boolean> = playbackState
        .map { it.currentSong != null }
        .distinctUntilChanged()
        .stateIn(scope = scope, started = SharingStarted.WhileSubscribed(5_000L), initialValue = playbackState.value.currentSong != null)

    val activeTrackIndicator: StateFlow<ActiveTrackIndicator> = playbackState
        .map { ActiveTrackIndicator(songId = it.currentSong?.id, isPlaying = it.isPlaying) }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = ActiveTrackIndicator(
                songId = playbackState.value.currentSong?.id,
                isPlaying = playbackState.value.isPlaying,
            ),
        )

    val miniPlayerSnapshot: StateFlow<MiniPlayerSnapshot?> = playbackState
        .map { state ->
            state.currentSong?.let { song ->
                MiniPlayerSnapshot(
                    songId = song.id,
                    serverId = song.serverId,
                    title = song.title,
                    displayArtist = song.displayArtist,
                    coverArtId = song.coverArtId,
                    isPlaying = state.isPlaying,
                    isBuffering = state.isBuffering,
                    hasNext = resolveMiniPlayerHasNext(state),
                    coverAlbum = CoverArtworkAlbum.from(song),
                )
            }
        }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = playbackState.value.currentSong?.let { song ->
                MiniPlayerSnapshot(
                    songId = song.id,
                    serverId = song.serverId,
                    title = song.title,
                    displayArtist = song.displayArtist,
                    coverArtId = song.coverArtId,
                    isPlaying = playbackState.value.isPlaying,
                    isBuffering = playbackState.value.isBuffering,
                    hasNext = resolveMiniPlayerHasNext(playbackState.value),
                    coverAlbum = CoverArtworkAlbum.from(song),
                )
            },
        )

    val recentHistory: StateFlow<ImmutableList<Song>> = activeServer
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { serverId ->
            if (serverId == null) flowOf(persistentListOf())
            else playbackPersistenceRepository.observeRecentHistory(serverId)
        }
        .stateIn(scope = scope, started = SharingStarted.WhileSubscribed(5_000L), initialValue = persistentListOf())

    fun observeDevicePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> =
        libraryRepository.observePlaylists(serverId)
            .map { list -> list.filter { it.isDevicePlaylist }.toImmutableList() }
            .distinctUntilChanged()

    val devicePlaylists: StateFlow<ImmutableList<Playlist>> = activeServer
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { serverId ->
            if (serverId == null) flowOf(persistentListOf()) else observeDevicePlaylists(serverId)
        }
        .stateIn(scope = scope, started = SharingStarted.WhileSubscribed(5_000L), initialValue = persistentListOf())

    val libraryArtists: StateFlow<LibraryArtistsState> = roomCatalogServer
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { serverId ->
            if (serverId == null) {
                flowOf(LibraryArtistsState())
            } else {
                libraryRepository.observeArtists(serverId)
                    .distinctUntilChanged()
                    .map(::buildLibraryArtistsState)
                    .distinctUntilChanged()
                    .flowOn(Dispatchers.Default)
            }
        }
        .stateIn(scope = scope, started = SharingStarted.WhileSubscribed(5_000L), initialValue = LibraryArtistsState())

    val libraryMusicFolders: StateFlow<ImmutableList<MusicFolder>> = roomCatalogServer
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { serverId ->
            if (serverId == null) {
                flowOf(persistentListOf())
            } else {
                libraryRepository.observeMusicFolders(serverId).distinctUntilChanged()
            }
        }
        .stateIn(scope = scope, started = SharingStarted.WhileSubscribed(5_000L), initialValue = persistentListOf())

    val libraryOverview: StateFlow<LibraryOverviewState> = roomCatalogServer
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { serverId ->
            if (serverId == null) {
                flowOf(LibraryOverviewState())
            } else {
                val sortedArtistsFlow = libraryRepository.observeArtists(serverId)
                    .distinctUntilChanged()
                    .map(::buildLibraryArtistsState)
                val visiblePlaylistsFlow = libraryRepository.observePlaylists(serverId)
                    .distinctUntilChanged()
                combine(
                    sortedArtistsFlow,
                    visiblePlaylistsFlow,
                    libraryRepository.observeGenres(serverId).distinctUntilChanged(),
                    libraryRepository.observeStarred(serverId).distinctUntilChanged(),
                    libraryRepository.observeMusicFolders(serverId).distinctUntilChanged(),
                ) { artistsState, visiblePlaylists, genres, starred, folders ->
                    LibraryOverviewState(
                        artists = artistsState.artists,
                        playlists = visiblePlaylists,
                        genres = genres,
                        starred = starred,
                        musicFolders = folders,
                        sortedArtists = artistsState.sortedArtists,
                        artistLetterIndexMap = artistsState.artistLetterIndexMap,
                    )
                }.combine(libraryRepository.observeSongCount(serverId).distinctUntilChanged()) { state, songCount ->
                    state.copy(songCount = songCount)
                }.distinctUntilChanged().flowOn(Dispatchers.Default)
            }
        }
        .stateIn(scope = scope, started = SharingStarted.WhileSubscribed(5_000L), initialValue = LibraryOverviewState())

    val realAlbumCount: StateFlow<Int> = roomCatalogServer
        .map { server -> server?.let { it.id to it.musicFolderId } }
        .distinctUntilChanged()
        .flatMapLatest { serverPair ->
            if (serverPair == null) flowOf(0)
            else libraryRepository.observeAlbumCount(serverId = serverPair.first, musicFolderId = serverPair.second)
        }
        .stateIn(scope = scope, started = SharingStarted.WhileSubscribed(5_000L), initialValue = 0)

    val libraryCounts: StateFlow<LibraryCountsState> = combine(activeServer, roomCatalogServer) { server, roomServer ->
        server?.let { Triple(it.id, it.musicFolderId, roomServer?.id == it.id) }
    }
        .distinctUntilChanged()
        .flatMapLatest { serverSpec ->
            if (serverSpec == null) {
                flowOf(LibraryCountsState())
            } else {
                val (serverId, musicFolderId, usesRoomCatalog) = serverSpec
                if (!usesRoomCatalog) {
                    observeDevicePlaylists(serverId)
                        .map { deviceList -> LibraryCountsState(playlistCount = deviceList.size) }
                        .distinctUntilChanged()
                } else {
                    combine(
                        libraryRepository.observePlaylistCount(serverId),
                        libraryRepository.observeArtistCount(serverId),
                        libraryRepository.observeAlbumCount(serverId, musicFolderId),
                        libraryRepository.observeSongCount(serverId),
                        libraryRepository.observeGenreCount(serverId),
                    ) { playlists, artists, albums, songs, genres ->
                        LibraryCountsState(
                            playlistCount = playlists,
                            artistCount = artists,
                            albumCount = albums,
                            songCount = songs,
                            genreCount = genres,
                        )
                    }.combine(
                        combine(
                            libraryRepository.observeStarredCount(serverId),
                            libraryRepository.observeMusicFolderCount(serverId),
                        ) { starred, folders -> starred to folders },
                    ) { base, (starred, folders) ->
                        base.copy(starredCount = starred, musicFolderCount = folders)
                    }.distinctUntilChanged()
                }
            }
        }
        .stateIn(scope = scope, started = SharingStarted.WhileSubscribed(5_000L), initialValue = LibraryCountsState())

    val libraryGenres: StateFlow<ImmutableList<Genre>> = roomCatalogServer
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { serverId ->
            if (serverId == null) flowOf(persistentListOf()) else libraryRepository.observeGenres(serverId)
        }
        .stateIn(scope = scope, started = SharingStarted.WhileSubscribed(5_000L), initialValue = persistentListOf())

    val libraryPlaylists: StateFlow<ImmutableList<Playlist>> = roomCatalogServer
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { serverId ->
            if (serverId == null) {
                flowOf(persistentListOf())
            } else {
                libraryRepository.observePlaylists(serverId)
                    .distinctUntilChanged()
            }
        }
        .stateIn(scope = scope, started = SharingStarted.WhileSubscribed(5_000L), initialValue = persistentListOf())

    val starredItems: StateFlow<StarredItems> = roomCatalogServer
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { serverId ->
            if (serverId == null) flowOf(StarredItems()) else libraryRepository.observeStarred(serverId)
        }
        .stateIn(scope = scope, started = SharingStarted.WhileSubscribed(5_000L), initialValue = StarredItems())

    val pagedAllSongs: Flow<PagingData<Song>> = combine(
        roomCatalogServer.map { it?.id }.distinctUntilChanged(),
        selectedSongSortOrder,
    ) { serverId, sortOrder -> serverId to sortOrder }.flatMapLatest { (serverId, sortOrder) ->
        if (serverId == null) flowOf(PagingData.empty())
        else libraryRepository.pagedAllSongs(serverId = serverId, sortOrder = sortOrder)
    }.cachedIn(scope)

    val pagedRecentlyAddedAlbums: Flow<PagingData<Album>> = roomCatalogServer
        .map { server -> server?.let { it.id to it.musicFolderId } }
        .distinctUntilChanged()
        .flatMapLatest { serverPair ->
            if (serverPair == null) {
                flowOf(PagingData.empty())
            } else {
                libraryRepository.pagedAlbums(
                    serverId = serverPair.first,
                    sortOrder = LibraryAlbumSortOrder.RECENTLY_ADDED,
                    musicFolderId = serverPair.second,
                )
            }
        }
        .cachedIn(scope)

    val pagedAlbums: Flow<PagingData<Album>> = combine(
        roomCatalogServer.map { server -> server?.let { it.id to it.musicFolderId } }.distinctUntilChanged(),
        selectedAlbumSortOrder,
    ) { serverPair, sortOrder -> serverPair to sortOrder }.flatMapLatest { (serverPair, sortOrder) ->
        if (serverPair == null) {
            flowOf(PagingData.empty())
        } else {
            libraryRepository.pagedAlbums(
                serverId = serverPair.first,
                sortOrder = sortOrder,
                musicFolderId = serverPair.second,
            )
        }
    }.cachedIn(scope)

    val allSongs: StateFlow<ImmutableList<Song>> = combine(
        roomCatalogServer.map { it?.id }.distinctUntilChanged(),
        selectedSongSortOrder,
    ) { serverId, sortOrder -> serverId to sortOrder }.flatMapLatest { (serverId, sortOrder) ->
        if (serverId == null) flowOf(persistentListOf())
        else libraryRepository.observeAllSongs(serverId = serverId, sortOrder = sortOrder)
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 1_000L, replayExpirationMillis = 0L),
        initialValue = persistentListOf(),
    )

    val pagedGenreAlbums: Flow<PagingData<Album>> = combine(
        roomCatalogServer.map { server -> server?.let { it.id to it.musicFolderId } }.distinctUntilChanged(),
        selectedGenre,
    ) { serverPair, genre -> serverPair to genre }.flatMapLatest { (serverPair, genre) ->
        if (serverPair == null || genre.isNullOrBlank()) {
            flowOf(PagingData.empty())
        } else {
            libraryRepository.pagedAlbums(
                serverId = serverPair.first,
                type = AlbumListType.BY_GENRE,
                genre = genre,
                musicFolderId = serverPair.second,
            )
        }
    }.cachedIn(scope)
}
