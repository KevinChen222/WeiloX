package com.amplayer.navidrome.ui

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.amplayer.navidrome.core.database.LibraryDirectorySection
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.LibraryTechFilter
import com.amplayer.navidrome.core.model.LocalDirectoryListing
import com.amplayer.navidrome.core.model.LocalDirectorySortOrder
import com.amplayer.navidrome.core.model.LocalTechFacets
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.subsonic.CoverArtworkAlbum
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.local.LocalFolderLibraryManager
import com.amplayer.navidrome.ui.local.LocalDirectorySortMode
import com.amplayer.navidrome.ui.local.LocalFolderBrowserLogic
import com.amplayer.navidrome.ui.local.LocalFolderNavLocation
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.net.ssl.SSLException
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class AlbumQuickPlayMode {
    PLAY_NOW,
    SHUFFLE,
    PLAY_NEXT,
    PLAY_LATER,
}

@Immutable
data class LibraryCountsState(
    val playlistCount: Int = 0,
    val artistCount: Int = 0,
    val albumCount: Int = 0,
    val songCount: Int = 0,
    val genreCount: Int = 0,
    val starredCount: Int = 0,
    val musicFolderCount: Int = 0,
)

@Immutable
data class LibraryOverviewState(
    val artists: ImmutableList<Artist> = persistentListOf(),
    val playlists: ImmutableList<Playlist> = persistentListOf(),
    val genres: ImmutableList<Genre> = persistentListOf(),
    val starred: StarredItems = StarredItems(),
    val musicFolders: ImmutableList<MusicFolder> = persistentListOf(),
    val sortedArtists: ImmutableList<Artist> = artists,
    val artistLetterIndexMap: ImmutableMap<Char, Int> = persistentMapOf(),
    val songCount: Int = 0,
)

internal fun buildLibraryOverviewState(
    artists: ImmutableList<Artist>,
    playlists: ImmutableList<Playlist>,
    genres: ImmutableList<Genre>,
    starred: StarredItems,
    musicFolders: ImmutableList<MusicFolder>,
): LibraryOverviewState {
    val sorted = artists.sortedBy { it.name.lowercase() }.toImmutableList()
    val letterMap = buildMap<Char, Int> {
        sorted.forEachIndexed { index, artist ->
            val ch = artist.name.trim().firstOrNull()?.uppercaseChar()
            val letter = if (ch != null && ch in 'A'..'Z') ch else '#'
            if (letter !in this) {
                this[letter] = index
            }
        }
    }.toImmutableMap()
    return LibraryOverviewState(
        artists = artists,
        playlists = playlists,
        genres = genres,
        starred = starred,
        musicFolders = musicFolders,
        sortedArtists = sorted,
        artistLetterIndexMap = letterMap,
    )
}

@Immutable
data class ListenNowSectionsState(
    val heroAlbums: ImmutableList<Album> = persistentListOf(),
    val recentAlbums: ImmutableList<Album> = persistentListOf(),
    val newestAlbums: ImmutableList<Album> = persistentListOf(),
    val frequentAlbums: ImmutableList<Album> = persistentListOf(),
    val starredAlbums: ImmutableList<Album> = persistentListOf(),
    val randomAlbums: ImmutableList<Album> = persistentListOf(),
)

/**
 * Strips high-frequency ticking fields (`positionMs`, `queueSnapshot.positionMs`, and
 * `sleepTimerState`, which Now Playing observes separately) so [LibraryBrowseViewModel.nowPlayingPlaybackState]
 * remains invariant across periodic playback ticks.
 */
internal fun PlaybackUiState.withoutTickingPosition(): PlaybackUiState = copy(
    positionMs = 0L,
    queueSnapshot = queueSnapshot.copy(positionMs = 0L),
    sleepTimerState = SleepTimerState(),
)

/**
 * Narrow, `positionMs`-free active track indicator so browse/detail rows never recompose
 * on playback position ticks.
 */
@Immutable
data class ActiveTrackIndicator(
    val songId: String? = null,
    val isPlaying: Boolean = false,
)

/**
 * Narrow, `positionMs`-free snapshot for MiniPlayer chrome and PlayerSheetOverlay pre-warming.
 */
@Immutable
data class MiniPlayerSnapshot(
    val songId: String,
    val serverId: ServerId,
    val title: String,
    val displayArtist: String,
    val coverArtId: String?,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val hasNext: Boolean,
    val coverAlbum: CoverArtworkAlbum? = null,
)

internal fun resolveMiniPlayerHasNext(state: PlaybackUiState): Boolean {
    val queue = state.queueSnapshot
    if (queue.items.isEmpty()) return false
    return queue.items.size > 1 ||
        queue.repeatMode == RepeatMode.ALL ||
        queue.isAutoplayEnabled ||
        queue.currentIndex in 0 until queue.items.lastIndex
}

/**
 * Narrow, `positionMs`-free snapshot for Glance widget & dynamic shortcuts updates.
 */
@Immutable
data class GlanceWidgetTrackSnapshot(
    val songId: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val isPlaying: Boolean = false,
)

