package com.amplayer.navidrome.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.geometry.Rect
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
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.local.LocalFolderScanSummary
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.home.ListenNowActions
import com.amplayer.navidrome.ui.home.ListenNowContentState
import com.amplayer.navidrome.ui.home.bindListenNowActions
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BrowseNavigator
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.io.IOException
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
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
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenNowGroupingAndEffectsTest {

    private val subsonicServerId = ServerId("srv-home")
    private val pluginServerId = ServerId("plugin:home-demo")

    private val subsonicServer = ServerConfig(
        id = subsonicServerId,
        name = "Home NAS",
        primaryUrl = "https://nas.example.invalid",
        username = "alice",
        kind = ServerKind.SUBSONIC,
        isActive = true,
    )

    private val pluginServer = ServerConfig(
        id = pluginServerId,
        name = "Demo Plugin",
        primaryUrl = "plugin://home-demo",
        kind = ServerKind.PLUGIN,
        isActive = true,
    )

    private fun album(id: String, serverId: ServerId = subsonicServerId) = Album(
        id = id,
        serverId = serverId,
        title = "Album $id",
        displayArtist = "Artist $id",
        coverArtId = "cov-$id",
    )

    private fun song(id: String, serverId: ServerId = subsonicServerId) = Song(
        id = id,
        serverId = serverId,
        title = "Song $id",
        displayArtist = "Artist $id",
        albumId = "al-$id",
        albumTitle = "Album $id",
        coverArtId = "cov-s-$id",
    )

    private fun playlist(id: String, serverId: ServerId = pluginServerId) = Playlist(
        id = id,
        serverId = serverId,
        name = "Playlist $id",
        songCount = 12,
    )

    private fun podcast(
        id: String,
        subscribed: Boolean = false,
        serverId: ServerId = pluginServerId,
    ) = Podcast(
        id = id,
        serverId = serverId,
        title = "Podcast $id",
        host = "Host",
        episodeCount = 24,
        subscribed = subscribed,
    )

    private fun artist(id: String, serverId: ServerId = subsonicServerId) = Artist(
        id = id,
        serverId = serverId,
        name = "Artist $id",
        coverArtId = "cov-ar-$id",
    )

    @Test
    fun listenNowActionsRoutesEveryCallbackToExactOwnerAndRebindsCleanly() {
        val host1Events = mutableListOf<String>()
        val host2Events = mutableListOf<String>()
        val al = album("al-1")
        val sg = song("sg-1")
        val ep = song("ep-1")
        val pl = playlist("pl-1")
        val pod = podcast("pod-1", subscribed = true)
        val ar = artist("ar-1")
        val anchor = AlbumZoomAnchor(
            sourceKey = "album_card_al-1",
            boundsInRoot = Rect(0f, 0f, 100f, 100f),
            cornerRadiusDp = 10f,
        )

        var actions = ListenNowActions(
            onOpenAlbum = { host1Events += "openAlbum:${it.id}" },
            onOpenAlbumWithAnchor = { a, an -> host1Events += "openAlbumAnchor:${a.id}:${an.sourceKey}" },
            onPlayAlbumQuick = { a, m -> host1Events += "playAlbum:${a.id}:${m.name}" },
            onPlaySong = { host1Events += "playSong:${it.id}" },
            onOpenPlaylist = { host1Events += "openPlaylist:${it.id}" },
            onPlayPlaylistQuick = { host1Events += "playPlaylist:${it.id}" },
            onShufflePlaylistQuick = { host1Events += "shufflePlaylist:${it.id}" },
            onPlayPlaylistNext = { host1Events += "playlistNext:${it.id}" },
            onPlayPlaylistLater = { host1Events += "playlistLater:${it.id}" },
            canToggleSubscribePlaylist = { it.id == "pl-1" },
            isPlaylistSubscribed = { true },
            onToggleSubscribePlaylist = { host1Events += "subPlaylist:${it.id}" },
            onOpenPodcast = { host1Events += "openPodcast:${it.id}" },
            onPlayPodcastLatest = { host1Events += "playPodcastLatest:${it.id}" },
            canToggleSubscribePodcast = { true },
            isPodcastSubscribed = { it.subscribed },
            onToggleSubscribePodcast = { host1Events += "subPodcast:${it.id}" },
            onPlayPodcastEpisode = { host1Events += "playEpisode:${it.id}" },
            onOpenArtist = { host1Events += "openArtist:${it.id}" },
            onOpenGenre = { host1Events += "openGenre:$it" },
            onPlayArtistRadio = { host1Events += "artistRadio:${it.id}" },
            onOpenDownloads = { host1Events += "downloads" },
            onOpenCustomizeHome = { host1Events += "customize" },
            onOpenPluginAuth = { host1Events += "auth:${it?.name}" },
        )

        actions.onOpenAlbum(al)
        actions.onOpenAlbumWithAnchor?.invoke(al, anchor)
        actions.onPlayAlbumQuick(al, AlbumQuickPlayMode.PLAY_NEXT)
        actions.onPlaySong(sg)
        actions.onOpenPlaylist(pl)
        actions.onPlayPlaylistQuick(pl)
        actions.onShufflePlaylistQuick(pl)
        actions.onPlayPlaylistNext?.invoke(pl)
        actions.onPlayPlaylistLater?.invoke(pl)
        assertTrue(actions.canToggleSubscribePlaylist(pl))
        assertTrue(actions.isPlaylistSubscribed(pl))
        actions.onToggleSubscribePlaylist?.invoke(pl)
        actions.onOpenPodcast(pod)
        actions.onPlayPodcastLatest(pod)
        assertTrue(actions.canToggleSubscribePodcast(pod))
        assertTrue(actions.isPodcastSubscribed(pod))
        actions.onToggleSubscribePodcast?.invoke(pod)
        actions.onPlayPodcastEpisode(ep)
        actions.onOpenArtist(ar)
        actions.onOpenGenre("Ambient")
        actions.onPlayArtistRadio(ar)
        actions.onOpenDownloads?.invoke()
        actions.onOpenCustomizeHome?.invoke()
        actions.onOpenPluginAuth?.invoke(PluginAuthTab.VARIABLES)

        assertEquals(
            listOf(
                "openAlbum:al-1",
                "openAlbumAnchor:al-1:album_card_al-1",
                "playAlbum:al-1:PLAY_NEXT",
                "playSong:sg-1",
                "openPlaylist:pl-1",
                "playPlaylist:pl-1",
                "shufflePlaylist:pl-1",
                "playlistNext:pl-1",
                "playlistLater:pl-1",
                "subPlaylist:pl-1",
                "openPodcast:pod-1",
                "playPodcastLatest:pod-1",
                "subPodcast:pod-1",
                "playEpisode:ep-1",
                "openArtist:ar-1",
                "openGenre:Ambient",
                "artistRadio:ar-1",
                "downloads",
                "customize",
                "auth:VARIABLES",
            ),
            host1Events,
        )

        val host1CountBeforeRebind = host1Events.size
        actions = ListenNowActions(
            onOpenAlbum = { host2Events += "openAlbum:${it.id}" },
            onPlaySong = { host2Events += "playSong:${it.id}" },
            onOpenPlaylist = { host2Events += "openPlaylist:${it.id}" },
            onOpenCustomizeHome = { host2Events += "customize" },
            onOpenPluginAuth = { host2Events += "auth:${it?.name}" },
        )

        actions.onOpenAlbum(al)
        actions.onPlaySong(sg)
        actions.onPlayPodcastEpisode(ep)
        actions.onOpenPlaylist(pl)
        actions.onOpenCustomizeHome?.invoke()
        actions.onOpenPluginAuth?.invoke(PluginAuthTab.QR)

        assertEquals(host1CountBeforeRebind, host1Events.size)
        assertEquals(
            listOf(
                "openAlbum:al-1",
                "playSong:sg-1",
                "playSong:ep-1",
                "openPlaylist:pl-1",
                "customize",
                "auth:QR",
            ),
            host2Events,
        )
    }

    @Test
    fun bindListenNowActionsEnforcesPluginSubscribeGatesAndRebindsCleanlyAcrossHosts() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val vm1 = createMinimalBrowseViewModel(scope)
            val vm2 = createMinimalBrowseViewModel(scope)
            val nav1 = AppShellNavigationState(uptimeMsProvider = { 1_000L }, eventLogger = { _, _ -> })
            val nav2 = AppShellNavigationState(uptimeMsProvider = { 2_000L }, eventLogger = { _, _ -> })
            val navigator1 = BrowseNavigator(vm1, nav1)
            val navigator2 = BrowseNavigator(vm2, nav2)

            val ownedPlaylist = playlist("pl-owned")
            val externalSubscribed = playlist("pl-sub")
            val externalUnsubscribed = playlist("pl-ext")
            val subscribedPodcast = podcast("pod-sub", subscribed = false)
            val unsubscribedPodcast = podcast("pod-ext", subscribed = false)

            val loggedInPluginState = PluginLibraryState(
                serverId = pluginServerId,
                isLoggedIn = true,
                capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsCollectionSaveMutation = true),
                createdPlaylists = persistentListOf(ownedPlaylist),
                subscribedPlaylists = persistentListOf(externalSubscribed),
                subscribedPodcasts = persistentListOf(subscribedPodcast),
            )
            val loggedOutPluginState = loggedInPluginState.copy(isLoggedIn = false)

            // Non-plugin server disables plugin subscription and auth callbacks.
            val subsonicActions = bindListenNowActions(
                activeServer = subsonicServer,
                scopedPluginLibrary = null,
                libraryBrowseViewModel = vm1,
                navigator = navigator1,
                onOpenAlbumWithAnchor = { _, _ -> },
                onOpenDownloads = {},
                onOpenCustomizeHome = {},
                onOpenPluginAuth = null,
            )
            assertFalse(subsonicActions.canToggleSubscribePlaylist(externalSubscribed))
            assertFalse(subsonicActions.isPlaylistSubscribed(externalSubscribed))
            assertNull(subsonicActions.onToggleSubscribePlaylist)
            assertFalse(subsonicActions.canToggleSubscribePodcast(subscribedPodcast))
            assertNull(subsonicActions.onToggleSubscribePodcast)
            assertNull(subsonicActions.onOpenPluginAuth)

            // Logged-out plugin cannot mutate subscriptions.
            val loggedOutActions = bindListenNowActions(
                activeServer = pluginServer,
                scopedPluginLibrary = loggedOutPluginState,
                libraryBrowseViewModel = vm1,
                navigator = navigator1,
                onOpenAlbumWithAnchor = { _, _ -> },
                onOpenDownloads = {},
                onOpenCustomizeHome = {},
                onOpenPluginAuth = {},
            )
            assertFalse(loggedOutActions.canToggleSubscribePlaylist(externalUnsubscribed))
            assertFalse(loggedOutActions.canToggleSubscribePodcast(unsubscribedPodcast))

            // Logged-in plugin with save mutation capability allows toggling only non-owned playlists & podcasts.
            val host1Hits = mutableListOf<String>()
            val host2Hits = mutableListOf<String>()
            val pluginActionsHost1 = bindListenNowActions(
                activeServer = pluginServer,
                scopedPluginLibrary = loggedInPluginState,
                libraryBrowseViewModel = vm1,
                navigator = navigator1,
                onOpenAlbumWithAnchor = { a, _ -> host1Hits += "anchor:${a.id}" },
                onOpenDownloads = { host1Hits += "downloads" },
                onOpenCustomizeHome = { host1Hits += "customize" },
                onOpenPluginAuth = { host1Hits += "auth:${it?.name}" },
            )
            assertFalse(pluginActionsHost1.canToggleSubscribePlaylist(ownedPlaylist))
            assertTrue(pluginActionsHost1.canToggleSubscribePlaylist(externalSubscribed))
            assertTrue(pluginActionsHost1.isPlaylistSubscribed(externalSubscribed))
            assertFalse(pluginActionsHost1.isPlaylistSubscribed(externalUnsubscribed))
            assertNotNull(pluginActionsHost1.onToggleSubscribePlaylist)
            assertTrue(pluginActionsHost1.canToggleSubscribePodcast(subscribedPodcast))
            assertTrue(pluginActionsHost1.isPodcastSubscribed(subscribedPodcast))
            assertFalse(pluginActionsHost1.isPodcastSubscribed(unsubscribedPodcast))
            assertNotNull(pluginActionsHost1.onToggleSubscribePodcast)

            pluginActionsHost1.onOpenGenre("Electronic")
            pluginActionsHost1.onOpenDownloads?.invoke()
            pluginActionsHost1.onOpenCustomizeHome?.invoke()
            pluginActionsHost1.onOpenPluginAuth?.invoke(PluginAuthTab.QR)
            assertEquals(BrowseRoute.LibrarySub(LibrarySubPage.GENRE_DETAIL("Electronic")), nav1.currentRoute)
            assertEquals(BrowseRoute.TabRoot, nav2.currentRoute)
            assertEquals(listOf("downloads", "customize", "auth:QR"), host1Hits)

            // Rebind to host 2: calls must dispatch strictly to nav2 / host2 with zero leakage to host 1.
            val pluginActionsHost2 = bindListenNowActions(
                activeServer = pluginServer,
                scopedPluginLibrary = loggedInPluginState,
                libraryBrowseViewModel = vm2,
                navigator = navigator2,
                onOpenAlbumWithAnchor = { a, _ -> host2Hits += "anchor:${a.id}" },
                onOpenDownloads = { host2Hits += "downloads" },
                onOpenCustomizeHome = { host2Hits += "customize" },
                onOpenPluginAuth = { host2Hits += "auth:${it?.name}" },
            )
            pluginActionsHost2.onOpenGenre("Jazz")
            pluginActionsHost2.onOpenDownloads?.invoke()
            pluginActionsHost2.onOpenCustomizeHome?.invoke()
            pluginActionsHost2.onOpenPluginAuth?.invoke(PluginAuthTab.VARIABLES)

            assertEquals(BrowseRoute.LibrarySub(LibrarySubPage.GENRE_DETAIL("Electronic")), nav1.currentRoute)
            assertEquals(BrowseRoute.LibrarySub(LibrarySubPage.GENRE_DETAIL("Jazz")), nav2.currentRoute)
            assertEquals(3, host1Hits.size)
            assertEquals(listOf("downloads", "customize", "auth:VARIABLES"), host2Hits)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun hiddenSectionsNeverTriggerRedundantLoadsAndStayExcludedFromDisplay() = runTest {
        var remoteRandomSongsCalls = 0
        val newestAlbum = album("al-newest")
        val repo = RecordingHomeLibraryRepository(newestAlbum = newestAlbum)

        val api = Proxy.newProxyInstance(
            SubsonicApiClient::class.java.classLoader,
            arrayOf(SubsonicApiClient::class.java),
        ) { _, method, _ ->
            when (method.name.substringBefore('-')) {
                "getRandomSongs" -> {
                    remoteRandomSongsCalls += 1
                    persistentListOf(song("net-hidden"))
                }
                else -> error("Unexpected SubsonicApiClient.${method.name}")
            }
        } as SubsonicApiClient

        val session = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        val epoch = session.activateServerSession(subsonicServerId, isLocalFolder = false, onSameServerRefreshReset = {})
        val loader = ListenNowLoader(
            libraryRepository = repo,
            subsonicApiClient = api,
            sessionCoordinator = session,
        )

        val enabledOnlyNewest = setOf(HomeSectionKey.NEWEST)
        var sectionsState = ListenNowSectionsState()
        loader.refreshMetadataAndListenNow(
            serverId = subsonicServerId,
            musicFolderId = null,
            epoch = epoch,
            force = false,
            enabledSections = enabledOnlyNewest,
            isOfflineMode = false,
            currentSections = { sectionsState },
            updateSections = { transform -> sectionsState = transform(sectionsState) },
            onRefreshingChanged = {},
        )
        loader.loadMissingEnabledSections(
            serverId = subsonicServerId,
            musicFolderId = null,
            isLocalFolder = false,
            isOfflineMode = false,
            epoch = epoch,
            enabledSections = enabledOnlyNewest,
            currentSections = { sectionsState },
            updateSections = { transform -> sectionsState = transform(sectionsState) },
        )

        assertEquals(listOf(AlbumListType.NEWEST), repo.requestedCached)
        assertEquals(listOf(AlbumListType.NEWEST), repo.requestedStale)
        assertEquals(0, repo.randomSongsQueries)
        assertEquals(0, repo.randomArtistsQueries)
        assertEquals(0, repo.starredArtistsQueries)
        assertEquals(0, remoteRandomSongsCalls)

        val content = ListenNowContentState(
            sections = sectionsState.copy(
                frequentAlbums = persistentListOf(album("al-freq-stale")),
                randomSongs = persistentListOf(song("s-stale")),
            ),
            hiddenHomeSections = persistentSetOf(
                HomeSectionKey.RECENT,
                HomeSectionKey.FREQUENT,
                HomeSectionKey.STARRED_ALBUMS,
                HomeSectionKey.RANDOM_ALBUMS,
                HomeSectionKey.RANDOM_SONGS,
                HomeSectionKey.RANDOM_ARTISTS,
                HomeSectionKey.ARTIST_RADIO,
                HomeSectionKey.PLAYLISTS,
                HomeSectionKey.GENRES,
                HomeSectionKey.STARRED_SONGS,
            ),
        )
        val displayed = resolveListenNowDisplaySections(
            listenNow = content.sections,
            effectiveNewest = content.sections.newestAlbums,
            favoritesTitle = "Favorites",
            sectionOrder = content.homeSectionOrder,
            hiddenSections = content.hiddenHomeSections,
            applySectionCustomization = true,
            activeServerId = subsonicServerId,
        )
        assertEquals(listOf("section_newest"), displayed.map { it.key })
    }

    @Test
    fun forcedRefreshFailurePreservesExistingVisibleContentForPluginAndSubsonic() = runTest {
        // 1. Plugin forced refresh failure keeps existing visible hero + custom shelves intact.
        val existingPluginSection = HomeSectionSpec(
            id = "plugin_featured",
            title = "Featured",
            items = persistentListOf(HomeShelfItem.Playlist(playlist("pl-visible"))),
        )
        var pluginState = ListenNowSectionsState(
            heroItems = persistentListOf(HomeShelfItem.Album(album("al-hero", pluginServerId))),
            customSections = persistentListOf(existingPluginSection),
        )
        val failingPluginSource = object : MusicSource {
            override val serverId: ServerId = pluginServerId
            override val displayName: String = "Demo Plugin"
            override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT
            override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> =
                Result.failure(IOException("upstream 503"))
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia? = null
        }
        val registry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> =
                MutableStateFlow(persistentListOf(failingPluginSource))
            override fun getSource(serverId: ServerId): MusicSource? =
                failingPluginSource.takeIf { it.serverId == serverId }
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }
        val pluginSession = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        val pluginEpoch = pluginSession.activateServerSession(pluginServerId, isLocalFolder = false, onSameServerRefreshReset = {})
        val pluginLoader = ListenNowLoader(
            libraryRepository = unusedProxy(),
            subsonicApiClient = unusedProxy(),
            sessionCoordinator = pluginSession,
            sourceRegistry = registry,
        )
        val pluginRefreshTransitions = mutableListOf<Boolean>()
        val pluginErrors = mutableListOf<Throwable?>()

        pluginLoader.loadPluginSections(
            serverId = pluginServerId,
            epoch = pluginEpoch,
            force = true,
            hasVisibleSections = { pluginState.heroItems.isNotEmpty() || pluginState.customSections.isNotEmpty() },
            updateSections = { transform -> pluginState = transform(pluginState) },
            onRefreshingChanged = { pluginRefreshTransitions += it },
            onError = { pluginErrors += it },
        )

        assertEquals(listOf("al-hero"), pluginState.heroItems.map { it.id })
        assertEquals(listOf(existingPluginSection), pluginState.customSections)
        assertEquals(listOf(true, false), pluginRefreshTransitions)
        assertTrue("Visible plugin content must not be replaced by empty-page error", pluginErrors.isEmpty())

        // 2. Subsonic forced refresh failure preserves already-visible album shelves.
        val visibleNewest = persistentListOf(album("al-keep-newest"))
        val visibleFrequent = persistentListOf(album("al-keep-freq"))
        var subsonicState = ListenNowSectionsState(
            heroAlbums = visibleNewest,
            newestAlbums = visibleNewest,
            frequentAlbums = visibleFrequent,
        )
        val failingRepo = RecordingHomeLibraryRepository(failHomeLoads = true)
        val failingApi = Proxy.newProxyInstance(
            SubsonicApiClient::class.java.classLoader,
            arrayOf(SubsonicApiClient::class.java),
        ) { _, method, _ ->
            when (method.name.substringBefore('-')) {
                "getAlbumList2" -> throw IOException("network offline")
                else -> error("Unexpected SubsonicApiClient.${method.name}")
            }
        } as SubsonicApiClient
        val subsonicSession = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        val subsonicEpoch = subsonicSession.activateServerSession(subsonicServerId, isLocalFolder = false, onSameServerRefreshReset = {})
        val subsonicLoader = ListenNowLoader(
            libraryRepository = failingRepo,
            subsonicApiClient = failingApi,
            sessionCoordinator = subsonicSession,
        )
        val subsonicRefreshTransitions = mutableListOf<Boolean>()

        subsonicLoader.refreshMetadataAndListenNow(
            serverId = subsonicServerId,
            musicFolderId = null,
            epoch = subsonicEpoch,
            force = true,
            enabledSections = setOf(HomeSectionKey.NEWEST, HomeSectionKey.FREQUENT),
            isOfflineMode = false,
            currentSections = { subsonicState },
            updateSections = { transform -> subsonicState = transform(subsonicState) },
            onRefreshingChanged = { subsonicRefreshTransitions += it },
        )

        assertEquals(visibleNewest, subsonicState.newestAlbums)
        assertEquals(visibleFrequent, subsonicState.frequentAlbums)
        assertEquals((visibleFrequent + visibleNewest).map { it.id }, subsonicState.heroAlbums.map { it.id })
        assertEquals(listOf(true, false), subsonicRefreshTransitions)
    }

    @Test
    fun scrollPositioningAndSectionOrderHelpersPreserveExactSemantics() {
        assertTrue(shouldAutoScrollHeroToDailySlot(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0))
        assertTrue(shouldAutoScrollHeroToDailySlot(firstVisibleItemIndex = 1, firstVisibleItemScrollOffset = 0))
        assertFalse(shouldAutoScrollHeroToDailySlot(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 1))
        assertFalse(shouldAutoScrollHeroToDailySlot(firstVisibleItemIndex = 1, firstVisibleItemScrollOffset = 12))
        assertFalse(shouldAutoScrollHeroToDailySlot(firstVisibleItemIndex = 2, firstVisibleItemScrollOffset = 0))

        assertTrue(
            shouldAutoScrollRecentToHead(
                previousServerId = subsonicServerId,
                previousHeadKey = "album:a1",
                currentServerId = subsonicServerId,
                currentHeadKey = "album:a2",
            ),
        )
        assertFalse(
            shouldAutoScrollRecentToHead(
                previousServerId = subsonicServerId,
                previousHeadKey = "album:a1",
                currentServerId = subsonicServerId,
                currentHeadKey = "album:a1",
            ),
        )
        assertFalse(
            shouldAutoScrollRecentToHead(
                previousServerId = subsonicServerId,
                previousHeadKey = "album:a1",
                currentServerId = pluginServerId,
                currentHeadKey = "album:a2",
            ),
        )
        assertFalse(
            shouldAutoScrollRecentToHead(
                previousServerId = null,
                previousHeadKey = null,
                currentServerId = subsonicServerId,
                currentHeadKey = "album:a1",
            ),
        )
        assertFalse(
            shouldAutoScrollRecentToHead(
                previousServerId = subsonicServerId,
                previousHeadKey = "album:a1",
                currentServerId = subsonicServerId,
                currentHeadKey = null,
            ),
        )

        assertEquals(
            listOf(
                ListenNowSection.RECENT_ALBUMS,
                ListenNowSection.NEWEST,
                ListenNowSection.FREQUENT,
                ListenNowSection.STARRED,
                ListenNowSection.RANDOM,
            ),
            resolveListenNowSectionOrder(
                hasRecentItems = true,
                hasNewestAlbums = true,
                hasFrequentAlbums = true,
                hasStarredAlbums = true,
                hasRandomAlbums = true,
            ),
        )
        assertEquals(
            listOf(ListenNowSection.NEWEST, ListenNowSection.STARRED),
            resolveListenNowSectionOrder(
                hasRecentItems = false,
                hasNewestAlbums = true,
                hasFrequentAlbums = false,
                hasStarredAlbums = true,
                hasRandomAlbums = false,
            ),
        )
        assertTrue(
            resolveListenNowSectionOrder(
                hasRecentItems = false,
                hasNewestAlbums = false,
                hasFrequentAlbums = false,
                hasStarredAlbums = false,
                hasRandomAlbums = false,
            ).isEmpty(),
        )

        val newestState = LazyListState()
        val scrollStates = ListenNowScrollStates(
            initialSections = mapOf(ListenNowSectionIds.NEWEST to newestState),
        )
        assertSame(newestState, scrollStates.newest)
        assertSame(newestState, scrollStates.sectionState(ListenNowSectionIds.NEWEST))
        val customA = scrollStates.sectionState("plugin_shelf_a")
        val customB = scrollStates.sectionState("plugin_shelf_b")
        assertSame(customA, scrollStates.sectionState("plugin_shelf_a"))
        assertNotSame(customA, customB)
        assertNotSame(scrollStates.vertical, scrollStates.hero)
        assertNotSame(scrollStates.hero, scrollStates.recentHistory)
    }

    private fun createMinimalBrowseViewModel(scope: CoroutineScope): LibraryBrowseViewModel {
        val serverRepo = object : ServerRepository {
            override val servers: Flow<ImmutableList<ServerConfig>> = MutableStateFlow(persistentListOf(pluginServer))
            override val activeServer: Flow<ServerConfig?> = MutableStateFlow(pluginServer)
            override suspend fun testAndSaveServer(draft: ServerDraft) = Result.failure<ServerConfig>(UnsupportedOperationException())
            override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?) =
                Result.failure<ServerConfig>(UnsupportedOperationException())
            override suspend fun setActiveServer(serverId: ServerId) = Unit
            override suspend fun deleteServer(serverId: ServerId) = Unit
            override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
            override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
        }
        val libraryRepo = Proxy.newProxyInstance(
            LibraryRepository::class.java.classLoader,
            arrayOf(LibraryRepository::class.java),
        ) { _, method, _ ->
            when (method.name.substringBefore('-')) {
                "observePlaylists" -> flowOf(persistentListOf<Playlist>())
                "invalidateSearch" -> Unit
                else -> null
            }
        } as LibraryRepository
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
        return LibraryBrowseViewModel(
            serverRepository = serverRepo,
            subsonicApiClient = unusedProxy(),
            libraryRepository = libraryRepo,
            playbackPersistenceRepository = playbackPersistence,
            playbackController = playback,
            localFolderLibraryManager = localBridge,
            sessionCoordinator = coordinator,
            scopeOverride = scope,
        )
    }

    private inner class RecordingHomeLibraryRepository(
        private val newestAlbum: Album = album("al-newest"),
        private val failHomeLoads: Boolean = false,
    ) : LibraryRepository {
        val requestedCached = mutableListOf<AlbumListType>()
        val requestedStale = mutableListOf<AlbumListType>()
        var randomSongsQueries = 0
        var randomArtistsQueries = 0
        var starredArtistsQueries = 0

        override suspend fun loadCachedHomeAlbums(
            serverId: ServerId,
            type: AlbumListType,
            musicFolderId: String?,
            limit: Int,
        ): ImmutableList<Album> {
            requestedCached += type
            return if (type == AlbumListType.NEWEST) persistentListOf(newestAlbum) else persistentListOf()
        }

        override suspend fun loadHomeAlbumsIfStale(
            serverId: ServerId,
            type: AlbumListType,
            musicFolderId: String?,
            limit: Int,
            force: Boolean,
        ): Result<ImmutableList<Album>> {
            requestedStale += type
            return if (failHomeLoads) {
                Result.failure(IOException("network offline"))
            } else {
                Result.success(if (type == AlbumListType.NEWEST) persistentListOf(newestAlbum) else persistentListOf())
            }
        }

        override suspend fun getRandomArtists(serverId: ServerId, limit: Int): ImmutableList<Artist> {
            randomArtistsQueries += 1
            return persistentListOf(artist("ar-hidden"))
        }

        override suspend fun getRandomSongs(serverId: ServerId, limit: Int): ImmutableList<Song> {
            randomSongsQueries += 1
            return persistentListOf(song("s-hidden"))
        }

        override fun observeStarredArtists(serverId: ServerId): Flow<ImmutableList<Artist>> {
            starredArtistsQueries += 1
            return flowOf(persistentListOf(artist("ar-star")))
        }

        override suspend fun refreshDirectoryIfStale(
            serverId: ServerId,
            section: LibraryDirectorySection,
            musicFolderId: String?,
        ): Result<Unit> = if (failHomeLoads) Result.failure(IOException("network offline")) else Result.success(Unit)

        override suspend fun reconcileStarred(
            serverId: ServerId,
            musicFolderId: String?,
            afterQueueDrain: Boolean,
        ): Result<Unit> = Result.success(Unit)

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

    private inline fun <reified T : Any> unusedProxy(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("Unexpected ${T::class.java.simpleName}.${method.name}")
        } as T
}
