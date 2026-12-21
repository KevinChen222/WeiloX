package com.amplayer.navidrome.ui.library

import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryDirectorySection
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.sync.PodcastResumeCheckpoint
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginCustomSectionPage
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.local.LocalFolderScanSummary
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.FavoritesCategory
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.LocalFolderSessionBridge
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BrowseNavigator
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginCustomLibrarySectionState
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.PluginPaginatedSlice
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryStarredProjectionAndRoutingTest {

    private val subsonicServerId = ServerId("srv-starred")
    private val pluginServerId = ServerId("plugin:starred-demo")

    private val subsonicServer = ServerConfig(
        id = subsonicServerId,
        name = "NAS",
        primaryUrl = "https://nas.example.invalid",
        username = "alice",
        kind = ServerKind.SUBSONIC,
        isActive = true,
    )

    private val pluginServer = ServerConfig(
        id = pluginServerId,
        name = "Plugin Source",
        primaryUrl = "plugin://starred-demo",
        kind = ServerKind.PLUGIN,
        isActive = true,
    )

    private fun song(id: String, serverId: ServerId = subsonicServerId, starred: Boolean = false) = Song(
        id = id,
        serverId = serverId,
        title = "Song $id",
        displayArtist = "Artist",
        albumId = "al-$id",
        albumTitle = "Album",
        isStarred = starred,
    )

    private fun album(id: String, serverId: ServerId = subsonicServerId) = Album(
        id = id,
        serverId = serverId,
        title = "Album $id",
        displayArtist = "Artist",
    )

    private fun artist(id: String, serverId: ServerId = subsonicServerId) = Artist(
        id = id,
        serverId = serverId,
        name = "Artist $id",
    )

    private fun podcast(id: String, subscribed: Boolean = false) = Podcast(
        id = id,
        serverId = pluginServerId,
        title = "Podcast $id",
        host = "Host",
        episodeCount = 10,
        subscribed = subscribed,
    )

    private fun customSection(id: String, showInFavorites: Boolean = true) = PluginLibrarySectionSpec(
        id = id,
        title = "Section $id",
        itemType = PluginItemType.SONG,
        showInFavorites = showInFavorites,
    )

    @Test
    fun nonPluginSourceExposesZeroPluginStateAndNeverFiresPluginRequests() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var pluginCallCount = 0
            val forbiddingPluginRegistry = object : SourceRegistry {
                override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(persistentListOf())
                override fun getSource(serverId: ServerId): MusicSource? {
                    pluginCallCount += 1
                    throw AssertionError("Non-plugin starred flow must never resolve plugin source $serverId")
                }
                override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
            }
            var starredRefreshCalls = 0
            val repo = MinimalStarredLibraryRepository(
                onReconcileStarred = { starredRefreshCalls += 1 },
            )
            val vm = createBrowseViewModel(
                scope = scope,
                activeServer = subsonicServer,
                libraryRepo = repo,
                sourceRegistry = forbiddingPluginRegistry,
            )
            val nav = AppShellNavigationState(uptimeMsProvider = { 1_000L }, eventLogger = { _, _ -> })
            val navigator = BrowseNavigator(vm, nav)

            val starred = StarredItems(
                songs = persistentListOf(song("s1", starred = true)),
                albums = persistentListOf(album("a1")),
                artists = persistentListOf(artist("ar1")),
            )
            val content = projectNonPluginStarredContent(
                starred = starred,
                selectedCategory = FavoritesCategory.PODCASTS,
                currentPlayingSongId = "s1",
                isPlaying = true,
            )
            val actions = bindNonPluginStarredActions(
                libraryBrowseViewModel = vm,
                navigator = navigator,
                onOpenAlbumWithAnchor = { _, _ -> },
            )

            assertEquals(listOf("s1"), content.songs.map { it.id })
            assertEquals(listOf("a1"), content.albums.map { it.id })
            assertEquals(listOf("ar1"), content.artists.map { it.id })
            assertEquals("s1", content.currentPlayingSongId)
            assertTrue(content.isPlaying)

            assertEquals(
                listOf(FavoritesCategory.SONGS, FavoritesCategory.ALBUMS, FavoritesCategory.ARTISTS),
                resolveVisibleStarredCategories(showPodcastsTab = false),
            )
            assertEquals(
                FavoritesCategory.SONGS,
                resolveEffectiveStarredCategory(FavoritesCategory.PODCASTS, showPodcastsTab = false),
            )

            // Non-plugin passes pluginState = null -> pagination is strictly disabled everywhere.
            for (cat in FavoritesCategory.entries) {
                val spec = resolveStarredPaginationSpec(
                    pluginState = null,
                    effectiveCategory = cat,
                    activeCustomSection = null,
                )
                assertEquals(StarredLoadMoreTarget.NONE, spec.target)
                assertFalse(spec.canLoadMore)
                assertFalse(spec.shouldTrigger(lastVisibleIndex = 10, totalItemsCount = 10))
            }

            actions.onEnsureFresh()
            actions.onSelectCategory(FavoritesCategory.ALBUMS)
            actions.onOpenAlbum(album("a1"))
            assertEquals(FavoritesCategory.ALBUMS, vm.selectedFavoritesCategory.value)
            assertEquals(BrowseRoute.AlbumDetail(subsonicServerId, "a1"), nav.currentRoute)
            assertEquals(0, pluginCallCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun pluginLoggedOutAndMissingCapabilitiesGateSignInPromptPodcastTabAndAuthRefreshScope() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val favSec1 = customSection("fav_picks", showInFavorites = true)
            val nonFavSec = customSection("library_only", showInFavorites = false)

            // 1. Logged-out plugin with user auth enabled -> shows sign-in prompt, blocks pagination & mutations.
            val loggedOutLib = PluginLibraryState(
                serverId = pluginServerId,
                isLoggedIn = false,
                supportsUserAuth = true,
                capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                    supportsPodcasts = false,
                    supportsUserSubscribedPodcasts = false,
                    supportsRecommendPodcasts = false,
                    supportsCollectionSaveMutation = true,
                ),
                librarySections = persistentListOf(favSec1, nonFavSec),
                likedSongsPage = 1,
                likedSongsEnd = false,
            )
            val loggedOutState = projectStarredPluginState(
                scopedPluginLibrary = loggedOutLib,
                overlaidCustomSectionStates = overlayPluginCustomSectionsWithLikedIds(loggedOutLib),
            )
            assertTrue(loggedOutState.showSignInPrompt)
            assertFalse(loggedOutState.showPodcastsTab)
            assertEquals(listOf("fav_picks"), loggedOutState.favoriteCustomSections.map { it.id })
            assertEquals(
                StarredLoadMoreTarget.NONE,
                resolveStarredPaginationSpec(loggedOutState, FavoritesCategory.SONGS, null).target,
            )
            assertEquals(
                StarredLoadMoreTarget.NONE,
                resolveStarredPaginationSpec(loggedOutState, FavoritesCategory.SONGS, favSec1).target,
            )

            // 2. Logged-in plugin missing podcast & collection-save capabilities -> hides Podcasts tab and blocks toggle.
            val noCapLib = loggedOutLib.copy(
                isLoggedIn = true,
                capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                    supportsPodcasts = false,
                    supportsUserSubscribedPodcasts = false,
                    supportsRecommendPodcasts = false,
                    supportsCollectionSaveMutation = false,
                ),
            )
            val noCapState = projectStarredPluginState(
                scopedPluginLibrary = noCapLib,
                overlaidCustomSectionStates = overlayPluginCustomSectionsWithLikedIds(noCapLib),
            )
            assertFalse(noCapState.showSignInPrompt)
            assertFalse(noCapState.showPodcastsTab)
            assertEquals(
                FavoritesCategory.SONGS,
                resolveEffectiveStarredCategory(FavoritesCategory.PODCASTS, noCapState.showPodcastsTab),
            )

            val vm = createBrowseViewModel(scope, pluginServer, MinimalStarredLibraryRepository())
            val nav = AppShellNavigationState(uptimeMsProvider = { 1_000L }, eventLogger = { _, _ -> })
            val navigator = BrowseNavigator(vm, nav)
            val openedTabs = mutableListOf<Pair<PluginAuthTab?, ServerId>>()
            var authChangedCallback: (() -> Unit)? = null

            val pluginActions = bindStarredPluginActions(
                serverId = pluginServerId,
                scopedPluginLibrary = noCapLib,
                libraryBrowseViewModel = vm,
                navigator = navigator,
                onOpenPluginAuth = { openedTabs += null to pluginServerId },
                openPluginAuthSheet = { tab, srvId, onAuthChanged ->
                    openedTabs += tab to srvId
                    authChangedCallback = onAuthChanged
                },
            )
            assertFalse(pluginActions.canToggleSubscribePodcast(podcast("pod-1")))

            pluginActions.onOpenPluginAuthWithTab?.invoke(PluginAuthTab.VARIABLES)
            pluginActions.onOpenPluginAuthWithTab?.invoke(PluginAuthTab.QR)
            assertEquals(
                listOf(
                    PluginAuthTab.VARIABLES to pluginServerId,
                    PluginAuthTab.QR to pluginServerId,
                ),
                openedTabs,
            )
            // Invoking post-auth refresh callback executes cleanly without throwing.
            authChangedCallback?.invoke()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun paginationBlocksLoadMoreWhileLoadingTerminatesOnDuplicatePageAndPropagatesErrors() {
        val sec = customSection("fav_custom")

        // Active page 1 slices with more pages available -> exact thresholds per category.
        val page1Songs = PluginPaginatedSlice<Song>().mergePage(
            pageNumber = 1,
            incoming = (1..20).map { song("s$it", pluginServerId) },
            incomingIsEnd = false,
            keySelector = Song::id,
        )
        val page1Albums = PluginPaginatedSlice<Album>().mergePage(
            pageNumber = 1,
            incoming = (1..8).map { album("a$it", pluginServerId) },
            incomingIsEnd = false,
            keySelector = Album::id,
        )
        val page1Artists = PluginPaginatedSlice<Artist>().mergePage(
            pageNumber = 1,
            incoming = (1..10).map { artist("ar$it", pluginServerId) },
            incomingIsEnd = false,
            keySelector = Artist::id,
        )
        val page1Podcasts = PluginPaginatedSlice<Podcast>().mergePage(
            pageNumber = 1,
            incoming = (1..6).map { podcast("p$it", subscribed = true) },
            incomingIsEnd = false,
            keySelector = Podcast::id,
        )
        val page1Custom = PluginCustomLibrarySectionState().merge(
            itemType = PluginItemType.SONG,
            pageResult = PluginCustomSectionPage(
                songs = persistentListOf(song("cs1", pluginServerId)),
                page = 1,
                isEnd = false,
            ),
        )

        val readyState = StarredPluginState(
            isLoggedIn = true,
            showSignInPrompt = false,
            supportsPodcasts = true,
            songsSlice = page1Songs,
            albumsSlice = page1Albums,
            artistsSlice = page1Artists,
            podcastsSlice = page1Podcasts,
            favoriteCustomSections = persistentListOf(sec),
            customSectionStates = persistentMapOf(sec.id to page1Custom),
        )

        val songsSpec = resolveStarredPaginationSpec(readyState, FavoritesCategory.SONGS, null)
        assertEquals(StarredPaginationSpec(StarredLoadMoreTarget.SONGS, threshold = 12), songsSpec)
        assertFalse(songsSpec.shouldTrigger(lastVisibleIndex = 7, totalItemsCount = 20))
        assertTrue(songsSpec.shouldTrigger(lastVisibleIndex = 8, totalItemsCount = 20))

        val albumsSpec = resolveStarredPaginationSpec(readyState, FavoritesCategory.ALBUMS, null)
        assertEquals(StarredPaginationSpec(StarredLoadMoreTarget.ALBUMS, threshold = 4), albumsSpec)
        assertFalse(albumsSpec.shouldTrigger(lastVisibleIndex = 3, totalItemsCount = 8))
        assertTrue(albumsSpec.shouldTrigger(lastVisibleIndex = 4, totalItemsCount = 8))

        val artistsSpec = resolveStarredPaginationSpec(readyState, FavoritesCategory.ARTISTS, null)
        assertEquals(StarredPaginationSpec(StarredLoadMoreTarget.ARTISTS, threshold = 6), artistsSpec)

        val podcastsSpec = resolveStarredPaginationSpec(readyState, FavoritesCategory.PODCASTS, null)
        assertEquals(StarredPaginationSpec(StarredLoadMoreTarget.PODCASTS, threshold = 4), podcastsSpec)

        val customSpec = resolveStarredPaginationSpec(readyState, FavoritesCategory.SONGS, sec)
        assertEquals(StarredPaginationSpec(StarredLoadMoreTarget.CUSTOM_SECTION, threshold = 6), customSpec)

        // While already loading, scrolling to bottom MUST NOT trigger duplicate loadMore.
        val loadingState = readyState.copy(
            songsSlice = page1Songs.withLoading(),
            albumsSlice = page1Albums.withLoading(),
            artistsSlice = page1Artists.withLoading(),
            podcastsSlice = page1Podcasts.withLoading(),
            customSectionStates = persistentMapOf(sec.id to page1Custom.copy(isLoading = true)),
        )
        assertEquals(StarredLoadMoreTarget.NONE, resolveStarredPaginationSpec(loadingState, FavoritesCategory.SONGS, null).target)
        assertEquals(StarredLoadMoreTarget.NONE, resolveStarredPaginationSpec(loadingState, FavoritesCategory.ALBUMS, null).target)
        assertEquals(StarredLoadMoreTarget.NONE, resolveStarredPaginationSpec(loadingState, FavoritesCategory.ARTISTS, null).target)
        assertEquals(StarredLoadMoreTarget.NONE, resolveStarredPaginationSpec(loadingState, FavoritesCategory.PODCASTS, null).target)
        assertEquals(StarredLoadMoreTarget.NONE, resolveStarredPaginationSpec(loadingState, FavoritesCategory.SONGS, sec).target)

        // Error state carries remediation and clears loading so retry is possible.
        val erroredSongs = page1Songs.withError("Token expired", PluginErrorRemediation.SIGN_IN)
        assertFalse(erroredSongs.isLoading)
        assertEquals("Token expired", erroredSongs.errorMessage)
        assertEquals(PluginErrorRemediation.SIGN_IN, erroredSongs.errorRemediation)

        // Duplicate page 2 returning 0 net-new items MUST terminate pagination (`isEnd = true`, `hasMore = false`).
        val duplicatePage2Songs = page1Songs.mergePage(
            pageNumber = 2,
            incoming = page1Songs.items,
            incomingIsEnd = false,
            keySelector = Song::id,
        )
        assertTrue(duplicatePage2Songs.isEnd)
        assertFalse(duplicatePage2Songs.hasMore)
        val afterDupState = readyState.copy(songsSlice = duplicatePage2Songs)
        assertEquals(StarredLoadMoreTarget.NONE, resolveStarredPaginationSpec(afterDupState, FavoritesCategory.SONGS, null).target)

        // Duplicate custom section page 2 also terminates pagination.
        val duplicatePage2Custom = page1Custom.merge(
            itemType = PluginItemType.SONG,
            pageResult = PluginCustomSectionPage(
                songs = persistentListOf(song("cs1", pluginServerId)),
                page = 2,
                isEnd = false,
            ),
        )
        assertTrue(duplicatePage2Custom.isEnd)
        val afterDupCustomState = readyState.copy(
            customSectionStates = persistentMapOf(sec.id to duplicatePage2Custom),
        )
        assertEquals(StarredLoadMoreTarget.NONE, resolveStarredPaginationSpec(afterDupCustomState, FavoritesCategory.SONGS, sec).target)
    }

    @Test
    fun partialPodcastSubscriptionsAndCustomSectionStarredOverridesStayConsistent() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val sec = customSection("fav_tracks")
            val podSubscribedByList = podcast("pod-list", subscribed = false)
            val podUnsubscribedByOverride = podcast("pod-override-off", subscribed = true)
            val podSubscribedByOverride = podcast("pod-override-on", subscribed = false)
            val podUntouched = podcast("pod-untouched", subscribed = false)

            val rawCustomState = PluginCustomLibrarySectionState(
                songs = persistentListOf(
                    song("s-a", pluginServerId, starred = false),
                    song("s-b", pluginServerId, starred = true),
                ),
                page = 1,
                isEnd = false,
                totalCount = 42,
            )
            val pluginLib = PluginLibraryState(
                serverId = pluginServerId,
                isLoggedIn = true,
                capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                    supportsPodcasts = true,
                    supportsCollectionSaveMutation = true,
                ),
                subscribedPodcasts = persistentListOf(podSubscribedByList, podUnsubscribedByOverride),
                podcastSubscribedOverrides = persistentMapOf(
                    podUnsubscribedByOverride.id to false,
                    podSubscribedByOverride.id to true,
                ),
                likedSongIds = persistentSetOf("s-a"),
                librarySections = persistentListOf(sec),
                customSections = persistentMapOf(sec.id to rawCustomState),
            )

            val overlaid = overlayPluginCustomSectionsWithLikedIds(pluginLib)
            val overlaidSec = requireNotNull(overlaid[sec.id])
            assertEquals(listOf(true, false), overlaidSec.songs.map { it.isStarred })
            assertEquals(1, overlaidSec.page)
            assertFalse(overlaidSec.isEnd)
            assertEquals(42, overlaidSec.totalCount)

            // Updating likedSongIds updates overlaid custom section starred status immediately.
            val updatedOverlaid = overlayPluginCustomSectionsWithLikedIds(
                pluginLib.copy(likedSongIds = persistentSetOf("s-a", "s-b")),
            )
            assertEquals(listOf(true, true), requireNotNull(updatedOverlaid[sec.id]).songs.map { it.isStarred })

            // Partial podcast subscriptions reflect overrides ahead of list/model defaults.
            val vm = createBrowseViewModel(scope, pluginServer, MinimalStarredLibraryRepository())
            val nav = AppShellNavigationState(uptimeMsProvider = { 1_000L }, eventLogger = { _, _ -> })
            val actions = bindStarredPluginActions(
                serverId = pluginServerId,
                scopedPluginLibrary = pluginLib,
                libraryBrowseViewModel = vm,
                navigator = BrowseNavigator(vm, nav),
                onOpenPluginAuth = null,
                openPluginAuthSheet = null,
            )
            assertTrue(actions.canToggleSubscribePodcast(podUntouched))
            assertTrue(actions.isPodcastSubscribed(podSubscribedByList))
            assertFalse(actions.isPodcastSubscribed(podUnsubscribedByOverride))
            assertTrue(actions.isPodcastSubscribed(podSubscribedByOverride))
            assertFalse(actions.isPodcastSubscribed(podUntouched))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sourceSwitchRebindsCleanlyAcrossHostsWithZeroStaleCaptures() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val vmPlugin = createBrowseViewModel(scope, pluginServer, MinimalStarredLibraryRepository())
            val vmSubsonic = createBrowseViewModel(scope, subsonicServer, MinimalStarredLibraryRepository())
            val navPlugin = AppShellNavigationState(uptimeMsProvider = { 1_000L }, eventLogger = { _, _ -> })
            val navSubsonic = AppShellNavigationState(uptimeMsProvider = { 2_000L }, eventLogger = { _, _ -> })
            val navigatorPlugin = BrowseNavigator(vmPlugin, navPlugin)
            val navigatorSubsonic = BrowseNavigator(vmSubsonic, navSubsonic)

            val pluginLib = PluginLibraryState(
                serverId = pluginServerId,
                isLoggedIn = true,
                capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsPodcasts = true),
                likedSongs = persistentListOf(song("ps1", pluginServerId, starred = true)),
                likedSongsPage = 1,
                likedSongsEnd = false,
            )
            val pluginProjectedState = projectStarredPluginState(
                scopedPluginLibrary = pluginLib,
                overlaidCustomSectionStates = persistentMapOf(),
            )
            assertTrue(pluginProjectedState.showPodcastsTab)
            assertEquals(
                FavoritesCategory.PODCASTS,
                resolveEffectiveStarredCategory(FavoritesCategory.PODCASTS, pluginProjectedState.showPodcastsTab),
            )

            val pluginActions = bindPluginStarredLibraryActions(
                libraryBrowseViewModel = vmPlugin,
                navigator = navigatorPlugin,
                onOpenAlbumWithAnchor = { _, _ -> },
            )
            pluginActions.onSelectCategory(FavoritesCategory.PODCASTS)
            pluginActions.onOpenArtist(artist("ar-plugin", pluginServerId))
            assertEquals(FavoritesCategory.PODCASTS, vmPlugin.selectedFavoritesCategory.value)
            assertEquals(BrowseRoute.ArtistDetail(pluginServerId, "ar-plugin", "Artist ar-plugin"), navPlugin.currentRoute)

            // Switch source to Subsonic host: pluginState becomes null, PODCASTS falls back to SONGS,
            // and rebound actions dispatch strictly to the new host with zero leakage to plugin host.
            val nonPluginActions = bindNonPluginStarredActions(
                libraryBrowseViewModel = vmSubsonic,
                navigator = navigatorSubsonic,
                onOpenAlbumWithAnchor = { _, _ -> },
            )
            assertEquals(
                FavoritesCategory.SONGS,
                resolveEffectiveStarredCategory(FavoritesCategory.PODCASTS, showPodcastsTab = false),
            )
            assertNull(projectStarredPluginState(null, persistentMapOf()).songsSlice.errorMessage)
            assertEquals(
                StarredLoadMoreTarget.NONE,
                resolveStarredPaginationSpec(pluginState = null, effectiveCategory = FavoritesCategory.SONGS, activeCustomSection = null).target,
            )

            nonPluginActions.onSelectCategory(FavoritesCategory.ALBUMS)
            nonPluginActions.onOpenAlbum(album("al-nas", subsonicServerId))

            assertEquals(FavoritesCategory.ALBUMS, vmSubsonic.selectedFavoritesCategory.value)
            assertEquals(BrowseRoute.AlbumDetail(subsonicServerId, "al-nas"), navSubsonic.currentRoute)
            // Plugin host stayed completely untouched after rebind.
            assertEquals(FavoritesCategory.PODCASTS, vmPlugin.selectedFavoritesCategory.value)
            assertEquals(BrowseRoute.ArtistDetail(pluginServerId, "ar-plugin", "Artist ar-plugin"), navPlugin.currentRoute)
        } finally {
            scope.cancel()
        }
    }

    private fun createBrowseViewModel(
        scope: CoroutineScope,
        activeServer: ServerConfig,
        libraryRepo: LibraryRepository,
        sourceRegistry: SourceRegistry? = null,
    ): LibraryBrowseViewModel {
        val serverRepo = object : ServerRepository {
            override val servers: Flow<ImmutableList<ServerConfig>> = MutableStateFlow(persistentListOf(activeServer))
            override val activeServer: Flow<ServerConfig?> = MutableStateFlow(activeServer)
            override suspend fun testAndSaveServer(draft: ServerDraft) = Result.failure<ServerConfig>(UnsupportedOperationException())
            override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?) =
                Result.failure<ServerConfig>(UnsupportedOperationException())
            override suspend fun setActiveServer(serverId: ServerId) = Unit
            override suspend fun deleteServer(serverId: ServerId) = Unit
            override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
            override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
        }
        val playbackPersistence = object : PlaybackPersistenceRepository {
            override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
            override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
            override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
            override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
            override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = flowOf(persistentListOf())
            override suspend fun setSongStarredLocal(serverId: ServerId, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
        }
        val playbackState = MutableStateFlow(PlaybackUiState())
        val podcastCheckpoints = MutableSharedFlow<PodcastResumeCheckpoint>()
        val playback = Proxy.newProxyInstance(
            PlaybackController::class.java.classLoader,
            arrayOf(PlaybackController::class.java),
        ) { _, method, _ ->
            when (method.name.substringBefore('-')) {
                "getPlaybackState" -> playbackState
                "getPodcastResumeCheckpoints" -> podcastCheckpoints
                "stopAndClearQueue" -> Unit
                else -> null
            }
        } as PlaybackController
        val localBridge = object : LocalFolderSessionBridge {
            override fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>> = flowOf(emptyList())
            override suspend fun scanFolder(server: ServerConfig, force: Boolean): Result<LocalFolderScanSummary> =
                Result.success(LocalFolderScanSummary(0, 0, 0, false))
            override fun startWatching(server: ServerConfig, onLibraryUpdated: suspend (LocalFolderScanSummary) -> Unit) = Unit
            override fun stopWatching() = Unit
            override fun clearServerCache(serverId: ServerId) = Unit
            override fun releasePersistableReadPermission(folderUriOrManifest: String) = Unit
            override fun releaseSingleFolderPermission(folderUri: String) = Unit
        }
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = serverRepo::disconnectAllConnections,
            stopLocalWatching = localBridge::stopWatching,
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = playback::stopAndClearQueue,
        )
        val subsonicApi = Proxy.newProxyInstance(
            SubsonicApiClient::class.java.classLoader,
            arrayOf(SubsonicApiClient::class.java),
        ) { _, _, _ -> null } as SubsonicApiClient
        return LibraryBrowseViewModel(
            serverRepository = serverRepo,
            subsonicApiClient = subsonicApi,
            libraryRepository = libraryRepo,
            playbackPersistenceRepository = playbackPersistence,
            playbackController = playback,
            localFolderLibraryManager = localBridge,
            sessionCoordinator = coordinator,
            scopeOverride = scope,
            sourceRegistry = sourceRegistry,
        )
    }

    private class MinimalStarredLibraryRepository(
        private val onReconcileStarred: () -> Unit = {},
    ) : LibraryRepository {
        override suspend fun loadCachedHomeAlbums(serverId: ServerId, type: AlbumListType, musicFolderId: String?, limit: Int): ImmutableList<Album> = persistentListOf()
        override suspend fun loadHomeAlbumsIfStale(serverId: ServerId, type: AlbumListType, musicFolderId: String?, limit: Int, force: Boolean): Result<ImmutableList<Album>> = Result.success(persistentListOf())
        override suspend fun refreshDirectoryIfStale(serverId: ServerId, section: LibraryDirectorySection, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override suspend fun reconcileStarred(serverId: ServerId, musicFolderId: String?, afterQueueDrain: Boolean): Result<Unit> {
            onReconcileStarred()
            return Result.success(Unit)
        }
        override fun pagedAlbums(serverId: ServerId, type: AlbumListType, genre: String?, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun pagedAlbumsByReleaseYear(serverId: ServerId, descending: Boolean, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> = flowOf(null)
        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> = flowOf(persistentListOf())
        override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> = flowOf(null)
        override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> = Result.failure(UnsupportedOperationException())
        override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> = flowOf(persistentListOf())
        override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observePlaylistDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> = flowOf(null)
        override suspend fun refreshPlaylistDetail(serverId: ServerId, playlistId: String): Result<PlaylistWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> = flowOf(persistentListOf())
        override suspend fun refreshGenres(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observeStarred(serverId: ServerId): Flow<StarredItems> = flowOf(StarredItems())
        override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> = flowOf(persistentListOf())
        override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> = flowOf(SearchUiResult(query = ""))
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(serverId: ServerId, songs: List<Song>, albums: List<Album>, artists: List<Artist>, genres: List<Genre>, playlists: List<PlaylistWithSongs>) = Unit
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> = persistentListOf()
    }
}