/**
 * Dedicated domain ViewModel for browsing the active music library:
 * - Listen Now staged online refresh (`<= 4` concurrent cap) & local folder scanning/watching
 * - Room-backed overview, Paging 3 albums & genre albums, local+remote search
 * - Route-scoped detail state caching ([RouteDetailStateCache]) for Album / Artist / Playlist
 * - Playback delegation actions & narrow `positionMs`-free playback slices for UI hosts
 * - Global media-info & multi-artist picker dialog states
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryBrowseViewModel internal constructor(
    private val serverRepository: ServerRepository,
    private val subsonicApiClient: SubsonicApiClient,
    private val libraryRepository: LibraryRepository,
    private val playbackPersistenceRepository: PlaybackPersistenceRepository,
    private val playbackController: PlaybackController,
    private val localFolderLibraryManager: LocalFolderSessionBridge,
    private val sessionCoordinator: ServerSessionCoordinator,
    scopeOverride: CoroutineScope?,
    private val otherCacheRepository: OtherCacheRepository? = null,
    private val uiPreferencesRepository: AppUiPreferencesRepository? = null,
    private val fullCatalogSyncStartupDelayMs: Long = FULL_CATALOG_SYNC_STARTUP_DELAY_MS,
) : ViewModel() {

    @Inject
    constructor(
        serverRepository: ServerRepository,
        subsonicApiClient: SubsonicApiClient,
        libraryRepository: LibraryRepository,
        playbackPersistenceRepository: PlaybackPersistenceRepository,
        playbackController: PlaybackController,
        localFolderLibraryManager: LocalFolderLibraryManager,
        sessionCoordinator: ServerSessionCoordinator,
        otherCacheRepository: OtherCacheRepository,
        uiPreferencesRepository: AppUiPreferencesRepository,
    ) : this(
        serverRepository = serverRepository,
        subsonicApiClient = subsonicApiClient,
        libraryRepository = libraryRepository,
        playbackPersistenceRepository = playbackPersistenceRepository,
        playbackController = playbackController,
        localFolderLibraryManager = DefaultLocalFolderSessionBridge(localFolderLibraryManager),
        sessionCoordinator = sessionCoordinator,
        scopeOverride = null,
        otherCacheRepository = otherCacheRepository,
        uiPreferencesRepository = uiPreferencesRepository,
    )

    private val scope: CoroutineScope = scopeOverride ?: viewModelScope

    private data class ServerSessionKey(
        val id: ServerId,
        val musicFolderId: String?,
        val localManifest: String,
        val kind: ServerKind,
    )

    private data class FullCatalogSyncToggleKey(
        val id: ServerId,
        val musicFolderId: String?,
        val isLocalFolder: Boolean,
        val enabled: Boolean,
    )

    private var activeRefreshJob: Job? = null
    private var fullSongSyncJob: Job? = null
    private var fullAlbumSyncJob: Job? = null
    private val onlineHomeRefreshLock = Mutex()
    private var unregisterIsolationListener: (() -> Unit)? = null

    private val activeServer: StateFlow<ServerConfig?> = serverRepository.activeServer
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = null,
        )

    val playbackState: StateFlow<PlaybackUiState> = playbackController.playbackState

    /**
     * `positionMs`-free playback slice for [com.amplayer.navidrome.ui.player.NowPlayingFullScreen]
     * so periodic playback position ticks and queue-position flushes never recompose the root
     * Now Playing tree (including during MiniPlayer second-half expand transitions).
     */
    val nowPlayingPlaybackState: StateFlow<PlaybackUiState> = playbackState
        .map { it.withoutTickingPosition() }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = playbackState.value.withoutTickingPosition(),
        )

    /**
     * Dedicated high-frequency playback position stream collected exclusively inside the
     * scrubber / timestamp leaf subtree of Now Playing.
     */
    val playbackPositionMs: StateFlow<Long> = playbackState
        .map { it.positionMs }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = playbackState.value.positionMs,
        )

    val hasCurrentSong: StateFlow<Boolean> = playbackState
        .map { it.currentSong != null }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = playbackState.value.currentSong != null,
        )

    val activeTrackIndicator: StateFlow<ActiveTrackIndicator> = playbackState
        .map { state ->
            ActiveTrackIndicator(
                songId = state.currentSong?.id,
                isPlaying = state.isPlaying,
            )
        }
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

    val glanceTrackSnapshot: StateFlow<GlanceWidgetTrackSnapshot> = playbackState
        .map { state ->
            GlanceWidgetTrackSnapshot(
                songId = state.currentSong?.id,
                title = state.currentSong?.title,
                artist = state.currentSong?.displayArtist,
                isPlaying = state.isPlaying,
            )
        }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = GlanceWidgetTrackSnapshot(
                songId = playbackState.value.currentSong?.id,
                title = playbackState.value.currentSong?.title,
                artist = playbackState.value.currentSong?.displayArtist,
                isPlaying = playbackState.value.isPlaying,
            ),
        )

    private val _selectedAlbumListType = MutableStateFlow(AlbumListType.NEWEST)
    val selectedAlbumListType: StateFlow<AlbumListType> = _selectedAlbumListType.asStateFlow()

    private val _selectedAlbumSortOrder = MutableStateFlow(LibraryAlbumSortOrder.RECENTLY_ADDED)
    val selectedAlbumSortOrder: StateFlow<LibraryAlbumSortOrder> = _selectedAlbumSortOrder.asStateFlow()

    private val _selectedArtistAlbumSortOrder = MutableStateFlow(ArtistAlbumSortOrder.Default)
    val selectedArtistAlbumSortOrder: StateFlow<ArtistAlbumSortOrder> = _selectedArtistAlbumSortOrder.asStateFlow()

    private val _selectedSongSortOrder = MutableStateFlow(LibrarySongSortOrder.Default)
    val selectedSongSortOrder: StateFlow<LibrarySongSortOrder> = _selectedSongSortOrder.asStateFlow()

    private val _isRefreshingSongs = MutableStateFlow(false)
    val isRefreshingSongs: StateFlow<Boolean> = _isRefreshingSongs.asStateFlow()

    private val _selectedGenre = MutableStateFlow<String?>(null)
    val selectedGenre: StateFlow<String?> = _selectedGenre.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _localScanStatus = MutableStateFlow<String?>(null)
    val localScanStatus: StateFlow<String?> = _localScanStatus.asStateFlow()

    private val _listenNowSections = MutableStateFlow(ListenNowSectionsState())
    val listenNowSections: StateFlow<ListenNowSectionsState> = _listenNowSections.asStateFlow()

    private val _albumPlaybackNotices = Channel<AlbumPlaybackNotice>(Channel.BUFFERED)
    val albumPlaybackNotices: Flow<AlbumPlaybackNotice> = _albumPlaybackNotices.receiveAsFlow()

    // Route-scoped detail states (isolated by DetailRouteKey so concurrent transition layers
    // such as outgoing Album A and incoming Album B never overwrite each other)
    private val detailLoadGeneration = AtomicLong(0L)
    private val albumDetailCache = RouteDetailStateCache<Album, AlbumWithSongs>(maxEntries = DETAIL_CACHE_LIMIT)
    private val artistDetailCache = RouteDetailStateCache<Artist, ArtistWithAlbums>(maxEntries = DETAIL_CACHE_LIMIT)
    private val playlistDetailCache = RouteDetailStateCache<Playlist, PlaylistWithSongs>(maxEntries = DETAIL_CACHE_LIMIT)
    private val albumStarOverlay = DetailRouteStarOverlay()
    private val artistStarOverlay = DetailRouteStarOverlay()
    private val playIntentCoordinator = LibraryPlayIntentCoordinator(scope)
    private enum class DetailType { ALBUM, ARTIST, PLAYLIST }
    private data class DetailRefreshKey(val type: DetailType, val route: DetailRouteKey)
    private data class DetailRefreshJob(val epoch: Long, val job: Job)
    private class DetailRefreshLane {
        val mutex = Mutex()
        var latest: DetailRefreshJob? = null
        var latestGeneration: Long = 0L
        var users = 0
    }
    private data class FreshDetail(val epoch: Long, val loadedAtMs: Long)
    private val detailRefreshJobsLock = Any()
    private val detailRefreshLanes = mutableMapOf<DetailRefreshKey, DetailRefreshLane>()
    private val freshDetails = LinkedHashMap<DetailRefreshKey, FreshDetail>(16, 0.75f, true)

    // Global dialog states
    private val _mediaInfoSong = MutableStateFlow<Song?>(null)
    val mediaInfoSong: StateFlow<Song?> = _mediaInfoSong.asStateFlow()

    private val _artistPickerTargets = MutableStateFlow<ImmutableList<ArtistRef>>(persistentListOf())
    val artistPickerTargets: StateFlow<ImmutableList<ArtistRef>> = _artistPickerTargets.asStateFlow()

    val recentHistory: StateFlow<ImmutableList<Song>> = activeServer
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { serverId ->
            if (serverId == null) flowOf(persistentListOf())
            else playbackPersistenceRepository.observeRecentHistory(serverId)
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = persistentListOf(),
        )

    val libraryOverview: StateFlow<LibraryOverviewState> = activeServer
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { serverId ->
            if (serverId == null) {
                flowOf(LibraryOverviewState())
            } else {
                combine(
                    libraryRepository.observeArtists(serverId),
                    libraryRepository.observePlaylists(serverId),
                    libraryRepository.observeGenres(serverId),
                    libraryRepository.observeStarred(serverId),
                    libraryRepository.observeMusicFolders(serverId),
                ) { artists, playlists, genres, starred, folders ->
                    buildLibraryOverviewState(
                        artists = artists,
                        playlists = playlists,
                        genres = genres,
                        starred = starred,
                        musicFolders = folders,
                    )
                }.combine(libraryRepository.observeSongCount(serverId)) { state, songCount ->
                    state.copy(songCount = songCount)
                }.flowOn(Dispatchers.Default)
            }
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LibraryOverviewState(),
        )

    val realAlbumCount: StateFlow<Int> = activeServer
        .map { server -> server?.let { it.id to it.musicFolderId } }
        .distinctUntilChanged()
        .flatMapLatest { serverPair ->
            if (serverPair == null) {
                flowOf(0)
            } else {
                libraryRepository.observeAlbumCount(
                    serverId = serverPair.first,
                    musicFolderId = serverPair.second,
                )
            }
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = 0,
        )

    /**
     * Lightweight SQLite COUNT(*)-backed category badge counts for Library Root & subpage headers.
     * Avoids collecting 10k+ artist rows or `@Transaction` starred lists on every sync batch.
     */
    val libraryCounts: StateFlow<LibraryCountsState> = activeServer
        .map { server -> server?.let { it.id to it.musicFolderId } }
        .distinctUntilChanged()
        .flatMapLatest { serverPair ->
            if (serverPair == null) {
                flowOf(LibraryCountsState())
            } else {
                val (serverId, musicFolderId) = serverPair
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
                    base.copy(
                        starredCount = starred,
                        musicFolderCount = folders,
                    )
                }.distinctUntilChanged()
            }
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LibraryCountsState(),
        )

    /** Focused genre list observer so Search & Genres screens do not pull in full [libraryOverview]. */
    val libraryGenres: StateFlow<ImmutableList<Genre>> = activeServer
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { serverId ->
            if (serverId == null) flowOf(persistentListOf())
            else libraryRepository.observeGenres(serverId)
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = persistentListOf(),
        )

    /** Paging 3 stream over all indexed songs for [LibrarySongsScreen] without loading 400k rows into RAM. */
    val pagedAllSongs: Flow<PagingData<Song>> = combine(
        activeServer.map { it?.id }.distinctUntilChanged(),
        _selectedSongSortOrder,
    ) { serverId, sortOrder ->
        serverId to sortOrder
    }.flatMapLatest { (serverId, sortOrder) ->
        if (serverId == null) {
            flowOf(PagingData.empty())
        } else {
            libraryRepository.pagedAllSongs(serverId = serverId, sortOrder = sortOrder)
        }
    }.cachedIn(scope)
    /**
     * Paged stream strictly pinned to [LibraryAlbumSortOrder.RECENTLY_ADDED] for Library Root's
     * "最近添加" grid and Listen Now fallback, completely isolated from the `ALL_ALBUMS` subpage sort.
     */
    val pagedRecentlyAddedAlbums: Flow<PagingData<Album>> = activeServer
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
        activeServer.map { server -> server?.let { it.id to it.musicFolderId } }.distinctUntilChanged(),
        _selectedAlbumSortOrder,
    ) { serverPair, sortOrder ->
        serverPair to sortOrder
    }.flatMapLatest { (serverPair, sortOrder) ->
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
        activeServer.map { it?.id }.distinctUntilChanged(),
        _selectedSongSortOrder,
    ) { serverId, sortOrder ->
        serverId to sortOrder
    }.flatMapLatest { (serverId, sortOrder) ->
        if (serverId == null) {
            flowOf(persistentListOf())
        } else {
            libraryRepository.observeAllSongs(serverId = serverId, sortOrder = sortOrder)
        }
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(
            stopTimeoutMillis = 1_000L,
            replayExpirationMillis = 0L,
        ),
        initialValue = persistentListOf(),
    )

    val pagedGenreAlbums: Flow<PagingData<Album>> = combine(
        activeServer.map { server -> server?.let { it.id to it.musicFolderId } }.distinctUntilChanged(),
        _selectedGenre,
    ) { serverPair, genre ->
        serverPair to genre
    }.flatMapLatest { (serverPair, genre) ->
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

    private val searchRefresh = MutableStateFlow(0L)
    val searchState: StateFlow<SearchUiResult> = combine(
        activeServer.map { server -> server?.let { it.id to it.musicFolderId } }.distinctUntilChanged(),
        searchRefresh,
    ) { serverPair, revision -> serverPair to revision }
        .flatMapLatest { (serverPair, _) ->
            if (serverPair == null) {
                flowOf(SearchUiResult(query = "", source = SearchSource.OFFLINE_FTS))
            } else {
                libraryRepository.search(
                    serverId = serverPair.first,
                    queryFlow = _searchQuery,
                    musicFolderId = serverPair.second,
                )
            }
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = SearchUiResult(query = "", source = SearchSource.OFFLINE_FTS),
        )

    private val _localFolderLocation = MutableStateFlow(LocalFolderNavLocation())
    internal val localFolderLocation: StateFlow<LocalFolderNavLocation> = _localFolderLocation.asStateFlow()

    private val _localDirectorySortMode = MutableStateFlow(LocalDirectorySortMode.FILENAME)
    internal val localDirectorySortMode: StateFlow<LocalDirectorySortMode> = _localDirectorySortMode.asStateFlow()

    internal val localDirectoryListing: StateFlow<LocalDirectoryListing> = combine(
        activeServer.map { server -> server?.takeIf { it.isLocalFolder }?.id }.distinctUntilChanged(),
        _localFolderLocation,
    ) { serverId, location ->
        serverId to location
    }.flatMapLatest { (serverId, location) ->
        if (serverId == null) {
            flowOf(LocalDirectoryListing(rootId = null, currentPath = "", folders = persistentListOf(), songs = persistentListOf()))
        } else {
            combine(
                libraryRepository.observeLocalDirectoryListing(
                    serverId = serverId,
                    rootId = location.rootId,
                    relativePath = location.relativePath,
                ),
                _localDirectorySortMode,
            ) { listing, sortMode ->
                listing.copy(
                    songs = LocalFolderBrowserLogic.sortSongs(listing.songs, sortMode),
                )
            }.flowOn(Dispatchers.Default)
        }
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = LocalDirectoryListing(rootId = null, currentPath = "", folders = persistentListOf(), songs = persistentListOf()),
    )

    private val _localTechFilter = MutableStateFlow(LibraryTechFilter())
    val localTechFilter: StateFlow<LibraryTechFilter> = _localTechFilter.asStateFlow()

    val availableLocalTechFacets: StateFlow<LocalTechFacets> = activeServer
        .map { server -> server?.takeIf { it.isLocalFolder }?.id }
        .distinctUntilChanged()
        .flatMapLatest { serverId ->
            if (serverId == null) flowOf(LocalTechFacets())
            else libraryRepository.observeAvailableLocalTechFacets(serverId)
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LocalTechFacets(),
        )

    val filteredLocalSongs: StateFlow<ImmutableList<Song>> = combine(
        activeServer.map { server -> server?.takeIf { it.isLocalFolder }?.id }.distinctUntilChanged(),
        _localTechFilter,
    ) { serverId, filter ->
        serverId to filter
    }.flatMapLatest { (serverId, filter) ->
        if (serverId == null || !LocalFolderBrowserLogic.isFilterActive(filter)) {
            flowOf(persistentListOf())
        } else {
            libraryRepository.observeLocalSongsFiltered(serverId, filter)
        }
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(
            stopTimeoutMillis = 1_000L,
            replayExpirationMillis = 0L,
        ),
        initialValue = persistentListOf(),
    )

    init {
        unregisterIsolationListener = sessionCoordinator.registerIsolationListener {
            clearSessionBrowseState()
        }

        otherCacheRepository?.let { cacheRepo ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                cacheRepo.clearGeneration
                    .drop(1)
                    .collect {
                        clearRemoteOtherCacheMemoryState()
                    }
            }
        }

        uiPreferencesRepository?.let { prefsRepo ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                prefsRepo.preferences.collect { prefs ->
                    applyAlbumSortOrderLocal(prefs.libraryAlbumSortOrder)
                    _selectedArtistAlbumSortOrder.value = prefs.artistAlbumSortOrder
                    _localDirectorySortMode.value = prefs.localDirectorySortOrder.toLocalDirectorySortMode()
                    _selectedSongSortOrder.value = prefs.librarySongSortOrder
                }
            }
        }

        scope.launch {
            serverRepository.activeServer
                .distinctUntilChangedBy { server ->
                    server?.let {
                        ServerSessionKey(
                            id = it.id,
                            musicFolderId = it.musicFolderId,
                            localManifest = if (it.isLocalFolder) it.primaryUrl else "",
                            kind = it.kind,
                        )
                    }
                }
                .collectLatest { server ->
                    val epoch = sessionCoordinator.activateServerSession(
                        nextServerId = server?.id,
                        isLocalFolder = server?.isLocalFolder == true,
                        onSameServerRefreshReset = {
                            if (server?.isLocalFolder == true) localFolderLibraryManager.stopWatching()
                            activeRefreshJob?.cancel()
                            cancelFullCatalogSyncJobs()
                            cancelDetailRefreshJobs()
                            _listenNowSections.value = ListenNowSectionsState()
                        },
                    )

                    if (server == null) {
                        _listenNowSections.value = ListenNowSectionsState()
                        _localScanStatus.value = null
                        _isRefreshing.value = false
                        return@collectLatest
                    }

                    if (server.isLocalFolder) {
                        activateLocalFolderSession(server, epoch)
                    } else {
                        launchOnlineHomeRefresh(server, epoch, force = false)
                        if (server.backgroundCatalogSyncEnabled) {
                            launchFullCatalogSync(server, epoch)
                        }
                    }
                }
        }

        scope.launch {
            var previous: FullCatalogSyncToggleKey? = null
            serverRepository.activeServer
                .map { server ->
                    server?.let {
                        FullCatalogSyncToggleKey(
                            id = it.id,
                            musicFolderId = it.musicFolderId,
                            isLocalFolder = it.isLocalFolder,
                            enabled = it.backgroundCatalogSyncEnabled,
                        ) to it
                    }
                }
                .distinctUntilChangedBy { it?.first }
                .collect { pair ->
                    val prev = previous
                    val next = pair?.first
                    previous = next
                    if (prev != null &&
                        next != null &&
                        prev.id == next.id &&
                        prev.musicFolderId == next.musicFolderId &&
                        !next.isLocalFolder &&
                        prev.enabled != next.enabled
                    ) {
                        if (next.enabled) {
                            launchFullCatalogSync(pair.second, sessionCoordinator.currentEpoch())
                        } else {
                            cancelFullCatalogSyncJobs()
                        }
                    }
                }
        }
    }

    override fun onCleared() {
        unregisterIsolationListener?.invoke()
        unregisterIsolationListener = null
        localFolderLibraryManager.stopWatching()
        activeRefreshJob?.cancel()
        cancelFullCatalogSyncJobs()
        cancelDetailRefreshJobs()
        playIntentCoordinator.cancelAll()
        super.onCleared()
    }

    private fun applyAlbumSortOrderLocal(sortOrder: LibraryAlbumSortOrder) {
        _selectedAlbumSortOrder.value = sortOrder
        val mappedListType = when (sortOrder) {
            LibraryAlbumSortOrder.RECENTLY_ADDED -> AlbumListType.NEWEST
            LibraryAlbumSortOrder.ALPHABETICAL_BY_NAME -> AlbumListType.ALPHABETICAL_BY_NAME
            LibraryAlbumSortOrder.FREQUENT -> AlbumListType.FREQUENT
            LibraryAlbumSortOrder.RECENT -> AlbumListType.RECENT
            LibraryAlbumSortOrder.STARRED -> AlbumListType.STARRED
            LibraryAlbumSortOrder.RANDOM -> AlbumListType.RANDOM
            LibraryAlbumSortOrder.RELEASE_YEAR_DESC,
            LibraryAlbumSortOrder.RELEASE_YEAR_ASC,
            -> null
        }
        if (mappedListType != null) {
            _selectedAlbumListType.value = mappedListType
        }
    }

    fun selectAlbumSortOrder(sortOrder: LibraryAlbumSortOrder) {
        applyAlbumSortOrderLocal(sortOrder)
        uiPreferencesRepository?.let { repo ->
            scope.launch { repo.setLibraryAlbumSortOrder(sortOrder) }
        }
    }

    fun selectAlbumListType(type: AlbumListType) {
        _selectedAlbumListType.value = type
        val mappedSort = type.toLibraryAlbumSortOrder()
        _selectedAlbumSortOrder.value = mappedSort
        uiPreferencesRepository?.let { repo ->
            scope.launch { repo.setLibraryAlbumSortOrder(mappedSort) }
        }
    }

    fun selectArtistAlbumSortOrder(sortOrder: ArtistAlbumSortOrder) {
        _selectedArtistAlbumSortOrder.value = sortOrder
        uiPreferencesRepository?.let { repo ->
            scope.launch { repo.setArtistAlbumSortOrder(sortOrder) }
        }
    }

    fun selectSongSortOrder(sortOrder: LibrarySongSortOrder) {
        _selectedSongSortOrder.value = sortOrder
        uiPreferencesRepository?.let { repo ->
            scope.launch { repo.setLibrarySongSortOrder(sortOrder) }
        }
    }

    /**
     * Resolves the 0-based Paging offset for [initial] (`"A"`..`"Z"` or `"#"`) in [LibrarySongsScreen]
     * using a lightweight SQLite `COUNT(*)` query without loading all songs into RAM.
     */
    suspend fun findSongIndexOffsetForInitial(initial: String): Int? {
        val serverId = activeServer.value?.id ?: return null
        val sortOrder = _selectedSongSortOrder.value
        return libraryRepository.findSongIndexOffsetForInitial(
            serverId = serverId,
            sortOrder = sortOrder,
            initial = initial,
        )
    }

    fun refreshAllSongs(force: Boolean = false) {
        val server = activeServer.value ?: return
        if (server.isLocalFolder) return
        if (!force && (libraryCounts.value.songCount > 0 || allSongs.value.isNotEmpty())) return
        if (_isRefreshingSongs.value) return
        val epoch = sessionCoordinator.currentEpoch()
        if (force) {
            fullSongSyncJob?.cancel()
        }
        scope.launch {
            if (!force) {
                val existingCount = libraryRepository.observeSongCount(server.id).firstOrNull() ?: 0
                if (existingCount > 0 || !sessionCoordinator.isSessionCurrent(epoch, server.id)) {
                    return@launch
                }
            }
            _isRefreshingSongs.value = true
            try {
                libraryRepository.refreshAllSongs(
                    serverId = server.id,
                    musicFolderId = server.musicFolderId,
                    maxSongs = Int.MAX_VALUE,
                    resetProgress = force,
                )
            } finally {
                if (sessionCoordinator.isSessionCurrent(epoch, server.id)) {
                    _isRefreshingSongs.value = false
                }
            }
        }
    }

    fun selectGenre(genre: String) {
        _selectedGenre.value = genre
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun refreshSearch() {
        val serverId = activeServer.value?.id ?: return
        libraryRepository.invalidateSearch(serverId)
        searchRefresh.update { it + 1 }
    }

    // Route-scoped detail observers & loaders
    fun observeAlbumRouteState(
        serverId: ServerId,
        albumId: String,
    ): StateFlow<RouteScopedDetailState<Album, AlbumWithSongs>> {
        val key = DetailRouteKey(serverId = serverId, entityId = albumId)
        return albumDetailCache.observe(
            key = key,
            scope = scope,
            upstreamDetail = { libraryRepository.observeAlbumDetail(serverId, albumId) },
            extractSummary = { it.album },
            commitUpstreamDetail = { observed ->
                synchronized(detailRefreshJobsLock) {
                    val effectiveStarred = albumStarOverlay.resolveForUpstream(key, observed.album.isStarred)
                    val reconciled = if (effectiveStarred == observed.album.isStarred) {
                        observed
                    } else {
                        observed.copy(album = observed.album.copy(isStarred = effectiveStarred))
                    }
                    if (reconciled.songs.isNotEmpty()) {
                        albumDetailCache.clearError(key)
                    }
                    albumDetailCache.putDetail(key, reconciled, AlbumWithSongs::album)
                }
            },
        )
    }

    fun observeArtistRouteState(
        serverId: ServerId,
        artistId: String,
    ): StateFlow<RouteScopedDetailState<Artist, ArtistWithAlbums>> {
        val key = DetailRouteKey(serverId = serverId, entityId = artistId)
        return artistDetailCache.observe(
            key = key,
            scope = scope,
            upstreamDetail = { libraryRepository.observeArtistDetail(serverId, artistId) },
            extractSummary = { it.artist },
            commitUpstreamDetail = { observed ->
                synchronized(detailRefreshJobsLock) {
                    val effectiveStarred = artistStarOverlay.resolveForUpstream(key, observed.artist.isStarred)
                    val reconciled = if (effectiveStarred == observed.artist.isStarred) {
                        observed
                    } else {
                        observed.copy(artist = observed.artist.copy(isStarred = effectiveStarred))
                    }
                    if (reconciled.albums.isNotEmpty()) {
                        artistDetailCache.clearError(key)
                    }
                    artistDetailCache.putDetail(key, reconciled, ArtistWithAlbums::artist)
                }
            },
        )
    }

    fun observePlaylistRouteState(
        serverId: ServerId,
        playlistId: String,
    ): StateFlow<RouteScopedDetailState<Playlist, PlaylistWithSongs>> {
        val key = DetailRouteKey(serverId = serverId, entityId = playlistId)
        return playlistDetailCache.observe(
            key = key,
            scope = scope,
            upstreamDetail = { libraryRepository.observePlaylistDetail(serverId, playlistId) },
            extractSummary = { it.playlist },
            commitUpstreamDetail = { observed ->
                if (observed.songs.isNotEmpty()) {
                    playlistDetailCache.clearError(key)
                }
                playlistDetailCache.putDetail(key, observed, PlaylistWithSongs::playlist)
            },
        )
    }

    fun openAlbum(album: Album) {
        val key = DetailRouteKey(serverId = album.serverId, entityId = album.id)
        albumDetailCache.seedSummary(key = key, summary = album, overwrite = false)
        launchAlbumRefresh(key = key)
    }

    fun openAlbumById(serverId: ServerId, albumId: String) {
        prepareAlbumById(serverId = serverId, albumId = albumId, fallbackSummary = null)
    }

    fun prepareAlbumById(
        serverId: ServerId,
        albumId: String,
        fallbackSummary: Album? = null,
    ) {
        val key = DetailRouteKey(serverId = serverId, entityId = albumId)
        if (fallbackSummary != null) {
            albumDetailCache.seedSummary(key = key, summary = fallbackSummary, overwrite = false)
        }
        launchAlbumRefresh(key = key)
    }

    fun ensureAlbumPrepared(
        serverId: ServerId,
        albumId: String,
        fallbackSummary: Album? = null,
    ) {
        val key = DetailRouteKey(serverId = serverId, entityId = albumId)
        if (fallbackSummary != null) {
            albumDetailCache.seedSummary(key = key, summary = fallbackSummary, overwrite = false)
        }
        launchAlbumRefresh(key)
    }

    fun refreshAlbumRoute(serverId: ServerId, albumId: String) =
        launchAlbumRefresh(DetailRouteKey(serverId, albumId), force = true)

    fun openArtist(artist: Artist) {
        val key = DetailRouteKey(serverId = artist.serverId, entityId = artist.id)
        artistDetailCache.seedSummary(key = key, summary = artist, overwrite = false)
        launchArtistRefresh(key = key)
    }

    fun openArtistByRef(serverId: ServerId, artistRef: ArtistRef) {
        prepareArtistByRef(serverId = serverId, artistRef = artistRef)
    }

    fun prepareArtistByRef(serverId: ServerId, artistRef: ArtistRef) {
        val key = DetailRouteKey(serverId = serverId, entityId = artistRef.id)
        artistDetailCache.seedSummary(
            key = key,
            summary = Artist(
                id = artistRef.id,
                serverId = serverId,
                name = artistRef.name,
            ),
            overwrite = false,
        )
        launchArtistRefresh(key = key)
    }

    fun ensureArtistPrepared(serverId: ServerId, artistRef: ArtistRef) {
        val key = DetailRouteKey(serverId = serverId, entityId = artistRef.id)
        artistDetailCache.seedSummary(
            key = key,
            summary = Artist(
                id = artistRef.id,
                serverId = serverId,
                name = artistRef.name,
            ),
            overwrite = false,
        )
        launchArtistRefresh(key)
    }

    fun refreshArtistRoute(serverId: ServerId, artistId: String) =
        launchArtistRefresh(DetailRouteKey(serverId, artistId), force = true)

    fun openPlaylist(playlist: Playlist) {
        val key = DetailRouteKey(serverId = playlist.serverId, entityId = playlist.id)
        playlistDetailCache.seedSummary(key = key, summary = playlist, overwrite = false)
        launchPlaylistRefresh(key = key)
    }

    fun ensurePlaylistPrepared(serverId: ServerId, playlistId: String) {
        val key = DetailRouteKey(serverId = serverId, entityId = playlistId)
        launchPlaylistRefresh(key)
    }

    fun refreshPlaylistRoute(serverId: ServerId, playlistId: String) =
        launchPlaylistRefresh(DetailRouteKey(serverId, playlistId), force = true)

    // Dialog helpers
    fun showMediaInfo(song: Song) {
        _mediaInfoSong.value = song
    }

    fun dismissMediaInfo() {
        _mediaInfoSong.value = null
    }

    fun showArtistPicker(artists: ImmutableList<ArtistRef>) {
        _artistPickerTargets.value = artists
    }

    fun dismissArtistPicker() {
        _artistPickerTargets.value = persistentListOf()
    }

    // Playback Controller actions
    fun playAlbum(album: Album, songs: List<Song>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (songs.isEmpty()) return
        playIntentCoordinator.commitDirectReplace {
            commitPlayAlbum(
                album = album,
                songs = songs,
                startIndex = startIndex,
                shuffle = shuffle,
            )
        }
    }

    fun playAlbumByFetch(
        album: Album,
        mode: AlbumQuickPlayMode = AlbumQuickPlayMode.PLAY_NOW,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, album.serverId) }
        val fetchResolution: suspend () -> AlbumQuickPlayResolution = {
            val refreshed = libraryRepository.refreshAlbumDetail(album.serverId, album.id).getOrNull()
            val cached = if (refreshed?.songs.isNullOrEmpty() && isSessionCurrent()) {
                libraryRepository.observeAlbumDetail(album.serverId, album.id).firstOrNull()
            } else {
                null
            }
            resolveAlbumQuickPlay(
                summaryAlbum = album,
                refreshed = refreshed,
                cached = cached,
            )
        }
        when (mode) {
            AlbumQuickPlayMode.PLAY_NOW,
            AlbumQuickPlayMode.SHUFFLE,
            -> playIntentCoordinator.launchReplaceFetch(
                isSessionCurrent = isSessionCurrent,
                fetch = fetchResolution,
                onCommit = { resolution ->
                    if (resolution.songs.isNotEmpty()) {
                        commitPlayAlbum(
                            album = album,
                            songs = resolution.songs,
                            startIndex = 0,
                            shuffle = mode == AlbumQuickPlayMode.SHUFFLE,
                        )
                    }
                    resolution.notice?.let { _albumPlaybackNotices.trySend(it) }
                },
            )
            AlbumQuickPlayMode.PLAY_NEXT,
            AlbumQuickPlayMode.PLAY_LATER,
            -> playIntentCoordinator.launchAdditiveFetch(
                isSessionCurrent = isSessionCurrent,
                fetch = fetchResolution,
                onCommit = { resolution ->
                    if (resolution.songs.isNotEmpty()) {
                        when (mode) {
                            AlbumQuickPlayMode.PLAY_NEXT -> playbackController.playNext(resolution.songs)
                            AlbumQuickPlayMode.PLAY_LATER -> playbackController.playLater(resolution.songs)
                            AlbumQuickPlayMode.PLAY_NOW,
                            AlbumQuickPlayMode.SHUFFLE,
                            -> Unit
                        }
                    }
                    resolution.notice?.let { _albumPlaybackNotices.trySend(it) }
                },
            )
        }
    }

    fun playPlaylist(playlist: Playlist, songs: List<Song>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (songs.isEmpty()) return
        playIntentCoordinator.commitDirectReplace {
            commitPlayPlaylist(
                playlist = playlist,
                songs = songs,
                startIndex = startIndex,
                shuffle = shuffle,
            )
        }
    }

    fun playPlaylistByFetch(playlist: Playlist, shuffle: Boolean = false) {
        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, playlist.serverId) }
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = isSessionCurrent,
            fetch = {
                libraryRepository.refreshPlaylistDetail(playlist.serverId, playlist.id).getOrNull()
                    ?: if (isSessionCurrent()) {
                        libraryRepository.observePlaylistDetail(playlist.serverId, playlist.id).firstOrNull()
                    } else {
                        null
                    }
            },
            onCommit = { detail ->
                val songs = detail?.songs.orEmpty()
                if (songs.isNotEmpty()) {
                    commitPlayPlaylist(playlist = playlist, songs = songs, startIndex = 0, shuffle = shuffle)
                }
            },
        )
    }

    /**
     * Queries starred songs directly from Room for the active server (does not require
     * [libraryOverview] to have an active UI collector on the current tab) and starts shuffled playback.
     */
    suspend fun shuffleFavoriteSongs(serverId: ServerId): Boolean {
        val epoch = sessionCoordinator.currentEpoch()
        return playIntentCoordinator.runSuspendReplace(
            isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, serverId) },
            fetch = { libraryRepository.observeStarred(serverId).firstOrNull()?.songs.orEmpty() },
            onCommit = { starredSongs ->
                if (starredSongs.isEmpty()) {
                    false
                } else {
                    commitPlaySongs(starredSongs, shuffle = true)
                    true
                }
            },
        )
    }

    fun playSongs(
        songs: List<Song>,
        startIndex: Int = 0,
        sourceContext: QueueSourceContext? = null,
        shuffle: Boolean = false,
    ) {
        if (songs.isEmpty()) return
        playIntentCoordinator.commitDirectReplace {
            commitPlaySongs(
                songs = songs,
                startIndex = startIndex,
                sourceContext = sourceContext,
                shuffle = shuffle,
            )
        }
    }

    internal suspend fun awaitPendingPlayFetches() {
        playIntentCoordinator.awaitPendingFetches()
    }

    private fun commitPlayAlbum(
        album: Album,
        songs: List<Song>,
        startIndex: Int,
        shuffle: Boolean,
    ) {
        playbackController.playAlbum(
            album = album,
            songs = songs,
            startIndex = startIndex,
            shuffle = shuffle,
        )
    }

    private fun commitPlayPlaylist(
        playlist: Playlist,
        songs: List<Song>,
        startIndex: Int,
        shuffle: Boolean,
    ) {
        playbackController.playSongs(
            songs = songs,
            startIndex = startIndex,
            sourceContext = QueueSourceContext(
                title = playlist.name,
                type = QueueSourceType.PLAYLIST,
                sourceId = playlist.id,
            ),
            shuffle = shuffle,
        )
    }

    private fun commitPlaySongs(
        songs: List<Song>,
        startIndex: Int = 0,
        sourceContext: QueueSourceContext? = null,
        shuffle: Boolean = false,
    ) {
        playbackController.playSongs(
            songs = songs,
            startIndex = startIndex,
            sourceContext = sourceContext,
            shuffle = shuffle,
        )
    }

    fun playSingleSongOnly(song: Song) {
        playIntentCoordinator.commitDirectReplace {
            playbackController.playSingleSongOnly(song)
        }
    }

    fun playNext(song: Song) = playbackController.playNext(song)

    fun playLater(song: Song) = playbackController.playLater(song)

    fun playAlbumNext(songs: List<Song>) {
        if (songs.isEmpty()) return
        playbackController.playNext(songs)
    }

    fun playAlbumLater(songs: List<Song>) {
        if (songs.isEmpty()) return
        playbackController.playLater(songs)
    }

    fun togglePlayPause() = playbackController.togglePlayPause()

    fun skipToNext() = playbackController.skipToNext()

    fun skipToPrevious() = playbackController.skipToPrevious()

    fun seekTo(positionMs: Long) = playbackController.seekTo(positionMs)

    fun toggleShuffle() = playbackController.toggleShuffle()

    fun cycleRepeatMode() = playbackController.cycleRepeatMode()

    fun toggleAutoplay() = playbackController.toggleAutoplay()

    fun toggleFavoriteCurrent() = playbackController.toggleFavoriteCurrent()

    fun toggleFavorite(song: Song) = playbackController.toggleFavorite(song)

    fun toggleFavoriteAlbum(album: Album) {
        val nextStarred = !album.isStarred
        val key = DetailRouteKey(serverId = album.serverId, entityId = album.id)
        synchronized(detailRefreshJobsLock) {
            albumStarOverlay.recordToggle(key, nextStarred)
            albumDetailCache.updateSummaryIfPresent(key) { current ->
                current.copy(isStarred = nextStarred)
            }
            albumDetailCache.updateDetailIfPresent(key) { current ->
                current.copy(album = current.album.copy(isStarred = nextStarred))
            }
        }
        playbackController.toggleFavoriteAlbum(album)
    }

    fun toggleFavoriteArtist(artist: Artist) {
        val nextStarred = !artist.isStarred
        val key = DetailRouteKey(serverId = artist.serverId, entityId = artist.id)
        synchronized(detailRefreshJobsLock) {
            artistStarOverlay.recordToggle(key, nextStarred)
            artistDetailCache.updateSummaryIfPresent(key) { current ->
                current.copy(isStarred = nextStarred)
            }
            artistDetailCache.updateDetailIfPresent(key) { current ->
                current.copy(artist = current.artist.copy(isStarred = nextStarred))
            }
        }
        playbackController.toggleFavoriteArtist(artist)
    }

    fun skipToQueueIndex(index: Int) = playbackController.skipToQueueIndex(index)

    fun removeQueueItem(queueItemId: String) = playbackController.removeQueueItem(queueItemId)

    fun moveQueueItem(fromIndex: Int, toIndex: Int) = playbackController.moveQueueItem(fromIndex, toIndex)

    fun clearPlaybackError() = playbackController.clearError()

    fun refreshActiveLibrary() {
        val server = activeServer.value ?: return
        val epoch = sessionCoordinator.currentEpoch()
        if (server.isLocalFolder) {
            activeRefreshJob?.cancel()
            activeRefreshJob = scope.launch { scanAndLoadLocalFolder(server, epoch, force = true) }
        } else {
            launchOnlineHomeRefresh(server, epoch, force = true)
        }
    }

    /**
     * Lazily repopulates Listen Now sections (with `force = false`) if in-memory home state was
     * cleared (e.g. after clearing "Other Cache" in Settings) and the user returns to Home.
     */
    fun ensureListenNowLoaded() {
        val server = activeServer.value ?: return
        if (server.isLocalFolder) return
        val sections = _listenNowSections.value
        val hasAny = sections.heroAlbums.isNotEmpty() ||
            sections.newestAlbums.isNotEmpty() ||
            sections.recentAlbums.isNotEmpty() ||
            sections.frequentAlbums.isNotEmpty() ||
            sections.starredAlbums.isNotEmpty() ||
            sections.randomAlbums.isNotEmpty()
        if (!hasAny) {
            launchOnlineHomeRefresh(server, sessionCoordinator.currentEpoch(), force = false)
        }
    }

    private fun launchOnlineHomeRefresh(
        server: ServerConfig,
        epoch: Long,
        force: Boolean = false,
    ) {
        if (!sessionCoordinator.isSessionCurrent(epoch, server.id)) return
        val previous = activeRefreshJob
        if (previous?.isActive == true) {
            if (!force) return
            previous.cancel()
        }
        val next = scope.launch(start = CoroutineStart.LAZY) {
            onlineHomeRefreshLock.withLock {
                refreshMetadataAndListenNow(server.id, server.musicFolderId, epoch, force = force)
            }
        }
        activeRefreshJob = next
        next.start()
    }

    private fun launchFullCatalogSync(server: ServerConfig, epoch: Long) {
        if (!sessionCoordinator.isSessionCurrent(epoch, server.id)) return
        cancelFullCatalogSyncJobs()
        val albumJob = scope.launch {
            if (fullCatalogSyncStartupDelayMs > 0L) {
                delay(fullCatalogSyncStartupDelayMs)
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, server.id)) return@launch
            libraryRepository.refreshAllAlbums(
                serverId = server.id,
                musicFolderId = server.musicFolderId,
                maxAlbums = Int.MAX_VALUE,
            )
        }
        fullAlbumSyncJob = albumJob
        fullSongSyncJob = scope.launch {
            albumJob.join()
            if (!sessionCoordinator.isSessionCurrent(epoch, server.id)) return@launch
            libraryRepository.refreshAllSongs(
                serverId = server.id,
                musicFolderId = server.musicFolderId,
                maxSongs = Int.MAX_VALUE,
            )
        }
    }

    private fun cancelFullCatalogSyncJobs() {
        fullSongSyncJob?.cancel()
        fullSongSyncJob = null
        fullAlbumSyncJob?.cancel()
        fullAlbumSyncJob = null
    }

    fun onAppForegrounded() {
        val server = activeServer.value ?: return
        if (!server.isLocalFolder) return
        val epoch = sessionCoordinator.currentEpoch()
        scope.launch {
            val summary = localFolderLibraryManager.scanFolder(server, force = false).getOrNull()
            if (summary != null && summary.changed && sessionCoordinator.isSessionCurrent(epoch, server.id)) {
                loadLocalListenNowSections(server.id, epoch)
            }
        }
    }

    fun rescanActiveLocalFolder() {
        val server = activeServer.value?.takeIf { it.isLocalFolder } ?: return
        rescanLocalFolder(server)
    }

    fun rescanLocalFolder(server: ServerConfig) {
        if (!server.isLocalFolder) return
        if (activeServer.value?.id == server.id) {
            val epoch = sessionCoordinator.currentEpoch()
            activeRefreshJob?.cancel()
            activeRefreshJob = scope.launch {
                scanAndLoadLocalFolder(server = server, epoch = epoch, force = true)
            }
        } else {
            scope.launch {
                localFolderLibraryManager.scanFolder(server, force = true)
            }
        }
    }

    /**
     * Explicit opt-in rebuild of the active remote server's persistent catalog index.
     * Cancels active sync/refresh jobs, wipes unprotected remote catalog index rows while
     * preserving offline downloads, device playlists, queues, history, pending sync mutations,
     * and local libraries, and immediately starts a fresh refresh (plus background catalog sync
     * when enabled for this server).
     */
    fun rebuildActiveServerCatalogIndex() {
        val server = activeServer.value ?: return
        if (server.isLocalFolder) return
        val epoch = sessionCoordinator.currentEpoch()
        activeRefreshJob?.cancel()
        cancelFullCatalogSyncJobs()
        cancelDetailRefreshJobs()
        _listenNowSections.value = ListenNowSectionsState()
        albumDetailCache.clear()
        artistDetailCache.clear()
        playlistDetailCache.clear()
        libraryRepository.invalidateSearch(server.id)
        activeRefreshJob = scope.launch {
            _isRefreshing.value = true
            try {
                libraryRepository.rebuildServerCatalogIndex(server.id)
                if (!sessionCoordinator.isSessionCurrent(epoch, server.id)) return@launch
                onlineHomeRefreshLock.withLock {
                    refreshMetadataAndListenNow(server.id, server.musicFolderId, epoch, force = true)
                }
                val current = activeServer.value
                if (current != null &&
                    current.id == server.id &&
                    !current.isLocalFolder &&
                    current.backgroundCatalogSyncEnabled &&
                    sessionCoordinator.isSessionCurrent(epoch, server.id)
                ) {
                    launchFullCatalogSync(current, epoch)
                }
            } finally {
                if (sessionCoordinator.isSessionCurrent(epoch, server.id)) {
                    _isRefreshing.value = false
                }
            }
        }
    }

    private fun clearRemoteOtherCacheMemoryState() {
        val active = activeServer.value
        if (active == null || !active.isLocalFolder) {
            activeRefreshJob?.cancel()
            _isRefreshing.value = false
            _listenNowSections.value = ListenNowSectionsState()
            active?.id?.let { libraryRepository.invalidateSearch(it) }
        }
        cancelDetailRefreshJobs()
        albumDetailCache.clear()
        artistDetailCache.clear()
        playlistDetailCache.clear()
    }

    private fun clearSessionBrowseState() {
        activeRefreshJob?.cancel()
        cancelFullCatalogSyncJobs()
        cancelDetailRefreshJobs()
        playIntentCoordinator.cancelAll()

        _isRefreshing.value = false
        _localScanStatus.value = null
        _listenNowSections.value = ListenNowSectionsState()
        synchronized(detailRefreshJobsLock) {
            albumStarOverlay.clear()
            artistStarOverlay.clear()
        }
        albumDetailCache.clear()
        artistDetailCache.clear()
        playlistDetailCache.clear()
        _selectedGenre.value = null
        _searchQuery.value = ""
        _mediaInfoSong.value = null
        _artistPickerTargets.value = persistentListOf()
        _localFolderLocation.value = LocalFolderNavLocation()
        _localTechFilter.value = LibraryTechFilter()
    }

    internal fun selectLocalFolderLocation(location: LocalFolderNavLocation) {
        _localFolderLocation.value = location
    }

    internal fun navigateLocalFolderUp(): Boolean {
        val parent = LocalFolderBrowserLogic.navigateUp(_localFolderLocation.value) ?: return false
        _localFolderLocation.value = parent
        return true
    }

    internal fun setLocalDirectorySortMode(mode: LocalDirectorySortMode) {
        _localDirectorySortMode.value = mode
        uiPreferencesRepository?.let { repo ->
            scope.launch { repo.setLocalDirectorySortOrder(mode.toLocalDirectorySortOrder()) }
        }
    }

    private fun LocalDirectorySortOrder.toLocalDirectorySortMode(): LocalDirectorySortMode = when (this) {
        LocalDirectorySortOrder.TRACK_NUMBER -> LocalDirectorySortMode.TRACK_NUMBER
        LocalDirectorySortOrder.FILE_NAME,
        LocalDirectorySortOrder.TITLE,
        -> LocalDirectorySortMode.FILENAME
    }

    private fun LocalDirectorySortMode.toLocalDirectorySortOrder(): LocalDirectorySortOrder = when (this) {
        LocalDirectorySortMode.TRACK_NUMBER -> LocalDirectorySortOrder.TRACK_NUMBER
        LocalDirectorySortMode.FILENAME -> LocalDirectorySortOrder.FILE_NAME
    }

    fun updateLocalTechFilter(filter: LibraryTechFilter) {
        _localTechFilter.value = filter
    }

    fun locateCurrentPlayingInLocalFolders() {
        val server = activeServer.value?.takeIf { it.isLocalFolder } ?: return
        val currentSong = playbackState.value.currentSong?.takeIf { it.serverId == server.id } ?: return
        val epoch = sessionCoordinator.currentEpoch()
        scope.launch {
            val found = libraryRepository.findSongDirectoryLocation(server.id, currentSong.id) ?: return@launch
            if (!sessionCoordinator.isSessionCurrent(epoch, server.id)) return@launch
            _localFolderLocation.value = LocalFolderNavLocation(
                rootId = found.first,
                relativePath = found.second,
            )
        }
    }

    fun playLocalDirectory(
        includeSubdirectories: Boolean,
        shuffle: Boolean = false,
    ) {
        val server = activeServer.value?.takeIf { it.isLocalFolder } ?: return
        val loc = _localFolderLocation.value
        val sortMode = _localDirectorySortMode.value
        if (!includeSubdirectories) {
            val songs = localDirectoryListing.value.songs
            if (songs.isNotEmpty()) {
                playSongs(
                    songs = songs,
                    startIndex = 0,
                    sourceContext = QueueSourceContext(
                        title = loc.relativePath.substringAfterLast('/').ifBlank { server.name },
                        type = QueueSourceType.PLAYLIST,
                        sourceId = "local-dir:${loc.rootId.orEmpty()}:${loc.relativePath}",
                    ),
                    shuffle = shuffle,
                )
            }
            return
        }
        val epoch = sessionCoordinator.currentEpoch()
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, server.id) },
            fetch = {
                val recursive = libraryRepository.getLocalDirectorySongsRecursive(
                    serverId = server.id,
                    rootId = loc.rootId,
                    relativePath = loc.relativePath,
                )
                LocalFolderBrowserLogic.sortSongs(recursive, sortMode)
            },
            onCommit = { songs ->
                if (songs.isNotEmpty()) {
                    commitPlaySongs(
                        songs = songs,
                        startIndex = 0,
                        sourceContext = QueueSourceContext(
                            title = loc.relativePath.substringAfterLast('/').ifBlank { server.name },
                            type = QueueSourceType.PLAYLIST,
                            sourceId = "local-dir-rec:${loc.rootId.orEmpty()}:${loc.relativePath}",
                        ),
                        shuffle = shuffle,
                    )
                }
            },
        )
    }

    private fun launchAlbumRefresh(key: DetailRouteKey, force: Boolean = false) = launchDetailRefresh(
        type = DetailType.ALBUM,
        key = key,
        force = force,
        cache = albumDetailCache,
        readCached = libraryRepository::getAlbumDetail,
        refresh = libraryRepository::refreshAlbumDetail,
        isFreshInLedger = libraryRepository::isAlbumDetailFresh,
        isDetailComplete = { detail ->
            if (!detail.album.serverId.isLocalFolderId && detail.songs.isEmpty()) {
                false
            } else {
                val summaryAlbum = albumDetailCache.snapshot(key, AlbumWithSongs::album).summary ?: detail.album
                when (classifyAlbumCacheCompleteness(summaryAlbum, detail)) {
                    is AlbumCacheCompleteness.Complete,
                    is AlbumCacheCompleteness.UnknownCompleteness,
                    -> true
                    is AlbumCacheCompleteness.Partial,
                    AlbumCacheCompleteness.Empty,
                    -> false
                }
            }
        },
        hasDisplayableContent = { it.songs.isNotEmpty() },
        summary = AlbumWithSongs::album,
        matchesRoute = { it.serverId == key.serverId && it.id == key.entityId },
        starOverlay = albumStarOverlay,
        extractStarred = { it.album.isStarred },
        withStarred = { detail, starred -> detail.copy(album = detail.album.copy(isStarred = starred)) },
    )

    private fun launchArtistRefresh(key: DetailRouteKey, force: Boolean = false) = launchDetailRefresh(
        type = DetailType.ARTIST,
        key = key,
        force = force,
        cache = artistDetailCache,
        readCached = libraryRepository::getArtistDetail,
        refresh = libraryRepository::refreshArtistDetail,
        isFreshInLedger = libraryRepository::isArtistDetailFresh,
        isDetailComplete = { detail ->
            detail.artist.serverId.isLocalFolderId ||
                detail.albums.isNotEmpty() ||
                detail.artist.albumCount == 0
        },
        hasDisplayableContent = { it.albums.isNotEmpty() },
        summary = ArtistWithAlbums::artist,
        matchesRoute = { it.serverId == key.serverId && it.id == key.entityId },
        starOverlay = artistStarOverlay,
        extractStarred = { it.artist.isStarred },
        withStarred = { detail, starred -> detail.copy(artist = detail.artist.copy(isStarred = starred)) },
    )

    private fun launchPlaylistRefresh(key: DetailRouteKey, force: Boolean = false) = launchDetailRefresh(
        type = DetailType.PLAYLIST,
        key = key,
        force = force,
        cache = playlistDetailCache,
        readCached = libraryRepository::getPlaylistDetail,
        refresh = libraryRepository::refreshPlaylistDetail,
        isFreshInLedger = libraryRepository::isPlaylistDetailFresh,
        isDetailComplete = { detail ->
            detail.playlist.serverId.isLocalFolderId ||
                detail.playlist.id.startsWith("device-playlist:") ||
                detail.playlist.songCount == 0 ||
                (detail.songs.isNotEmpty() && detail.songs.size >= detail.playlist.songCount)
        },
        hasDisplayableContent = { it.songs.isNotEmpty() },
        summary = PlaylistWithSongs::playlist,
        matchesRoute = { it.serverId == key.serverId && it.id == key.entityId },
    )

    private fun <S, D> launchDetailRefresh(
        type: DetailType,
        key: DetailRouteKey,
        force: Boolean,
        cache: RouteDetailStateCache<S, D>,
        readCached: suspend (ServerId, String) -> D?,
        refresh: suspend (ServerId, String) -> Result<D>,
        isFreshInLedger: suspend (ServerId, String) -> Boolean,
        isDetailComplete: (D) -> Boolean,
        hasDisplayableContent: (D) -> Boolean = { true },
        summary: (D) -> S,
        matchesRoute: (S) -> Boolean,
        starOverlay: DetailRouteStarOverlay? = null,
        extractStarred: ((D) -> Boolean)? = null,
        withStarred: ((D, Boolean) -> D)? = null,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        val refreshKey = DetailRefreshKey(type, key)
        val job = synchronized(detailRefreshJobsLock) {
            if (!sessionCoordinator.isSessionCurrent(epoch, key.serverId)) return
            val latest = detailRefreshLanes[refreshKey]?.latest
            if (latest?.epoch == epoch && !latest.job.isCompleted && !latest.job.isCancelled) {
                if (!force) return
                latest.job.cancel()
            }

            val lane = detailRefreshLanes.getOrPut(refreshKey) { DetailRefreshLane() }
            lane.users++
            val generation = detailLoadGeneration.incrementAndGet()
            lane.latestGeneration = generation
            val initialCached = cache.snapshot(key, summary).detail
            val initialHasContent = initialCached != null && hasDisplayableContent(initialCached)
            // Mark loading synchronously BEFORE any Room read when content is missing or on
            // explicit retry so the UI never flashes or stalls on "该专辑暂无曲目" while Room is busy.
            val preMarkedLoading = !initialHasContent || force
            if (preMarkedLoading) {
                cache.markLoading(key, generation)
            }
            val next = scope.launch(start = CoroutineStart.LAZY) {
                suspend fun executeRefreshBody() {
                    if (!sessionCoordinator.isSessionCurrent(epoch, key.serverId)) return
                    val starRefreshHandle = starOverlay?.beginRefresh(key)
                    var markedLoading = preMarkedLoading
                    try {
                        var cachedDetail = cache.snapshot(key, summary).detail
                        // On explicit forced retry ("重新拉取"), skip Room read completely so a busy
                        // SQLite executor can never delay or block the interactive network fetch.
                        if (!force && cachedDetail == null) {
                            val observed = runCancellableCatching {
                                readCached(key.serverId, key.entityId)
                            }.getOrNull()
                            coroutineContext.ensureActive()
                            if (observed != null) {
                                synchronized(detailRefreshJobsLock) {
                                    if (lane.latestGeneration == generation &&
                                        matchesRoute(summary(observed)) &&
                                        sessionCoordinator.isSessionCurrent(epoch, key.serverId)
                                    ) {
                                        val reconciled = reconcileDetailStar(
                                            key = key,
                                            detail = observed,
                                            starOverlay = starOverlay,
                                            refreshHandle = starRefreshHandle,
                                            extractStarred = extractStarred,
                                            withStarred = withStarred,
                                            isAuthoritativeServerRefresh = false,
                                        )
                                        cache.putDetail(key, reconciled, summary)
                                        cachedDetail = reconciled
                                    }
                                }
                            }
                        }

                        val hasContent = cachedDetail != null && hasDisplayableContent(cachedDetail)
                        if (!key.serverId.isLocalFolderId && playbackState.value.offlineMode) {
                            if (!hasContent) {
                                synchronized(detailRefreshJobsLock) {
                                    if (lane.latestGeneration == generation &&
                                        sessionCoordinator.isSessionCurrent(epoch, key.serverId)
                                    ) {
                                        cache.markError(key, "当前处于离线模式，无法加载在线曲目")
                                    }
                                }
                            }
                            return
                        }

                        // Persistent lazy-TTL gate: if Room already has complete data and the
                        // ledger entry is still fresh (including across app restarts), serve
                        // directly with 0 network requests.
                        val hasCompleteCache = cachedDetail != null && isDetailComplete(cachedDetail)
                        if (!force && hasCompleteCache) {
                            val freshInLedger = runCancellableCatching {
                                isFreshInLedger(key.serverId, key.entityId)
                            }.getOrDefault(false)
                            coroutineContext.ensureActive()
                            if (freshInLedger) {
                                synchronized(detailRefreshJobsLock) {
                                    if (lane.latestGeneration == generation &&
                                        sessionCoordinator.isSessionCurrent(epoch, key.serverId)
                                    ) {
                                        cache.clearError(key)
                                        freshDetails[refreshKey] = FreshDetail(epoch, detailClockMs())
                                        if (freshDetails.size > DETAIL_CACHE_LIMIT * DetailType.entries.size) {
                                            freshDetails.remove(freshDetails.keys.first())
                                        }
                                    }
                                }
                                return
                            }
                        }

                        // Stale-While-Revalidate: if Room already had displayable content on a non-forced
                        // refresh, clear the provisional loading indicator while revalidating silently;
                        // otherwise ensure loading is marked before the network call.
                        if (!hasContent || force) {
                            if (!markedLoading) {
                                cache.markLoading(key, generation)
                                markedLoading = true
                            }
                        } else if (markedLoading) {
                            cache.clearLoading(key, generation)
                            markedLoading = false
                        }
                        val refreshResult = refresh(key.serverId, key.entityId)
                        coroutineContext.ensureActive()
                        val detail = refreshResult.getOrElse { error ->
                            synchronized(detailRefreshJobsLock) {
                                if (lane.latestGeneration == generation &&
                                    sessionCoordinator.isSessionCurrent(epoch, key.serverId) &&
                                    !hasContent
                                ) {
                                    cache.markError(key, formatDetailLoadError(error))
                                }
                            }
                            return
                        }
                        synchronized(detailRefreshJobsLock) {
                            if (lane.latestGeneration == generation &&
                                matchesRoute(summary(detail)) &&
                                sessionCoordinator.isSessionCurrent(epoch, key.serverId)
                            ) {
                                val reconciled = reconcileDetailStar(
                                    key = key,
                                    detail = detail,
                                    starOverlay = starOverlay,
                                    refreshHandle = starRefreshHandle,
                                    extractStarred = extractStarred,
                                    withStarred = withStarred,
                                    isAuthoritativeServerRefresh = true,
                                )
                                cache.clearError(key)
                                cache.putDetail(key, reconciled, summary)
                                freshDetails[refreshKey] = FreshDetail(epoch, detailClockMs())
                                if (freshDetails.size > DETAIL_CACHE_LIMIT * DetailType.entries.size) {
                                    freshDetails.remove(freshDetails.keys.first())
                                }
                            }
                        }
                    } finally {
                        if (starOverlay != null && starRefreshHandle != null) {
                            starOverlay.endRefresh(key, starRefreshHandle)
                        }
                        if (markedLoading) {
                            cache.clearLoading(key, generation)
                        }
                    }
                }

                // Forced retry ("重新拉取") bypasses lane.mutex so it can never be stalled behind a
                // cancelled previous attempt still blocked inside a non-interruptible SQLite query;
                // commit ordering is fenced by lane.latestGeneration under detailRefreshJobsLock.
                if (force) {
                    executeRefreshBody()
                } else {
                    lane.mutex.withLock {
                        executeRefreshBody()
                    }
                }
            }
            lane.latest = DetailRefreshJob(epoch, next)
            next.invokeOnCompletion {
                if (preMarkedLoading) {
                    cache.clearLoading(key, generation)
                }
                synchronized(detailRefreshJobsLock) {
                    if (lane.latest?.job === next) lane.latest = null
                    if (--lane.users == 0) detailRefreshLanes.remove(refreshKey)
                }
            }
            next
        }
        job.start()
    }

    private fun formatDetailLoadError(error: Throwable): String {
        val apiError = findCause<SubsonicApiException>(error)
        return when {
            apiError?.isAuthenticationError == true -> "服务器认证失败（错误 ${apiError.code}），请检查账号凭据"
            apiError?.code == SubsonicApiException.ERROR_NOT_FOUND -> "服务器上未找到该内容"
            apiError != null -> {
                val detailMsg = apiError.message?.trim()?.takeIf { it.isNotEmpty() }
                if (detailMsg != null) "服务器返回错误（${apiError.code}）：$detailMsg"
                else "服务器返回错误（${apiError.code}）"
            }
            findCause<SocketTimeoutException>(error) != null -> "请求超时，请检查网络或服务器连接后重试"
            findCause<UnknownHostException>(error) != null || findCause<ConnectException>(error) != null ->
                "无法连接到服务器，请检查网络或线路设置"
            findCause<SSLException>(error) != null -> "安全连接验证失败，请检查服务器证书设置"
            findCause<IOException>(error) != null -> "网络请求失败，请稍后重试"
            else -> "加载失败，请重试"
        }
    }

    private inline fun <reified T : Throwable> findCause(throwable: Throwable): T? {
        var current: Throwable? = throwable
        while (current != null) {
            if (current is T) return current
            current = current.cause
        }
        return null
    }

    private fun <D> reconcileDetailStar(
        key: DetailRouteKey,
        detail: D,
        starOverlay: DetailRouteStarOverlay?,
        refreshHandle: DetailRouteStarOverlay.RefreshHandle?,
        extractStarred: ((D) -> Boolean)?,
        withStarred: ((D, Boolean) -> D)?,
        isAuthoritativeServerRefresh: Boolean,
    ): D {
        if (starOverlay == null || refreshHandle == null || extractStarred == null || withStarred == null) {
            return detail
        }
        val incomingStarred = extractStarred(detail)
        val effectiveStarred = starOverlay.resolveForRefresh(
            key = key,
            incomingStarred = incomingStarred,
            handle = refreshHandle,
            isAuthoritativeServerRefresh = isAuthoritativeServerRefresh,
        )
        return if (effectiveStarred == incomingStarred) detail else withStarred(detail, effectiveStarred)
    }

    internal suspend fun awaitPendingDetailRefreshes() {
        while (true) {
            val activeJobs = synchronized(detailRefreshJobsLock) {
                detailRefreshLanes.values.mapNotNull { it.latest?.job }.filterNot { it.isCompleted }
            }
            if (activeJobs.isEmpty()) return
            activeJobs.forEach { it.join() }
        }
    }

    internal suspend fun awaitActiveHomeRefresh() {
        activeRefreshJob?.join()
    }

    private fun detailClockMs(): Long = System.nanoTime() / 1_000_000L

    private fun cancelDetailRefreshJobs() {
        synchronized(detailRefreshJobsLock) {
            freshDetails.clear()
            detailRefreshLanes.values.mapNotNull { it.latest?.job }.forEach { it.cancel() }
        }
    }

    private fun activateLocalFolderSession(server: ServerConfig, epoch: Long) {
        activeRefreshJob = scope.launch {
            loadLocalListenNowSections(server.id, epoch)
            scanAndLoadLocalFolder(server = server, epoch = epoch, force = false)
            if (sessionCoordinator.isSessionCurrent(epoch, server.id)) {
                localFolderLibraryManager.startWatching(server) {
                    if (sessionCoordinator.isSessionCurrent(epoch, server.id)) {
                        loadLocalListenNowSections(server.id, epoch)
                    }
                }
            }
        }
    }

    private suspend fun scanAndLoadLocalFolder(
        server: ServerConfig,
        epoch: Long,
        force: Boolean,
    ) {
        if (!sessionCoordinator.isSessionCurrent(epoch, server.id)) return
        _isRefreshing.value = true
        _localScanStatus.value = "正在扫描本地曲库…"
        try {
            localFolderLibraryManager.scanFolder(server, force = force)
            if (sessionCoordinator.isSessionCurrent(epoch, server.id)) {
                loadLocalListenNowSections(server.id, epoch)
            }
        } finally {
            if (sessionCoordinator.isSessionCurrent(epoch, server.id)) {
                _isRefreshing.value = false
                _localScanStatus.value = null
            }
        }
    }

    private suspend fun loadLocalListenNowSections(serverId: ServerId, epoch: Long) {
        val newest = libraryRepository.loadLocalAlbums(serverId, AlbumListType.NEWEST, limit = 12)
        val recent = libraryRepository.loadLocalAlbums(serverId, AlbumListType.RECENT, limit = 12)
        val frequent = libraryRepository.loadLocalAlbums(serverId, AlbumListType.FREQUENT, limit = 12)
        val random = libraryRepository.loadLocalAlbums(serverId, AlbumListType.RANDOM, limit = 12)
        val starred = newest.filter { it.isStarred }.toImmutableList()
        val hero = (newest + frequent + recent)
            .distinctBy { it.id }
            .take(HOME_HERO_LIMIT)
            .toImmutableList()

        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        _listenNowSections.update { current ->
            val resolvedHero = when {
                hero.isEmpty() -> current.heroAlbums
                hero.map { it.id } == current.heroAlbums.map { it.id } -> current.heroAlbums
                else -> hero
            }
            val next = ListenNowSectionsState(
                heroAlbums = resolvedHero,
                recentAlbums = if (recent == current.recentAlbums) current.recentAlbums else recent,
                newestAlbums = if (newest == current.newestAlbums) current.newestAlbums else newest,
                frequentAlbums = if (frequent == current.frequentAlbums) current.frequentAlbums else frequent,
                starredAlbums = if (starred == current.starredAlbums) current.starredAlbums else starred,
                randomAlbums = if (random == current.randomAlbums) current.randomAlbums else random,
            )
            if (next == current) current else next
        }
    }

    private data class HomeSectionBatch(
        val newest: ImmutableList<Album>,
        val recent: ImmutableList<Album>,
        val frequent: ImmutableList<Album>,
        val starred: ImmutableList<Album>,
        val random: ImmutableList<Album>,
    ) {
        val hasAny: Boolean
            get() = newest.isNotEmpty() ||
                recent.isNotEmpty() ||
                frequent.isNotEmpty() ||
                starred.isNotEmpty() ||
                random.isNotEmpty()
    }

    private suspend fun loadHomeSectionAlbums(
        serverId: ServerId,
        type: AlbumListType,
        musicFolderId: String?,
        force: Boolean,
        fallback: ImmutableList<Album>,
    ): ImmutableList<Album> = runCancellableCatching {
        val result = libraryRepository.loadHomeAlbumsIfStale(
            serverId = serverId,
            type = type,
            musicFolderId = musicFolderId,
            limit = HOME_SECTION_PAGE_SIZE,
            force = force,
        )
        if (result.exceptionOrNull() is UnsupportedOperationException) {
            if (type == AlbumListType.NEWEST) {
                val sharedHead = libraryRepository.loadNewestAlbumsForHome(
                    serverId = serverId,
                    musicFolderId = musicFolderId,
                    limit = HOME_SECTION_PAGE_SIZE,
                )
                if (sharedHead.exceptionOrNull() !is UnsupportedOperationException) {
                    return@runCancellableCatching sharedHead.getOrThrow()
                }
            }
            subsonicApiClient.getAlbumList2(
                serverId = serverId,
                type = type,
                size = HOME_SECTION_PAGE_SIZE,
                musicFolderId = musicFolderId,
            )
        } else {
            result.getOrThrow()
        }
    }.getOrElse { fallback }

    /**
     * Gentle staged server refresh respecting the global `<= 4` online sync concurrency cap:
     * - When `force == false`, loads Room-cached home sections immediately and only refreshes
     *   stale or empty sections via [LibraryRepository.loadHomeAlbumsIfStale] & [LibraryRepository.refreshDirectoryIfStale].
     * - When `force == true` (manual pull-to-refresh), forces all home & directory sections to refresh.
     * - Stage 1 (max 2 concurrent): `NEWEST` + `RECENT`, emitted immediately.
     * - Stage 2 (max 3 concurrent): `FREQUENT` + `STARRED` + `RANDOM`, merged into Home.
     * - Stage 3 (max 2 concurrent then sequential): `musicFolders` & `genres`, then `playlists`,
     *   then `starred`, then `artists`.
     */
    private suspend fun refreshMetadataAndListenNow(
        serverId: ServerId,
        musicFolderId: String?,
        epoch: Long,
        force: Boolean = false,
    ) {
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        var hasCachedHome = false
        if (!force) {
            val cached = coroutineScope {
                val newestDeferred = async {
                    runCancellableCatching {
                        libraryRepository.loadCachedHomeAlbums(serverId, AlbumListType.NEWEST, musicFolderId, HOME_SECTION_PAGE_SIZE)
                    }.getOrDefault(persistentListOf())
                }
                val recentDeferred = async {
                    runCancellableCatching {
                        libraryRepository.loadCachedHomeAlbums(serverId, AlbumListType.RECENT, musicFolderId, HOME_SECTION_PAGE_SIZE)
                    }.getOrDefault(persistentListOf())
                }
                val frequentDeferred = async {
                    runCancellableCatching {
                        libraryRepository.loadCachedHomeAlbums(serverId, AlbumListType.FREQUENT, musicFolderId, HOME_SECTION_PAGE_SIZE)
                    }.getOrDefault(persistentListOf())
                }
                val starredDeferred = async {
                    runCancellableCatching {
                        libraryRepository.loadCachedHomeAlbums(serverId, AlbumListType.STARRED, musicFolderId, HOME_SECTION_PAGE_SIZE)
                    }.getOrDefault(persistentListOf())
                }
                val randomDeferred = async {
                    runCancellableCatching {
                        libraryRepository.loadCachedHomeAlbums(serverId, AlbumListType.RANDOM, musicFolderId, HOME_SECTION_PAGE_SIZE)
                    }.getOrDefault(persistentListOf())
                }
                HomeSectionBatch(
                    newest = newestDeferred.await(),
                    recent = recentDeferred.await(),
                    frequent = frequentDeferred.await(),
                    starred = starredDeferred.await(),
                    random = randomDeferred.await(),
                )
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            hasCachedHome = cached.hasAny
            if (hasCachedHome) {
                _listenNowSections.update { current ->
                    mergeStage2ListenNow(
                        current = current,
                        newest = cached.newest.ifEmpty { current.newestAlbums },
                        recent = cached.recent.ifEmpty { current.recentAlbums },
                        frequent = cached.frequent.ifEmpty { current.frequentAlbums },
                        starred = cached.starred.ifEmpty { current.starredAlbums },
                        random = cached.random.ifEmpty { current.randomAlbums },
                    )
                }
            }
        }

        val showRefreshingIndicator = force || !hasCachedHome
        if (showRefreshingIndicator) {
            _isRefreshing.value = true
        }
        try {
            // Stage 1: Priority Home (2 concurrent calls)
            val (newest, recent) = coroutineScope {
                val newestDeferred = async {
                    loadHomeSectionAlbums(
                        serverId = serverId,
                        type = AlbumListType.NEWEST,
                        musicFolderId = musicFolderId,
                        force = force,
                        fallback = _listenNowSections.value.newestAlbums,
                    )
                }
                val recentDeferred = async {
                    loadHomeSectionAlbums(
                        serverId = serverId,
                        type = AlbumListType.RECENT,
                        musicFolderId = musicFolderId,
                        force = force,
                        fallback = _listenNowSections.value.recentAlbums,
                    )
                }
                newestDeferred.await() to recentDeferred.await()
            }

            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            _listenNowSections.update { current ->
                mergeStage1ListenNow(current = current, newest = newest, recent = recent)
            }

            // Stage 2: Secondary Home (3 concurrent calls, within <= 4 online sync cap)
            val (frequent, starred, random) = coroutineScope {
                val frequentDeferred = async {
                    loadHomeSectionAlbums(
                        serverId = serverId,
                        type = AlbumListType.FREQUENT,
                        musicFolderId = musicFolderId,
                        force = force,
                        fallback = _listenNowSections.value.frequentAlbums,
                    )
                }
                val starredDeferred = async {
                    loadHomeSectionAlbums(
                        serverId = serverId,
                        type = AlbumListType.STARRED,
                        musicFolderId = musicFolderId,
                        force = force,
                        fallback = _listenNowSections.value.starredAlbums,
                    )
                }
                val randomDeferred = async {
                    loadHomeSectionAlbums(
                        serverId = serverId,
                        type = AlbumListType.RANDOM,
                        musicFolderId = musicFolderId,
                        force = force,
                        fallback = _listenNowSections.value.randomAlbums,
                    )
                }
                Triple(
                    frequentDeferred.await(),
                    starredDeferred.await(),
                    randomDeferred.await(),
                )
            }

            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            _listenNowSections.update { current ->
                mergeStage2ListenNow(
                    current = current,
                    newest = newest,
                    recent = recent,
                    frequent = frequent,
                    starred = starred,
                    random = random,
                )
            }

            // Stage 3: Gentle background directory indexes (max 2 concurrent, then sequential)
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            coroutineScope {
                launch {
                    runCancellableCatching {
                        if (force) {
                            libraryRepository.refreshMusicFolders(serverId)
                        } else {
                            libraryRepository.refreshDirectoryIfStale(serverId, LibraryDirectorySection.MUSIC_FOLDERS, musicFolderId)
                        }
                    }
                }
                launch {
                    runCancellableCatching {
                        if (force) {
                            libraryRepository.refreshGenres(serverId)
                        } else {
                            libraryRepository.refreshDirectoryIfStale(serverId, LibraryDirectorySection.GENRES, musicFolderId)
                        }
                    }
                }
            }

            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            runCancellableCatching {
                if (force) {
                    libraryRepository.refreshPlaylists(serverId)
                } else {
                    libraryRepository.refreshDirectoryIfStale(serverId, LibraryDirectorySection.PLAYLISTS, musicFolderId)
                }
            }

            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            runCancellableCatching {
                libraryRepository.reconcileStarred(serverId, musicFolderId, afterQueueDrain = force)
            }

            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            runCancellableCatching {
                if (force) {
                    libraryRepository.refreshArtists(serverId, musicFolderId)
                } else {
                    libraryRepository.refreshDirectoryIfStale(serverId, LibraryDirectorySection.ARTISTS, musicFolderId)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            if (showRefreshingIndicator && sessionCoordinator.isSessionCurrent(epoch, serverId)) {
                _isRefreshing.value = false
            }
        }
    }

    private inline fun <T> runCancellableCatching(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }

    companion object {
        const val HOME_SECTION_PAGE_SIZE: Int = 12
        const val HOME_HERO_LIMIT: Int = 6
        private const val DETAIL_CACHE_LIMIT: Int = 16
        internal const val FULL_CATALOG_SYNC_STARTUP_DELAY_MS: Long = 2_000L

        internal fun mergeStage1ListenNow(
            current: ListenNowSectionsState,
            newest: ImmutableList<Album>,
            recent: ImmutableList<Album>,
        ): ListenNowSectionsState {
            // Preserve existing hero carousel during Stage 1 pull-to-refresh so covers never
            // swap to `newest + recent` and then swap back 200ms later when Stage 2 arrives.
            val hero = if (current.heroAlbums.isNotEmpty()) {
                current.heroAlbums
            } else {
                (newest + recent)
                    .distinctBy { it.id }
                    .take(HOME_HERO_LIMIT)
                    .toImmutableList()
            }
            val nextNewest = if (newest == current.newestAlbums) current.newestAlbums else newest
            val nextRecent = if (recent == current.recentAlbums) current.recentAlbums else recent
            val next = current.copy(
                heroAlbums = hero,
                newestAlbums = nextNewest,
                recentAlbums = nextRecent,
            )
            return if (next == current) current else next
        }

        internal fun mergeStage2ListenNow(
            current: ListenNowSectionsState,
            newest: ImmutableList<Album>,
            recent: ImmutableList<Album>,
            frequent: ImmutableList<Album>,
            starred: ImmutableList<Album>,
            random: ImmutableList<Album>,
        ): ListenNowSectionsState {
            val nextHero = (frequent + newest + recent)
                .distinctBy { it.id }
                .take(HOME_HERO_LIMIT)
                .toImmutableList()
            val resolvedHero = when {
                nextHero.isEmpty() -> current.heroAlbums
                nextHero.map { it.id } == current.heroAlbums.map { it.id } -> current.heroAlbums
                else -> nextHero
            }
            val next = current.copy(
                heroAlbums = resolvedHero,
                newestAlbums = if (newest == current.newestAlbums) current.newestAlbums else newest,
                recentAlbums = if (recent == current.recentAlbums) current.recentAlbums else recent,
                frequentAlbums = if (frequent == current.frequentAlbums) current.frequentAlbums else frequent,
                starredAlbums = if (starred == current.starredAlbums) current.starredAlbums else starred,
                randomAlbums = if (random == current.randomAlbums) current.randomAlbums else random,
            )
            return if (next == current) current else next
        }
    }
}
