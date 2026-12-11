package com.amplayer.navidrome.ui

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.recommendations.DailyRecommendationStore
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
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.CoverArtworkAlbum
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.data.recommendations.isHiddenSystemRecommendationPlaylist
import com.amplayer.navidrome.local.LocalFolderLibraryManager
import com.amplayer.navidrome.ui.common.ErrorMessages
import com.amplayer.navidrome.ui.local.LocalFolderBrowserLogic
import com.amplayer.navidrome.ui.local.LocalFolderNavLocation
import com.amplayer.navidrome.ui.plugin.PluginSearchUiState
import com.amplayer.navidrome.util.runCatchingCancellable
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Optional
import javax.inject.Inject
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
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
enum class FavoritesCategory(
    val testTagSuffix: String,
) {
    SONGS("songs"),
    ALBUMS("albums"),
    ARTISTS("artists"),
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
    val visiblePlaylists = playlists
        .filterNot(::isHiddenSystemRecommendationPlaylist)
        .toImmutableList()
    return LibraryOverviewState(
        artists = artists,
        playlists = visiblePlaylists,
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
    val heroItems: ImmutableList<HomeShelfItem> = persistentListOf(),
    val customSections: ImmutableList<HomeSectionSpec> = persistentListOf(),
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
    private val dailyRecommendationStore: DailyRecommendationStore? = null,
    private val getString: (Int, Array<out Any>) -> String = { id, _ -> id.toString() },
    private val sourceRegistry: SourceRegistry? = null,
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
        dailyRecommendationStore: DailyRecommendationStore,
        optionalSourceRegistry: Optional<SourceRegistry>,
        @ApplicationContext context: Context,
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
        dailyRecommendationStore = dailyRecommendationStore,
        getString = { id, args -> context.getString(id, *args) },
        sourceRegistry = optionalSourceRegistry.orElse(null),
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
        val isSubsonic: Boolean,
        val enabled: Boolean,
    )

    private var activeRefreshJob: Job? = null
    private var fullSongSyncJob: Job? = null
    private var fullAlbumSyncJob: Job? = null
    private var pluginSearchJob: Job? = null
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

    private val fallbackAlbumSortOrder = MutableStateFlow(LibraryAlbumSortOrder.RECENTLY_ADDED)

    val selectedAlbumSortOrder: StateFlow<LibraryAlbumSortOrder> = uiPreferencesRepository
        ?.preferences
        ?.map { it.libraryAlbumSortOrder }
        ?.distinctUntilChanged()
        ?.stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = LibraryAlbumSortOrder.RECENTLY_ADDED,
        )
        ?: fallbackAlbumSortOrder.asStateFlow()

    val selectedAlbumListType: StateFlow<AlbumListType> =
        selectedAlbumSortOrder.mapState { it.toAlbumListType() }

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

    private val _pluginSearchType = MutableStateFlow(PluginSearchType.SONG)
    private val _pluginSearchState = MutableStateFlow(PluginSearchUiState())
    val pluginSearchState: StateFlow<PluginSearchUiState> = _pluginSearchState.asStateFlow()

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
    private val albumDetailCache = RouteDetailStateCache<Album, AlbumWithSongs>(maxEntries = DETAIL_CACHE_LIMIT)
    private val artistDetailCache = RouteDetailStateCache<Artist, ArtistWithAlbums>(maxEntries = DETAIL_CACHE_LIMIT)
    private val playlistDetailCache = RouteDetailStateCache<Playlist, PlaylistWithSongs>(maxEntries = DETAIL_CACHE_LIMIT)
    private val albumStarOverlay = DetailRouteStarOverlay()
    private val artistStarOverlay = DetailRouteStarOverlay()
    private val playIntentCoordinator = LibraryPlayIntentCoordinator(scope)
    private val listenNowLoader = ListenNowLoader(
        libraryRepository = libraryRepository,
        subsonicApiClient = subsonicApiClient,
        sessionCoordinator = sessionCoordinator,
        sourceRegistry = sourceRegistry,
    )
    private val detailRefreshEngine = DetailRefreshEngine(
        scope = scope,
        sessionCoordinator = sessionCoordinator,
        isOfflineMode = { playbackState.value.offlineMode },
        formatError = { error -> ErrorMessages.formatDetailLoadError(error, getString) },
        cacheLimit = DETAIL_CACHE_LIMIT,
    )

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
                    combine(
                        libraryRepository.observePlaylistCount(serverId),
                        libraryRepository.observePlaylists(serverId)
                            .map { list -> list.count(::isHiddenSystemRecommendationPlaylist) }
                            .distinctUntilChanged(),
                    ) { totalPlaylists, hiddenSystemPlaylists ->
                        (totalPlaylists - hiddenSystemPlaylists).coerceAtLeast(0)
                    },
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

    /** Focused favorites observer (songs, albums, artists) so Favorites avoids full [libraryOverview]. */
    val starredItems: StateFlow<StarredItems> = activeServer
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { serverId ->
            if (serverId == null) flowOf(StarredItems())
            else libraryRepository.observeStarred(serverId)
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = StarredItems(),
        )

    private val _selectedFavoritesCategory = MutableStateFlow(FavoritesCategory.SONGS)
    val selectedFavoritesCategory: StateFlow<FavoritesCategory> = _selectedFavoritesCategory.asStateFlow()

    fun selectFavoritesCategory(category: FavoritesCategory) {
        _selectedFavoritesCategory.value = category
    }

    /** Reconciles starred songs, albums, and artists from OpenSubsonic `getStarred2` when stale. */
    fun ensureStarredFresh(force: Boolean = false) {
        val server = activeServer.value ?: return
        if (!server.isSubsonic) return
        val epoch = sessionCoordinator.currentEpoch()
        scope.launch {
            if (!sessionCoordinator.isSessionCurrent(epoch, server.id)) return@launch
            libraryRepository.reconcileStarred(
                serverId = server.id,
                musicFolderId = server.musicFolderId,
                afterQueueDrain = force,
            )
        }
    }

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
        selectedAlbumSortOrder,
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
        activeServer.map { server -> server?.takeUnless { it.isPlugin }?.let { it.id to it.musicFolderId } }.distinctUntilChanged(),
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

    private val _localDirectorySortMode = MutableStateFlow(LocalDirectorySortOrder.Default)
    internal val localDirectorySortMode: StateFlow<LocalDirectorySortOrder> = _localDirectorySortMode.asStateFlow()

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
                    _selectedArtistAlbumSortOrder.value = prefs.artistAlbumSortOrder
                    _localDirectorySortMode.value = prefs.localDirectorySortOrder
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

                    when {
                        server.isLocalFolder -> {
                            activateLocalFolderSession(server, epoch)
                        }
                        server.isPlugin -> {
                            launchPluginHomeRefresh(server, epoch)
                        }
                        else -> {
                            launchOnlineHomeRefresh(server, epoch, force = false)
                            if (server.backgroundCatalogSyncEnabled) {
                                launchFullCatalogSync(server, epoch)
                            }
                        }
                    }
                }
        }

        // If a plugin finishes loading into SourceRegistry after startup, hydrate Home shelves once.
        sourceRegistry?.let { registry ->
            scope.launch {
                registry.sources.collect { sources ->
                    val current = activeServer.value ?: return@collect
                    if (!current.isPlugin) return@collect
                    val ready = sources.any { it.serverId == current.id }
                    if (ready && _listenNowSections.value.heroItems.isEmpty() && _listenNowSections.value.customSections.isEmpty()) {
                        launchPluginHomeRefresh(current, sessionCoordinator.currentEpoch())
                    }
                }
            }
        }

        // In-memory debounced plugin search (zero Room writes).
        scope.launch {
            combine(
                activeServer.map { server -> server?.takeIf { it.isPlugin }?.id }.distinctUntilChanged(),
                _searchQuery,
                _pluginSearchType,
                searchRefresh,
            ) { pluginServerId, query, type, _ ->
                Triple(pluginServerId, query, type)
            }.collectLatest { (pluginServerId, rawQuery, requestedType) ->
                if (pluginServerId == null) {
                    _pluginSearchState.value = PluginSearchUiState()
                    return@collectLatest
                }
                val supported = sourceRegistry?.getSource(pluginServerId)
                    ?.supportedSearchTypes
                    ?.takeIf { it.isNotEmpty() }
                    ?: PluginSearchUiState.DEFAULT_PLUGIN_SEARCH_TYPES
                val effectiveType = if (requestedType in supported) requestedType else supported.first()
                val trimmed = rawQuery.trim()
                if (trimmed.isEmpty()) {
                    _pluginSearchState.value = PluginSearchUiState(
                        query = "",
                        activeType = effectiveType,
                        supportedTypes = supported,
                    )
                    return@collectLatest
                }
                val current = _pluginSearchState.value
                val sameQuery = current.query == trimmed
                if (sameQuery && current.pageFor(effectiveType) > 0) {
                    _pluginSearchState.value = current.copy(
                        activeType = effectiveType,
                        supportedTypes = supported,
                        isLoadingInitial = false,
                        errorMessage = null,
                    )
                    return@collectLatest
                }
                if (!sameQuery) {
                    _pluginSearchState.value = PluginSearchUiState(
                        query = trimmed,
                        activeType = effectiveType,
                        supportedTypes = supported,
                        isLoadingInitial = true,
                    )
                    delay(PLUGIN_SEARCH_DEBOUNCE_MS)
                } else {
                    _pluginSearchState.value = current.copy(
                        activeType = effectiveType,
                        supportedTypes = supported,
                        isLoadingInitial = true,
                        isLoadingMore = false,
                        errorMessage = null,
                    )
                }
                val epoch = sessionCoordinator.currentEpoch()
                val result = runCatchingCancellable {
                    sourceRegistry?.search(
                        serverId = pluginServerId,
                        query = trimmed,
                        type = effectiveType,
                        page = 1,
                    )?.getOrThrow()
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, pluginServerId) ||
                    _searchQuery.value.trim() != trimmed
                ) {
                    return@collectLatest
                }
                result.onSuccess { pageResult ->
                    if (pageResult != null) {
                        _pluginSearchState.update { state ->
                            if (state.query == trimmed) state.mergePage(pageResult) else state
                        }
                    } else {
                        _pluginSearchState.update { it.copy(isLoadingInitial = false) }
                    }
                }.onFailure { err ->
                    _pluginSearchState.update { state ->
                        if (state.query == trimmed) {
                            state.copy(
                                isLoadingInitial = false,
                                isLoadingMore = false,
                                errorMessage = ErrorMessages.formatDetailLoadError(err, getString),
                            )
                        } else {
                            state
                        }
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
                            isSubsonic = it.isSubsonic,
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
                        next.isSubsonic &&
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
        pluginSearchJob?.cancel()
        cancelFullCatalogSyncJobs()
        cancelDetailRefreshJobs()
        playIntentCoordinator.cancelAll()
        super.onCleared()
    }

    fun selectAlbumSortOrder(sortOrder: LibraryAlbumSortOrder) {
        val repo = uiPreferencesRepository
        if (repo != null) {
            scope.launch { repo.setLibraryAlbumSortOrder(sortOrder) }
        } else {
            fallbackAlbumSortOrder.value = sortOrder
        }
    }

    fun selectAlbumListType(type: AlbumListType) {
        selectAlbumSortOrder(type.toLibraryAlbumSortOrder())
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
        if (!server.isSubsonic) return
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

    fun selectPluginSearchType(type: PluginSearchType) {
        _pluginSearchType.value = type
    }

    fun loadMorePluginSearch() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val snapshot = _pluginSearchState.value
        val activeType = snapshot.activeType
        val query = snapshot.query.trim()
        if (query.isEmpty() || snapshot.isLoadingInitial || snapshot.isLoadingMore || snapshot.isEndFor(activeType)) {
            return
        }
        val nextPage = snapshot.pageFor(activeType) + 1
        val epoch = sessionCoordinator.currentEpoch()
        pluginSearchJob?.cancel()
        _pluginSearchState.update { it.copy(isLoadingMore = true, errorMessage = null) }
        pluginSearchJob = scope.launch {
            val result = runCatchingCancellable {
                registry.search(
                    serverId = server.id,
                    query = query,
                    type = activeType,
                    page = nextPage,
                ).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, server.id) ||
                _pluginSearchState.value.query != query
            ) {
                return@launch
            }
            result.onSuccess { pageResult ->
                _pluginSearchState.update { state ->
                    if (state.query == query) state.mergePage(pageResult) else state
                }
            }.onFailure { err ->
                _pluginSearchState.update { state ->
                    if (state.query == query) {
                        state.copy(
                            isLoadingMore = false,
                            errorMessage = ErrorMessages.formatDetailLoadError(err, getString),
                        )
                    } else {
                        state
                    }
                }
            }
        }
    }

    fun refreshSearch() {
        val serverId = activeServer.value?.id ?: return
        if (serverId.isPluginId) {
            _pluginSearchState.update { it.copy(songsPage = 0, albumsPage = 0, artistsPage = 0, playlistsPage = 0) }
        } else {
            libraryRepository.invalidateSearch(serverId)
        }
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
            upstreamDetail = {
                if (serverId.isPluginId) flowOf(null) else libraryRepository.observeAlbumDetail(serverId, albumId)
            },
            extractSummary = { it.album },
            commitUpstreamDetail = { observed ->
                synchronized(detailRefreshEngine.commitLock) {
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
            upstreamDetail = {
                if (serverId.isPluginId) flowOf(null) else libraryRepository.observeArtistDetail(serverId, artistId)
            },
            extractSummary = { it.artist },
            commitUpstreamDetail = { observed ->
                synchronized(detailRefreshEngine.commitLock) {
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
            upstreamDetail = {
                if (serverId.isPluginId) flowOf(null) else libraryRepository.observePlaylistDetail(serverId, playlistId)
            },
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
            if (album.serverId.isPluginId) {
                val refreshed = sourceRegistry?.getAlbumDetail(album.serverId, album)?.getOrNull()?.toAlbumWithSongs()
                resolveAlbumQuickPlay(
                    summaryAlbum = album,
                    refreshed = refreshed,
                    cached = null,
                )
            } else {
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
                            AlbumQuickPlayMode.PLAY_NEXT -> playAlbumNext(resolution.songs)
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
                if (playlist.serverId.isPluginId) {
                    sourceRegistry?.getPlaylistDetail(playlist.serverId, playlist)?.getOrNull()?.toPlaylistWithSongs()
                } else {
                    libraryRepository.refreshPlaylistDetail(playlist.serverId, playlist.id).getOrNull()
                        ?: if (isSessionCurrent()) {
                            libraryRepository.observePlaylistDetail(playlist.serverId, playlist.id).firstOrNull()
                        } else {
                            null
                        }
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

    internal fun playDailyRecommendations(
        isCurrent: () -> Boolean,
        sourceId: String,
        sourceTitle: String,
        shuffle: Boolean,
        songId: String?,
        fetch: suspend () -> List<Song>,
        onUnavailable: () -> Unit,
    ) {
        if (!isCurrent()) return
        val epoch = sessionCoordinator.currentEpoch()
        val serverId = sessionCoordinator.currentServerId() ?: return
        val stillCurrent = { isCurrent() && sessionCoordinator.isSessionCurrent(epoch, serverId) }
        playIntentCoordinator.launchGuardedReplaceFetch(
            isSessionCurrent = stillCurrent,
            fetch = {
                try {
                    fetch()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
            },
            onCommit = { songs, guard ->
                val start = songId?.let { id -> songs.indexOfFirst { it.id == id } } ?: 0
                if (songs.isEmpty() || start < 0 || songs.any { it.serverId != serverId }) {
                    onUnavailable()
                } else {
                    playbackController.playSongsIfCurrent(
                        songs = songs,
                        startIndex = start,
                        sourceContext = QueueSourceContext(
                            title = sourceTitle,
                            type = QueueSourceType.DAILY_RECOMMENDATIONS,
                            sourceId = sourceId,
                        ),
                        shuffle = shuffle,
                        isCurrent = guard,
                    )
                }
            },
        )
    }

    internal fun enqueueDailyRecommendation(
        isCurrent: () -> Boolean,
        serverId: ServerId,
        next: Boolean,
        fetch: suspend () -> Song?,
        onUnavailable: () -> Unit,
    ) {
        if (!isCurrent()) return
        val epoch = sessionCoordinator.currentEpoch()
        val stillCurrent = { isCurrent() && sessionCoordinator.isSessionCurrent(epoch, serverId) }
        val queueMatches = {
            val state = playbackController.playbackState.value
            (state.currentSong?.serverId?.let { it == serverId } ?: true) &&
                state.queueSnapshot.items.all { it.song.serverId == serverId }
        }
        playIntentCoordinator.launchAdditiveFetch(
            isSessionCurrent = stillCurrent,
            fetch = {
                try {
                    fetch()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            },
            onCommit = { song ->
                if (song?.serverId != serverId || !queueMatches()) {
                    onUnavailable()
                } else {
                    playbackController.enqueueSongIfCurrent(song, next) { stillCurrent() && queueMatches() }
                    if (next) recordPlayNextIntent(listOf(song))
                }
            },
        )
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

    fun playNext(song: Song) {
        playbackController.playNext(song)
        recordPlayNextIntent(listOf(song))
    }

    fun playLater(song: Song) = playbackController.playLater(song)

    fun playAlbumNext(songs: List<Song>) {
        if (songs.isEmpty()) return
        playbackController.playNext(songs)
        recordPlayNextIntent(songs)
    }

    private fun recordPlayNextIntent(songs: List<Song>) {
        val store = dailyRecommendationStore ?: return
        if (songs.isEmpty()) return
        val targetsByServer = songs.asSequence()
            .distinctBy { it.serverId to it.id }
            .take(12)
            .groupBy({ it.serverId }, { it.id })
        if (targetsByServer.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            for ((serverId, songIds) in targetsByServer) {
                try {
                    store.recordIntents(
                        serverId = serverId,
                        songIds = songIds,
                        outcome = DailyRecommendationListenEventEntity.PLAY_NEXT,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Best-effort intent capture; ignore revoked tokens or transient store failures.
                }
            }
        }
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
        synchronized(detailRefreshEngine.commitLock) {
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
        synchronized(detailRefreshEngine.commitLock) {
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
        when {
            server.isLocalFolder -> {
                activeRefreshJob?.cancel()
                activeRefreshJob = scope.launch { scanAndLoadLocalFolder(server, epoch, force = true) }
            }
            server.isPlugin -> {
                launchPluginHomeRefresh(server, epoch, force = true)
            }
            else -> {
                launchOnlineHomeRefresh(server, epoch, force = true)
            }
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
        val hasAny = sections.heroItems.isNotEmpty() ||
            sections.customSections.isNotEmpty() ||
            sections.heroAlbums.isNotEmpty() ||
            sections.newestAlbums.isNotEmpty() ||
            sections.recentAlbums.isNotEmpty() ||
            sections.frequentAlbums.isNotEmpty() ||
            sections.starredAlbums.isNotEmpty() ||
            sections.randomAlbums.isNotEmpty()
        if (!hasAny) {
            if (server.isPlugin) {
                launchPluginHomeRefresh(server, sessionCoordinator.currentEpoch(), force = false)
            } else {
                launchOnlineHomeRefresh(server, sessionCoordinator.currentEpoch(), force = false)
            }
        }
    }

    private fun launchPluginHomeRefresh(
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
                listenNowLoader.loadPluginSections(
                    serverId = server.id,
                    epoch = epoch,
                    updateSections = _listenNowSections::update,
                    onRefreshingChanged = { _isRefreshing.value = it },
                )
            }
        }
        activeRefreshJob = next
        next.start()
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
        if (!server.isSubsonic) return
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
                    current.isSubsonic &&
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
        pluginSearchJob?.cancel()
        cancelFullCatalogSyncJobs()
        cancelDetailRefreshJobs()
        playIntentCoordinator.cancelAll()

        _isRefreshing.value = false
        _localScanStatus.value = null
        _listenNowSections.value = ListenNowSectionsState()
        _pluginSearchState.value = PluginSearchUiState()
        _pluginSearchType.value = PluginSearchType.SONG
        synchronized(detailRefreshEngine.commitLock) {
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

    internal fun setLocalDirectorySortMode(mode: LocalDirectorySortOrder) {
        _localDirectorySortMode.value = mode
        uiPreferencesRepository?.let { repo ->
            scope.launch { repo.setLocalDirectorySortOrder(mode) }
        }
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

    private fun launchAlbumRefresh(key: DetailRouteKey, force: Boolean = false) = detailRefreshEngine.launch(
        type = DetailRefreshEngine.DetailType.ALBUM,
        key = key,
        force = force,
        cache = albumDetailCache,
        readCached = { serverId, albumId ->
            if (serverId.isPluginId) null else libraryRepository.getAlbumDetail(serverId, albumId)
        },
        refresh = { serverId, albumId ->
            if (serverId.isPluginId) {
                val seed = albumDetailCache.snapshot(key, AlbumWithSongs::album).summary
                    ?: Album(id = albumId, serverId = serverId, title = albumId, displayArtist = "")
                sourceRegistry?.getAlbumDetail(serverId, seed)?.map { it.toAlbumWithSongs() }
                    ?: Result.failure(IllegalStateException("Plugin runtime unavailable"))
            } else {
                libraryRepository.refreshAlbumDetail(serverId, albumId)
            }
        },
        isFreshInLedger = { serverId, albumId ->
            if (serverId.isPluginId) false else libraryRepository.isAlbumDetailFresh(serverId, albumId)
        },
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

    private fun launchArtistRefresh(key: DetailRouteKey, force: Boolean = false) = detailRefreshEngine.launch(
        type = DetailRefreshEngine.DetailType.ARTIST,
        key = key,
        force = force,
        cache = artistDetailCache,
        readCached = { serverId, artistId ->
            if (serverId.isPluginId) null else libraryRepository.getArtistDetail(serverId, artistId)
        },
        refresh = { serverId, artistId ->
            if (serverId.isPluginId) {
                val seed = artistDetailCache.snapshot(key, ArtistWithAlbums::artist).summary
                    ?: Artist(id = artistId, serverId = serverId, name = artistId)
                sourceRegistry?.getArtistDetail(serverId, seed)?.map { detail ->
                    ArtistWithAlbums(artist = detail.artist, albums = detail.albums.items)
                } ?: Result.failure(IllegalStateException("Plugin runtime unavailable"))
            } else {
                libraryRepository.refreshArtistDetail(serverId, artistId)
            }
        },
        isFreshInLedger = { serverId, artistId ->
            if (serverId.isPluginId) false else libraryRepository.isArtistDetailFresh(serverId, artistId)
        },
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

    private fun launchPlaylistRefresh(key: DetailRouteKey, force: Boolean = false) = detailRefreshEngine.launch(
        type = DetailRefreshEngine.DetailType.PLAYLIST,
        key = key,
        force = force,
        cache = playlistDetailCache,
        readCached = { serverId, playlistId ->
            if (serverId.isPluginId) null else libraryRepository.getPlaylistDetail(serverId, playlistId)
        },
        refresh = { serverId, playlistId ->
            if (serverId.isPluginId) {
                val seed = playlistDetailCache.snapshot(key, PlaylistWithSongs::playlist).summary
                    ?: Playlist(id = playlistId, serverId = serverId, name = playlistId)
                sourceRegistry?.getPlaylistDetail(serverId, seed)?.map { it.toPlaylistWithSongs() }
                    ?: Result.failure(IllegalStateException("Plugin runtime unavailable"))
            } else {
                libraryRepository.refreshPlaylistDetail(serverId, playlistId)
            }
        },
        isFreshInLedger = { serverId, playlistId ->
            if (serverId.isPluginId) false else libraryRepository.isPlaylistDetailFresh(serverId, playlistId)
        },
        isDetailComplete = { detail ->
            detail.playlist.serverId.isLocalFolderId ||
                detail.playlist.isDevicePlaylist ||
                detail.playlist.songCount == 0 ||
                (detail.songs.isNotEmpty() && detail.songs.size >= detail.playlist.songCount)
        },
        hasDisplayableContent = { it.songs.isNotEmpty() },
        summary = PlaylistWithSongs::playlist,
        matchesRoute = { it.serverId == key.serverId && it.id == key.entityId },
    )

    internal suspend fun awaitPendingDetailRefreshes() {
        detailRefreshEngine.awaitPending()
    }

    internal suspend fun awaitActiveHomeRefresh() {
        activeRefreshJob?.join()
    }

    private fun cancelDetailRefreshJobs() {
        detailRefreshEngine.cancelAll()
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
        listenNowLoader.loadLocalSections(
            serverId = serverId,
            epoch = epoch,
            updateSections = _listenNowSections::update,
        )
    }

    private suspend fun refreshMetadataAndListenNow(
        serverId: ServerId,
        musicFolderId: String?,
        epoch: Long,
        force: Boolean = false,
    ) {
        listenNowLoader.refreshMetadataAndListenNow(
            serverId = serverId,
            musicFolderId = musicFolderId,
            epoch = epoch,
            force = force,
            currentSections = _listenNowSections::value,
            updateSections = _listenNowSections::update,
            onRefreshingChanged = { _isRefreshing.value = it },
        )
    }

    companion object {
        const val HOME_SECTION_PAGE_SIZE: Int = ListenNowLoader.HOME_SECTION_PAGE_SIZE
        const val HOME_HERO_LIMIT: Int = ListenNowLoader.HOME_HERO_LIMIT
        private const val DETAIL_CACHE_LIMIT: Int = 16
        private const val PLUGIN_SEARCH_DEBOUNCE_MS: Long = 300L
        internal const val FULL_CATALOG_SYNC_STARTUP_DELAY_MS: Long = 2_000L

        internal fun mergeStage1ListenNow(
            current: ListenNowSectionsState,
            newest: ImmutableList<Album>,
            recent: ImmutableList<Album>,
        ): ListenNowSectionsState = ListenNowLoader.mergeStage1(
            current = current,
            newest = newest,
            recent = recent,
        )

        internal fun mergeStage2ListenNow(
            current: ListenNowSectionsState,
            newest: ImmutableList<Album>,
            recent: ImmutableList<Album>,
            frequent: ImmutableList<Album>,
            starred: ImmutableList<Album>,
            random: ImmutableList<Album>,
        ): ListenNowSectionsState = ListenNowLoader.mergeStage2(
            current = current,
            newest = newest,
            recent = recent,
            frequent = frequent,
            starred = starred,
            random = random,
        )
    }
}

private fun <T, R> StateFlow<T>.mapState(transform: (T) -> R): StateFlow<R> =
    DerivedStateFlow(this, transform)

private class DerivedStateFlow<T, R>(
    private val upstream: StateFlow<T>,
    private val transform: (T) -> R,
) : StateFlow<R> {
    override val replayCache: List<R>
        get() = listOf(value)

    override val value: R
        get() = transform(upstream.value)

    override suspend fun collect(collector: FlowCollector<R>): Nothing {
        var hasEmitted = false
        var lastValue: Any? = null
        upstream.collect { raw ->
            val mapped = transform(raw)
            if (!hasEmitted || lastValue != mapped) {
                hasEmitted = true
                lastValue = mapped
                collector.emit(mapped)
            }
        }
    }
}
