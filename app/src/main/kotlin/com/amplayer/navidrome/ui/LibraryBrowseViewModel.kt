package com.amplayer.navidrome.ui

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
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
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.source.PluginCustomSearchTab
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import com.amplayer.navidrome.core.source.PluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.network.CoverArtworkAlbum
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.data.RecentlyPlayedContainerStorage
import com.amplayer.navidrome.data.RecentlyPlayedContainerStore
import com.amplayer.navidrome.local.LocalFolderLibraryManager
import com.amplayer.navidrome.ui.browse.ArtistExtrasState
import com.amplayer.navidrome.ui.browse.BrowseRefreshSlot
import com.amplayer.navidrome.ui.browse.CatalogBrowseFlows
import com.amplayer.navidrome.ui.browse.CatalogMutationCoordinator
import com.amplayer.navidrome.ui.browse.CatalogSyncAndLocalCoordinator
import com.amplayer.navidrome.ui.browse.DetailRouteCoordinator
import com.amplayer.navidrome.ui.browse.PluginArtistSectionsLoadState
import com.amplayer.navidrome.ui.browse.PluginContentRefreshPolicy
import com.amplayer.navidrome.ui.browse.PluginLibraryCoordinator
import com.amplayer.navidrome.ui.browse.QuickPlayQueueCoordinator
import com.amplayer.navidrome.ui.browse.SearchBrowseCoordinator
import com.amplayer.navidrome.ui.browse.mapBrowseState
import com.amplayer.navidrome.ui.browse.resolveNowPlayingPlaybackStateSnapshot
import com.amplayer.navidrome.ui.browse.supportsRemoteFullCatalogSync
import com.amplayer.navidrome.ui.common.ShareMediaCoordinator
import com.amplayer.navidrome.ui.common.ShareMediaHelper
import com.amplayer.navidrome.ui.local.LocalFolderNavLocation
import com.amplayer.navidrome.ui.plugin.PluginArtistPaginationState
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.PluginSearchUiState
import com.amplayer.navidrome.ui.plugin.PluginTrackListPaginationState
import com.amplayer.navidrome.ui.plugin.PluginUiError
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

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
data class LibraryArtistsState(
    val artists: ImmutableList<Artist> = persistentListOf(),
    val sortedArtists: ImmutableList<Artist> = artists,
    val artistLetterIndexMap: ImmutableMap<Char, Int> = persistentMapOf(),
)

internal fun buildLibraryArtistsState(
    artists: ImmutableList<Artist>,
): LibraryArtistsState {
    if (artists.isEmpty()) {
        return LibraryArtistsState()
    }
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
    return LibraryArtistsState(
        artists = artists,
        sortedArtists = sorted,
        artistLetterIndexMap = letterMap,
    )
}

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
    val artistsState = buildLibraryArtistsState(artists)
    return LibraryOverviewState(
        artists = artistsState.artists,
        playlists = playlists,
        genres = genres,
        starred = starred,
        musicFolders = musicFolders,
        sortedArtists = artistsState.sortedArtists,
        artistLetterIndexMap = artistsState.artistLetterIndexMap,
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
    val randomSongs: ImmutableList<Song> = persistentListOf(),
    val randomArtists: ImmutableList<Artist> = persistentListOf(),
    val artistRadioSeeds: ImmutableList<Artist> = persistentListOf(),
)

internal fun PlaybackUiState.withoutTickingPosition(): PlaybackUiState = copy(
    positionMs = 0L,
    queueSnapshot = queueSnapshot.copy(positionMs = 0L),
    sleepTimerState = SleepTimerState(),
)

