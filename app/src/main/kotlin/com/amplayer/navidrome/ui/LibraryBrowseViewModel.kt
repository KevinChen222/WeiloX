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
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.LibraryTechFilter
import com.amplayer.navidrome.core.model.LocalDirectoryListing
import com.amplayer.navidrome.core.model.LocalDirectorySortOrder
import com.amplayer.navidrome.core.model.LocalTechFacets
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.model.podcastEpisodeMeta
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginCustomSearchTab
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.common.PODCAST_RESUME_PERIODIC_SAVE_INTERVAL_MS
import com.amplayer.navidrome.ui.common.buildEpisodeResumeProgress
import com.amplayer.navidrome.ui.common.resolveEpisodeResumePositionMs
import com.amplayer.navidrome.ui.common.shouldMarkEpisodeCompleted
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
import com.amplayer.navidrome.ui.plugin.PLUGIN_PLAYBACK_MAX_PAGES
import com.amplayer.navidrome.ui.plugin.PLUGIN_PLAYBACK_MAX_TRACKS
import com.amplayer.navidrome.ui.plugin.PluginArtistPaginationState
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.PluginSearchUiState
import com.amplayer.navidrome.ui.plugin.PluginTrackListPaginationState
import com.amplayer.navidrome.ui.plugin.PluginUiError
import com.amplayer.navidrome.ui.plugin.collectBoundedPluginSongs
import com.amplayer.navidrome.ui.plugin.isPluginAuthFailure
import com.amplayer.navidrome.ui.plugin.isPluginSetupFailure
import com.amplayer.navidrome.ui.plugin.movePlaylistTrack
import com.amplayer.navidrome.ui.plugin.resolvePluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.toHomeShelfItem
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
import kotlinx.collections.immutable.toImmutableSet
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

enum class PlaylistQuickPlayMode {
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
    PODCASTS("podcasts"),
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
    val recentItems: ImmutableList<HomeShelfItem> = persistentListOf(),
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

@Immutable
data class PluginMutationNotice(
    val message: String,
    val isError: Boolean = false,
    val requiresAuth: Boolean = false,
    val requiresSetup: Boolean = false,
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
    private val dailyRecommendationStore: DailyRecommendationStore? = null,
    private val getString: (Int, Array<out Any>) -> String = { id, _ -> id.toString() },
    private val sourceRegistry: SourceRegistry? = null,
    private val pluginManager: PluginManager? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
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
        optionalPluginManager: Optional<PluginManager>,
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
        pluginManager = optionalPluginManager.orElse(null),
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

    private data class SearchRequestTuple(
        val serverId: ServerId?,
        val query: String,
        val requestedType: PluginSearchType,
        val requestedCustomTabId: String?,
    )

    internal data class PluginSessionAuthKey(
        val serverId: ServerId,
        val authRevision: Long,
        val isLoggedIn: Boolean,
        val supportsUserAuth: Boolean,
        val capabilities: SourceCapabilities,
        val sourceReady: Boolean,
        val pluginVersion: String? = null,
        val librarySections: ImmutableList<PluginLibrarySectionSpec> = persistentListOf(),
        val hiddenLibraryCategories: ImmutableList<String> = persistentListOf(),
        val customSearchTabs: ImmutableList<PluginCustomSearchTab> = persistentListOf(),
    )

    private var activeRefreshJob: Job? = null
    private var fullSongSyncJob: Job? = null
    private var fullAlbumSyncJob: Job? = null
    private var pluginSearchJob: Job? = null
    private var pluginSnapshotHydrationJob: Job? = null
    private val artistAlbumsLoadMoreJobs = mutableMapOf<DetailRouteKey, Job>()
    private val artistSongsLoadMoreJobs = mutableMapOf<DetailRouteKey, Job>()
    private val playlistSongsLoadMoreJobs = mutableMapOf<DetailRouteKey, Job>()
    private val albumSongsLoadMoreJobs = mutableMapOf<DetailRouteKey, Job>()
    private val podcastEpisodesLoadMoreJobs = mutableMapOf<DetailRouteKey, Job>()
    private var pluginHomeAccountJob: Job? = null
    private var pluginPlaylistsJob: Job? = null
    private var pluginAlbumsJob: Job? = null
    private var pluginArtistsJob: Job? = null
    private var pluginLikedSongsJob: Job? = null
    private var pluginSubscribedPodcastsJob: Job? = null
    private var pluginRecommendPodcastsJob: Job? = null
    private var pluginLibrarySectionsJob: Job? = null
    private val pluginCustomSectionJobs = mutableMapOf<String, Job>()
    private var pluginDailySongsJob: Job? = null
    private val onlineHomeRefreshLock = Mutex()
    private val recentPlayedItemsByServer = HashMap<ServerId, ImmutableList<HomeShelfItem>>()
    private var unregisterIsolationListener: (() -> Unit)? = null

    private val _pluginLibraryState = MutableStateFlow(PluginLibraryState())
    val pluginLibraryState: StateFlow<PluginLibraryState> = _pluginLibraryState.asStateFlow()

    private val _pluginMutationNotices = Channel<PluginMutationNotice>(Channel.BUFFERED)
    val pluginMutationNotices: Flow<PluginMutationNotice> = _pluginMutationNotices.receiveAsFlow()

    private val activeServer: StateFlow<ServerConfig?> = serverRepository.activeServer
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = null,
        )

    val activeServerId: ServerId?
        get() = activeServer.value?.id

    val playbackState: StateFlow<PlaybackUiState> = playbackController.playbackState

    /**
     * `positionMs`-free playback slice for [com.amplayer.navidrome.ui.player.NowPlayingFullScreen]
     * so periodic playback position ticks and queue-position flushes never recompose the root
     * Now Playing tree (including during MiniPlayer second-half expand transitions).
     * Overlays in-memory plugin liked state for plugin tracks without writing to Room.
     */
    val nowPlayingPlaybackState: StateFlow<PlaybackUiState> = combine(
        playbackState.map { it.withoutTickingPosition() }.distinctUntilChanged(),
        _pluginLibraryState.map { Triple(it.serverId, it.likedSongIds, it.hasLoadedLikedSongIds || it.likedSongsPage > 0) }.distinctUntilChanged(),
    ) { state, (pluginServerId, likedSongIds, hasAuthoritativeLikes) ->
        val current = state.currentSong
        if (current != null &&
            current.serverId.isPluginId &&
            current.serverId == pluginServerId &&
            (hasAuthoritativeLikes || current.id in likedSongIds)
        ) {
            val liked = current.id in likedSongIds
            if (current.isStarred != liked) {
                state.copy(currentSong = current.copy(isStarred = liked))
            } else {
                state
            }
        } else {
            state
        }
    }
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
    private val _pluginCustomSearchTabId = MutableStateFlow<String?>(null)
    private val _pluginSearchState = MutableStateFlow(PluginSearchUiState())
    val pluginSearchState: StateFlow<PluginSearchUiState> = _pluginSearchState.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _localScanStatus = MutableStateFlow<String?>(null)
    val localScanStatus: StateFlow<String?> = _localScanStatus.asStateFlow()

    private val _listenNowSections = MutableStateFlow(ListenNowSectionsState())
    val listenNowSections: StateFlow<ListenNowSectionsState> = _listenNowSections.asStateFlow()

    private val _pluginHomeError = MutableStateFlow<PluginUiError?>(null)
    val pluginHomeError: StateFlow<PluginUiError?> = _pluginHomeError.asStateFlow()

    private val artistPaginationStates =
        MutableStateFlow<Map<DetailRouteKey, PluginArtistPaginationState>>(emptyMap())
    private val playlistPaginationStates =
        MutableStateFlow<Map<DetailRouteKey, PluginTrackListPaginationState>>(emptyMap())
    private val albumPaginationStates =
        MutableStateFlow<Map<DetailRouteKey, PluginTrackListPaginationState>>(emptyMap())
    private val podcastPaginationStates =
        MutableStateFlow<Map<DetailRouteKey, PluginTrackListPaginationState>>(emptyMap())
    private val podcastSortOrders =
        MutableStateFlow<Map<DetailRouteKey, PodcastEpisodeSortOrder>>(emptyMap())

    private val _albumPlaybackNotices = Channel<AlbumPlaybackNotice>(Channel.BUFFERED)
    val albumPlaybackNotices: Flow<AlbumPlaybackNotice> = _albumPlaybackNotices.receiveAsFlow()