@Immutable
data class ActiveTrackIndicator(
    val songId: String? = null,
    val isPlaying: Boolean = false,
)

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
 * Facade ViewModel for browsing the active music library, delegating cohesive domains to:
 * - [PluginLibraryCoordinator] (in-memory `plugin:*` slices, SWR disk hydration & write-through)
 * - [SearchBrowseCoordinator] (Room FTS / Subsonic search & plugin multi-tab/custom-tab search)
 * - [DetailRouteCoordinator] (route-scoped detail caches & bounded `<= 16` pagination/sort maps)
 * - [CatalogMutationCoordinator] (optimistic favorite/follow/subscribe/playlist mutations)
 * - [QuickPlayQueueCoordinator] (playback intents, bounded multi-page expansion, recently-played shelf)
 * - [CatalogSyncAndLocalCoordinator] (Subsonic Listen Now/full sync & Local Folder browser)
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryBrowseViewModel internal constructor(
    private val serverRepository: ServerRepository,
    private val libraryRepository: LibraryRepository,
    private val playbackPersistenceRepository: PlaybackPersistenceRepository,
    private val playbackController: PlaybackController,
    private val localFolderLibraryManager: LocalFolderSessionBridge,
    private val sessionCoordinator: ServerSessionCoordinator,
    scopeOverride: CoroutineScope?,
    private val otherCacheRepository: OtherCacheRepository? = null,
    private val uiPreferencesRepository: AppUiPreferencesRepository? = null,
    fullCatalogSyncStartupDelayMs: Long = FULL_CATALOG_SYNC_STARTUP_DELAY_MS,
    getString: (Int, Array<out Any>) -> String = { id, _ -> id.toString() },
    sourceRegistry: SourceRegistry? = null,
    pluginManager: PluginManager? = null,
    clockMs: () -> Long = System::currentTimeMillis,
    snapshotStorageOverride: PluginSnapshotStorageController? = null,
    pluginRatingCapabilityProvider: ((ServerId) -> Boolean)? = sourceRegistry?.let { registry ->
        { srvId -> registry.getSource(srvId)?.capabilities?.supportsSongRating == true }
    },
    pluginRatingHandler: (suspend (Song, Int) -> Result<Boolean>)? = sourceRegistry?.let { registry ->
        { song, rating -> registry.setSongRating(song.serverId, song, rating) }
    },
    private val shareMediaCoordinator: ShareMediaCoordinator? = null,
    private val rateLimitInspector: PluginRateLimitInspector? = null,
    private val recentlyPlayedContainerStore: RecentlyPlayedContainerStorage? = null,
) : ViewModel() {

    @Inject
    constructor(
        serverRepository: ServerRepository, libraryRepository: LibraryRepository,
        playbackPersistenceRepository: PlaybackPersistenceRepository, playbackController: PlaybackController,
        localFolderLibraryManager: LocalFolderLibraryManager, sessionCoordinator: ServerSessionCoordinator,
        otherCacheRepository: OtherCacheRepository, uiPreferencesRepository: AppUiPreferencesRepository,
        optionalSourceRegistry: Optional<SourceRegistry>, optionalPluginManager: Optional<PluginManager>,
        optionalPluginRateLimitInspector: Optional<PluginRateLimitInspector>,
        shareMediaCoordinator: ShareMediaCoordinator,
        recentlyPlayedContainerStore: RecentlyPlayedContainerStore,
        @ApplicationContext context: Context,
    ) : this(
        serverRepository = serverRepository,
        libraryRepository = libraryRepository, playbackPersistenceRepository = playbackPersistenceRepository,
        playbackController = playbackController,
        localFolderLibraryManager = DefaultLocalFolderSessionBridge(localFolderLibraryManager),
        sessionCoordinator = sessionCoordinator, scopeOverride = null,
        otherCacheRepository = otherCacheRepository, uiPreferencesRepository = uiPreferencesRepository,
        getString = { id, args -> context.getString(id, *args) },
        sourceRegistry = optionalSourceRegistry.orElse(null), pluginManager = optionalPluginManager.orElse(null),
        pluginRatingCapabilityProvider = { srvId -> optionalSourceRegistry.orElse(null)?.getSource(srvId)?.capabilities?.supportsSongRating == true },
        pluginRatingHandler = { song, rating -> optionalSourceRegistry.orElse(null)?.setSongRating(song.serverId, song, rating) ?: Result.failure(UnsupportedOperationException("SourceRegistry unavailable")) },
        shareMediaCoordinator = shareMediaCoordinator, rateLimitInspector = optionalPluginRateLimitInspector.orElse(null),
        recentlyPlayedContainerStore = recentlyPlayedContainerStore,
    )

    private data class ServerSessionKey(
        val id: ServerId,
        val musicFolderId: String?,
        val localManifest: String,
        val kind: ServerKind,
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
        val contentSha256: String? = null,
        val pluginUpdatedAtEpochMs: Long? = null,
    )

    private val scope: CoroutineScope = scopeOverride ?: viewModelScope
    private val effectiveSnapshotStorage: PluginSnapshotStorageController? = snapshotStorageOverride ?: pluginManager
    private val refreshSlot = BrowseRefreshSlot()
    private var unregisterIsolationListener: (() -> Unit)? = null

    private val activeServer: StateFlow<ServerConfig?> = serverRepository.activeServer
        .stateIn(scope = scope, started = SharingStarted.Eagerly, initialValue = null)

    val activeServerId: ServerId?
        get() = activeServer.value?.id

    val playbackState: StateFlow<PlaybackUiState> = playbackController.playbackState

    fun currentPlaybackSongSync(): Song? = playbackState.value.currentSong
    internal fun currentNowPlayingPlaybackStateSync(): PlaybackUiState =
        resolveNowPlayingPlaybackStateSnapshot(playbackState.value, pluginLibraryState.value)

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _listenNowSections = MutableStateFlow(ListenNowSectionsState())
    val listenNowSections: StateFlow<ListenNowSectionsState> = _listenNowSections.asStateFlow()

    private val _selectedFavoritesCategory = MutableStateFlow(FavoritesCategory.SONGS)
    val selectedFavoritesCategory: StateFlow<FavoritesCategory> = _selectedFavoritesCategory.asStateFlow()

    private val fallbackAlbumSortOrder = MutableStateFlow(LibraryAlbumSortOrder.RECENTLY_ADDED)
    val selectedAlbumSortOrder: StateFlow<LibraryAlbumSortOrder> = uiPreferencesRepository
        ?.preferences
        ?.map { it.libraryAlbumSortOrder }
        ?.distinctUntilChanged()
        ?.stateIn(scope = scope, started = SharingStarted.Eagerly, initialValue = LibraryAlbumSortOrder.RECENTLY_ADDED)
        ?: fallbackAlbumSortOrder.asStateFlow()

    val selectedAlbumListType: StateFlow<AlbumListType> =
        selectedAlbumSortOrder.mapBrowseState { it.toAlbumListType() }

    private val _selectedArtistAlbumSortOrder = MutableStateFlow(ArtistAlbumSortOrder.Default)
    val selectedArtistAlbumSortOrder: StateFlow<ArtistAlbumSortOrder> = _selectedArtistAlbumSortOrder.asStateFlow()

    private val _selectedSongSortOrder = MutableStateFlow(LibrarySongSortOrder.Default)
    val selectedSongSortOrder: StateFlow<LibrarySongSortOrder> = _selectedSongSortOrder.asStateFlow()

    private val _selectedGenre = MutableStateFlow<String?>(null)
    val selectedGenre: StateFlow<String?> = _selectedGenre.asStateFlow()

    private val _mediaInfoSong = MutableStateFlow<Song?>(null)
    val mediaInfoSong: StateFlow<Song?> = _mediaInfoSong.asStateFlow()

    private val _ratingSong = MutableStateFlow<Song?>(null)
    val ratingSong: StateFlow<Song?> = _ratingSong.asStateFlow()

    private val _artistPickerTargets = MutableStateFlow<ImmutableList<ArtistRef>>(persistentListOf())
    val artistPickerTargets: StateFlow<ImmutableList<ArtistRef>> = _artistPickerTargets.asStateFlow()

    private val listenNowLoader = ListenNowLoader(
        libraryRepository = libraryRepository, sessionCoordinator = sessionCoordinator,
        sourceRegistry = sourceRegistry, snapshotStorage = effectiveSnapshotStorage, clockMs = clockMs,
    )

    private val searchCoordinator = SearchBrowseCoordinator(
        scope = scope, activeServer = activeServer, libraryRepository = libraryRepository,
        sessionCoordinator = sessionCoordinator, sourceRegistry = sourceRegistry, getString = getString,
        authRevisionProvider = { pluginManager?.authRevision?.value ?: 0L },
    )

    private val pluginCoordinator = PluginLibraryCoordinator(
        scope, activeServer, playbackState, sessionCoordinator, listenNowLoader, refreshSlot,
        _listenNowSections, _isRefreshing, _selectedFavoritesCategory, sourceRegistry, pluginManager,
        effectiveSnapshotStorage, getString, clockMs, searchCoordinator::bumpSearchRefresh,
        playbackController.podcastResumeCheckpoints,
    )

    val pluginLibraryState: StateFlow<PluginLibraryState> = pluginCoordinator.pluginLibraryState
    val pluginHomeError: StateFlow<PluginUiError?> = pluginCoordinator.pluginHomeError
    val searchQuery: StateFlow<String> = searchCoordinator.searchQuery
    val pluginSearchState: StateFlow<PluginSearchUiState> = searchCoordinator.pluginSearchState
    val searchState: StateFlow<SearchUiResult> = searchCoordinator.searchState
    val genreCoverArtIds: StateFlow<ImmutableMap<String, String>> = searchCoordinator.genreCoverArtIds

    private val catalogFlows = CatalogBrowseFlows(
        scope = scope, activeServer = activeServer, playbackState = playbackState,
        pluginLibraryState = pluginLibraryState, selectedAlbumSortOrder = selectedAlbumSortOrder,
        selectedSongSortOrder = _selectedSongSortOrder, selectedGenre = _selectedGenre,
        libraryRepository = libraryRepository, playbackPersistenceRepository = playbackPersistenceRepository,
        sourceRegistry = sourceRegistry,
    )
    val activeSupportsFullCatalogSync: StateFlow<Boolean> = catalogFlows.activeSupportsFullCatalogSync

    val nowPlayingPlaybackState: StateFlow<PlaybackUiState> = catalogFlows.nowPlayingPlaybackState
    val playbackPositionMs: StateFlow<Long> = catalogFlows.playbackPositionMs
    val hasCurrentSong: StateFlow<Boolean> = catalogFlows.hasCurrentSong
    val activeTrackIndicator: StateFlow<ActiveTrackIndicator> = catalogFlows.activeTrackIndicator
    val miniPlayerSnapshot: StateFlow<MiniPlayerSnapshot?> = catalogFlows.miniPlayerSnapshot

    private val detailCoordinator = DetailRouteCoordinator(
        scope = scope,
        activeServer = activeServer,
        libraryRepository = libraryRepository,
        sessionCoordinator = sessionCoordinator,
        sourceRegistry = sourceRegistry,
        isOfflineMode = { playbackState.value.offlineMode },
        getString = getString,
        currentPluginLibraryState = { pluginLibraryState.value },
        updatePluginLibraryState = pluginCoordinator::updateState,
        onPluginPlaylistSongCountSynced = pluginCoordinator::syncPlaylistSongCount,
    )

    private val mutationCoordinator = CatalogMutationCoordinator(
        scope = scope,
        activeServer = activeServer,
        playbackState = playbackState,
        nowPlayingPlaybackState = nowPlayingPlaybackState,
        playbackController = playbackController,
        sessionCoordinator = sessionCoordinator,
        sourceRegistry = sourceRegistry,
        detailCoordinator = detailCoordinator,
        pluginCoordinator = pluginCoordinator,
        getString = getString,
        libraryRepository = libraryRepository,
        pluginRatingCapabilityProvider = pluginRatingCapabilityProvider,
        pluginRatingHandler = pluginRatingHandler,
        rateLimitInspector = rateLimitInspector,
    )
    val pluginMutationNotices: Flow<PluginMutationNotice> = mutationCoordinator.pluginMutationNotices

    private val quickPlayCoordinator = QuickPlayQueueCoordinator(
        scope = scope, activeServer = activeServer, libraryRepository = libraryRepository,
        playbackController = playbackController, sessionCoordinator = sessionCoordinator,
        listenNowSections = _listenNowSections, detailCoordinator = detailCoordinator,
        pluginCoordinator = pluginCoordinator, sourceRegistry = sourceRegistry,
        snapshotStorage = effectiveSnapshotStorage, clockMs = clockMs,
        emitMutationNotice = mutationCoordinator::emitNotice, getString = getString,
        isOfflineMode = { playbackState.value.offlineMode },
        containerStore = recentlyPlayedContainerStore,
    )
    val albumPlaybackNotices: Flow<AlbumPlaybackNotice> = quickPlayCoordinator.albumPlaybackNotices

    val recentHistory: StateFlow<ImmutableList<Song>> = catalogFlows.recentHistory
    fun observeDevicePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> =
        catalogFlows.observeDevicePlaylists(serverId)
    val devicePlaylists: StateFlow<ImmutableList<Playlist>> = catalogFlows.devicePlaylists
    val libraryArtists: StateFlow<LibraryArtistsState> = catalogFlows.libraryArtists
    val libraryMusicFolders: StateFlow<ImmutableList<MusicFolder>> = catalogFlows.libraryMusicFolders
    val libraryOverview: StateFlow<LibraryOverviewState> = catalogFlows.libraryOverview
    val realAlbumCount: StateFlow<Int> = catalogFlows.realAlbumCount
    val libraryCounts: StateFlow<LibraryCountsState> = catalogFlows.libraryCounts
    val libraryGenres: StateFlow<ImmutableList<Genre>> = catalogFlows.libraryGenres
    val libraryPlaylists: StateFlow<ImmutableList<Playlist>> = catalogFlows.libraryPlaylists
    val starredItems: StateFlow<StarredItems> = catalogFlows.starredItems
    val pagedAllSongs: Flow<PagingData<Song>> = catalogFlows.pagedAllSongs
    val pagedRecentlyAddedAlbums: Flow<PagingData<Album>> = catalogFlows.pagedRecentlyAddedAlbums
    val pagedAlbums: Flow<PagingData<Album>> = catalogFlows.pagedAlbums
    val allSongs: StateFlow<ImmutableList<Song>> = catalogFlows.allSongs
    val pagedGenreAlbums: Flow<PagingData<Album>> = catalogFlows.pagedGenreAlbums

    private val syncAndLocalCoordinator = CatalogSyncAndLocalCoordinator(
        scope = scope, serverRepository = serverRepository, activeServer = activeServer,
        playbackState = playbackState, libraryRepository = libraryRepository,
        localFolderLibraryManager = localFolderLibraryManager, sessionCoordinator = sessionCoordinator,
        uiPreferencesRepository = uiPreferencesRepository, listenNowLoader = listenNowLoader,
        refreshSlot = refreshSlot, listenNowSections = _listenNowSections, isRefreshing = _isRefreshing,
        libraryCounts = libraryCounts, allSongs = allSongs, detailCoordinator = detailCoordinator,
        quickPlayCoordinator = quickPlayCoordinator, fullCatalogSyncStartupDelayMs = fullCatalogSyncStartupDelayMs,
        getString = getString,
        supportsRemoteFullCatalogSync = { srv ->
            srv.supportsRemoteFullCatalogSync(sourceRegistry, pluginLibraryState.value.takeIf { it.serverId == srv.id }?.capabilities)
        },
        onPluginRebuildHomeRefresh = { srv, epoch -> pluginCoordinator.launchPluginHomeRefresh(srv, epoch, force = true) },
    )

    val isRefreshingSongs: StateFlow<Boolean> = syncAndLocalCoordinator.isRefreshingSongs
    val localScanStatus: StateFlow<String?> = syncAndLocalCoordinator.localScanStatus
    internal val localFolderLocation: StateFlow<LocalFolderNavLocation> = syncAndLocalCoordinator.localFolderLocation
    internal val localDirectorySortMode: StateFlow<LocalDirectorySortOrder> = syncAndLocalCoordinator.localDirectorySortMode
    internal val localDirectoryListing: StateFlow<LocalDirectoryListing> = syncAndLocalCoordinator.localDirectoryListing
    val localTechFilter: StateFlow<LibraryTechFilter> = syncAndLocalCoordinator.localTechFilter
    val availableLocalTechFacets: StateFlow<LocalTechFacets> = syncAndLocalCoordinator.availableLocalTechFacets
    val filteredLocalSongs: StateFlow<ImmutableList<Song>> = syncAndLocalCoordinator.filteredLocalSongs

    internal val podcastSortOrderMapSizeForTest: Int
        get() = detailCoordinator.podcastSortOrderMapSizeForTest

    internal val podcastPaginationMapSizeForTest: Int
        get() = detailCoordinator.podcastPaginationMapSizeForTest

    init {
        unregisterIsolationListener = sessionCoordinator.registerIsolationListener {
            clearSessionBrowseState()
        }

        otherCacheRepository?.let { cacheRepo ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                cacheRepo.clearGeneration.drop(1).collect {
                    clearRemoteOtherCacheMemoryState()
                }
            }
        }

        uiPreferencesRepository?.let { prefsRepo ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                prefsRepo.preferences.collect { prefs ->
                    _selectedArtistAlbumSortOrder.value = prefs.artistAlbumSortOrder
                    syncAndLocalCoordinator.applyPersistedSortMode(prefs.localDirectorySortOrder)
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
                            refreshSlot.cancelActive()
                            syncAndLocalCoordinator.cancelFullCatalogSyncJobs()
                            detailCoordinator.cancelDetailRefreshJobs()
                            _listenNowSections.value = ListenNowSectionsState()
                        },
                    )
                    if (server == null) {
                        _listenNowSections.value = ListenNowSectionsState()
                        syncAndLocalCoordinator.clearScanStatus()
                        _isRefreshing.value = false
                        return@collectLatest
                    }
                    when {
                        server.isLocalFolder -> {
                            quickPlayCoordinator.restoreRecentPlayedItemsForServer(server.id)
                            syncAndLocalCoordinator.activateLocalFolderSession(server, epoch)
                        }
                        server.isPlugin -> {
                            pluginCoordinator.launchPluginHomeRefresh(server, epoch)
                            val plState = pluginLibraryState.value.takeIf { it.serverId == server.id }
                            val authReady = (sourceRegistry?.capabilitiesFor(server.id) ?: plState?.capabilities)?.supportsUserAuth != true || plState?.isLoggedIn == true
                            if (authReady && server.supportsRemoteFullCatalogSync(sourceRegistry, plState?.capabilities))
                                syncAndLocalCoordinator.launchPluginCatalogSync(server, epoch, plState?.authRevision ?: 0L)
                        }
                        else -> {
                            quickPlayCoordinator.restoreRecentPlayedItemsForServer(server.id)
                            syncAndLocalCoordinator.launchOnlineHomeRefresh(server, epoch, force = false)
                            if (server.backgroundCatalogSyncEnabled) {
                                syncAndLocalCoordinator.launchFullCatalogSync(server, epoch)
                            }
                        }
                    }
                }
        }

        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            pluginLibraryState.map {
                Triple(it.serverId, it.authRevision, it.isLoggedIn to it.capabilities.supportsFullCatalogSync)
            }.distinctUntilChanged().drop(1).collect { (sid, authRev, flags) ->
                val (isLoggedIn, supportsSync) = flags
                if (sid != null && sid.isPluginId) {
                    detailCoordinator.onPluginAuthStateChanged(sid)
                    searchCoordinator.onPluginAuthStateChanged(sid)
                    val active = activeServer.value
                    val caps = pluginLibraryState.value.capabilities
                    if (active != null && active.id == sid && supportsSync && (!caps.supportsUserAuth || isLoggedIn)) {
                        syncAndLocalCoordinator.launchPluginCatalogSync(active, sessionCoordinator.currentEpoch(), authRev)
                    }
                }
            }
        }
        scope.launch {
            var knownServerIds: Set<ServerId>? = null
            serverRepository.servers.map { list -> list.mapTo(HashSet()) { it.id } }.distinctUntilChanged().collect { nextIds ->
                knownServerIds?.forEach { oldId -> if (oldId !in nextIds) quickPlayCoordinator.evictRecentlyPlayedServer(oldId) }
                knownServerIds = nextIds
            }
        }
        pluginCoordinator.startObservers()
        searchCoordinator.startObservers()
        syncAndLocalCoordinator.startObservers()
    }

    override fun onCleared() {
        unregisterIsolationListener?.invoke()
        unregisterIsolationListener = null
        localFolderLibraryManager.stopWatching()
        refreshSlot.cancelActive()
        searchCoordinator.cancelJobs()
        pluginCoordinator.cancelPluginLibraryJobs()
        syncAndLocalCoordinator.cancelFullCatalogSyncJobs()
        detailCoordinator.cancelDetailRefreshJobs()
        quickPlayCoordinator.cancelAll()
        super.onCleared()
    }

    private fun clearRemoteOtherCacheMemoryState() {
        val active = activeServer.value
        if (active == null || !active.isLocalFolder) {
            refreshSlot.cancelActive()
            _isRefreshing.value = false
            _listenNowSections.value = ListenNowSectionsState()
            active?.id?.let { libraryRepository.invalidateSearch(it) }
            if (active?.isPlugin == true) {
                pluginCoordinator.invalidateSWRTimestampsForActiveServer(active.id)
            }
        }
        detailCoordinator.clearAllCachesAndPagination()
    }

    private fun clearSessionBrowseState() {
        refreshSlot.cancelActive()
        searchCoordinator.resetSessionState()
        pluginCoordinator.resetSessionState()
        syncAndLocalCoordinator.resetSessionState()
        detailCoordinator.resetSessionState()
        quickPlayCoordinator.cancelForSessionSwitch()

        _isRefreshing.value = false
        _listenNowSections.value = ListenNowSectionsState()
        if (_selectedFavoritesCategory.value == FavoritesCategory.PODCASTS) {
            _selectedFavoritesCategory.value = FavoritesCategory.SONGS
        }
        _selectedGenre.value = null
        _mediaInfoSong.value = null
        _ratingSong.value = null
        _artistPickerTargets.value = persistentListOf()
    }

    // --- Sort, Category & Dialog Actions ---
    fun selectFavoritesCategory(category: FavoritesCategory) {
        _selectedFavoritesCategory.value = category
    }

    fun selectAlbumSortOrder(sortOrder: LibraryAlbumSortOrder) {
        val repo = uiPreferencesRepository
        if (repo != null) scope.launch { repo.setLibraryAlbumSortOrder(sortOrder) }
        else fallbackAlbumSortOrder.value = sortOrder
    }

    fun selectAlbumListType(type: AlbumListType) = selectAlbumSortOrder(type.toLibraryAlbumSortOrder())

    fun selectArtistAlbumSortOrder(sortOrder: ArtistAlbumSortOrder) {
        _selectedArtistAlbumSortOrder.value = sortOrder
        uiPreferencesRepository?.let { repo -> scope.launch { repo.setArtistAlbumSortOrder(sortOrder) } }
    }

    fun selectSongSortOrder(sortOrder: LibrarySongSortOrder) {
        _selectedSongSortOrder.value = sortOrder
        uiPreferencesRepository?.let { repo -> scope.launch { repo.setLibrarySongSortOrder(sortOrder) } }
    }

    suspend fun findSongIndexOffsetForInitial(initial: String): Int? {
        val serverId = activeServer.value?.id ?: return null
        return libraryRepository.findSongIndexOffsetForInitial(serverId, _selectedSongSortOrder.value, initial)
    }

    fun selectGenre(genre: String) {
        _selectedGenre.value = genre
    }

    fun showMediaInfo(song: Song) {
        _mediaInfoSong.value = song
    }

    fun dismissMediaInfo() {
        _mediaInfoSong.value = null
    }

    fun requestRateSong(song: Song) {
        if (!canRateSong(song)) {
            mutationCoordinator.emitUnsupportedRatingNotice()
            return
        }
        _ratingSong.value = song
    }

    fun dismissRateSong() {
        _ratingSong.value = null
    }

    fun canRateSong(song: Song): Boolean = mutationCoordinator.canRateSong(song)

    fun setSongRating(song: Song, rating: Int) = mutationCoordinator.setSongRating(song, rating)

    fun showArtistPicker(artists: ImmutableList<ArtistRef>) { _artistPickerTargets.value = artists }
    fun dismissArtistPicker() { _artistPickerTargets.value = persistentListOf() }

    // --- Search Delegation ---
    fun updateSearchQuery(query: String) = searchCoordinator.updateSearchQuery(query)
    fun selectPluginSearchType(type: PluginSearchType) = searchCoordinator.selectPluginSearchType(type)
    fun selectPluginCustomSearchTab(tabId: String) = searchCoordinator.selectPluginCustomSearchTab(tabId)
    fun loadMorePluginSearch() = searchCoordinator.loadMorePluginSearch()
    fun refreshSearch() = searchCoordinator.refreshSearch()
    fun ensureGenreCovers(genres: List<String>) = searchCoordinator.ensureGenreCovers(genres)

    // --- Detail Route Delegation ---
    fun observeAlbumRouteState(serverId: ServerId, albumId: String): StateFlow<RouteScopedDetailState<Album, AlbumWithSongs>> =
        detailCoordinator.observeAlbumRouteState(serverId, albumId)

    fun observeArtistRouteState(serverId: ServerId, artistId: String): StateFlow<RouteScopedDetailState<Artist, ArtistWithAlbums>> =
        detailCoordinator.observeArtistRouteState(serverId, artistId)

    fun observeArtistExtras(serverId: ServerId, artistId: String): StateFlow<ArtistExtrasState> =
        detailCoordinator.observeArtistExtras(serverId, artistId)

    fun observeArtistAppearsOnAlbums(serverId: ServerId, artistId: String): Flow<ImmutableList<Album>> =
        detailCoordinator.observeArtistAppearsOnAlbums(serverId, artistId)

    fun ensureArtistExtrasLoaded(
        serverId: ServerId, artistId: String, artistName: String?, artistSeed: Artist? = null, force: Boolean = false,
    ) = detailCoordinator.ensureArtistExtrasLoaded(serverId, artistId, artistName, artistSeed, force)

    fun observePluginArtistSections(serverId: ServerId, artistId: String): StateFlow<PluginArtistSectionsLoadState> =
        detailCoordinator.observePluginArtistSections(serverId, artistId)

    fun ensurePluginArtistSectionsLoaded(serverId: ServerId, artist: Artist, force: Boolean = false) =
        detailCoordinator.ensurePluginArtistSectionsLoaded(serverId, artist, force)

    fun loadMorePluginArtistSection(serverId: ServerId, artist: Artist, sectionId: String) =
        detailCoordinator.loadMorePluginArtistSection(serverId, artist, sectionId)

    fun retryPluginArtistSection(serverId: ServerId, artist: Artist, sectionId: String) =
        detailCoordinator.retryPluginArtistSection(serverId, artist, sectionId)

    fun observePlaylistRouteState(serverId: ServerId, playlistId: String): StateFlow<RouteScopedDetailState<Playlist, PlaylistWithSongs>> =
        detailCoordinator.observePlaylistRouteState(serverId, playlistId)

    fun observePodcastRouteState(serverId: ServerId, podcastId: String): StateFlow<RouteScopedDetailState<Podcast, PluginPodcastDetail>> =
        detailCoordinator.observePodcastRouteState(serverId, podcastId)

    fun observePluginArtistPaginationState(serverId: ServerId, artistId: String): StateFlow<PluginArtistPaginationState> =
        detailCoordinator.observePluginArtistPaginationState(serverId, artistId)

    fun observePluginPlaylistPaginationState(serverId: ServerId, playlistId: String): StateFlow<PluginTrackListPaginationState> =
        detailCoordinator.observePluginPlaylistPaginationState(serverId, playlistId)

    fun observePluginAlbumPaginationState(serverId: ServerId, albumId: String): StateFlow<PluginTrackListPaginationState> =
        detailCoordinator.observePluginAlbumPaginationState(serverId, albumId)

    fun observePluginPodcastPaginationState(serverId: ServerId, podcastId: String): StateFlow<PluginTrackListPaginationState> =
        detailCoordinator.observePluginPodcastPaginationState(serverId, podcastId)

    fun observePodcastSortOrder(serverId: ServerId, podcastId: String): StateFlow<PodcastEpisodeSortOrder> =
        detailCoordinator.observePodcastSortOrder(serverId, podcastId)

    fun loadMorePluginArtistAlbums(serverId: ServerId, artistId: String) =
        detailCoordinator.loadMorePluginArtistAlbums(serverId, artistId)

    fun loadMorePluginArtistSongs(serverId: ServerId, artistId: String) =
        detailCoordinator.loadMorePluginArtistSongs(serverId, artistId)

    fun loadMorePluginPlaylistSongs(playlist: Playlist) =
        detailCoordinator.loadMorePluginPlaylistSongs(playlist.serverId, playlist.id)

    fun loadMorePluginPlaylistSongs(serverId: ServerId, playlistId: String) =
        detailCoordinator.loadMorePluginPlaylistSongs(serverId, playlistId)

    fun loadMorePluginAlbumSongs(album: Album) =
        detailCoordinator.loadMorePluginAlbumSongs(album.serverId, album.id)

    fun loadMorePluginAlbumSongs(serverId: ServerId, albumId: String) =
        detailCoordinator.loadMorePluginAlbumSongs(serverId, albumId)

    fun loadMorePluginPodcastEpisodes(serverId: ServerId, podcastId: String) =
        detailCoordinator.loadMorePluginPodcastEpisodes(serverId, podcastId)

    fun openAlbum(album: Album) = detailCoordinator.openAlbum(album)
    fun openAlbumById(serverId: ServerId, albumId: String) = detailCoordinator.prepareAlbumById(serverId, albumId, null)
    fun prepareAlbumById(serverId: ServerId, albumId: String, fallbackSummary: Album? = null) =
        detailCoordinator.prepareAlbumById(serverId, albumId, fallbackSummary)
    fun ensureAlbumPrepared(serverId: ServerId, albumId: String, fallbackSummary: Album? = null) =
        detailCoordinator.ensureAlbumPrepared(serverId, albumId, fallbackSummary)
    fun refreshAlbumRoute(serverId: ServerId, albumId: String) = detailCoordinator.refreshAlbumRoute(serverId, albumId)

    fun openArtist(artist: Artist) = detailCoordinator.openArtist(artist)
    fun openArtistByRef(serverId: ServerId, artistRef: ArtistRef) = detailCoordinator.prepareArtistByRef(serverId, artistRef)
    fun prepareArtistByRef(serverId: ServerId, artistRef: ArtistRef) = detailCoordinator.prepareArtistByRef(serverId, artistRef)
    fun ensureArtistPrepared(serverId: ServerId, artistRef: ArtistRef) = detailCoordinator.ensureArtistPrepared(serverId, artistRef)
    fun refreshArtistRoute(serverId: ServerId, artistId: String) = detailCoordinator.refreshArtistRoute(serverId, artistId)

    fun openPlaylist(playlist: Playlist) = detailCoordinator.openPlaylist(playlist)
    fun ensurePlaylistPrepared(serverId: ServerId, playlistId: String) = detailCoordinator.ensurePlaylistPrepared(serverId, playlistId)
    fun refreshPlaylistRoute(serverId: ServerId, playlistId: String) = detailCoordinator.refreshPlaylistRoute(serverId, playlistId)

    fun openPodcast(podcast: Podcast) = detailCoordinator.openPodcast(podcast)
    fun openPodcastById(serverId: ServerId, podcastId: String, fallbackPodcast: Podcast? = null) =
        detailCoordinator.preparePodcastById(serverId, podcastId, fallbackPodcast)
    fun preparePodcastById(serverId: ServerId, podcastId: String, fallbackPodcast: Podcast? = null) =
        detailCoordinator.preparePodcastById(serverId, podcastId, fallbackPodcast)
    fun ensurePodcastPrepared(serverId: ServerId, podcastId: String, fallbackPodcast: Podcast? = null) =
        detailCoordinator.ensurePodcastPrepared(serverId, podcastId, fallbackPodcast)
    fun refreshPodcastRoute(serverId: ServerId, podcastId: String) = detailCoordinator.refreshPodcastRoute(serverId, podcastId)
    fun setPodcastSortOrder(serverId: ServerId, podcastId: String, sortOrder: PodcastEpisodeSortOrder) =
        detailCoordinator.setPodcastSortOrder(serverId, podcastId, sortOrder)

    internal suspend fun awaitPendingDetailRefreshes() = detailCoordinator.awaitPendingDetailRefreshes()
    internal suspend fun awaitActiveHomeRefresh() = refreshSlot.awaitActive()

    // --- Playback & QuickPlay Delegation ---
    fun playAlbum(album: Album, songs: List<Song>, startIndex: Int = 0, shuffle: Boolean = false) =
        quickPlayCoordinator.playAlbum(album, songs, startIndex, shuffle)
    fun playAlbumByFetch(album: Album, mode: AlbumQuickPlayMode = AlbumQuickPlayMode.PLAY_NOW) =
        quickPlayCoordinator.playAlbumByFetch(album, mode)
    fun playPlaylist(playlist: Playlist, songs: List<Song>, startIndex: Int = 0, shuffle: Boolean = false) =
        quickPlayCoordinator.playPlaylist(playlist, songs, startIndex, shuffle)
    fun playPlaylistByFetch(playlist: Playlist, shuffle: Boolean = false) =
        quickPlayCoordinator.playPlaylistByFetch(playlist, if (shuffle) PlaylistQuickPlayMode.SHUFFLE else PlaylistQuickPlayMode.PLAY_NOW)
    fun playPlaylistNextByFetch(playlist: Playlist) =
        quickPlayCoordinator.playPlaylistByFetch(playlist, PlaylistQuickPlayMode.PLAY_NEXT)
    fun playPlaylistLaterByFetch(playlist: Playlist) =
        quickPlayCoordinator.playPlaylistByFetch(playlist, PlaylistQuickPlayMode.PLAY_LATER)
    fun playPlaylistByFetch(playlist: Playlist, mode: PlaylistQuickPlayMode) =
        quickPlayCoordinator.playPlaylistByFetch(playlist, mode)
    suspend fun shuffleFavoriteSongs(serverId: ServerId): Boolean = quickPlayCoordinator.shuffleFavoriteSongs(serverId)
    fun playPluginLikedSongs(songs: List<Song>, startIndex: Int = 0, shuffle: Boolean = false) =
        quickPlayCoordinator.playPluginLikedSongs(songs, startIndex, shuffle)
    fun playSongs(songs: List<Song>, startIndex: Int = 0, sourceContext: QueueSourceContext? = null, shuffle: Boolean = false) =
        quickPlayCoordinator.playSongs(songs, startIndex, sourceContext, shuffle)
    fun playSongWithContinuation(song: Song, entryPoint: String = "search") =
        quickPlayCoordinator.playSongWithContinuation(song, entryPoint)
    fun shuffleArtistAlbums(artist: Artist, albums: List<Album>, pluginSongs: List<Song> = emptyList()) =
        quickPlayCoordinator.shuffleArtistAlbums(artist, albums, pluginSongs)
    fun playArtistRadio(artist: Artist, toastController: WeiloToastController? = AppToastBridge.current) =
        quickPlayCoordinator.playArtistRadio(artist, toastController)
    internal suspend fun awaitPendingPlayFetches() = quickPlayCoordinator.awaitPendingPlayFetches()
    fun playPodcastEpisodes(podcast: Podcast, episodes: List<Song>, startIndex: Int = 0) =
        quickPlayCoordinator.playPodcastEpisodes(podcast, episodes, startIndex)
    fun playPodcastEpisode(episode: Song, fallbackPodcast: Podcast? = null) =
        quickPlayCoordinator.playPodcastEpisode(episode, fallbackPodcast)
    fun playPodcastLatestByFetch(podcast: Podcast) = quickPlayCoordinator.playPodcastLatestByFetch(podcast)
    fun playSingleSongOnly(song: Song) = quickPlayCoordinator.playSingleSongOnly(song)
    fun playNext(song: Song) = quickPlayCoordinator.playNext(song)
    fun playLater(song: Song) = quickPlayCoordinator.playLater(song)
    fun playAlbumNext(songs: List<Song>) = quickPlayCoordinator.playAlbumNext(songs)
    fun playAlbumLater(songs: List<Song>) = quickPlayCoordinator.playAlbumLater(songs)

    fun togglePlayPause() = playbackController.togglePlayPause()
    fun skipToNext() = playbackController.skipToNext()
    fun skipToPrevious() = playbackController.skipToPrevious()
    fun seekTo(positionMs: Long) = playbackController.seekTo(positionMs)
    fun seekBy(deltaMs: Long) = playbackController.seekBy(deltaMs)
    fun toggleShuffle() = playbackController.toggleShuffle()
    fun cycleRepeatMode() = playbackController.cycleRepeatMode()
    fun toggleAutoplay() = playbackController.toggleAutoplay()
    fun skipToQueueIndex(index: Int) = playbackController.skipToQueueIndex(index)
    fun removeQueueItem(queueItemId: String) = playbackController.removeQueueItem(queueItemId)
    fun moveQueueItem(fromIndex: Int, toIndex: Int) = playbackController.moveQueueItem(fromIndex, toIndex)
    fun clearPlaybackError() = playbackController.clearError()
    fun retryPlayback() = playbackController.retryCurrentPlayback()

    // --- Mutation Delegation ---
    fun toggleFavoriteCurrent() = mutationCoordinator.toggleFavoriteCurrent()
    fun toggleFavorite(song: Song) = mutationCoordinator.toggleFavorite(song)
    fun toggleFavoriteAlbum(album: Album) = mutationCoordinator.toggleFavoriteAlbum(album)
    fun toggleFavoriteArtist(artist: Artist) = mutationCoordinator.toggleFavoriteArtist(artist)
    fun toggleSubscribePluginPlaylist(playlist: Playlist) = mutationCoordinator.toggleSubscribePluginPlaylist(playlist)
    fun deletePluginPlaylist(playlist: Playlist) = mutationCoordinator.deletePluginPlaylist(playlist)

    fun shareSong(context: Context, song: Song, toastController: WeiloToastController? = AppToastBridge.current) {
        val coordinator = shareMediaCoordinator ?: return Unit.also { ShareMediaHelper.shareSong(context, song) }
        scope.launch { coordinator.shareSong(context, song, playbackState.value.offlineMode, toastController) }
    }

    fun shareAlbum(context: Context, album: Album, toastController: WeiloToastController? = AppToastBridge.current) {
        val coordinator = shareMediaCoordinator ?: return Unit.also { ShareMediaHelper.shareAlbum(context, album) }
        scope.launch { coordinator.shareAlbum(context, album, playbackState.value.offlineMode, toastController) }
    }

    fun sharePlaylist(context: Context, playlist: Playlist, toastController: WeiloToastController? = AppToastBridge.current) {
        val coordinator = shareMediaCoordinator ?: return Unit.also { ShareMediaHelper.sharePlaylist(context, playlist) }
        scope.launch { coordinator.sharePlaylist(context, playlist, playbackState.value.offlineMode, toastController) }
    }

    fun shareArtist(
        context: Context, artist: Artist, externalUrl: String? = null, toastController: WeiloToastController? = AppToastBridge.current,
    ) {
        val coordinator = shareMediaCoordinator ?: return Unit.also { ShareMediaHelper.shareArtist(context, artist) }
        scope.launch { coordinator.shareArtist(context, artist, playbackState.value.offlineMode, externalUrl, toastController) }
    }
    fun renamePluginPlaylist(playlist: Playlist, newTitle: String) = mutationCoordinator.renamePluginPlaylist(playlist, newTitle)
    fun reorderPluginPlaylistTrack(playlist: Playlist, fromIndex: Int, toIndex: Int) =
        mutationCoordinator.reorderPluginPlaylistTrack(playlist, fromIndex, toIndex)
    internal fun onPluginPlaylistCreated(playlist: Playlist) = mutationCoordinator.onPluginPlaylistCreated(playlist)
    internal fun onPluginPlaylistTracksMutated(
        serverId: ServerId,
        playlistId: String,
        removedSongId: String? = null,
        removedSongIds: Set<String> = emptySet(),
    ) = mutationCoordinator.onPluginPlaylistTracksMutated(
        serverId = serverId,
        playlistId = playlistId,
        removedSongId = removedSongId,
        removedSongIds = removedSongIds,
    )
    internal fun cachedPluginPlaylistSongsSnapshot(serverId: ServerId, playlistId: String): Pair<List<Song>, Boolean>? {
        val key = DetailRouteKey(serverId = serverId, entityId = playlistId)
        val detail = detailCoordinator.playlistDetailCache.snapshot(key, PlaylistWithSongs::playlist).detail ?: return null
        val pagination = detailCoordinator.playlistPaginationSnapshot(key)
        val isComplete = pagination?.songsIsEnd ?: (detail.songs.size >= detail.playlist.songCount)
        return detail.songs to isComplete
    }
    fun checkPluginPlaylistSaved(serverId: ServerId, playlistId: String) =
        mutationCoordinator.checkPluginPlaylistSaved(serverId, playlistId)
    fun checkPluginPodcastSubscribed(podcast: Podcast) = mutationCoordinator.checkPluginPodcastSubscribed(podcast)
    fun toggleSubscribePluginPodcast(podcast: Podcast) = mutationCoordinator.toggleSubscribePluginPodcast(podcast)

    // --- Plugin Library & Sync/Local Delegation ---
    fun refreshActiveLibrary() {
        val server = activeServer.value ?: return
        val epoch = sessionCoordinator.currentEpoch()
        when {
            server.isLocalFolder -> syncAndLocalCoordinator.launchLocalScan(server, epoch)
            server.isPlugin -> {
                pluginCoordinator.launchPluginHomeRefresh(server, epoch, force = true)
                if (pluginLibraryState.value.isLoggedIn) {
                    pluginCoordinator.launchPluginHomeAccountData(server.id, epoch, force = true)
                }
                if (activeSupportsFullCatalogSync.value) {
                    syncAndLocalCoordinator.launchPluginCatalogSync(server, epoch, pluginLibraryState.value.authRevision, forceMetadata = true)
                }
            }
            else -> syncAndLocalCoordinator.launchOnlineHomeRefresh(server, epoch, force = true)
        }
    }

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
            sections.randomAlbums.isNotEmpty() ||
            sections.randomSongs.isNotEmpty() ||
            sections.randomArtists.isNotEmpty() ||
            sections.artistRadioSeeds.isNotEmpty()
        if (!hasAny) {
            if (server.isPlugin) pluginCoordinator.launchPluginHomeRefresh(server, sessionCoordinator.currentEpoch(), force = false)
            else syncAndLocalCoordinator.launchOnlineHomeRefresh(server, sessionCoordinator.currentEpoch(), force = false)
        }
    }

    fun refreshPluginDailyRecommendations() = pluginCoordinator.refreshPluginDailyRecommendations()
    fun ensurePluginLibraryRootLoaded(force: Boolean = false) = pluginCoordinator.ensurePluginLibraryRootLoaded(force)
    fun ensurePluginPlaylistsLoaded(force: Boolean = false) = pluginCoordinator.ensurePluginPlaylistsLoaded(force)
    fun loadMorePluginPlaylists() = pluginCoordinator.loadMorePluginPlaylists()
    fun ensurePluginSavedAlbumsLoaded(force: Boolean = false) = pluginCoordinator.ensurePluginSavedAlbumsLoaded(force)
    fun loadMorePluginSavedAlbums() = pluginCoordinator.loadMorePluginSavedAlbums()
    fun ensurePluginFollowedArtistsLoaded(force: Boolean = false) = pluginCoordinator.ensurePluginFollowedArtistsLoaded(force)
    fun loadMorePluginFollowedArtists() = pluginCoordinator.loadMorePluginFollowedArtists()
    fun ensurePluginLikedSongsLoaded(force: Boolean = false) = pluginCoordinator.ensurePluginLikedSongsLoaded(force)
    fun loadMorePluginLikedSongs() = pluginCoordinator.loadMorePluginLikedSongs()
    fun ensurePluginSubscribedPodcastsLoaded(force: Boolean = false) = pluginCoordinator.ensurePluginSubscribedPodcastsLoaded(force)
    fun loadMorePluginSubscribedPodcasts() = pluginCoordinator.loadMorePluginSubscribedPodcasts()
    fun ensurePluginRecommendPodcastsLoaded(force: Boolean = false) = pluginCoordinator.ensurePluginRecommendPodcastsLoaded(force)
    fun loadMorePluginRecommendPodcasts() = pluginCoordinator.loadMorePluginRecommendPodcasts()
    fun ensurePluginCustomSectionLoaded(section: PluginLibrarySectionSpec, force: Boolean = false) =
        pluginCoordinator.ensurePluginCustomSectionLoaded(section, force)
    fun loadMorePluginCustomSection(section: PluginLibrarySectionSpec) =
        pluginCoordinator.loadMorePluginCustomSection(section)

    fun ensureStarredFresh(force: Boolean = false) = syncAndLocalCoordinator.ensureStarredFresh(force)
    fun refreshAllSongs(force: Boolean = false) = syncAndLocalCoordinator.refreshAllSongs(force)
    fun onAppForegrounded() = syncAndLocalCoordinator.onAppForegrounded()
    fun rescanActiveLocalFolder(mode: com.amplayer.navidrome.local.LocalScanMode = com.amplayer.navidrome.local.LocalScanMode.INCREMENTAL) = syncAndLocalCoordinator.rescanActiveLocalFolder(mode)
    fun rescanLocalFolder(server: ServerConfig, mode: com.amplayer.navidrome.local.LocalScanMode = com.amplayer.navidrome.local.LocalScanMode.INCREMENTAL) = syncAndLocalCoordinator.rescanLocalFolder(server, mode)
    fun rebuildActiveServerCatalogIndex() = syncAndLocalCoordinator.rebuildActiveServerCatalogIndex()
    internal fun observeLocalDirectoryListingFor(
        serverId: ServerId,
        location: LocalFolderNavLocation,
    ): StateFlow<LocalDirectoryListing> =
        syncAndLocalCoordinator.observeLocalDirectoryListingFor(serverId, location)
    internal fun selectLocalFolderLocation(location: LocalFolderNavLocation) = syncAndLocalCoordinator.selectLocalFolderLocation(location)
    internal fun navigateLocalFolderUp(): Boolean = syncAndLocalCoordinator.navigateLocalFolderUp()
    internal fun setLocalDirectorySortMode(mode: LocalDirectorySortOrder) = syncAndLocalCoordinator.setLocalDirectorySortMode(mode)
    fun updateLocalTechFilter(filter: LibraryTechFilter) = syncAndLocalCoordinator.updateLocalTechFilter(filter)
    fun locateCurrentPlayingInLocalFolders(
        onLocated: ((LocalFolderNavLocation) -> Unit)? = null,
    ) = syncAndLocalCoordinator.locateCurrentPlayingInLocalFolders(onLocated)
    fun playLocalDirectory(
        includeSubdirectories: Boolean,
        shuffle: Boolean = false,
        location: LocalFolderNavLocation? = null,
    ) = syncAndLocalCoordinator.playLocalDirectory(includeSubdirectories, shuffle, location)

    companion object {
        const val HOME_SECTION_PAGE_SIZE: Int = ListenNowLoader.HOME_SECTION_PAGE_SIZE
        const val HOME_HERO_LIMIT: Int = ListenNowLoader.HOME_HERO_LIMIT
        internal const val FULL_CATALOG_SYNC_STARTUP_DELAY_MS: Long = 2_000L

        internal fun mergeStage1ListenNow(
            current: ListenNowSectionsState,
            newest: ImmutableList<Album>,
            recent: ImmutableList<Album>,
        ): ListenNowSectionsState = ListenNowLoader.mergeStage1(current = current, newest = newest, recent = recent)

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

        internal fun shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
            previous: PluginSessionAuthKey?, next: PluginSessionAuthKey,
        ): Boolean = PluginContentRefreshPolicy.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(previous, next)
    }
}