    // Route-scoped detail states (isolated by DetailRouteKey so concurrent transition layers
    // such as outgoing Album A and incoming Album B never overwrite each other)
    private val albumDetailCache = RouteDetailStateCache<Album, AlbumWithSongs>(maxEntries = DETAIL_CACHE_LIMIT)
    private val artistDetailCache = RouteDetailStateCache<Artist, ArtistWithAlbums>(maxEntries = DETAIL_CACHE_LIMIT)
    private val playlistDetailCache = RouteDetailStateCache<Playlist, PlaylistWithSongs>(maxEntries = DETAIL_CACHE_LIMIT)
    private val podcastDetailCache = RouteDetailStateCache<Podcast, PluginPodcastDetail>(maxEntries = DETAIL_CACHE_LIMIT)
    private val albumStarOverlay = DetailRouteStarOverlay()
    private val artistStarOverlay = DetailRouteStarOverlay()
    private val playIntentCoordinator = LibraryPlayIntentCoordinator(scope)
    private val listenNowLoader = ListenNowLoader(
        libraryRepository = libraryRepository,
        subsonicApiClient = subsonicApiClient,
        sessionCoordinator = sessionCoordinator,
        sourceRegistry = sourceRegistry,
        snapshotStorage = pluginManager,
        clockMs = clockMs,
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

    fun observeDevicePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> =
        libraryRepository.observePlaylists(serverId)
            .map { list -> list.filter { it.isDevicePlaylist }.toImmutableList() }
            .distinctUntilChanged()

    val devicePlaylists: StateFlow<ImmutableList<Playlist>> = activeServer
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { serverId ->
            if (serverId == null) flowOf(persistentListOf())
            else observeDevicePlaylists(serverId)
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = persistentListOf(),
        )

    private fun isRemotePluginPlaylist(serverId: ServerId, playlistId: String): Boolean =
        serverId.isPluginId && !(playlistId.isNotBlank() && Playlist(id = playlistId, serverId = serverId, name = "_").isDevicePlaylist)

    val libraryOverview: StateFlow<LibraryOverviewState> = activeServer
        .map { server -> server?.takeUnless { it.isPlugin }?.id }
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
        .map { server -> server?.takeUnless { it.isPlugin }?.let { it.id to it.musicFolderId } }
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
     * On plugin sources, short-circuits all catalog tables and tracks only `仅本设备` playlists.
     */
    val libraryCounts: StateFlow<LibraryCountsState> = activeServer
        .map { server -> server?.let { Triple(it.id, it.musicFolderId, it.isPlugin) } }
        .distinctUntilChanged()
        .flatMapLatest { serverSpec ->
            if (serverSpec == null) {
                flowOf(LibraryCountsState())
            } else {
                val (serverId, musicFolderId, isPlugin) = serverSpec
                if (isPlugin) {
                    observeDevicePlaylists(serverId)
                        .map { deviceList -> LibraryCountsState(playlistCount = deviceList.size) }
                        .distinctUntilChanged()
                } else {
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
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LibraryCountsState(),
        )

    /** Focused genre list observer so Search & Genres screens do not pull in full [libraryOverview]. */
    val libraryGenres: StateFlow<ImmutableList<Genre>> = activeServer
        .map { server -> server?.takeUnless { it.isPlugin }?.id }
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
        .map { server -> server?.takeUnless { it.isPlugin }?.id }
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
        activeServer.map { server -> server?.takeUnless { it.isPlugin }?.id }.distinctUntilChanged(),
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
        .map { server -> server?.takeUnless { it.isPlugin }?.let { it.id to it.musicFolderId } }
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
        activeServer.map { server -> server?.takeUnless { it.isPlugin }?.let { it.id to it.musicFolderId } }.distinctUntilChanged(),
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
        activeServer.map { server -> server?.takeUnless { it.isPlugin }?.id }.distinctUntilChanged(),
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
        activeServer.map { server -> server?.takeUnless { it.isPlugin }?.let { it.id to it.musicFolderId } }.distinctUntilChanged(),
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
                            restoreRecentPlayedItemsForServer(server.id)
                            activateLocalFolderSession(server, epoch)
                        }
                        server.isPlugin -> {
                            launchPluginHomeRefresh(server, epoch)
                        }
                        else -> {
                            restoreRecentPlayedItemsForServer(server.id)
                            launchOnlineHomeRefresh(server, epoch, force = false)
                            if (server.backgroundCatalogSyncEnabled) {
                                launchFullCatalogSync(server, epoch)
                            }
                        }
                    }
                }
        }

        // React to plugin registration, capability refresh (e.g. silent v2 migration), and authRevision
        // changes so plugin Home, official Daily Recommendations, and in-memory Account Library stay
        // automatically synced on login, profile refresh, or logout with zero Room writes.
        if (sourceRegistry != null || pluginManager != null) {
            scope.launch {
                var previousKey: PluginSessionAuthKey? = null
                combine(
                    activeServer,
                    pluginManager?.installedPlugins ?: flowOf(persistentListOf()),
                    pluginManager?.authRevision ?: flowOf(0L),
                    sourceRegistry?.sources ?: flowOf(persistentListOf()),
                ) { server, installed, authRev, sources ->
                    if (server == null || !server.isPlugin) {
                        null to null
                    } else {
                        val source = sources.firstOrNull { it.serverId == server.id }
                        val installedPlugin = installed.firstOrNull { it.serverId == server.id }
                        val capabilities = source?.capabilities
                            ?: installedPlugin?.capabilities
                            ?: SourceCapabilities()
                        val supportsUserAuth = capabilities.supportsUserAuth ||
                            installedPlugin?.authSpec?.hasAnyAuthMethod == true
                        val isLoggedIn = installedPlugin?.authState?.loggedIn == true
                        val sections = source?.librarySections?.takeIf { it.isNotEmpty() }
                            ?: installedPlugin?.librarySections
                            ?: persistentListOf()
                        val hiddenCats = source?.hiddenLibraryCategories?.takeIf { it.isNotEmpty() }
                            ?: installedPlugin?.hiddenLibraryCategories
                            ?: persistentListOf()
                        val customTabs = source?.customSearchTabs?.takeIf { it.isNotEmpty() }
                            ?: installedPlugin?.customSearchTabs
                            ?: persistentListOf()
                        server to PluginSessionAuthKey(
                            serverId = server.id,
                            authRevision = authRev,
                            isLoggedIn = isLoggedIn,
                            supportsUserAuth = supportsUserAuth,
                            capabilities = capabilities,
                            sourceReady = source != null,
                            pluginVersion = installedPlugin?.version,
                            librarySections = sections,
                            hiddenLibraryCategories = hiddenCats,
                            customSearchTabs = customTabs,
                        )
                    }
                }.distinctUntilChangedBy { it.second }.collect { (server, nextKey) ->
                    val prev = previousKey
                    previousKey = nextKey
                    if (server == null || nextKey == null) {
                        cancelPluginLibraryJobs()
                        if (_pluginLibraryState.value.serverId != null) {
                            _pluginLibraryState.value = PluginLibraryState()
                        }
                        if (_selectedFavoritesCategory.value == FavoritesCategory.PODCASTS) {
                            _selectedFavoritesCategory.value = FavoritesCategory.SONGS
                        }
                        return@collect
                    }

                    val identityOrAuthChanged = prev == null ||
                        prev.serverId != nextKey.serverId ||
                        prev.authRevision != nextKey.authRevision ||
                        prev.isLoggedIn != nextKey.isLoggedIn
                    val becameReady = prev?.sourceReady != true && nextKey.sourceReady
                    val epoch = sessionCoordinator.currentEpoch()

                    val supportsPodcastsNow = nextKey.capabilities.supportsPodcasts ||
                        nextKey.capabilities.supportsUserSubscribedPodcasts ||
                        nextKey.capabilities.supportsRecommendPodcasts
                    if (!supportsPodcastsNow &&
                        _selectedFavoritesCategory.value == FavoritesCategory.PODCASTS &&
                        _pluginLibraryState.value.subscribedPodcasts.isEmpty()
                    ) {
                        _selectedFavoritesCategory.value = FavoritesCategory.SONGS
                    }

                    if (identityOrAuthChanged) {
                        cancelPluginLibraryJobs()
                        _pluginLibraryState.value = PluginLibraryState(
                            serverId = nextKey.serverId,
                            authRevision = nextKey.authRevision,
                            isLoggedIn = nextKey.isLoggedIn,
                            supportsUserAuth = nextKey.supportsUserAuth,
                            capabilities = nextKey.capabilities,
                            librarySections = nextKey.librarySections,
                            hiddenLibraryCategories = nextKey.hiddenLibraryCategories,
                        )
                        val isAuthTransitionOnSameServer = prev != null && prev.serverId == nextKey.serverId
                        if (nextKey.sourceReady) {
                            if (isAuthTransitionOnSameServer ||
                                (_listenNowSections.value.heroItems.isEmpty() && _listenNowSections.value.customSections.isEmpty())
                            ) {
                                launchPluginHomeRefresh(server, epoch, force = isAuthTransitionOnSameServer)
                            }
                            launchPluginLibrarySectionsRefresh(server.id, epoch)
                        }
                        launchPluginSnapshotHydrationAndAccountSync(
                            serverId = server.id,
                            epoch = epoch,
                            isLoggedIn = nextKey.isLoggedIn,
                            sourceReady = nextKey.sourceReady,
                            force = isAuthTransitionOnSameServer,
                        )
                    } else {
                        val pluginUpgradedOrCapabilitiesChanged =
                            shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(prev, nextKey)
                        val librarySectionsMetadataChanged = prev.librarySections != nextKey.librarySections
                        val searchMetadataChanged = prev.capabilities != nextKey.capabilities ||
                            prev.customSearchTabs != nextKey.customSearchTabs
                        _pluginLibraryState.update { current ->
                            if (current.serverId == nextKey.serverId) {
                                current.copy(
                                    supportsUserAuth = nextKey.supportsUserAuth,
                                    capabilities = nextKey.capabilities,
                                    librarySections = if (
                                        current.librarySections.isNotEmpty() &&
                                        nextKey.librarySections.isEmpty() &&
                                        nextKey.capabilities.supportsCustomLibrarySections &&
                                        !pluginUpgradedOrCapabilitiesChanged
                                    ) {
                                        current.librarySections
                                    } else {
                                        nextKey.librarySections
                                    },
                                    hiddenLibraryCategories = nextKey.hiddenLibraryCategories,
                                    customSections = if (pluginUpgradedOrCapabilitiesChanged) {
                                        persistentMapOf()
                                    } else {
                                        current.customSections
                                    },
                                )
                            } else {
                                current
                            }
                        }
                        if (searchMetadataChanged) {
                            searchRefresh.update { it + 1 }
                        }
                        if (nextKey.sourceReady) {
                            if (becameReady || pluginUpgradedOrCapabilitiesChanged || librarySectionsMetadataChanged) {
                                launchPluginLibrarySectionsRefresh(server.id, epoch)
                            }
                            if (pluginUpgradedOrCapabilitiesChanged) {
                                launchPluginHomeRefresh(server, epoch, force = true)
                            } else if (becameReady &&
                                _listenNowSections.value.heroItems.isEmpty() &&
                                _listenNowSections.value.customSections.isEmpty()
                            ) {
                                launchPluginHomeRefresh(server, epoch, force = false)
                            }
                            if (nextKey.isLoggedIn) {
                                launchPluginHomeAccountData(
                                    serverId = server.id,
                                    epoch = epoch,
                                    force = pluginUpgradedOrCapabilitiesChanged,
                                )
                                if (pluginUpgradedOrCapabilitiesChanged &&
                                    nextKey.capabilities.supportsUserSubscribedPodcasts
                                ) {
                                    ensurePluginSubscribedPodcastsLoaded(force = true)
                                }
                            }
                        }
                    }
                }
            }
        }

        // In-memory debounced plugin search (zero Room writes), supporting all built-in types
        // including PODCAST / PODCAST_EPISODE plus declarative plugin custom search tabs.
        scope.launch {
            combine(
                activeServer.map { server -> server?.takeIf { it.isPlugin }?.id }.distinctUntilChanged(),
                _searchQuery,
                _pluginSearchType,
                _pluginCustomSearchTabId,
                searchRefresh,
            ) { pluginServerId, query, type, customTabId, _ ->
                SearchRequestTuple(
                    serverId = pluginServerId,
                    query = query,
                    requestedType = type,
                    requestedCustomTabId = customTabId,
                )
            }.collectLatest { req ->
                val pluginServerId = req.serverId
                if (pluginServerId == null) {
                    _pluginSearchState.value = PluginSearchUiState()
                    return@collectLatest
                }
                val source = sourceRegistry?.getSource(pluginServerId)
                val supported = source
                    ?.supportedSearchTypes
                    ?.takeIf { it.isNotEmpty() }
                    ?: PluginSearchUiState.DEFAULT_PLUGIN_SEARCH_TYPES
                val customTabs = source?.customSearchTabs ?: persistentListOf()
                val supportsSuggestions = source?.capabilities?.supportsSearchSuggestions == true
                val activeCustomTab = req.requestedCustomTabId?.let { id ->
                    customTabs.firstOrNull { it.id == id }
                }
                val effectiveType = if (req.requestedType in supported) {
                    req.requestedType
                } else {
                    supported.first()
                }
                val trimmed = req.query.trim()
                if (trimmed.isEmpty()) {
                    _pluginSearchState.value = PluginSearchUiState(
                        query = "",
                        activeType = effectiveType,
                        supportedTypes = supported,
                        customTabs = customTabs,
                        activeCustomTabId = activeCustomTab?.id,
                        supportsSuggestions = supportsSuggestions,
                    )
                    return@collectLatest
                }
                val current = _pluginSearchState.value
                val sameQuery = current.query == trimmed
                val alreadyLoaded = if (activeCustomTab != null) {
                    current.pageForCustomTab(activeCustomTab.id) > 0
                } else {
                    current.pageFor(effectiveType) > 0
                }
                if (sameQuery && alreadyLoaded) {
                    _pluginSearchState.value = current.copy(
                        activeType = effectiveType,
                        supportedTypes = supported,
                        customTabs = customTabs,
                        activeCustomTabId = activeCustomTab?.id,
                        supportsSuggestions = supportsSuggestions,
                        isLoadingInitial = false,
                        errorMessage = null,
                        errorRemediation = null,
                    )
                    return@collectLatest
                }
                if (!sameQuery) {
                    _pluginSearchState.value = PluginSearchUiState(
                        query = trimmed,
                        activeType = effectiveType,
                        supportedTypes = supported,
                        customTabs = customTabs,
                        activeCustomTabId = activeCustomTab?.id,
                        supportsSuggestions = supportsSuggestions,
                        suggestions = if (current.suggestionsQuery == trimmed) current.suggestions else persistentListOf(),
                        suggestionsQuery = if (current.suggestionsQuery == trimmed) current.suggestionsQuery else "",
                        isLoadingInitial = true,
                    )
                    delay(PLUGIN_SEARCH_DEBOUNCE_MS)
                } else {
                    _pluginSearchState.value = current.copy(
                        activeType = effectiveType,
                        supportedTypes = supported,
                        customTabs = customTabs,
                        activeCustomTabId = activeCustomTab?.id,
                        supportsSuggestions = supportsSuggestions,
                        isLoadingInitial = true,
                        isLoadingMore = false,
                        errorMessage = null,
                        errorRemediation = null,
                    )
                }
                val epoch = sessionCoordinator.currentEpoch()
                val result = runCatchingCancellable {
                    if (activeCustomTab != null) {
                        sourceRegistry?.searchCustomTab(
                            serverId = pluginServerId,
                            tab = activeCustomTab,
                            query = trimmed,
                            page = 1,
                        )?.getOrThrow()
                    } else {
                        sourceRegistry?.search(
                            serverId = pluginServerId,
                            query = trimmed,
                            type = effectiveType,
                            page = 1,
                        )?.getOrThrow()
                    }
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, pluginServerId) ||
                    _searchQuery.value.trim() != trimmed
                ) {
                    return@collectLatest
                }
                result.onSuccess { pageResult ->
                    if (pageResult != null) {
                        _pluginSearchState.update { state ->
                            if (state.query != trimmed) {
                                state
                            } else if (activeCustomTab != null) {
                                state.mergeCustomTabPage(activeCustomTab, pageResult)
                            } else {
                                state.mergePage(pageResult)
                            }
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
                                errorRemediation = resolvePluginErrorRemediation(err),
                            )
                        } else {
                            state
                        }
                    }
                }
            }
        }

        // Throttled local podcast episode resume persistence (zero idle churn, zero main-thread I/O).
        scope.launch {
            var trackedSong: Song? = null
            var trackedPosMs = 0L
            var trackedDurMs = 0L
            var trackedWasPlaying = false
            var lastSavedAtMs = 0L
            var lastSavedCompleted = false

            fun persistCheckpoint(song: Song, posMs: Long, durMs: Long) {
                val now = clockMs()
                val progress = buildEpisodeResumeProgress(
                    song = song,
                    positionMs = posMs,
                    durationMs = durMs,
                    nowMs = now,
                ) ?: return
                lastSavedAtMs = now
                lastSavedCompleted = progress.completed
                _pluginLibraryState.update { state ->
                    if (state.serverId == song.serverId) state.withEpisodeResumeUpdated(progress) else state
                }
                val manager = pluginManager ?: return
                scope.launch(Dispatchers.IO) {
                    runCatchingCancellable {
                        manager.saveEpisodeResumeProgress(song.serverId, progress)
                    }
                }
            }

            playbackController.playbackState
                .distinctUntilChanged { a, b ->
                    a.currentSong?.id == b.currentSong?.id &&
                        a.currentSong?.serverId == b.currentSong?.serverId &&
                        a.isPlaying == b.isPlaying &&
                        (
                            a.currentSong?.isPodcastEpisode != true || (
                                a.positionMs / 15_000L == b.positionMs / 15_000L &&
                                    shouldMarkEpisodeCompleted(
                                        a.positionMs,
                                        maxOf(a.durationMs, a.currentSong?.durationMs ?: 0L),
                                    ) == shouldMarkEpisodeCompleted(
                                        b.positionMs,
                                        maxOf(b.durationMs, b.currentSong?.durationMs ?: 0L),
                                    )
                                )
                            )
                }
                .collect { state ->
                val current = state.currentSong
                val prev = trackedSong
                if (prev != null && prev.isPodcastEpisode && (current == null || current.id != prev.id || current.serverId != prev.serverId)) {
                    persistCheckpoint(prev, trackedPosMs, trackedDurMs)
                    lastSavedAtMs = 0L
                    lastSavedCompleted = false
                }
                if (current == null || !current.isPodcastEpisode) {
                    trackedSong = current
                    trackedPosMs = 0L
                    trackedDurMs = 0L
                    trackedWasPlaying = state.isPlaying
                    return@collect
                }
                val isNewEpisode = prev == null || prev.id != current.id || prev.serverId != current.serverId
                val posMs = state.positionMs
                val durMs = maxOf(state.durationMs, current.durationMs)
                val now = clockMs()
                val isNowCompleted = shouldMarkEpisodeCompleted(posMs, durMs)
                val pausedJustNow = !isNewEpisode && trackedWasPlaying && !state.isPlaying
                val completedJustNow = !lastSavedCompleted && isNowCompleted
                val intervalElapsed = state.isPlaying && (now - lastSavedAtMs >= PODCAST_RESUME_PERIODIC_SAVE_INTERVAL_MS)
                if (pausedJustNow || completedJustNow || intervalElapsed) {
                    persistCheckpoint(current, posMs, durMs)
                }
                trackedSong = current
                trackedPosMs = posMs
                trackedDurMs = durMs
                trackedWasPlaying = state.isPlaying
            }
        }

        // Fast debounced search suggestions for plugins advertising `supportsSearchSuggestions`.
        scope.launch {
            combine(
                activeServer.map { server -> server?.takeIf { it.isPlugin }?.id }.distinctUntilChanged(),
                _searchQuery,
            ) { pluginServerId, query ->
                pluginServerId to query
            }.collectLatest { (pluginServerId, rawQuery) ->
                if (pluginServerId == null) return@collectLatest
                val source = sourceRegistry?.getSource(pluginServerId)
                val supportsSuggestions = source?.capabilities?.supportsSearchSuggestions == true
                val trimmed = rawQuery.trim()
                if (!supportsSuggestions || trimmed.isEmpty()) {
                    _pluginSearchState.update { state ->
                        state.copy(
                            supportsSuggestions = supportsSuggestions,
                            suggestions = persistentListOf(),
                            suggestionsQuery = "",
                            isLoadingSuggestions = false,
                        )
                    }
                    return@collectLatest
                }
                _pluginSearchState.update { state ->
                    state.copy(
                        supportsSuggestions = true,
                        isLoadingSuggestions = true,
                    )
                }
                delay(PLUGIN_SEARCH_SUGGESTIONS_DEBOUNCE_MS)
                val epoch = sessionCoordinator.currentEpoch()
                val suggestions = runCatchingCancellable {
                    sourceRegistry?.getSearchSuggestions(pluginServerId, trimmed)?.getOrNull()
                }.getOrNull() ?: persistentListOf()
                if (!sessionCoordinator.isSessionCurrent(epoch, pluginServerId) ||
                    _searchQuery.value.trim() != trimmed
                ) {
                    return@collectLatest
                }
                _pluginSearchState.update { state ->
                    if (state.query == trimmed || _searchQuery.value.trim() == trimmed) {
                        state.copy(
                            supportsSuggestions = true,
                            suggestions = suggestions,
                            suggestionsQuery = trimmed,
                            isLoadingSuggestions = false,
                        )
                    } else {
                        state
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
        cancelPluginLibraryJobs()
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
        _pluginCustomSearchTabId.value = null
        _pluginSearchType.value = type
    }

    fun selectPluginCustomSearchTab(tabId: String) {
        _pluginCustomSearchTabId.value = tabId
    }

    fun loadMorePluginSearch() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val snapshot = _pluginSearchState.value
        val activeCustomTab = snapshot.activeCustomTab
        val activeType = snapshot.activeType
        val query = snapshot.query.trim()
        if (query.isEmpty() || snapshot.isLoadingInitial || snapshot.isLoadingMore || snapshot.isCurrentTabEnd()) {
            return
        }
        val nextPage = snapshot.currentTabPage() + 1
        val epoch = sessionCoordinator.currentEpoch()
        pluginSearchJob?.cancel()
        _pluginSearchState.update { it.copy(isLoadingMore = true, errorMessage = null, errorRemediation = null) }
        pluginSearchJob = scope.launch {
            val result = runCatchingCancellable {
                if (activeCustomTab != null) {
                    registry.searchCustomTab(
                        serverId = server.id,
                        tab = activeCustomTab,
                        query = query,
                        page = nextPage,
                    ).getOrThrow()
                } else {
                    registry.search(
                        serverId = server.id,
                        query = query,
                        type = activeType,
                        page = nextPage,
                    ).getOrThrow()
                }
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, server.id) ||
                _pluginSearchState.value.query != query
            ) {
                return@launch
            }
            result.onSuccess { pageResult ->
                _pluginSearchState.update { state ->
                    if (state.query != query) {
                        state
                    } else if (activeCustomTab != null) {
                        state.mergeCustomTabPage(activeCustomTab, pageResult)
                    } else {
                        state.mergePage(pageResult)
                    }
                }
            }.onFailure { err ->
                _pluginSearchState.update { state ->
                    if (state.query == query) {
                        state.copy(
                            isLoadingMore = false,
                            errorMessage = ErrorMessages.formatDetailLoadError(err, getString),
                            errorRemediation = resolvePluginErrorRemediation(err),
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
            _pluginSearchState.update {
                it.copy(
                    songsPage = 0,
                    albumsPage = 0,
                    artistsPage = 0,
                    playlistsPage = 0,
                    podcastsPage = 0,
                    podcastEpisodesPage = 0,
                    customTabResults = persistentMapOf(),
                )
            }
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

    fun observePluginArtistPaginationState(
        serverId: ServerId,
        artistId: String,
    ): StateFlow<PluginArtistPaginationState> {
        val key = DetailRouteKey(serverId = serverId, entityId = artistId)
        return artistPaginationStates.mapState { it[key] ?: PluginArtistPaginationState() }
    }

    fun loadMorePluginArtistAlbums(serverId: ServerId, artistId: String) {
        if (!serverId.isPluginId) return
        val registry = sourceRegistry ?: return
        val key = DetailRouteKey(serverId = serverId, entityId = artistId)
        val current = artistPaginationStates.value[key] ?: return
        if (current.isLoadingMoreAlbums || !current.hasMoreAlbums) return
        val nextPage = current.nextAlbumsPageToLoad ?: return
        val epoch = sessionCoordinator.currentEpoch()
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        val artistSeed = artistDetailCache.snapshot(key, ArtistWithAlbums::artist).summary
            ?: Artist(id = artistId, serverId = serverId, name = artistId)

        artistAlbumsLoadMoreJobs[key]?.cancel()
        updateArtistPaginationState(key) {
            it.copy(isLoadingMoreAlbums = true, albumsLoadMoreError = null)
        }
        artistAlbumsLoadMoreJobs[key] = scope.launch {
            val result = runCatchingCancellable {
                registry.getArtistAlbums(serverId = serverId, artist = artistSeed, page = nextPage).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            result.onSuccess { pageResult ->
                val existingDetail = artistDetailCache.snapshot(key, ArtistWithAlbums::artist).detail
                val existingAlbums = existingDetail?.albums.orEmpty()
                val latestPagination = artistPaginationStates.value[key] ?: current
                val (mergedAlbums, nextPagination) = latestPagination.mergeAlbumsPageResult(
                    existingAlbums = existingAlbums,
                    pageResult = pageResult,
                )
                if (existingDetail != null) {
                    artistDetailCache.putDetail(
                        key = key,
                        detail = existingDetail.copy(albums = mergedAlbums),
                        extractSummary = ArtistWithAlbums::artist,
                    )
                } else {
                    artistDetailCache.putDetail(
                        key = key,
                        detail = ArtistWithAlbums(artist = artistSeed, albums = mergedAlbums),
                        extractSummary = ArtistWithAlbums::artist,
                    )
                }
                updateArtistPaginationState(key) { nextPagination }
            }.onFailure { err ->
                updateArtistPaginationState(key) {
                    it.copy(
                        isLoadingMoreAlbums = false,
                        albumsLoadMoreError = ErrorMessages.formatDetailLoadError(err, getString),
                    )
                }
            }
        }
    }

    fun loadMorePluginArtistSongs(serverId: ServerId, artistId: String) {
        if (!serverId.isPluginId) return
        val registry = sourceRegistry ?: return
        val key = DetailRouteKey(serverId = serverId, entityId = artistId)
        val current = artistPaginationStates.value[key] ?: return
        if (current.isLoadingMoreSongs || !current.hasMoreSongs) return
        val nextPage = current.nextSongsPageToLoad ?: return
        val epoch = sessionCoordinator.currentEpoch()
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        val artistSeed = artistDetailCache.snapshot(key, ArtistWithAlbums::artist).summary
            ?: Artist(id = artistId, serverId = serverId, name = artistId)

        artistSongsLoadMoreJobs[key]?.cancel()
        updateArtistPaginationState(key) {
            it.copy(isLoadingMoreSongs = true, songsLoadMoreError = null)
        }
        artistSongsLoadMoreJobs[key] = scope.launch {
            val result = runCatchingCancellable {
                registry.getArtistSongs(serverId = serverId, artist = artistSeed, page = nextPage).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            result.onSuccess { pageResult ->
                updateArtistPaginationState(key) { state ->
                    state.mergeSongsPageResult(pageResult)
                }
            }.onFailure { err ->
                updateArtistPaginationState(key) {
                    it.copy(
                        isLoadingMoreSongs = false,
                        songsLoadMoreError = ErrorMessages.formatDetailLoadError(err, getString),
                    )
                }
            }
        }
    }

    private fun updateArtistPaginationState(
        key: DetailRouteKey,
        transform: (PluginArtistPaginationState) -> PluginArtistPaginationState,
    ) {
        artistPaginationStates.update { map ->
            val current = map[key] ?: PluginArtistPaginationState()
            RouteDetailStateCache.putBounded(map, key, transform(current), DETAIL_CACHE_LIMIT)
        }
    }

    fun observePluginPlaylistPaginationState(
        serverId: ServerId,
        playlistId: String,
    ): StateFlow<PluginTrackListPaginationState> {
        val key = DetailRouteKey(serverId = serverId, entityId = playlistId)
        return playlistPaginationStates.mapState { it[key] ?: PluginTrackListPaginationState() }
    }

    fun loadMorePluginPlaylistSongs(playlist: Playlist) {
        loadMorePluginPlaylistSongs(serverId = playlist.serverId, playlistId = playlist.id)
    }

    fun loadMorePluginPlaylistSongs(serverId: ServerId, playlistId: String) {
        if (!serverId.isPluginId) return
        val registry = sourceRegistry ?: return
        val key = DetailRouteKey(serverId = serverId, entityId = playlistId)
        val current = playlistPaginationStates.value[key] ?: return
        if (current.isLoadingMoreSongs || !current.hasMoreSongs) return
        val nextPage = current.nextSongsPageToLoad ?: return
        val epoch = sessionCoordinator.currentEpoch()
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        val snapshot = playlistDetailCache.snapshot(key, PlaylistWithSongs::playlist)
        val playlistSeed = snapshot.detail?.playlist
            ?: snapshot.summary
            ?: Playlist(id = playlistId, serverId = serverId, name = playlistId)

        playlistSongsLoadMoreJobs[key]?.cancel()
        updatePlaylistPaginationState(key) {
            it.copy(isLoadingMoreSongs = true, songsLoadMoreError = null)
        }
        playlistSongsLoadMoreJobs[key] = scope.launch {
            val result = runCatchingCancellable {
                registry.getPlaylistSongs(serverId = serverId, playlist = playlistSeed, page = nextPage).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            result.onSuccess { pageResult ->
                val existingDetail = playlistDetailCache.snapshot(key, PlaylistWithSongs::playlist).detail
                val existingSongs = existingDetail?.songs.orEmpty()
                val latestPagination = playlistPaginationStates.value[key] ?: current
                val (mergedSongs, nextPagination) = latestPagination.mergeSongsPageResult(
                    existingSongs = existingSongs,
                    pageResult = pageResult,
                )
                val basePlaylist = existingDetail?.playlist ?: playlistSeed
                val updatedSongCount = if (nextPagination.songsIsEnd) {
                    mergedSongs.size
                } else {
                    maxOf(basePlaylist.songCount, mergedSongs.size)
                }
                playlistDetailCache.putDetail(
                    key = key,
                    detail = PlaylistWithSongs(
                        playlist = basePlaylist.copy(songCount = updatedSongCount),
                        songs = mergedSongs,
                    ),
                    extractSummary = PlaylistWithSongs::playlist,
                )
                updatePlaylistPaginationState(key) { nextPagination }
            }.onFailure { err ->
                updatePlaylistPaginationState(key) {
                    it.copy(
                        isLoadingMoreSongs = false,
                        songsLoadMoreError = ErrorMessages.formatDetailLoadError(err, getString),
                    )
                }
            }
        }
    }

    private fun updatePlaylistPaginationState(
        key: DetailRouteKey,
        transform: (PluginTrackListPaginationState) -> PluginTrackListPaginationState,
    ) {
        playlistPaginationStates.update { map ->
            val current = map[key] ?: PluginTrackListPaginationState()
            RouteDetailStateCache.putBounded(map, key, transform(current), DETAIL_CACHE_LIMIT)
        }
    }

    fun observePluginAlbumPaginationState(
        serverId: ServerId,
        albumId: String,
    ): StateFlow<PluginTrackListPaginationState> {
        val key = DetailRouteKey(serverId = serverId, entityId = albumId)
        return albumPaginationStates.mapState { it[key] ?: PluginTrackListPaginationState() }
    }

    fun loadMorePluginAlbumSongs(album: Album) {
        loadMorePluginAlbumSongs(serverId = album.serverId, albumId = album.id)
    }

    fun loadMorePluginAlbumSongs(serverId: ServerId, albumId: String) {
        if (!serverId.isPluginId) return
        val registry = sourceRegistry ?: return
        val key = DetailRouteKey(serverId = serverId, entityId = albumId)
        val current = albumPaginationStates.value[key] ?: return
        if (current.isLoadingMoreSongs || !current.hasMoreSongs) return
        val nextPage = current.nextSongsPageToLoad ?: return
        val epoch = sessionCoordinator.currentEpoch()
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        val snapshot = albumDetailCache.snapshot(key, AlbumWithSongs::album)
        val albumSeed = snapshot.detail?.album
            ?: snapshot.summary
            ?: Album(id = albumId, serverId = serverId, title = albumId, displayArtist = "")

        albumSongsLoadMoreJobs[key]?.cancel()
        updateAlbumPaginationState(key) {
            it.copy(isLoadingMoreSongs = true, songsLoadMoreError = null)
        }
        albumSongsLoadMoreJobs[key] = scope.launch {
            val result = runCatchingCancellable {
                registry.getAlbumSongs(serverId = serverId, album = albumSeed, page = nextPage).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            result.onSuccess { pageResult ->
                val existingDetail = albumDetailCache.snapshot(key, AlbumWithSongs::album).detail
                val existingSongs = existingDetail?.songs.orEmpty()
                val latestPagination = albumPaginationStates.value[key] ?: current
                val (mergedSongs, nextPagination) = latestPagination.mergeSongsPageResult(
                    existingSongs = existingSongs,
                    pageResult = pageResult,
                )
                val baseAlbum = existingDetail?.album ?: albumSeed
                val updatedSongCount = if (nextPagination.songsIsEnd) {
                    mergedSongs.size
                } else {
                    maxOf(baseAlbum.songCount, mergedSongs.size)
                }
                albumDetailCache.putDetail(
                    key = key,
                    detail = AlbumWithSongs(
                        album = baseAlbum.copy(songCount = updatedSongCount),
                        songs = mergedSongs,
                    ),
                    extractSummary = AlbumWithSongs::album,
                )
                updateAlbumPaginationState(key) { nextPagination }
            }.onFailure { err ->
                updateAlbumPaginationState(key) {
                    it.copy(
                        isLoadingMoreSongs = false,
                        songsLoadMoreError = ErrorMessages.formatDetailLoadError(err, getString),
                    )
                }
            }
        }
    }

    private fun updateAlbumPaginationState(
        key: DetailRouteKey,
        transform: (PluginTrackListPaginationState) -> PluginTrackListPaginationState,
    ) {
        albumPaginationStates.update { map ->
            val current = map[key] ?: PluginTrackListPaginationState()
            RouteDetailStateCache.putBounded(map, key, transform(current), DETAIL_CACHE_LIMIT)
        }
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
                if (isRemotePluginPlaylist(serverId, playlistId)) {
                    flowOf(null)
                } else {
                    libraryRepository.observePlaylistDetail(serverId, playlistId)
                }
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
        if (serverId.isPluginId && albumDetailCache.snapshot(key, AlbumWithSongs::album).detail?.songs?.isNotEmpty() == true) {
            return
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
        if (serverId.isPluginId && artistDetailCache.snapshot(key, ArtistWithAlbums::artist).detail?.albums?.isNotEmpty() == true) {
            return
        }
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
        if (isRemotePluginPlaylist(serverId, playlistId) &&
            playlistDetailCache.snapshot(key, PlaylistWithSongs::playlist).detail?.songs?.isNotEmpty() == true
        ) {
            return
        }
        launchPlaylistRefresh(key)
    }

    fun refreshPlaylistRoute(serverId: ServerId, playlistId: String) =
        launchPlaylistRefresh(DetailRouteKey(serverId, playlistId), force = true)

    fun observePodcastRouteState(
        serverId: ServerId,
        podcastId: String,
    ): StateFlow<RouteScopedDetailState<Podcast, PluginPodcastDetail>> {
        val key = DetailRouteKey(serverId = serverId, entityId = podcastId)
        return podcastDetailCache.observe(
            key = key,
            scope = scope,
            upstreamDetail = { flowOf(null) },
            extractSummary = { it.podcast },
            commitUpstreamDetail = {},
        )
    }

    fun observePluginPodcastPaginationState(
        serverId: ServerId,
        podcastId: String,
    ): StateFlow<PluginTrackListPaginationState> {
        val key = DetailRouteKey(serverId = serverId, entityId = podcastId)
        return podcastPaginationStates.mapState { it[key] ?: PluginTrackListPaginationState() }
    }

    fun observePodcastSortOrder(
        serverId: ServerId,
        podcastId: String,
    ): StateFlow<PodcastEpisodeSortOrder> {
        val key = DetailRouteKey(serverId = serverId, entityId = podcastId)
        return podcastSortOrders.mapState { it[key] ?: PodcastEpisodeSortOrder.NEWEST_FIRST }
    }

    fun openPodcast(podcast: Podcast) {
        val resolvedServer = podcast.serverId ?: activeServer.value?.id ?: return
        val normalized = if (podcast.serverId == null) podcast.copy(serverId = resolvedServer) else podcast
        val key = DetailRouteKey(serverId = resolvedServer, entityId = normalized.id)
        podcastDetailCache.seedSummary(key = key, summary = normalized, overwrite = false)
        launchPodcastRefresh(key = key)
    }

    fun openPodcastById(
        serverId: ServerId,
        podcastId: String,
        fallbackPodcast: Podcast? = null,
    ) {
        preparePodcastById(serverId = serverId, podcastId = podcastId, fallbackPodcast = fallbackPodcast)
    }

    fun preparePodcastById(
        serverId: ServerId,
        podcastId: String,
        fallbackPodcast: Podcast? = null,
    ) {
        val key = DetailRouteKey(serverId = serverId, entityId = podcastId)
        if (fallbackPodcast != null) {
            val normalized = if (fallbackPodcast.serverId == null) {
                fallbackPodcast.copy(serverId = serverId)
            } else {
                fallbackPodcast
            }
            podcastDetailCache.seedSummary(key = key, summary = normalized, overwrite = false)
        }
        launchPodcastRefresh(key = key)
    }

    fun ensurePodcastPrepared(
        serverId: ServerId,
        podcastId: String,
        fallbackPodcast: Podcast? = null,
    ) {
        val key = DetailRouteKey(serverId = serverId, entityId = podcastId)
        if (fallbackPodcast != null) {
            val normalized = if (fallbackPodcast.serverId == null) {
                fallbackPodcast.copy(serverId = serverId)
            } else {
                fallbackPodcast
            }
            podcastDetailCache.seedSummary(key = key, summary = normalized, overwrite = false)
        }
        if (podcastDetailCache.snapshot(key, PluginPodcastDetail::podcast).detail?.episodes?.isNotEmpty() == true) {
            return
        }
        launchPodcastRefresh(key = key)
    }

    fun refreshPodcastRoute(serverId: ServerId, podcastId: String) =
        launchPodcastRefresh(DetailRouteKey(serverId, podcastId), force = true)

    fun setPodcastSortOrder(
        serverId: ServerId,
        podcastId: String,
        sortOrder: PodcastEpisodeSortOrder,
    ) {
        val key = DetailRouteKey(serverId = serverId, entityId = podcastId)
        if (podcastSortOrders.value[key] == sortOrder) return
        podcastSortOrders.update { it + (key to sortOrder) }
        podcastEpisodesLoadMoreJobs.remove(key)?.cancel()
        launchPodcastRefresh(key = key, force = true)
    }

    fun loadMorePluginPodcastEpisodes(serverId: ServerId, podcastId: String) {
        if (!serverId.isPluginId) return
        val registry = sourceRegistry ?: return
        val key = DetailRouteKey(serverId = serverId, entityId = podcastId)
        val currentState = podcastPaginationStates.value[key] ?: return
        val nextPage = currentState.nextSongsPageToLoad ?: return
        if (currentState.isLoadingMoreSongs || podcastEpisodesLoadMoreJobs[key]?.isActive == true) return
        val seed = podcastDetailCache.snapshot(key, PluginPodcastDetail::podcast).let { snap ->
            snap.detail?.podcast ?: snap.summary
        } ?: Podcast(id = podcastId, title = podcastId, serverId = serverId)
        val sortOrder = podcastSortOrders.value[key] ?: PodcastEpisodeSortOrder.NEWEST_FIRST
        val epoch = sessionCoordinator.currentEpoch()

        updatePodcastPaginationState(key) { it.copy(isLoadingMoreSongs = true, songsLoadMoreError = null) }
        podcastEpisodesLoadMoreJobs[key] = scope.launch {
            val result = runCatchingCancellable {
                registry.getPodcastEpisodes(
                    serverId = serverId,
                    podcast = seed,
                    page = nextPage,
                    sortOrder = sortOrder,
                ).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            result.onSuccess { pageResult ->
                val latestPagination = podcastPaginationStates.value[key] ?: currentState
                val currentDetail = podcastDetailCache.snapshot(key, PluginPodcastDetail::podcast).detail
                val existingEpisodes = currentDetail?.episodes.orEmpty()
                val (merged, updatedPagination) = latestPagination.mergeSongsPageResult(existingEpisodes, pageResult)
                updatePodcastPaginationState(key) { updatedPagination }
                if (currentDetail != null) {
                    podcastDetailCache.putDetail(
                        key = key,
                        detail = currentDetail.copy(
                            episodes = merged,
                            isEnd = updatedPagination.songsIsEnd,
                            page = updatedPagination.songsPage,
                            nextPage = updatedPagination.songsNextPage,
                        ),
                        extractSummary = PluginPodcastDetail::podcast,
                    )
                }
            }.onFailure { err ->
                updatePodcastPaginationState(key) {
                    it.copy(
                        isLoadingMoreSongs = false,
                        songsLoadMoreError = ErrorMessages.formatDetailLoadError(err, getString),
                    )
                }
            }
        }
    }

    private fun updatePodcastPaginationState(
        key: DetailRouteKey,
        transform: (PluginTrackListPaginationState) -> PluginTrackListPaginationState,
    ) {
        podcastPaginationStates.update { map ->
            val current = map[key] ?: PluginTrackListPaginationState()
            map + (key to transform(current))
        }
    }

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
        val key = DetailRouteKey(serverId = album.serverId, entityId = album.id)
        val pagination = if (album.serverId.isPluginId) albumPaginationStates.value[key] else null
        if (!album.serverId.isPluginId ||
            sourceRegistry == null ||
            pagination?.hasMoreSongs != true ||
            songs.size >= PLUGIN_PLAYBACK_MAX_TRACKS
        ) {
            playIntentCoordinator.commitDirectReplace {
                commitPlayAlbum(
                    album = album,
                    songs = songs,
                    startIndex = startIndex,
                    shuffle = shuffle,
                )
            }
            return
        }
        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, album.serverId) }
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = isSessionCurrent,
            fetch = {
                expandPluginAlbumForPlayback(
                    album = album,
                    initialSongs = songs,
                    epoch = epoch,
                    isSessionCurrent = isSessionCurrent,
                )
            },
            onCommit = { expanded ->
                val resolvedSongs = expanded?.songs?.takeIf { it.isNotEmpty() } ?: songs
                commitPlayAlbum(
                    album = expanded?.album ?: album,
                    songs = resolvedSongs,
                    startIndex = startIndex.coerceIn(0, resolvedSongs.lastIndex),
                    shuffle = shuffle,
                )
            },
        )
    }

    fun playAlbumByFetch(
        album: Album,
        mode: AlbumQuickPlayMode = AlbumQuickPlayMode.PLAY_NOW,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, album.serverId) }
        val fetchResolution: suspend () -> AlbumQuickPlayResolution = {
            if (album.serverId.isPluginId) {
                val refreshed = expandPluginAlbumForPlayback(
                    album = album,
                    initialSongs = null,
                    epoch = epoch,
                    isSessionCurrent = isSessionCurrent,
                )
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
        val key = DetailRouteKey(serverId = playlist.serverId, entityId = playlist.id)
        val isRemotePlugin = isRemotePluginPlaylist(playlist.serverId, playlist.id)
        val pagination = if (isRemotePlugin) playlistPaginationStates.value[key] else null
        if (!isRemotePlugin ||
            sourceRegistry == null ||
            pagination?.hasMoreSongs != true ||
            songs.size >= PLUGIN_PLAYBACK_MAX_TRACKS
        ) {
            playIntentCoordinator.commitDirectReplace {
                commitPlayPlaylist(
                    playlist = playlist,
                    songs = songs,
                    startIndex = startIndex,
                    shuffle = shuffle,
                )
            }
            return
        }
        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, playlist.serverId) }
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = isSessionCurrent,
            fetch = {
                expandPluginPlaylistForPlayback(
                    playlist = playlist,
                    initialSongs = songs,
                    epoch = epoch,
                    isSessionCurrent = isSessionCurrent,
                )
            },
            onCommit = { expanded ->
                val resolvedSongs = expanded?.songs?.takeIf { it.isNotEmpty() } ?: songs
                commitPlayPlaylist(
                    playlist = expanded?.playlist ?: playlist,
                    songs = resolvedSongs,
                    startIndex = startIndex.coerceIn(0, resolvedSongs.lastIndex),
                    shuffle = shuffle,
                )
            },
        )
    }

    fun playPlaylistByFetch(playlist: Playlist, shuffle: Boolean = false) {
        playPlaylistByFetch(
            playlist = playlist,
            mode = if (shuffle) PlaylistQuickPlayMode.SHUFFLE else PlaylistQuickPlayMode.PLAY_NOW,
        )
    }

    fun playPlaylistNextByFetch(playlist: Playlist) {
        playPlaylistByFetch(playlist = playlist, mode = PlaylistQuickPlayMode.PLAY_NEXT)
    }

    fun playPlaylistLaterByFetch(playlist: Playlist) {
        playPlaylistByFetch(playlist = playlist, mode = PlaylistQuickPlayMode.PLAY_LATER)
    }

    fun playPlaylistByFetch(
        playlist: Playlist,
        mode: PlaylistQuickPlayMode,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, playlist.serverId) }
        val fetchDetail: suspend () -> PlaylistWithSongs? = {
            if (isRemotePluginPlaylist(playlist.serverId, playlist.id)) {
                expandPluginPlaylistForPlayback(
                    playlist = playlist,
                    initialSongs = null,
                    epoch = epoch,
                    isSessionCurrent = isSessionCurrent,
                )
            } else {
                libraryRepository.refreshPlaylistDetail(playlist.serverId, playlist.id).getOrNull()
                    ?: if (isSessionCurrent()) {
                        libraryRepository.observePlaylistDetail(playlist.serverId, playlist.id).firstOrNull()
                    } else {
                        null
                    }
            }
        }
        when (mode) {
            PlaylistQuickPlayMode.PLAY_NOW,
            PlaylistQuickPlayMode.SHUFFLE,
            -> playIntentCoordinator.launchReplaceFetch(
                isSessionCurrent = isSessionCurrent,
                fetch = fetchDetail,
                onCommit = { detail ->
                    val songs = detail?.songs.orEmpty()
                    if (songs.isNotEmpty()) {
                        commitPlayPlaylist(
                            playlist = detail?.playlist ?: playlist,
                            songs = songs,
                            startIndex = 0,
                            shuffle = mode == PlaylistQuickPlayMode.SHUFFLE,
                        )
                    }
                },
            )
            PlaylistQuickPlayMode.PLAY_NEXT,
            PlaylistQuickPlayMode.PLAY_LATER,
            -> playIntentCoordinator.launchAdditiveFetch(
                isSessionCurrent = isSessionCurrent,
                fetch = fetchDetail,
                onCommit = { detail ->
                    val songs = detail?.songs.orEmpty()
                    if (songs.isNotEmpty()) {
                        when (mode) {
                            PlaylistQuickPlayMode.PLAY_NEXT -> playAlbumNext(songs)
                            PlaylistQuickPlayMode.PLAY_LATER -> playbackController.playLater(songs)
                            PlaylistQuickPlayMode.PLAY_NOW,
                            PlaylistQuickPlayMode.SHUFFLE,
                            -> Unit
                        }
                    }
                },
            )
        }
    }

    /**
     * Queries starred songs directly from Room for the active server (does not require
     * [libraryOverview] to have an active UI collector on the current tab) and starts shuffled playback.
     */
    suspend fun shuffleFavoriteSongs(serverId: ServerId): Boolean {
        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, serverId) }
        return playIntentCoordinator.runSuspendReplace(
            isSessionCurrent = isSessionCurrent,
            fetch = {
                if (serverId.isPluginId) {
                    expandPluginLikedSongsForPlayback(
                        serverId = serverId,
                        epoch = epoch,
                        isSessionCurrent = isSessionCurrent,
                    )
                } else {
                    libraryRepository.observeStarred(serverId).firstOrNull()?.songs.orEmpty()
                }
            },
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

    fun playPluginLikedSongs(
        songs: List<Song>,
        startIndex: Int = 0,
        shuffle: Boolean = false,
    ) {
        if (songs.isEmpty()) return
        val serverId = songs.first().serverId
        val state = _pluginLibraryState.value
        val hasMore = serverId.isPluginId &&
            sourceRegistry != null &&
            state.serverId == serverId &&
            !state.likedSongsEnd &&
            state.likedSongsPage > 0 &&
            songs.size < PLUGIN_PLAYBACK_MAX_TRACKS
        if (!hasMore) {
            playSongs(songs = songs, startIndex = startIndex, shuffle = shuffle)
            return
        }
        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, serverId) }
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = isSessionCurrent,
            fetch = {
                expandPluginLikedSongsForPlayback(
                    serverId = serverId,
                    epoch = epoch,
                    isSessionCurrent = isSessionCurrent,
                )
            },
            onCommit = { expandedSongs ->
                val resolved = expandedSongs.ifEmpty { songs }
                commitPlaySongs(
                    songs = resolved,
                    startIndex = startIndex.coerceIn(0, resolved.lastIndex),
                    shuffle = shuffle,
                )
            },
        )
    }

    private suspend fun expandPluginPlaylistForPlayback(
        playlist: Playlist,
        initialSongs: List<Song>?,
        epoch: Long,
        isSessionCurrent: () -> Boolean,
    ): PlaylistWithSongs? {
        val registry = sourceRegistry
            ?: return initialSongs?.let { PlaylistWithSongs(playlist = playlist, songs = it.toImmutableList()) }
        val key = DetailRouteKey(serverId = playlist.serverId, entityId = playlist.id)
        playlistSongsLoadMoreJobs.remove(key)?.cancel()

        val cachedDetail = playlistDetailCache.snapshot(key, PlaylistWithSongs::playlist).detail
        val cachedPagination = playlistPaginationStates.value[key]

        var resolvedPlaylist: Playlist
        val startSongs: ImmutableList<Song>
        val startPagination: PluginTrackListPaginationState
        if (initialSongs != null) {
            resolvedPlaylist = cachedDetail?.playlist ?: playlist
            startSongs = if (cachedDetail != null && cachedDetail.songs.size >= initialSongs.size) {
                cachedDetail.songs
            } else {
                initialSongs.toImmutableList()
            }
            startPagination = cachedPagination ?: PluginTrackListPaginationState(songsPage = 1, songsIsEnd = true)
        } else if (cachedDetail != null && cachedDetail.songs.isNotEmpty() && cachedPagination != null) {
            resolvedPlaylist = cachedDetail.playlist
            startSongs = cachedDetail.songs
            startPagination = cachedPagination
        } else {
            val firstPage = runCatchingCancellable {
                registry.getPlaylistDetail(playlist.serverId, playlist, page = 1).getOrThrow()
            }.getOrNull() ?: return null
            if (!isSessionCurrent()) return null
            resolvedPlaylist = firstPage.playlist
            startSongs = firstPage.songs
            startPagination = PluginTrackListPaginationState.fromInitialPlaylistDetail(firstPage)
            playlistDetailCache.putDetail(
                key = key,
                detail = firstPage.toPlaylistWithSongs(),
                extractSummary = PlaylistWithSongs::playlist,
            )
            updatePlaylistPaginationState(key) { startPagination }
        }

        if (!startPagination.hasMoreSongs || startSongs.size >= PLUGIN_PLAYBACK_MAX_TRACKS) {
            return PlaylistWithSongs(playlist = resolvedPlaylist, songs = startSongs)
        }

        updatePlaylistPaginationState(key) {
            it.copy(isLoadingMoreSongs = true, songsLoadMoreError = null)
        }
        try {
            val expanded = collectBoundedPluginSongs(
                initialSongs = startSongs,
                initialPagination = startPagination,
                maxPages = PLUGIN_PLAYBACK_MAX_PAGES,
                maxTracks = PLUGIN_PLAYBACK_MAX_TRACKS,
                isStillCurrent = isSessionCurrent,
                fetchPage = { page ->
                    registry.getPlaylistSongs(
                        serverId = playlist.serverId,
                        playlist = resolvedPlaylist,
                        page = page,
                    )
                },
                onPageMerged = { merged, nextPagination ->
                    if (!isSessionCurrent()) return@collectBoundedPluginSongs
                    val updatedCount = if (nextPagination.songsIsEnd) {
                        merged.size
                    } else {
                        maxOf(resolvedPlaylist.songCount, merged.size)
                    }
                    resolvedPlaylist = resolvedPlaylist.copy(songCount = updatedCount)
                    playlistDetailCache.putDetail(
                        key = key,
                        detail = PlaylistWithSongs(playlist = resolvedPlaylist, songs = merged),
                        extractSummary = PlaylistWithSongs::playlist,
                    )
                    val keepSpinning = nextPagination.hasMoreSongs &&
                        nextPagination.songsPage < PLUGIN_PLAYBACK_MAX_PAGES &&
                        merged.size < PLUGIN_PLAYBACK_MAX_TRACKS
                    updatePlaylistPaginationState(key) {
                        nextPagination.copy(isLoadingMoreSongs = keepSpinning)
                    }
                },
            )
            return PlaylistWithSongs(playlist = resolvedPlaylist, songs = expanded.songs)
        } finally {
            if (sessionCoordinator.isSessionCurrent(epoch, playlist.serverId)) {
                updatePlaylistPaginationState(key) {
                    if (it.isLoadingMoreSongs) it.copy(isLoadingMoreSongs = false) else it
                }
            }
        }
    }

    private suspend fun expandPluginAlbumForPlayback(
        album: Album,
        initialSongs: List<Song>?,
        epoch: Long,
        isSessionCurrent: () -> Boolean,
    ): AlbumWithSongs? {
        val registry = sourceRegistry
            ?: return initialSongs?.let { AlbumWithSongs(album = album, songs = it.toImmutableList()) }
        val key = DetailRouteKey(serverId = album.serverId, entityId = album.id)
        albumSongsLoadMoreJobs.remove(key)?.cancel()

        val cachedDetail = albumDetailCache.snapshot(key, AlbumWithSongs::album).detail
        val cachedPagination = albumPaginationStates.value[key]

        var resolvedAlbum: Album
        val startSongs: ImmutableList<Song>
        val startPagination: PluginTrackListPaginationState
        if (initialSongs != null) {
            resolvedAlbum = cachedDetail?.album ?: album
            startSongs = if (cachedDetail != null && cachedDetail.songs.size >= initialSongs.size) {
                cachedDetail.songs
            } else {
                initialSongs.toImmutableList()
            }
            startPagination = cachedPagination ?: PluginTrackListPaginationState(songsPage = 1, songsIsEnd = true)
        } else if (cachedDetail != null && cachedDetail.songs.isNotEmpty() && cachedPagination != null) {
            resolvedAlbum = cachedDetail.album
            startSongs = cachedDetail.songs
            startPagination = cachedPagination
        } else {
            val firstPage = runCatchingCancellable {
                registry.getAlbumDetail(album.serverId, album, page = 1).getOrThrow()
            }.getOrNull() ?: return null
            if (!isSessionCurrent()) return null
            resolvedAlbum = firstPage.album
            startSongs = firstPage.songs
            startPagination = PluginTrackListPaginationState.fromInitialAlbumDetail(firstPage)
            albumDetailCache.putDetail(
                key = key,
                detail = firstPage.toAlbumWithSongs(),
                extractSummary = AlbumWithSongs::album,
            )
            updateAlbumPaginationState(key) { startPagination }
        }

        if (!startPagination.hasMoreSongs || startSongs.size >= PLUGIN_PLAYBACK_MAX_TRACKS) {
            return AlbumWithSongs(album = resolvedAlbum, songs = startSongs)
        }

        updateAlbumPaginationState(key) {
            it.copy(isLoadingMoreSongs = true, songsLoadMoreError = null)
        }
        try {
            val expanded = collectBoundedPluginSongs(
                initialSongs = startSongs,
                initialPagination = startPagination,
                maxPages = PLUGIN_PLAYBACK_MAX_PAGES,
                maxTracks = PLUGIN_PLAYBACK_MAX_TRACKS,
                isStillCurrent = isSessionCurrent,
                fetchPage = { page ->
                    registry.getAlbumSongs(
                        serverId = album.serverId,
                        album = resolvedAlbum,
                        page = page,
                    )
                },
                onPageMerged = { merged, nextPagination ->
                    if (!isSessionCurrent()) return@collectBoundedPluginSongs
                    val updatedCount = if (nextPagination.songsIsEnd) {
                        merged.size
                    } else {
                        maxOf(resolvedAlbum.songCount, merged.size)
                    }
                    resolvedAlbum = resolvedAlbum.copy(songCount = updatedCount)
                    albumDetailCache.putDetail(
                        key = key,
                        detail = AlbumWithSongs(album = resolvedAlbum, songs = merged),
                        extractSummary = AlbumWithSongs::album,
                    )
                    val keepSpinning = nextPagination.hasMoreSongs &&
                        nextPagination.songsPage < PLUGIN_PLAYBACK_MAX_PAGES &&
                        merged.size < PLUGIN_PLAYBACK_MAX_TRACKS
                    updateAlbumPaginationState(key) {
                        nextPagination.copy(isLoadingMoreSongs = keepSpinning)
                    }
                },
            )
            return AlbumWithSongs(album = resolvedAlbum, songs = expanded.songs)
        } finally {
            if (sessionCoordinator.isSessionCurrent(epoch, album.serverId)) {
                updateAlbumPaginationState(key) {
                    if (it.isLoadingMoreSongs) it.copy(isLoadingMoreSongs = false) else it
                }
            }
        }
    }

    private suspend fun expandPluginLikedSongsForPlayback(
        serverId: ServerId,
        epoch: Long,
        isSessionCurrent: () -> Boolean,
    ): ImmutableList<Song> {
        val registry = sourceRegistry ?: return persistentListOf()
        pluginLikedSongsJob?.cancel()
        pluginLikedSongsJob = null

        val currentState = _pluginLibraryState.value
        var startSongs: ImmutableList<Song>
        var startPagination: PluginTrackListPaginationState
        if (currentState.serverId == serverId && currentState.likedSongs.isNotEmpty() && currentState.likedSongsPage > 0) {
            startSongs = currentState.likedSongs
            startPagination = PluginTrackListPaginationState(
                songsPage = currentState.likedSongsPage,
                songsIsEnd = currentState.likedSongsEnd,
                songsNextPage = if (currentState.likedSongsEnd) null else currentState.likedSongsPage + 1,
            )
        } else {
            val firstPage = runCatchingCancellable {
                registry.getUserLikedSongs(serverId, page = 1).getOrThrow()
            }.getOrNull() ?: return persistentListOf()
            if (!isSessionCurrent()) return persistentListOf()
            val savedAt = clockMs()
            _pluginLibraryState.update { cur ->
                if (cur.serverId == serverId) cur.mergeLikedSongsPage(firstPage, savedAtEpochMs = savedAt) else cur
            }
            val updated = _pluginLibraryState.value
            startSongs = if (updated.serverId == serverId && updated.likedSongs.isNotEmpty()) {
                updated.likedSongs
            } else {
                firstPage.items
            }
            val reachedEnd = firstPage.isEnd || firstPage.items.isEmpty()
            startPagination = PluginTrackListPaginationState(
                songsPage = firstPage.page.coerceAtLeast(1),
                songsIsEnd = reachedEnd,
                songsNextPage = if (reachedEnd) null else firstPage.page + 1,
            )
        }

        if (!startPagination.hasMoreSongs || startSongs.size >= PLUGIN_PLAYBACK_MAX_TRACKS) {
            return startSongs
        }

        _pluginLibraryState.update { cur ->
            if (cur.serverId == serverId) cur.copy(isLoadingLikedSongs = true) else cur
        }
        try {
            val expanded = collectBoundedPluginSongs(
                initialSongs = startSongs,
                initialPagination = startPagination,
                maxPages = PLUGIN_PLAYBACK_MAX_PAGES,
                maxTracks = PLUGIN_PLAYBACK_MAX_TRACKS,
                isStillCurrent = isSessionCurrent,
                fetchPage = { page ->
                    val res = registry.getUserLikedSongs(serverId, page = page)
                    res.onSuccess { pageResult ->
                        if (isSessionCurrent()) {
                            _pluginLibraryState.update { cur ->
                                if (cur.serverId == serverId) cur.mergeLikedSongsPage(pageResult) else cur
                            }
                        }
                    }
                    res
                },
            )
            return expanded.songs
        } finally {
            if (sessionCoordinator.isSessionCurrent(epoch, serverId)) {
                _pluginLibraryState.update { cur ->
                    if (cur.serverId == serverId && cur.isLoadingLikedSongs) {
                        cur.copy(isLoadingLikedSongs = false)
                    } else {
                        cur
                    }
                }
            }
        }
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
        recordRecentlyPlayedAlbum(album)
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
        recordRecentlyPlayedPlaylist(playlist)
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

    private fun recordRecentlyPlayedAlbum(album: Album) {
        val shelfItem = HomeShelfItem.Album(album = album)
        if (album.serverId.isPluginId) {
            _pluginLibraryState.update { state ->
                if (state.serverId == album.serverId) state.withRecentlyPlayedItem(shelfItem) else state
            }
            val manager = pluginManager ?: return
            scope.launch {
                runCatchingCancellable {
                    manager.recordRecentlyPlayedItem(album.serverId, PluginShelfItem.AlbumItem(album = album))
                }
            }
        } else {
            recordNonPluginRecentlyPlayedItem(album.serverId, shelfItem)
        }
    }

    private fun recordRecentlyPlayedPlaylist(playlist: Playlist) {
        val shelfItem = HomeShelfItem.Playlist(playlist = playlist, eyebrow = "")
        if (playlist.serverId.isPluginId) {
            _pluginLibraryState.update { state ->
                if (state.serverId == playlist.serverId) state.withRecentlyPlayedItem(shelfItem) else state
            }
            val manager = pluginManager ?: return
            scope.launch {
                runCatchingCancellable {
                    manager.recordRecentlyPlayedItem(
                        playlist.serverId,
                        PluginShelfItem.PlaylistItem(playlist = playlist),
                    )
                }
            }
        } else {
            recordNonPluginRecentlyPlayedItem(playlist.serverId, shelfItem)
        }
    }

    private fun recordRecentlyPlayedPodcast(podcast: Podcast) {
        val serverId = podcast.serverId ?: activeServer.value?.id ?: return
        val normalized = if (podcast.serverId == null) podcast.copy(serverId = serverId) else podcast
        val shelfItem = HomeShelfItem.Podcast(podcast = normalized, serverId = serverId, eyebrow = "")
        if (serverId.isPluginId) {
            _pluginLibraryState.update { state ->
                if (state.serverId == serverId) state.withRecentlyPlayedItem(shelfItem) else state
            }
            val manager = pluginManager ?: return
            scope.launch {
                runCatchingCancellable {
                    manager.recordRecentlyPlayedPodcast(serverId, normalized)
                }
            }
        } else {
            recordNonPluginRecentlyPlayedItem(serverId, shelfItem)
        }
    }

    fun playPodcastEpisodes(
        podcast: Podcast,
        episodes: List<Song>,
        startIndex: Int = 0,
    ) {
        if (episodes.isEmpty()) return
        val clampedIndex = startIndex.coerceIn(0, episodes.lastIndex)
        val targetEpisode = episodes[clampedIndex]
        val resumeMs = resolveEpisodeResumePositionMs(
            episode = targetEpisode,
            resumeMap = _pluginLibraryState.value.episodeResumeMap,
        )
        val resolvedServer = podcast.serverId ?: targetEpisode.serverId
        val normalizedPodcast = if (podcast.serverId == null) podcast.copy(serverId = resolvedServer) else podcast
        playIntentCoordinator.commitDirectReplace {
            recordRecentlyPlayedPodcast(normalizedPodcast)
            playbackController.playPodcastEpisodes(
                podcast = normalizedPodcast,
                episodes = episodes,
                startIndex = clampedIndex,
                initialPositionMs = resumeMs,
            )
        }
    }

    fun playPodcastEpisode(
        episode: Song,
        fallbackPodcast: Podcast? = null,
    ) {
        val resumeMs = resolveEpisodeResumePositionMs(
            episode = episode,
            resumeMap = _pluginLibraryState.value.episodeResumeMap,
        )
        val meta = episode.podcastEpisodeMeta
        val derivedPodcast = fallbackPodcast ?: meta?.podcastId?.takeIf { it.isNotBlank() }?.let { pid ->
            Podcast(
                id = pid,
                title = meta.podcastTitle.ifBlank { episode.albumTitle ?: episode.title },
                host = episode.displayArtist,
                coverArt = episode.coverArtId,
                serverId = episode.serverId,
            )
        }
        playIntentCoordinator.commitDirectReplace {
            if (derivedPodcast != null) {
                recordRecentlyPlayedPodcast(derivedPodcast)
                playbackController.playPodcastEpisodes(
                    podcast = derivedPodcast,
                    episodes = listOf(episode),
                    startIndex = 0,
                    initialPositionMs = resumeMs,
                )
            } else {
                playbackController.playSongsAtPosition(
                    songs = listOf(episode),
                    startIndex = 0,
                    sourceContext = QueueSourceContext(
                        title = episode.albumTitle?.takeIf { it.isNotBlank() } ?: episode.title,
                        type = QueueSourceType.PODCAST,
                        sourceId = episode.id,
                    ),
                    shuffle = false,
                    initialPositionMs = resumeMs,
                )
            }
        }
    }

    fun playPodcastLatestByFetch(podcast: Podcast) {
        val serverId = podcast.serverId ?: activeServer.value?.id ?: return
        val normalized = if (podcast.serverId == null) podcast.copy(serverId = serverId) else podcast
        val key = DetailRouteKey(serverId = serverId, entityId = normalized.id)
        val cached = podcastDetailCache.snapshot(key, PluginPodcastDetail::podcast).detail
        if (cached != null && cached.episodes.isNotEmpty()) {
            playPodcastEpisodes(cached.podcast, cached.episodes, startIndex = 0)
            return
        }
        val registry = sourceRegistry ?: return
        val epoch = sessionCoordinator.currentEpoch()
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, serverId) },
            fetch = {
                registry.getPodcastDetail(
                    serverId = serverId,
                    podcast = normalized,
                    page = 1,
                    sortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST,
                ).getOrNull()
            },
            onCommit = { detail ->
                if (detail != null && detail.episodes.isNotEmpty()) {
                    podcastDetailCache.putDetail(key, detail, PluginPodcastDetail::podcast)
                    updatePodcastPaginationState(key) {
                        PluginTrackListPaginationState.fromInitialPodcastDetail(detail)
                    }
                    recordRecentlyPlayedPodcast(detail.podcast)
                    val first = detail.episodes.first()
                    val resumeMs = resolveEpisodeResumePositionMs(first, _pluginLibraryState.value.episodeResumeMap)
                    playbackController.playPodcastEpisodes(
                        podcast = detail.podcast,
                        episodes = detail.episodes,
                        startIndex = 0,
                        initialPositionMs = resumeMs,
                    )
                } else {
                    _pluginMutationNotices.trySend(PluginMutationNotice("暂时无法加载该播客节目", isError = true))
                }
            },
        )
    }

    private fun recordNonPluginRecentlyPlayedItem(
        serverId: ServerId,
        shelfItem: HomeShelfItem,
    ) {
        val existing = recentPlayedItemsByServer[serverId].orEmpty()
        val updated = (listOf(shelfItem) + existing.filterNot { it.stableKey == shelfItem.stableKey })
            .take(HOME_SECTION_PAGE_SIZE)
            .toImmutableList()
        recentPlayedItemsByServer[serverId] = updated
        if (activeServer.value?.id == serverId) {
            _listenNowSections.update { current ->
                if (current.recentItems == updated) current else current.copy(recentItems = updated)
            }
        }
    }

    private fun restoreRecentPlayedItemsForServer(serverId: ServerId) {
        val recorded = recentPlayedItemsByServer[serverId] ?: return
        if (recorded.isEmpty()) return
        _listenNowSections.update { current ->
            if (current.recentItems == recorded) current else current.copy(recentItems = recorded)
        }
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
        val musicSongs = songs.filterNot { it.isPodcastEpisode }
        if (musicSongs.isEmpty()) return
        val targetsByServer = musicSongs.asSequence()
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

    fun seekBy(deltaMs: Long) = playbackController.seekBy(deltaMs)

    fun toggleShuffle() = playbackController.toggleShuffle()

    fun cycleRepeatMode() = playbackController.cycleRepeatMode()

    fun toggleAutoplay() = playbackController.toggleAutoplay()

    fun toggleFavoriteCurrent() {
        val current = nowPlayingPlaybackState.value.currentSong ?: playbackState.value.currentSong
        if (current != null && current.serverId.isPluginId) {
            toggleFavorite(current)
        } else {
            playbackController.toggleFavoriteCurrent()
        }
    }

    fun toggleFavorite(song: Song) {
        if (!song.serverId.isPluginId) {
            playbackController.toggleFavorite(song)
            return
        }
        val source = sourceRegistry?.getSource(song.serverId)
        val caps = source?.capabilities ?: _pluginLibraryState.value.capabilities
        if (source == null || !caps.supportsSongLikeMutation) {
            _pluginMutationNotices.trySend(PluginMutationNotice("当前插件不支持收藏歌曲"))
            return
        }
        val snapshot = _pluginLibraryState.value
        if (snapshot.serverId == song.serverId && snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
            _pluginMutationNotices.trySend(PluginMutationNotice("请先登录账号", isError = true, requiresAuth = true))
            return
        }
        val currentlyLiked = if (snapshot.serverId == song.serverId &&
            (snapshot.hasLoadedLikedSongIds || snapshot.likedSongsPage > 0)
        ) {
            song.id in snapshot.likedSongIds
        } else {
            song.isStarred || (snapshot.serverId == song.serverId && song.id in snapshot.likedSongIds)
        }
        val nextLiked = !currentlyLiked
        val epoch = sessionCoordinator.currentEpoch()
        _pluginLibraryState.update { state ->
            if (state.serverId == song.serverId) state.withSongLikedOptimistic(song, nextLiked) else state
        }
        scope.launch {
            val result = runCatchingCancellable {
                source.setSongLiked(song, nextLiked).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, song.serverId)) return@launch
            result.onSuccess { confirmedLiked ->
                if (confirmedLiked != nextLiked) {
                    _pluginLibraryState.update { state ->
                        if (state.serverId == song.serverId) state.withSongLikedOptimistic(song, confirmedLiked) else state
                    }
                }
            }.onFailure { err ->
                _pluginLibraryState.update { state ->
                    if (state.serverId == song.serverId) state.withSongLikedOptimistic(song, currentlyLiked) else state
                }
                emitPluginMutationFailure(err, fallback = "收藏操作失败，请重试")
            }
        }
    }

    fun toggleFavoriteAlbum(album: Album) {
        if (!album.serverId.isPluginId) {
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
            return
        }

        val source = sourceRegistry?.getSource(album.serverId)
        val caps = source?.capabilities ?: _pluginLibraryState.value.capabilities
        if (source == null || !caps.supportsCollectionSaveMutation) {
            _pluginMutationNotices.trySend(PluginMutationNotice("当前插件不支持收藏专辑"))
            return
        }
        val snapshot = _pluginLibraryState.value
        if (snapshot.serverId == album.serverId && snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
            _pluginMutationNotices.trySend(PluginMutationNotice("请先登录账号", isError = true, requiresAuth = true))
            return
        }
        val key = DetailRouteKey(serverId = album.serverId, entityId = album.id)
        val currentlySaved = album.isStarred ||
            (snapshot.serverId == album.serverId && snapshot.isAlbumSaved(album.id))
        val nextSaved = !currentlySaved
        val epoch = sessionCoordinator.currentEpoch()

        applyPluginAlbumStarOptimistic(key, album, nextSaved)
        scope.launch {
            val result = runCatchingCancellable {
                source.setCollectionSaved(PluginCollectionType.ALBUM, album.id, nextSaved).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, album.serverId)) return@launch
            result.onSuccess { confirmedSaved ->
                if (confirmedSaved != nextSaved) {
                    applyPluginAlbumStarOptimistic(key, album, confirmedSaved)
                }
            }.onFailure { err ->
                applyPluginAlbumStarOptimistic(key, album, currentlySaved)
                emitPluginMutationFailure(err, fallback = "收藏专辑失败，请重试")
            }
        }
    }

    private fun applyPluginAlbumStarOptimistic(key: DetailRouteKey, album: Album, saved: Boolean) {
        synchronized(detailRefreshEngine.commitLock) {
            albumStarOverlay.recordToggle(key, saved)
            albumDetailCache.updateSummaryIfPresent(key) { current ->
                current.copy(isStarred = saved)
            }
            albumDetailCache.updateDetailIfPresent(key) { current ->
                current.copy(album = current.album.copy(isStarred = saved))
            }
        }
        _pluginLibraryState.update { state ->
            if (state.serverId == album.serverId) state.withAlbumSavedOptimistic(album, saved) else state
        }
    }

    fun toggleFavoriteArtist(artist: Artist) {
        if (!artist.serverId.isPluginId) {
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
            return
        }

        val source = sourceRegistry?.getSource(artist.serverId)
        val caps = source?.capabilities ?: _pluginLibraryState.value.capabilities
        if (source == null || !caps.supportsCollectionSaveMutation) {
            _pluginMutationNotices.trySend(PluginMutationNotice("当前插件不支持关注艺人"))
            return
        }
        val snapshot = _pluginLibraryState.value
        if (snapshot.serverId == artist.serverId && snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
            _pluginMutationNotices.trySend(PluginMutationNotice("请先登录账号", isError = true, requiresAuth = true))
            return
        }
        val key = DetailRouteKey(serverId = artist.serverId, entityId = artist.id)
        val currentlyFollowed = artist.isStarred ||
            (snapshot.serverId == artist.serverId && snapshot.isArtistFollowed(artist.id))
        val nextFollowed = !currentlyFollowed
        val epoch = sessionCoordinator.currentEpoch()

        applyPluginArtistStarOptimistic(key, artist, nextFollowed)
        scope.launch {
            val result = runCatchingCancellable {
                source.setCollectionSaved(PluginCollectionType.ARTIST, artist.id, nextFollowed).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, artist.serverId)) return@launch
            result.onSuccess { confirmedFollowed ->
                if (confirmedFollowed != nextFollowed) {
                    applyPluginArtistStarOptimistic(key, artist, confirmedFollowed)
                }
            }.onFailure { err ->
                applyPluginArtistStarOptimistic(key, artist, currentlyFollowed)
                emitPluginMutationFailure(err, fallback = "关注艺人失败，请重试")
            }
        }
    }

    private fun applyPluginArtistStarOptimistic(key: DetailRouteKey, artist: Artist, followed: Boolean) {
        synchronized(detailRefreshEngine.commitLock) {
            artistStarOverlay.recordToggle(key, followed)
            artistDetailCache.updateSummaryIfPresent(key) { current ->
                current.copy(isStarred = followed)
            }
            artistDetailCache.updateDetailIfPresent(key) { current ->
                current.copy(artist = current.artist.copy(isStarred = followed))
            }
        }
        _pluginLibraryState.update { state ->
            if (state.serverId == artist.serverId) state.withArtistFollowedOptimistic(artist, followed) else state
        }
    }

    fun toggleSubscribePluginPlaylist(playlist: Playlist) {
        if (!playlist.serverId.isPluginId) return
        val source = sourceRegistry?.getSource(playlist.serverId)
        val caps = source?.capabilities ?: _pluginLibraryState.value.capabilities
        if (source == null || !caps.supportsCollectionSaveMutation) {
            _pluginMutationNotices.trySend(PluginMutationNotice("当前插件不支持收藏歌单"))
            return
        }
        val snapshot = _pluginLibraryState.value
        if (snapshot.serverId == playlist.serverId && snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
            _pluginMutationNotices.trySend(PluginMutationNotice("请先登录账号", isError = true, requiresAuth = true))
            return
        }
        val currentlySubscribed = snapshot.serverId == playlist.serverId &&
            snapshot.isPlaylistSubscribed(playlist.id)
        val nextSubscribed = !currentlySubscribed
        val epoch = sessionCoordinator.currentEpoch()

        _pluginLibraryState.update { state ->
            if (state.serverId == playlist.serverId) {
                state.withPlaylistSubscribedOptimistic(playlist, nextSubscribed)
            } else {
                state
            }
        }
        scope.launch {
            val result = runCatchingCancellable {
                source.setCollectionSaved(PluginCollectionType.PLAYLIST, playlist.id, nextSubscribed).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, playlist.serverId)) return@launch
            result.onSuccess { confirmed ->
                if (confirmed != nextSubscribed) {
                    _pluginLibraryState.update { state ->
                        if (state.serverId == playlist.serverId) {
                            state.withPlaylistSubscribedOptimistic(playlist, confirmed)
                        } else {
                            state
                        }
                    }
                }
                _pluginMutationNotices.trySend(
                    PluginMutationNotice(if (confirmed) "已收藏歌单" else "已取消收藏歌单"),
                )
            }.onFailure { err ->
                _pluginLibraryState.update { state ->
                    if (state.serverId == playlist.serverId) {
                        state.withPlaylistSubscribedOptimistic(playlist, currentlySubscribed)
                    } else {
                        state
                    }
                }
                emitPluginMutationFailure(err, fallback = "操作歌单收藏失败，请重试")
            }
        }
    }

    fun deletePluginPlaylist(playlist: Playlist) {
        if (!playlist.serverId.isPluginId) return
        val source = sourceRegistry?.getSource(playlist.serverId)
        val caps = source?.capabilities ?: _pluginLibraryState.value.capabilities
        if (source == null || !caps.supportsPlaylistDelete) {
            _pluginMutationNotices.trySend(PluginMutationNotice("当前插件不支持删除歌单"))
            return
        }
        val snapshot = _pluginLibraryState.value
        if (snapshot.serverId == playlist.serverId && snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
            _pluginMutationNotices.trySend(PluginMutationNotice("请先登录账号", isError = true, requiresAuth = true))
            return
        }
        val epoch = sessionCoordinator.currentEpoch()
        _pluginLibraryState.update { state ->
            if (state.serverId == playlist.serverId) state.withCreatedPlaylistRemoved(playlist.id) else state
        }
        scope.launch {
            val result = runCatchingCancellable {
                source.deletePlaylist(playlist).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, playlist.serverId)) return@launch
            result.onSuccess {
                _pluginMutationNotices.trySend(PluginMutationNotice("已删除歌单「${playlist.name}」"))
            }.onFailure { err ->
                _pluginLibraryState.update { state ->
                    if (state.serverId == playlist.serverId) state.withCreatedPlaylistAdded(playlist) else state
                }
                emitPluginMutationFailure(err, fallback = "删除歌单失败，请重试")
            }
        }
    }

    fun renamePluginPlaylist(playlist: Playlist, newTitle: String) {
        if (!playlist.serverId.isPluginId) return
        val trimmedTitle = newTitle.trim()
        if (trimmedTitle.isEmpty() || trimmedTitle == playlist.name) return
        val source = sourceRegistry?.getSource(playlist.serverId)
        val caps = source?.capabilities ?: _pluginLibraryState.value.capabilities
        if (source == null || !caps.supportsPlaylistRename) {
            _pluginMutationNotices.trySend(PluginMutationNotice("当前插件不支持重命名歌单"))
            return
        }
        val snapshot = _pluginLibraryState.value
        if (snapshot.serverId == playlist.serverId && snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
            _pluginMutationNotices.trySend(PluginMutationNotice("请先登录账号", isError = true, requiresAuth = true))
            return
        }
        val previousName = playlist.name
        val routeKey = DetailRouteKey(serverId = playlist.serverId, entityId = playlist.id)
        val epoch = sessionCoordinator.currentEpoch()

        fun applyNameLocally(name: String) {
            _pluginLibraryState.update { state ->
                if (state.serverId == playlist.serverId) {
                    state.withCreatedPlaylistRenamed(playlist.id, name)
                } else {
                    state
                }
            }
            playlistDetailCache.updateSummaryIfPresent(routeKey) { it.copy(name = name) }
            playlistDetailCache.updateDetailIfPresent(routeKey) { detail ->
                detail.copy(playlist = detail.playlist.copy(name = name))
            }
        }

        applyNameLocally(trimmedTitle)
        scope.launch {
            val result = runCatchingCancellable {
                source.renamePlaylist(playlist, trimmedTitle).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, playlist.serverId)) return@launch
            result.onSuccess { updated ->
                val resolvedTitle = updated.name.trim().ifBlank { trimmedTitle }
                applyNameLocally(resolvedTitle)
                _pluginMutationNotices.trySend(PluginMutationNotice("已重命名为「$resolvedTitle」"))
            }.onFailure { err ->
                applyNameLocally(previousName)
                emitPluginMutationFailure(err, fallback = "重命名歌单失败，请重试")
            }
        }
    }

    fun reorderPluginPlaylistTrack(playlist: Playlist, fromIndex: Int, toIndex: Int) {
        if (!playlist.serverId.isPluginId) return
        if (fromIndex == toIndex) return
        val source = sourceRegistry?.getSource(playlist.serverId)
        val caps = source?.capabilities ?: _pluginLibraryState.value.capabilities
        if (source == null || !caps.supportsPlaylistReorder) {
            _pluginMutationNotices.trySend(PluginMutationNotice("当前插件不支持调整歌单曲目顺序"))
            return
        }
        val snapshot = _pluginLibraryState.value
        if (snapshot.serverId == playlist.serverId && snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
            _pluginMutationNotices.trySend(PluginMutationNotice("请先登录账号", isError = true, requiresAuth = true))
            return
        }
        val routeKey = DetailRouteKey(serverId = playlist.serverId, entityId = playlist.id)
        val existingDetail = playlistDetailCache.snapshot(routeKey, PlaylistWithSongs::playlist).detail ?: return
        val previousSongs = existingDetail.songs
        val reorderedSongs = movePlaylistTrack(previousSongs, fromIndex, toIndex) ?: return
        val epoch = sessionCoordinator.currentEpoch()

        playlistDetailCache.updateDetailIfPresent(routeKey) { detail ->
            detail.copy(songs = reorderedSongs)
        }
        scope.launch {
            val result = runCatchingCancellable {
                source.reorderPlaylistTracks(playlist, fromIndex, toIndex).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, playlist.serverId)) return@launch
            result.onFailure { err ->
                playlistDetailCache.updateDetailIfPresent(routeKey) { detail ->
                    detail.copy(songs = previousSongs)
                }
                emitPluginMutationFailure(err, fallback = "调整曲目顺序失败，请重试")
            }
        }
    }

    internal fun onPluginPlaylistCreated(playlist: Playlist) {
        _pluginLibraryState.update { state ->
            if (state.serverId == playlist.serverId) state.withCreatedPlaylistAdded(playlist) else state
        }
    }

    internal fun onPluginPlaylistTracksMutated(
        serverId: ServerId,
        playlistId: String,
        removedSongId: String? = null,
    ) {
        val key = DetailRouteKey(serverId = serverId, entityId = playlistId)
        if (removedSongId != null) {
            playlistDetailCache.updateDetailIfPresent(key) { current ->
                val filtered = current.songs.filterNot { it.id == removedSongId }.toImmutableList()
                current.copy(
                    playlist = current.playlist.copy(
                        songCount = (current.playlist.songCount - 1).coerceAtLeast(filtered.size),
                    ),
                    songs = filtered,
                )
            }
        }
        launchPlaylistRefresh(key, force = true)
        ensurePluginPlaylistsLoaded(force = true)
    }

    private fun emitPluginMutationFailure(err: Throwable, fallback: String) {
        val authFailure = isPluginAuthFailure(err)
        val setupFailure = isPluginSetupFailure(err)
        val message = when {
            authFailure -> "登录已过期，请重新登录"
            setupFailure -> "插件需要配置参数后使用"
            else -> err.message?.takeIf { it.isNotBlank() && it.length <= 60 } ?: fallback
        }
        if (authFailure) {
            _pluginLibraryState.update { it.copy(authError = message) }
        }
        _pluginMutationNotices.trySend(
            PluginMutationNotice(
                message = message,
                isError = true,
                requiresAuth = authFailure,
                requiresSetup = setupFailure,
            ),
        )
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
                if (_pluginLibraryState.value.isLoggedIn) {
                    launchPluginHomeAccountData(server.id, epoch, force = true)
                }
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
                    force = force,
                    updateSections = _listenNowSections::update,
                    onRefreshingChanged = { _isRefreshing.value = it },
                    onError = { err ->
                        _pluginHomeError.value = err?.let {
                            PluginUiError(
                                message = ErrorMessages.formatDetailLoadError(it, getString),
                                remediation = resolvePluginErrorRemediation(it),
                            )
                        }
                    },
                )
            }
        }
        activeRefreshJob = next
        next.start()
    }

    /**
     * Hydrates per-`(pluginId, accountId)` SWR disk snapshots onto [_pluginLibraryState] immediately
     * on source switch (Frame-1 instant render) and triggers background SWR refreshes only for
     * missing or expired slices under [CacheRuntimePolicy].
     */
    private fun launchPluginSnapshotHydrationAndAccountSync(
        serverId: ServerId,
        epoch: Long,
        isLoggedIn: Boolean,
        sourceReady: Boolean,
        force: Boolean,
    ) {
        pluginSnapshotHydrationJob?.cancel()
        pluginSnapshotHydrationJob = scope.launch {
            val manager = pluginManager
            if (manager != null && !force) {
                val recentSnap = runCatchingCancellable {
                    manager.loadRecentlyPlayedItems(serverId)
                }.getOrNull()
                val resumeMap = runCatchingCancellable {
                    manager.loadEpisodeResumeMap(serverId)
                }.getOrNull().orEmpty()
                val accountSnaps = if (isLoggedIn) {
                    coroutineScope {
                        val dailyDeferred = async {
                            runCatchingCancellable { manager.loadDailyRecommendSongsSnapshot(serverId) }.getOrNull()
                        }
                        val playlistsDeferred = async {
                            runCatchingCancellable { manager.loadUserPlaylistsSnapshot(serverId) }.getOrNull()
                        }
                        val albumsDeferred = async {
                            runCatchingCancellable { manager.loadUserSavedAlbumsSnapshot(serverId) }.getOrNull()
                        }
                        val artistsDeferred = async {
                            runCatchingCancellable { manager.loadUserFollowedArtistsSnapshot(serverId) }.getOrNull()
                        }
                        val likedSongsDeferred = async {
                            runCatchingCancellable { manager.loadUserLikedSongsSnapshot(serverId) }.getOrNull()
                        }
                        val subscribedPodcastsDeferred = async {
                            runCatchingCancellable { manager.loadUserSubscribedPodcastsSnapshot(serverId) }.getOrNull()
                        }
                        PluginHydratedAccountSnapshots(
                            daily = dailyDeferred.await(),
                            playlists = playlistsDeferred.await(),
                            savedAlbums = albumsDeferred.await(),
                            followedArtists = artistsDeferred.await(),
                            likedSongs = likedSongsDeferred.await(),
                            subscribedPodcasts = subscribedPodcastsDeferred.await(),
                        )
                    }
                } else {
                    null
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
                val mappedRecent = recentSnap?.data
                    ?.map { it.toHomeShelfItem(fallbackServerId = serverId) }
                    .orEmpty()
                _pluginLibraryState.update { state ->
                    if (state.serverId != serverId) return@update state
                    var next = state
                        .withRecentlyPlayedItems(mappedRecent)
                        .withEpisodeResumeMapMerged(resumeMap)
                    if (accountSnaps != null) {
                        accountSnaps.daily?.let { snap ->
                            if (next.dailySongs == null) {
                                next = next.copy(
                                    dailySongs = snap.data,
                                    hasLoadedDailySongs = true,
                                    dailySongsSavedAtMs = snap.savedAtEpochMs,
                                )
                            }
                        }
                        accountSnaps.playlists?.let { snap ->
                            if (next.playlistsPage == 0) {
                                next = next.mergePlaylistsPage(
                                    pageResult = snap.data,
                                    savedAtEpochMs = snap.savedAtEpochMs,
                                )
                            }
                        }
                        accountSnaps.savedAlbums?.let { snap ->
                            if (next.albumsPage == 0) {
                                next = next.mergeSavedAlbumsPage(
                                    pageResult = snap.data,
                                    savedAtEpochMs = snap.savedAtEpochMs,
                                )
                            }
                        }
                        accountSnaps.followedArtists?.let { snap ->
                            if (next.artistsPage == 0) {
                                next = next.mergeFollowedArtistsPage(
                                    pageResult = snap.data,
                                    savedAtEpochMs = snap.savedAtEpochMs,
                                )
                            }
                        }
                        accountSnaps.likedSongs?.let { snap ->
                            if (next.likedSongsPage == 0) {
                                next = next.mergeLikedSongsPage(
                                    pageResult = snap.data,
                                    savedAtEpochMs = snap.savedAtEpochMs,
                                )
                            }
                        }
                        accountSnaps.subscribedPodcasts?.let { snap ->
                            if (next.subscribedPodcastsPage == 0) {
                                next = next.mergeSubscribedPodcastsPage(
                                    pageResult = snap.data,
                                    savedAtEpochMs = snap.savedAtEpochMs,
                                )
                            }
                        }
                    }
                    next
                }
            } else if (manager != null && force) {
                val resumeMap = runCatchingCancellable {
                    manager.loadEpisodeResumeMap(serverId)
                }.getOrNull().orEmpty()
                if (resumeMap.isNotEmpty() && sessionCoordinator.isSessionCurrent(epoch, serverId)) {
                    _pluginLibraryState.update { state ->
                        if (state.serverId == serverId) state.withEpisodeResumeMapMerged(resumeMap) else state
                    }
                }
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            if (sourceReady && isLoggedIn) {
                launchPluginHomeAccountData(serverId, epoch, force = force)
            }
        }
    }

    private data class PluginHydratedAccountSnapshots(
        val daily: com.amplayer.navidrome.core.source.PluginSnapshotEntry<com.amplayer.navidrome.core.source.PluginDailyRecommendSongs>?,
        val playlists: com.amplayer.navidrome.core.source.PluginSnapshotEntry<com.amplayer.navidrome.core.source.PluginUserPlaylistsPage>?,
        val savedAlbums: com.amplayer.navidrome.core.source.PluginSnapshotEntry<com.amplayer.navidrome.core.source.PluginCatalogPage<Album>>?,
        val followedArtists: com.amplayer.navidrome.core.source.PluginSnapshotEntry<com.amplayer.navidrome.core.source.PluginCatalogPage<Artist>>?,
        val likedSongs: com.amplayer.navidrome.core.source.PluginSnapshotEntry<com.amplayer.navidrome.core.source.PluginCatalogPage<Song>>?,
        val subscribedPodcasts: com.amplayer.navidrome.core.source.PluginSnapshotEntry<com.amplayer.navidrome.core.source.PluginCatalogPage<Podcast>>?,
    )

    /**
     * Loads in-memory plugin Home account slices (official Daily Recommended Songs, account
     * playlists for Home "最近播放", recent play history, and lightweight liked song ID set)
     * without touching Room catalog tables, respecting [CacheRuntimePolicy] SWR TTLs.
     */
    private fun launchPluginHomeAccountData(
        serverId: ServerId,
        epoch: Long,
        force: Boolean,
    ) {
        val registry = sourceRegistry ?: return
        val source = registry.getSource(serverId) ?: return
        val caps = source.capabilities
        val snapshot = _pluginLibraryState.value
        if (snapshot.serverId != serverId || !snapshot.isLoggedIn) return
        val nowMs = clockMs()
        val homeTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.HOME_DYNAMIC_FEED)
        val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        val needDaily = caps.supportsDailyRecommendSongs &&
            (force || (!snapshot.isDailySongsFresh(nowMs, homeTtlMs) && !snapshot.isLoadingDailySongs))
        val needPlaylists = caps.supportsUserPlaylists &&
            (force || (!snapshot.isPlaylistsFresh(nowMs, favTtlMs) && !snapshot.isLoadingPlaylists))
        val needRecent = caps.supportsUserRecentSongs &&
            (force || (!snapshot.hasLoadedRecent && !snapshot.isLoadingRecent))
        val needLikedIds = caps.supportsUserLikedSongs && (force || !snapshot.hasLoadedLikedSongIds)
        if (!needDaily && !needPlaylists && !needRecent && !needLikedIds) return

        if (force) {
            pluginHomeAccountJob?.cancel()
        } else if (pluginHomeAccountJob?.isActive == true) {
            return
        }
        pluginHomeAccountJob = scope.launch {
            if (needDaily) {
                fetchPluginDailyRecommendSongs(serverId, epoch)
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            if (needPlaylists) {
                ensurePluginPlaylistsLoaded(force = force)
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            if (needLikedIds) {
                runCatchingCancellable {
                    registry.getUserLikedSongIds(serverId).getOrThrow()
                }.onSuccess { ids ->
                    if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@onSuccess
                    _pluginLibraryState.update { state ->
                        if (state.serverId == serverId) {
                            state.copy(
                                likedSongIds = (state.likedSongIds + ids).toImmutableSet(),
                                hasLoadedLikedSongIds = true,
                            )
                        } else {
                            state
                        }
                    }
                }.onFailure { err ->
                    if (isPluginAuthFailure(err)) {
                        _pluginLibraryState.update { if (it.serverId == serverId) it.copy(authError = err.message) else it }
                    }
                }
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            if (needRecent) {
                _pluginLibraryState.update { if (it.serverId == serverId) it.copy(isLoadingRecent = true) else it }
                val res = runCatchingCancellable {
                    registry.getUserRecentSongs(serverId, limit = 30).getOrThrow()
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
                res.onSuccess { songs ->
                    _pluginLibraryState.update { state ->
                        if (state.serverId == serverId) {
                            state.copy(
                                recentSongs = songs,
                                hasLoadedRecent = true,
                                isLoadingRecent = false,
                            )
                        } else {
                            state
                        }
                    }
                }.onFailure { err ->
                    _pluginLibraryState.update { state ->
                        if (state.serverId == serverId) {
                            state.copy(
                                isLoadingRecent = false,
                                authError = if (isPluginAuthFailure(err)) err.message else state.authError,
                            )
                        } else {
                            state
                        }
                    }
                }
            }
        }
    }

    fun refreshPluginDailyRecommendations() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val epoch = sessionCoordinator.currentEpoch()
        pluginDailySongsJob?.cancel()
        pluginDailySongsJob = scope.launch {
            fetchPluginDailyRecommendSongs(server.id, epoch)
        }
    }

    private suspend fun fetchPluginDailyRecommendSongs(serverId: ServerId, epoch: Long) {
        val registry = sourceRegistry ?: return
        val caps = registry.getSource(serverId)?.capabilities ?: return
        if (!caps.supportsDailyRecommendSongs) return
        val hasHydrated = _pluginLibraryState.value.let { it.serverId == serverId && it.dailySongs != null }
        if (!hasHydrated) {
            _pluginLibraryState.update { if (it.serverId == serverId) it.copy(isLoadingDailySongs = true) else it }
        }
        val res = runCatchingCancellable {
            registry.getDailyRecommendSongs(serverId).getOrThrow()
        }
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        res.onSuccess { daily ->
            val savedAt = clockMs()
            _pluginLibraryState.update { state ->
                if (state.serverId == serverId) {
                    state.copy(
                        dailySongs = daily,
                        hasLoadedDailySongs = true,
                        isLoadingDailySongs = false,
                        dailySongsSavedAtMs = savedAt,
                        authError = null,
                    )
                } else {
                    state
                }
            }
            pluginManager?.let { manager ->
                runCatchingCancellable { manager.saveDailyRecommendSongsSnapshot(serverId, daily) }
            }
        }.onFailure { err ->
            _pluginLibraryState.update { state ->
                if (state.serverId == serverId) {
                    state.copy(
                        isLoadingDailySongs = false,
                        authError = if (isPluginAuthFailure(err)) err.message else state.authError,
                    )
                } else {
                    state
                }
            }
        }
    }

    fun ensurePluginLibraryRootLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id) return
        if (state.capabilities.supportsCustomLibrarySections && (force || state.librarySections.isEmpty())) {
            launchPluginLibrarySectionsRefresh(server.id, sessionCoordinator.currentEpoch())
        }
        if (!state.isLoggedIn) return
        ensurePluginPlaylistsLoaded(force = force)
        ensurePluginSavedAlbumsLoaded(force = force)
        ensurePluginFollowedArtistsLoaded(force = force)
        ensurePluginSubscribedPodcastsLoaded(force = force)
        if (state.capabilities.supportsUserLikedSongs && (force || !state.hasLoadedLikedSongIds)) {
            val epoch = sessionCoordinator.currentEpoch()
            scope.launch {
                val res = runCatchingCancellable {
                    sourceRegistry?.getUserLikedSongIds(server.id)?.getOrThrow()
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, server.id)) return@launch
                res.onSuccess { ids ->
                    if (ids != null) {
                        _pluginLibraryState.update { cur ->
                            if (cur.serverId == server.id) {
                                cur.copy(
                                    likedSongIds = (cur.likedSongIds + ids).toImmutableSet(),
                                    hasLoadedLikedSongIds = true,
                                )
                            } else {
                                cur
                            }
                        }
                    }
                }
            }
        }
    }

    fun ensurePluginPlaylistsLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserPlaylists) return
        val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        if (!force && (state.isPlaylistsFresh(clockMs(), favTtlMs) || state.isLoadingPlaylists)) return
        loadPluginPlaylistsPage(server.id, page = 1, registry = registry, force = force)
    }

    fun loadMorePluginPlaylists() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserPlaylists) return
        if (state.isLoadingPlaylists || state.playlistsEnd || state.playlistsPage <= 0) return
        loadPluginPlaylistsPage(server.id, page = state.playlistsPage + 1, registry = registry, force = false)
    }

    private fun loadPluginPlaylistsPage(
        serverId: ServerId,
        page: Int,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        if (force) pluginPlaylistsJob?.cancel()
        else if (pluginPlaylistsJob?.isActive == true) return
        val hasHydrated = page == 1 && _pluginLibraryState.value.let { it.serverId == serverId && it.hasAnyAccountPlaylists }
        if (!hasHydrated) {
            _pluginLibraryState.update { if (it.serverId == serverId) it.copy(isLoadingPlaylists = true) else it }
        }
        pluginPlaylistsJob = scope.launch {
            val res = runCatchingCancellable {
                registry.getUserPlaylists(serverId, page = page).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            res.onSuccess { pageResult ->
                val savedAt = if (page == 1) clockMs() else null
                _pluginLibraryState.update { cur ->
                    if (cur.serverId == serverId) cur.mergePlaylistsPage(pageResult, savedAtEpochMs = savedAt) else cur
                }
                if (page == 1) {
                    pluginManager?.let { manager ->
                        runCatchingCancellable { manager.saveUserPlaylistsSnapshot(serverId, pageResult) }
                    }
                }
            }.onFailure { err ->
                _pluginLibraryState.update { cur ->
                    if (cur.serverId == serverId) {
                        cur.copy(
                            isLoadingPlaylists = false,
                            authError = if (isPluginAuthFailure(err)) err.message else cur.authError,
                        )
                    } else {
                        cur
                    }
                }
            }
        }
    }

    fun ensurePluginSavedAlbumsLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserSavedAlbums) return
        val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        if (!force && (state.isSavedAlbumsFresh(clockMs(), favTtlMs) || state.isLoadingAlbums)) return
        loadPluginSavedAlbumsPage(server.id, page = 1, registry = registry, force = force)
    }

    fun loadMorePluginSavedAlbums() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserSavedAlbums) return
        if (state.isLoadingAlbums || state.albumsEnd || state.albumsPage <= 0) return
        loadPluginSavedAlbumsPage(server.id, page = state.albumsPage + 1, registry = registry, force = false)
    }

    private fun loadPluginSavedAlbumsPage(
        serverId: ServerId,
        page: Int,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        if (force) pluginAlbumsJob?.cancel()
        else if (pluginAlbumsJob?.isActive == true) return
        val hasHydrated = page == 1 && _pluginLibraryState.value.let { it.serverId == serverId && it.savedAlbums.isNotEmpty() }
        if (!hasHydrated) {
            _pluginLibraryState.update { if (it.serverId == serverId) it.copy(isLoadingAlbums = true) else it }
        }
        pluginAlbumsJob = scope.launch {
            val res = runCatchingCancellable {
                registry.getUserSavedAlbums(serverId, page = page).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            res.onSuccess { pageResult ->
                val savedAt = if (page == 1) clockMs() else null
                _pluginLibraryState.update { cur ->
                    if (cur.serverId == serverId) cur.mergeSavedAlbumsPage(pageResult, savedAtEpochMs = savedAt) else cur
                }
                if (page == 1) {
                    pluginManager?.let { manager ->
                        runCatchingCancellable { manager.saveUserSavedAlbumsSnapshot(serverId, pageResult) }
                    }
                }
            }.onFailure { err ->
                _pluginLibraryState.update { cur ->
                    if (cur.serverId == serverId) {
                        cur.copy(
                            isLoadingAlbums = false,
                            authError = if (isPluginAuthFailure(err)) err.message else cur.authError,
                        )
                    } else {
                        cur
                    }
                }
            }
        }
    }

    fun ensurePluginFollowedArtistsLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserFollowedArtists) return
        val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        if (!force && (state.isFollowedArtistsFresh(clockMs(), favTtlMs) || state.isLoadingArtists)) return
        loadPluginFollowedArtistsPage(server.id, page = 1, registry = registry, force = force)
    }

    fun loadMorePluginFollowedArtists() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserFollowedArtists) return
        if (state.isLoadingArtists || state.artistsEnd || state.artistsPage <= 0) return
        loadPluginFollowedArtistsPage(server.id, page = state.artistsPage + 1, registry = registry, force = false)
    }

    private fun loadPluginFollowedArtistsPage(
        serverId: ServerId,
        page: Int,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        if (force) pluginArtistsJob?.cancel()
        else if (pluginArtistsJob?.isActive == true) return
        val hasHydrated = page == 1 && _pluginLibraryState.value.let { it.serverId == serverId && it.followedArtists.isNotEmpty() }
        if (!hasHydrated) {
            _pluginLibraryState.update { if (it.serverId == serverId) it.copy(isLoadingArtists = true) else it }
        }
        pluginArtistsJob = scope.launch {
            val res = runCatchingCancellable {
                registry.getUserFollowedArtists(serverId, page = page).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            res.onSuccess { pageResult ->
                val savedAt = if (page == 1) clockMs() else null
                _pluginLibraryState.update { cur ->
                    if (cur.serverId == serverId) cur.mergeFollowedArtistsPage(pageResult, savedAtEpochMs = savedAt) else cur
                }
                if (page == 1) {
                    pluginManager?.let { manager ->
                        runCatchingCancellable { manager.saveUserFollowedArtistsSnapshot(serverId, pageResult) }
                    }
                }
            }.onFailure { err ->
                _pluginLibraryState.update { cur ->
                    if (cur.serverId == serverId) {
                        cur.copy(
                            isLoadingArtists = false,
                            authError = if (isPluginAuthFailure(err)) err.message else cur.authError,
                        )
                    } else {
                        cur
                    }
                }
            }
        }
    }

    fun ensurePluginLikedSongsLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserLikedSongs) return
        val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        if (!force && (state.isLikedSongsFresh(clockMs(), favTtlMs) || state.isLoadingLikedSongs)) return
        loadPluginLikedSongsPage(server.id, page = 1, registry = registry, force = force)
    }

    fun loadMorePluginLikedSongs() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserLikedSongs) return
        if (state.isLoadingLikedSongs || state.likedSongsEnd || state.likedSongsPage <= 0) return
        loadPluginLikedSongsPage(server.id, page = state.likedSongsPage + 1, registry = registry, force = false)
    }

    private fun loadPluginLikedSongsPage(
        serverId: ServerId,
        page: Int,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        if (force) pluginLikedSongsJob?.cancel()
        else if (pluginLikedSongsJob?.isActive == true) return
        val hasHydrated = page == 1 && _pluginLibraryState.value.let { it.serverId == serverId && it.likedSongs.isNotEmpty() }
        if (!hasHydrated) {
            _pluginLibraryState.update { if (it.serverId == serverId) it.copy(isLoadingLikedSongs = true) else it }
        }
        pluginLikedSongsJob = scope.launch {
            val res = runCatchingCancellable {
                registry.getUserLikedSongs(serverId, page = page).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            res.onSuccess { pageResult ->
                val savedAt = if (page == 1) clockMs() else null
                _pluginLibraryState.update { cur ->
                    if (cur.serverId == serverId) cur.mergeLikedSongsPage(pageResult, savedAtEpochMs = savedAt) else cur
                }
                if (page == 1) {
                    pluginManager?.let { manager ->
                        runCatchingCancellable { manager.saveUserLikedSongsSnapshot(serverId, pageResult) }
                    }
                }
            }.onFailure { err ->
                _pluginLibraryState.update { cur ->
                    if (cur.serverId == serverId) {
                        cur.copy(
                            isLoadingLikedSongs = false,
                            authError = if (isPluginAuthFailure(err)) err.message else cur.authError,
                        )
                    } else {
                        cur
                    }
                }
            }
        }
    }

    fun checkPluginPlaylistSaved(serverId: ServerId, playlistId: String) {
        if (!serverId.isPluginId) return
        val state = _pluginLibraryState.value
        if (state.serverId != serverId || !state.isLoggedIn) return
        if (state.isPlaylistOwned(playlistId) || !state.capabilities.supportsCollectionSaveMutation) return
        val registry = sourceRegistry ?: return
        val epoch = sessionCoordinator.currentEpoch()
        scope.launch {
            val saved = runCatchingCancellable {
                registry.checkCollectionSaved(serverId, PluginCollectionType.PLAYLIST, playlistId).getOrThrow()
            }.getOrNull() ?: return@launch
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            _pluginLibraryState.update { cur ->
                if (cur.serverId == serverId) cur.withPlaylistSavedOverride(playlistId, saved) else cur
            }
        }
    }

    fun checkPluginPodcastSubscribed(podcast: Podcast) {
        val serverId = podcast.serverId ?: activeServer.value?.id ?: return
        if (!serverId.isPluginId) return
        val state = _pluginLibraryState.value
        if (state.serverId != serverId || !state.isLoggedIn) return
        if (!state.capabilities.supportsCollectionSaveMutation) return
        val registry = sourceRegistry ?: return
        val epoch = sessionCoordinator.currentEpoch()
        scope.launch {
            val subscribed = runCatchingCancellable {
                registry.checkPodcastSubscribed(serverId, podcast).getOrThrow()
            }.getOrNull() ?: return@launch
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            _pluginLibraryState.update { cur ->
                if (cur.serverId == serverId) cur.withPodcastSubscribedOverride(podcast.id, subscribed) else cur
            }
            val key = DetailRouteKey(serverId = serverId, entityId = podcast.id)
            podcastDetailCache.updateDetailIfPresent(key) { detail ->
                if (detail.podcast.subscribed != subscribed) {
                    detail.copy(podcast = detail.podcast.copy(subscribed = subscribed))
                } else {
                    detail
                }
            }
        }
    }

    fun toggleSubscribePluginPodcast(podcast: Podcast) {
        val serverId = podcast.serverId ?: activeServer.value?.id ?: return
        if (!serverId.isPluginId) return
        val source = sourceRegistry?.getSource(serverId)
        val caps = source?.capabilities ?: _pluginLibraryState.value.capabilities
        if (!caps.supportsCollectionSaveMutation) {
            _pluginMutationNotices.trySend(PluginMutationNotice("当前插件不支持订阅播客"))
            return
        }
        val snapshot = _pluginLibraryState.value
        if (snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
            _pluginMutationNotices.trySend(PluginMutationNotice("请先登录账号", isError = true, requiresAuth = true))
            return
        }
        val currentlySubscribed = if (snapshot.serverId == serverId) {
            snapshot.isPodcastSubscribed(podcast.id)
        } else {
            podcast.subscribed
        }
        val nextSubscribed = !currentlySubscribed
        val normalized = if (podcast.serverId == null) podcast.copy(serverId = serverId) else podcast
        val key = DetailRouteKey(serverId = serverId, entityId = normalized.id)

        fun applyLocal(subscribed: Boolean) {
            _pluginLibraryState.update { state ->
                if (state.serverId == serverId) {
                    state.withPodcastSubscribedOptimistic(normalized, subscribed)
                } else {
                    state
                }
            }
            podcastDetailCache.updateSummaryIfPresent(key) { it.copy(subscribed = subscribed) }
            podcastDetailCache.updateDetailIfPresent(key) { it.copy(podcast = it.podcast.copy(subscribed = subscribed)) }
        }

        applyLocal(nextSubscribed)
        val epoch = sessionCoordinator.currentEpoch()
        scope.launch {
            val result = runCatchingCancellable {
                source?.setPodcastSubscribed(normalized, nextSubscribed)?.getOrThrow()
                    ?: error("插件源未就绪")
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            result.onSuccess { confirmed ->
                if (confirmed != nextSubscribed) {
                    applyLocal(confirmed)
                }
                _pluginMutationNotices.trySend(
                    PluginMutationNotice(if (confirmed) "已订阅播客" else "已取消订阅播客"),
                )
            }.onFailure { err ->
                applyLocal(currentlySubscribed)
                emitPluginMutationFailure(err, fallback = "操作播客订阅失败，请重试")
            }
        }
    }

    fun ensurePluginSubscribedPodcastsLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.capabilities.supportsUserSubscribedPodcasts) return
        if (state.supportsUserAuth && !state.isLoggedIn) return
        val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        if (!force && (state.isSubscribedPodcastsFresh(clockMs(), favTtlMs) || state.isLoadingSubscribedPodcasts)) return
        loadPluginSubscribedPodcastsPage(server.id, page = 1, registry = registry, force = force)
    }

    fun loadMorePluginSubscribedPodcasts() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.capabilities.supportsUserSubscribedPodcasts) return
        if (state.supportsUserAuth && !state.isLoggedIn) return
        if (state.isLoadingSubscribedPodcasts || state.subscribedPodcastsEnd || state.subscribedPodcastsPage <= 0) return
        loadPluginSubscribedPodcastsPage(server.id, page = state.subscribedPodcastsPage + 1, registry = registry, force = false)
    }

    private fun loadPluginSubscribedPodcastsPage(
        serverId: ServerId,
        page: Int,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        if (force) pluginSubscribedPodcastsJob?.cancel()
        else if (pluginSubscribedPodcastsJob?.isActive == true) return
        val hasHydrated = page == 1 && _pluginLibraryState.value.let {
            it.serverId == serverId && it.subscribedPodcasts.isNotEmpty()
        }
        if (!hasHydrated) {
            _pluginLibraryState.update { if (it.serverId == serverId) it.copy(isLoadingSubscribedPodcasts = true) else it }
        }
        pluginSubscribedPodcastsJob = scope.launch {
            val res = runCatchingCancellable {
                registry.getUserSubscribedPodcasts(serverId, page = page).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            res.onSuccess { pageResult ->
                val savedAt = if (page == 1) clockMs() else null
                _pluginLibraryState.update { cur ->
                    if (cur.serverId == serverId) cur.mergeSubscribedPodcastsPage(pageResult, savedAtEpochMs = savedAt) else cur
                }
                if (page == 1) {
                    pluginManager?.let { manager ->
                        runCatchingCancellable { manager.saveUserSubscribedPodcastsSnapshot(serverId, pageResult) }
                    }
                }
            }.onFailure { err ->
                _pluginLibraryState.update { cur ->
                    if (cur.serverId == serverId) {
                        cur.copy(
                            isLoadingSubscribedPodcasts = false,
                            authError = if (isPluginAuthFailure(err)) err.message else cur.authError,
                        )
                    } else {
                        cur
                    }
                }
            }
        }
    }

    fun ensurePluginRecommendPodcastsLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.capabilities.supportsRecommendPodcasts) return
        if (!force && (state.recommendPodcastsPage > 0 || state.isLoadingRecommendPodcasts)) return
        loadPluginRecommendPodcastsPage(server.id, page = 1, registry = registry, force = force)
    }

    fun loadMorePluginRecommendPodcasts() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.capabilities.supportsRecommendPodcasts) return
        if (state.isLoadingRecommendPodcasts || state.recommendPodcastsEnd || state.recommendPodcastsPage <= 0) return
        loadPluginRecommendPodcastsPage(server.id, page = state.recommendPodcastsPage + 1, registry = registry, force = false)
    }

    private fun loadPluginRecommendPodcastsPage(
        serverId: ServerId,
        page: Int,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        if (force) pluginRecommendPodcastsJob?.cancel()
        else if (pluginRecommendPodcastsJob?.isActive == true) return
        _pluginLibraryState.update { if (it.serverId == serverId) it.copy(isLoadingRecommendPodcasts = true) else it }
        pluginRecommendPodcastsJob = scope.launch {
            val res = runCatchingCancellable {
                registry.getRecommendPodcasts(serverId, page = page).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            res.onSuccess { pageResult ->
                _pluginLibraryState.update { cur ->
                    if (cur.serverId == serverId) cur.mergeRecommendPodcastsPage(pageResult) else cur
                }
            }.onFailure {
                _pluginLibraryState.update { cur ->
                    if (cur.serverId == serverId) cur.copy(isLoadingRecommendPodcasts = false) else cur
                }
            }
        }
    }

    private fun launchPluginLibrarySectionsRefresh(serverId: ServerId, epoch: Long) {
        val registry = sourceRegistry ?: return
        val source = registry.getSource(serverId) ?: return
        if (!source.capabilities.supportsCustomLibrarySections) return
        pluginLibrarySectionsJob?.cancel()
        pluginLibrarySectionsJob = scope.launch {
            val res = runCatchingCancellable {
                registry.getLibrarySections(serverId).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            res.onSuccess { sections ->
                if (sections.isNotEmpty()) {
                    _pluginLibraryState.update { cur ->
                        if (cur.serverId == serverId) cur.copy(librarySections = sections) else cur
                    }
                }
            }
        }
    }

    fun ensurePluginCustomSectionLoaded(
        section: PluginLibrarySectionSpec,
        force: Boolean = false,
    ) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id) return
        if (section.requiresAuth && state.supportsUserAuth && !state.isLoggedIn) return
        val existing = state.customSectionState(section.id)
        if (!force && (existing.page > 0 || existing.isLoading)) return
        loadPluginCustomSectionPage(server.id, section, page = 1, registry = registry, force = force)
    }

    fun loadMorePluginCustomSection(section: PluginLibrarySectionSpec) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id) return
        if (section.requiresAuth && state.supportsUserAuth && !state.isLoggedIn) return
        val existing = state.customSectionState(section.id)
        if (existing.isLoading || existing.isEnd || existing.page <= 0) return
        loadPluginCustomSectionPage(server.id, section, page = existing.page + 1, registry = registry, force = false)
    }

    private fun loadPluginCustomSectionPage(
        serverId: ServerId,
        section: PluginLibrarySectionSpec,
        page: Int,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        val existingJob = pluginCustomSectionJobs[section.id]
        if (force) existingJob?.cancel()
        else if (existingJob?.isActive == true) return
        _pluginLibraryState.update { cur ->
            if (cur.serverId == serverId) cur.withCustomSectionLoading(section.id, true) else cur
        }
        pluginCustomSectionJobs[section.id] = scope.launch {
            val res = runCatchingCancellable {
                registry.getLibrarySectionItems(serverId, section, page = page).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            res.onSuccess { pageResult ->
                _pluginLibraryState.update { cur ->
                    if (cur.serverId == serverId) cur.mergeCustomSectionPage(section, pageResult) else cur
                }
            }.onFailure { err ->
                _pluginLibraryState.update { cur ->
                    if (cur.serverId == serverId) {
                        cur.withCustomSectionError(
                            sectionId = section.id,
                            message = ErrorMessages.formatDetailLoadError(err, getString),
                            remediation = resolvePluginErrorRemediation(err),
                        )
                    } else {
                        cur
                    }
                }
            }
        }
    }

    private fun cancelPluginLibraryJobs() {
        pluginSnapshotHydrationJob?.cancel()
        pluginSnapshotHydrationJob = null
        pluginHomeAccountJob?.cancel()
        pluginHomeAccountJob = null
        pluginPlaylistsJob?.cancel()
        pluginPlaylistsJob = null
        pluginAlbumsJob?.cancel()
        pluginAlbumsJob = null
        pluginArtistsJob?.cancel()
        pluginArtistsJob = null
        pluginLikedSongsJob?.cancel()
        pluginLikedSongsJob = null
        pluginSubscribedPodcastsJob?.cancel()
        pluginSubscribedPodcastsJob = null
        pluginRecommendPodcastsJob?.cancel()
        pluginRecommendPodcastsJob = null
        pluginLibrarySectionsJob?.cancel()
        pluginLibrarySectionsJob = null
        pluginCustomSectionJobs.values.forEach { it.cancel() }
        pluginCustomSectionJobs.clear()
        pluginDailySongsJob?.cancel()
        pluginDailySongsJob = null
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
            if (active?.isPlugin == true) {
                _pluginLibraryState.update { current ->
                    if (current.serverId == active.id) {
                        current.copy(
                            dailySongsSavedAtMs = 0L,
                            playlistsSavedAtMs = 0L,
                            savedAlbumsSavedAtMs = 0L,
                            followedArtistsSavedAtMs = 0L,
                            likedSongsSavedAtMs = 0L,
                            subscribedPodcastsSavedAtMs = 0L,
                        )
                    } else {
                        current
                    }
                }
            }
        }
        cancelDetailRefreshJobs()
        albumDetailCache.clear()
        artistDetailCache.clear()
        playlistDetailCache.clear()
        podcastDetailCache.clear()
        artistPaginationStates.value = emptyMap()
        playlistPaginationStates.value = emptyMap()
        albumPaginationStates.value = emptyMap()
        podcastPaginationStates.value = emptyMap()
        podcastSortOrders.value = emptyMap()
    }

    private fun clearSessionBrowseState() {
        activeRefreshJob?.cancel()
        pluginSearchJob?.cancel()
        cancelPluginLibraryJobs()
        cancelFullCatalogSyncJobs()
        cancelDetailRefreshJobs()
        playIntentCoordinator.cancelAll()

        _isRefreshing.value = false
        _localScanStatus.value = null
        _listenNowSections.value = ListenNowSectionsState()
        _pluginHomeError.value = null
        _pluginLibraryState.value = PluginLibraryState()
        _pluginSearchState.value = PluginSearchUiState()
        _pluginSearchType.value = PluginSearchType.SONG
        _pluginCustomSearchTabId.value = null
        if (_selectedFavoritesCategory.value == FavoritesCategory.PODCASTS) {
            _selectedFavoritesCategory.value = FavoritesCategory.SONGS
        }
        artistPaginationStates.value = emptyMap()
        playlistPaginationStates.value = emptyMap()
        albumPaginationStates.value = emptyMap()
        podcastPaginationStates.value = emptyMap()
        podcastSortOrders.value = emptyMap()
        synchronized(detailRefreshEngine.commitLock) {
            albumStarOverlay.clear()
            artistStarOverlay.clear()
        }
        albumDetailCache.clear()
        artistDetailCache.clear()
        playlistDetailCache.clear()
        podcastDetailCache.clear()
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
                sourceRegistry?.getAlbumDetail(serverId, seed)?.map { raw ->
                    albumSongsLoadMoreJobs.remove(key)?.cancel()
                    val initialPagination = PluginTrackListPaginationState.fromInitialAlbumDetail(raw)
                    updateAlbumPaginationState(key) { initialPagination }
                    val detail = raw.toAlbumWithSongs()
                    val lib = _pluginLibraryState.value
                    val isKnownSaved = lib.serverId == serverId && lib.isAlbumSaved(albumId)
                    val checkedSaved = if (lib.serverId == serverId &&
                        lib.isLoggedIn &&
                        lib.capabilities.supportsCollectionSaveMutation
                    ) {
                        runCatchingCancellable {
                            sourceRegistry.checkCollectionSaved(serverId, PluginCollectionType.ALBUM, albumId).getOrNull()
                        }.getOrNull()
                    } else {
                        null
                    }
                    val effectiveSaved = checkedSaved ?: (detail.album.isStarred || isKnownSaved)
                    if (effectiveSaved != detail.album.isStarred) {
                        detail.copy(album = detail.album.copy(isStarred = effectiveSaved))
                    } else {
                        detail
                    }
                } ?: Result.failure(IllegalStateException("Plugin runtime unavailable"))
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
                    val lib = _pluginLibraryState.value
                    val isKnownFollowed = lib.serverId == serverId && lib.isArtistFollowed(artistId)
                    val checkedFollowed = if (lib.serverId == serverId &&
                        lib.isLoggedIn &&
                        lib.capabilities.supportsCollectionSaveMutation
                    ) {
                        runCatchingCancellable {
                            sourceRegistry.checkCollectionSaved(serverId, PluginCollectionType.ARTIST, artistId).getOrNull()
                        }.getOrNull()
                    } else {
                        null
                    }
                    val effectiveFollowed = checkedFollowed ?: (detail.artist.isStarred || isKnownFollowed)
                    artistAlbumsLoadMoreJobs.remove(key)?.cancel()
                    artistSongsLoadMoreJobs.remove(key)?.cancel()
                    val initialPagination = PluginArtistPaginationState.fromInitialDetail(detail)
                    updateArtistPaginationState(key) { initialPagination }
                    ArtistWithAlbums(
                        artist = if (effectiveFollowed != detail.artist.isStarred) {
                            detail.artist.copy(isStarred = effectiveFollowed)
                        } else {
                            detail.artist
                        },
                        albums = detail.albums.items.distinctBy { it.id }.toImmutableList(),
                    )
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
            if (isRemotePluginPlaylist(serverId, playlistId)) {
                null
            } else {
                libraryRepository.getPlaylistDetail(serverId, playlistId)
            }
        },
        refresh = { serverId, playlistId ->
            if (isRemotePluginPlaylist(serverId, playlistId)) {
                val seed = playlistDetailCache.snapshot(key, PlaylistWithSongs::playlist).summary
                    ?: Playlist(id = playlistId, serverId = serverId, name = playlistId)
                sourceRegistry?.getPlaylistDetail(serverId, seed)?.map { raw ->
                    playlistSongsLoadMoreJobs.remove(key)?.cancel()
                    val initialPagination = PluginTrackListPaginationState.fromInitialPlaylistDetail(raw)
                    updatePlaylistPaginationState(key) { initialPagination }
                    raw.toPlaylistWithSongs()
                } ?: Result.failure(IllegalStateException("Plugin runtime unavailable"))
            } else {
                libraryRepository.refreshPlaylistDetail(serverId, playlistId)
            }
        },
        isFreshInLedger = { serverId, playlistId ->
            if (isRemotePluginPlaylist(serverId, playlistId)) {
                false
            } else {
                libraryRepository.isPlaylistDetailFresh(serverId, playlistId)
            }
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

    private fun launchPodcastRefresh(key: DetailRouteKey, force: Boolean = false) = detailRefreshEngine.launch(
        type = DetailRefreshEngine.DetailType.PODCAST,
        key = key,
        force = force,
        cache = podcastDetailCache,
        readCached = { _, _ -> null },
        refresh = { serverId, podcastId ->
            if (serverId.isPluginId) {
                val seed = podcastDetailCache.snapshot(key, PluginPodcastDetail::podcast).summary
                    ?: Podcast(id = podcastId, title = podcastId, serverId = serverId)
                val sortOrder = podcastSortOrders.value[key] ?: PodcastEpisodeSortOrder.NEWEST_FIRST
                sourceRegistry?.getPodcastDetail(
                    serverId = serverId,
                    podcast = seed,
                    page = 1,
                    sortOrder = sortOrder,
                )?.map { raw ->
                    podcastEpisodesLoadMoreJobs.remove(key)?.cancel()
                    val initialPagination = PluginTrackListPaginationState.fromInitialPodcastDetail(raw)
                    updatePodcastPaginationState(key) { initialPagination }
                    val lib = _pluginLibraryState.value
                    val normalizedPodcast = if (raw.podcast.serverId == null) {
                        raw.podcast.copy(serverId = serverId)
                    } else {
                        raw.podcast
                    }
                    val isKnownSubscribed = lib.serverId == serverId && lib.isPodcastSubscribed(podcastId)
                    val checkedSubscribed = if (lib.serverId == serverId &&
                        lib.isLoggedIn &&
                        lib.capabilities.supportsCollectionSaveMutation
                    ) {
                        runCatchingCancellable {
                            sourceRegistry.checkPodcastSubscribed(serverId, normalizedPodcast).getOrNull()
                        }.getOrNull()
                    } else {
                        null
                    }
                    val effectiveSubscribed = checkedSubscribed ?: (normalizedPodcast.subscribed || isKnownSubscribed)
                    if (checkedSubscribed != null) {
                        _pluginLibraryState.update { cur ->
                            if (cur.serverId == serverId) {
                                cur.withPodcastSubscribedOverride(podcastId, checkedSubscribed)
                            } else {
                                cur
                            }
                        }
                    }
                    if (effectiveSubscribed != normalizedPodcast.subscribed || raw.podcast.serverId == null) {
                        raw.copy(podcast = normalizedPodcast.copy(subscribed = effectiveSubscribed))
                    } else {
                        raw
                    }
                } ?: Result.failure(IllegalStateException("Plugin runtime unavailable"))
            } else {
                Result.failure(UnsupportedOperationException("Podcasts require a podcast-capable plugin source"))
            }
        },
        isFreshInLedger = { _, _ -> false },
        isDetailComplete = { detail -> detail.episodes.isNotEmpty() },
        hasDisplayableContent = { it.episodes.isNotEmpty() },
        summary = PluginPodcastDetail::podcast,
        matchesRoute = { (it.serverId == null || it.serverId == key.serverId) && it.id == key.entityId },
    )

    internal suspend fun awaitPendingDetailRefreshes() {
        detailRefreshEngine.awaitPending()
    }

    internal suspend fun awaitActiveHomeRefresh() {
        activeRefreshJob?.join()
    }

    private fun cancelDetailRefreshJobs() {
        detailRefreshEngine.cancelAll()
        artistAlbumsLoadMoreJobs.values.forEach { it.cancel() }
        artistAlbumsLoadMoreJobs.clear()
        artistSongsLoadMoreJobs.values.forEach { it.cancel() }
        artistSongsLoadMoreJobs.clear()
        playlistSongsLoadMoreJobs.values.forEach { it.cancel() }
        playlistSongsLoadMoreJobs.clear()
        albumSongsLoadMoreJobs.values.forEach { it.cancel() }
        albumSongsLoadMoreJobs.clear()
        podcastEpisodesLoadMoreJobs.values.forEach { it.cancel() }
        podcastEpisodesLoadMoreJobs.clear()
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
        private const val PLUGIN_SEARCH_SUGGESTIONS_DEBOUNCE_MS: Long = 180L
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

        /**
         * Returns `true` when the active plugin underwent an in-place upgrade or capability change
         * while staying on the same server & auth session, requiring a forced Home & Library
         * refresh to bypass stale `HOME_DYNAMIC_FEED` disk snapshots.
         */
        internal fun shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
            previous: PluginSessionAuthKey?,
            next: PluginSessionAuthKey,
        ): Boolean {
            if (previous == null || previous.serverId != next.serverId) return false
            if (!next.sourceReady) return false
            val capabilitiesChanged = previous.capabilities != next.capabilities
            val versionChanged = previous.sourceReady &&
                previous.pluginVersion != null &&
                next.pluginVersion != null &&
                previous.pluginVersion != next.pluginVersion
            return capabilitiesChanged || versionChanged
        }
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
