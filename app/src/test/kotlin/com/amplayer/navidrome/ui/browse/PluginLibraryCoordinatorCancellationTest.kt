package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCustomSectionPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.ui.FavoritesCategory
import com.amplayer.navidrome.ui.ListenNowLoader
import com.amplayer.navidrome.ui.ListenNowSectionsState
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginLibraryCoordinatorCancellationTest {

    private val pluginServerId = ServerId("plugin:cancel_test")
    private val pluginServer = ServerConfig(
        id = pluginServerId,
        name = "Cancel Test Plugin",
        primaryUrl = "plugin://cancel_test",
        kind = ServerKind.PLUGIN,
        isActive = true,
    )

    private val fullCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
        supportsUserAuth = true,
        supportsDailyRecommendSongs = true,
        supportsUserPlaylists = true,
        supportsUserSavedAlbums = true,
        supportsUserFollowedArtists = true,
        supportsUserLikedSongs = true,
        supportsUserRecentSongs = true,
        supportsPodcasts = true,
        supportsUserSubscribedPodcasts = true,
        supportsRecommendPodcasts = true,
        supportsCustomLibrarySections = true,
    )

    private fun sampleSong(id: String) = Song(
        id = id,
        serverId = pluginServerId,
        title = "Song $id",
        displayArtist = "Artist $id",
        albumTitle = "Album $id",
        durationMs = 180_000L,
    )

    private fun samplePlaylist(id: String) = Playlist(
        id = id,
        serverId = pluginServerId,
        name = "Playlist $id",
        owner = "Owner",
        songCount = 5,
    )

    private fun sampleAlbum(id: String) = Album(
        id = id,
        serverId = pluginServerId,
        title = "Album $id",
        displayArtist = "Artist $id",
    )

    private fun sampleArtist(id: String) = Artist(
        id = id,
        serverId = pluginServerId,
        name = "Artist $id",
    )

    private fun samplePodcast(id: String) = Podcast(
        id = id,
        serverId = pluginServerId,
        title = "Podcast $id",
    )

    private inline fun <reified T : Any> unusedProxy(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("Unexpected ${T::class.java.simpleName}.${method.name}")
        } as T

    private open class ControllableMusicSource(
        override val serverId: ServerId,
        override val capabilities: SourceCapabilities,
    ) : MusicSource {
        override val displayName: String = "Controllable Fake"
        override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> = Result.success(PluginHomeShelfFeed())
        override suspend fun resolveStream(
            song: Song,
            qualityTier: AudioQualityTier,
            forceRefresh: Boolean,
        ): ResolvedStreamMedia? = null
    }

    private class SingleSourceRegistry(private val source: MusicSource) : SourceRegistry {
        override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(persistentListOf(source))
        override fun getSource(serverId: ServerId): MusicSource? = source.takeIf { it.serverId == serverId }
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }

    private class Harness(
        val scope: TestScope,
        val coordinator: PluginLibraryCoordinator,
        val sessionCoordinator: ServerSessionCoordinator,
        val initialEpoch: Long,
    )

    private fun TestScope.createHarness(
        source: MusicSource,
        loggedIn: Boolean = true,
        capabilities: SourceCapabilities = source.capabilities,
    ): Harness {
        val activeServer = MutableStateFlow<ServerConfig?>(pluginServer)
        val playbackState = MutableStateFlow(PlaybackUiState())
        val sessionCoordinator = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        val epoch = sessionCoordinator.activateServerSession(pluginServerId, isLocalFolder = false) {}
        val registry = SingleSourceRegistry(source)
        val listenNowLoader = ListenNowLoader(
            libraryRepository = unusedProxy<LibraryRepository>(),
            subsonicApiClient = unusedProxy<SubsonicApiClient>(),
            sessionCoordinator = sessionCoordinator,
            sourceRegistry = registry,
            snapshotStorage = null,
        )
        val coordinator = PluginLibraryCoordinator(
            scope = this,
            activeServer = activeServer,
            playbackState = playbackState,
            sessionCoordinator = sessionCoordinator,
            listenNowLoader = listenNowLoader,
            refreshSlot = BrowseRefreshSlot(),
            listenNowSections = MutableStateFlow(ListenNowSectionsState()),
            isRefreshing = MutableStateFlow(false),
            selectedFavoritesCategory = MutableStateFlow(FavoritesCategory.SONGS),
            sourceRegistry = registry,
            pluginManager = null,
            snapshotStorage = null,
            getString = { _, _ -> "error" },
            clockMs = { 10_000L },
            onSearchMetadataChanged = {},
        )
        coordinator.updateState {
            PluginLibraryState(
                serverId = pluginServerId,
                isLoggedIn = loggedIn,
                supportsUserAuth = capabilities.supportsUserAuth,
                capabilities = capabilities,
            )
        }
        return Harness(
            scope = this,
            coordinator = coordinator,
            sessionCoordinator = sessionCoordinator,
            initialEpoch = epoch,
        )
    }

    @Test
    fun `cancelling fetchPluginDailyRecommendSongs mid-flight resets isLoadingDailySongs to false`() = runTest(StandardTestDispatcher()) {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Result<PluginDailyRecommendSongs>>()
        val source = object : ControllableMusicSource(pluginServerId, fullCapabilities) {
            override suspend fun getDailyRecommendSongs(): Result<PluginDailyRecommendSongs> {
                started.complete(Unit)
                return gate.await()
            }
        }
        val h = createHarness(source)

        h.coordinator.refreshPluginDailyRecommendations()
        runCurrent()
        started.await()
        assertTrue(h.coordinator.pluginLibraryState.value.isLoadingDailySongs)

        h.coordinator.cancelPluginLibraryJobs()
        advanceUntilIdle()

        assertFalse(h.coordinator.pluginLibraryState.value.isLoadingDailySongs)
        assertNull(h.coordinator.pluginLibraryState.value.dailySongs)
    }

    @Test
    fun `session epoch change mid-flight resets isLoadingDailySongs to false`() = runTest(StandardTestDispatcher()) {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Result<PluginDailyRecommendSongs>>()
        val source = object : ControllableMusicSource(pluginServerId, fullCapabilities) {
            override suspend fun getDailyRecommendSongs(): Result<PluginDailyRecommendSongs> {
                started.complete(Unit)
                return gate.await()
            }
        }
        val h = createHarness(source)

        h.coordinator.refreshPluginDailyRecommendations()
        runCurrent()
        started.await()
        assertTrue(h.coordinator.pluginLibraryState.value.isLoadingDailySongs)

        // Bump session epoch without resetting PluginLibraryState; the in-flight request exits on stale epoch.
        h.sessionCoordinator.activateServerSession(pluginServerId, isLocalFolder = false) {}
        gate.complete(Result.success(PluginDailyRecommendSongs(songs = persistentListOf(sampleSong("stale")))))
        advanceUntilIdle()

        val state = h.coordinator.pluginLibraryState.value
        assertFalse("Stale-epoch return must still clear isLoadingDailySongs", state.isLoadingDailySongs)
        assertNull("Stale-epoch payload must not be written", state.dailySongs)
    }

    @Test
    fun `overlapping daily force-refresh keeps isLoadingDailySongs true until latest request finishes or cancels`() = runTest(StandardTestDispatcher()) {
        val callCount = AtomicInteger(0)
        val req1Started = CompletableDeferred<Unit>()
        val req1Gate = CompletableDeferred<Result<PluginDailyRecommendSongs>>()
        val req2Started = CompletableDeferred<Unit>()
        val req2Gate = CompletableDeferred<Result<PluginDailyRecommendSongs>>()
        val req3Started = CompletableDeferred<Unit>()
        val req3Gate = CompletableDeferred<Result<PluginDailyRecommendSongs>>()

        val source = object : ControllableMusicSource(pluginServerId, fullCapabilities) {
            override suspend fun getDailyRecommendSongs(): Result<PluginDailyRecommendSongs> {
                return when (callCount.incrementAndGet()) {
                    1 -> {
                        req1Started.complete(Unit)
                        req1Gate.await()
                    }
                    2 -> {
                        req2Started.complete(Unit)
                        req2Gate.await()
                    }
                    else -> {
                        req3Started.complete(Unit)
                        req3Gate.await()
                    }
                }
            }
        }
        val h = createHarness(source)

        // Start request 1
        h.coordinator.refreshPluginDailyRecommendations()
        runCurrent()
        req1Started.await()
        assertTrue(h.coordinator.pluginLibraryState.value.isLoadingDailySongs)

        // Start request 2 (cancels request 1)
        h.coordinator.refreshPluginDailyRecommendations()
        runCurrent()
        req2Started.await()
        assertTrue(
            "Cancelled request 1 finally block must NOT clear request 2's isLoadingDailySongs",
            h.coordinator.pluginLibraryState.value.isLoadingDailySongs,
        )

        // Start request 3 (cancels request 2)
        h.coordinator.refreshPluginDailyRecommendations()
        runCurrent()
        req3Started.await()
        assertTrue(h.coordinator.pluginLibraryState.value.isLoadingDailySongs)

        // Complete request 3 cleanly
        req3Gate.complete(Result.success(PluginDailyRecommendSongs(songs = persistentListOf(sampleSong("fresh-3")))))
        advanceUntilIdle()

        val finalState = h.coordinator.pluginLibraryState.value
        assertFalse(finalState.isLoadingDailySongs)
        assertEquals(listOf("fresh-3"), finalState.dailySongs?.songs?.map { it.id })
    }

    @Test
    fun `home account recent songs load resets isLoadingRecent on cancellation, stale epoch, and overlapping refresh`() = runTest(StandardTestDispatcher()) {
        val recentCaps = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsUserAuth = true,
            supportsUserRecentSongs = true,
            supportsDailyRecommendSongs = false,
            supportsUserPlaylists = false,
            supportsUserLikedSongs = false,
        )
        val callCount = AtomicInteger(0)
        val req1Started = CompletableDeferred<Unit>()
        val req1Gate = CompletableDeferred<Result<ImmutableList<Song>>>()
        val req2Started = CompletableDeferred<Unit>()
        val req2Gate = CompletableDeferred<Result<ImmutableList<Song>>>()
        val req3Started = CompletableDeferred<Unit>()
        val req3Gate = CompletableDeferred<Result<ImmutableList<Song>>>()

        val source = object : ControllableMusicSource(pluginServerId, recentCaps) {
            override suspend fun getUserRecentSongs(limit: Int): Result<ImmutableList<Song>> {
                return when (callCount.incrementAndGet()) {
                    1 -> {
                        req1Started.complete(Unit)
                        req1Gate.await()
                    }
                    2 -> {
                        req2Started.complete(Unit)
                        req2Gate.await()
                    }
                    else -> {
                        req3Started.complete(Unit)
                        req3Gate.await()
                    }
                }
            }
        }
        val h = createHarness(source, capabilities = recentCaps)

        // 1. Overlapping force refresh: req2 cancels req1 -> isLoadingRecent stays true until req2 finishes
        h.coordinator.launchPluginHomeAccountData(pluginServerId, h.initialEpoch, force = false)
        runCurrent()
        req1Started.await()
        assertTrue(h.coordinator.pluginLibraryState.value.isLoadingRecent)

        h.coordinator.launchPluginHomeAccountData(pluginServerId, h.initialEpoch, force = true)
        runCurrent()
        req2Started.await()
        assertTrue(
            "Cancelled req1 must not clear req2's isLoadingRecent",
            h.coordinator.pluginLibraryState.value.isLoadingRecent,
        )

        req2Gate.complete(Result.success(persistentListOf(sampleSong("recent-2"))))
        advanceUntilIdle()
        assertFalse(h.coordinator.pluginLibraryState.value.isLoadingRecent)
        assertEquals(listOf("recent-2"), h.coordinator.pluginLibraryState.value.recentSongs.map { it.id })

        // 2. Stale session epoch mid-flight resets isLoadingRecent = false
        h.coordinator.launchPluginHomeAccountData(pluginServerId, h.initialEpoch, force = true)
        runCurrent()
        req3Started.await()
        assertTrue(h.coordinator.pluginLibraryState.value.isLoadingRecent)

        h.sessionCoordinator.activateServerSession(pluginServerId, isLocalFolder = false) {}
        req3Gate.complete(Result.success(persistentListOf(sampleSong("recent-stale"))))
        advanceUntilIdle()
        assertFalse(h.coordinator.pluginLibraryState.value.isLoadingRecent)
        assertEquals(listOf("recent-2"), h.coordinator.pluginLibraryState.value.recentSongs.map { it.id })
    }

    @Test
    fun `paginated library loads reset all isLoading flags on stale epoch, overlapping refresh, and cancelLikedSongsJob`() = runTest(StandardTestDispatcher()) {
        val plCalls = AtomicInteger(0)
        val pl1Started = CompletableDeferred<Unit>()
        val pl1Gate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()
        val pl2Started = CompletableDeferred<Unit>()
        val pl2Gate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()

        val alStarted = CompletableDeferred<Unit>()
        val alGate = CompletableDeferred<Result<PluginCatalogPage<Album>>>()
        val arStarted = CompletableDeferred<Unit>()
        val arGate = CompletableDeferred<Result<PluginCatalogPage<Artist>>>()
        val likedStarted = CompletableDeferred<Unit>()
        val likedGate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
        val subPodStarted = CompletableDeferred<Unit>()
        val subPodGate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()
        val recPodStarted = CompletableDeferred<Unit>()
        val recPodGate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()

        val source = object : ControllableMusicSource(pluginServerId, fullCapabilities) {
            override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> =
                if (plCalls.incrementAndGet() == 1) {
                    pl1Started.complete(Unit)
                    pl1Gate.await()
                } else {
                    pl2Started.complete(Unit)
                    pl2Gate.await()
                }

            override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> {
                alStarted.complete(Unit)
                return alGate.await()
            }

            override suspend fun getUserFollowedArtists(page: Int): Result<PluginCatalogPage<Artist>> {
                arStarted.complete(Unit)
                return arGate.await()
            }

            override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> {
                likedStarted.complete(Unit)
                return likedGate.await()
            }

            override suspend fun getUserSubscribedPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> {
                subPodStarted.complete(Unit)
                return subPodGate.await()
            }

            override suspend fun getRecommendPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> {
                recPodStarted.complete(Unit)
                return recPodGate.await()
            }
        }
        val h = createHarness(source)

        // Overlapping force refresh on playlists
        h.coordinator.ensurePluginPlaylistsLoaded(force = false)
        runCurrent()
        pl1Started.await()
        assertTrue(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)

        h.coordinator.ensurePluginPlaylistsLoaded(force = true)
        runCurrent()
        pl2Started.await()
        assertTrue(
            "Cancelling playlist req1 must not prematurely clear req2's isLoadingPlaylists",
            h.coordinator.pluginLibraryState.value.isLoadingPlaylists,
        )
        pl2Gate.complete(
            Result.success(
                PluginUserPlaylistsPage(
                    created = persistentListOf(samplePlaylist("pl-2")),
                    page = 1,
                    isEnd = true,
                ),
            ),
        )
        advanceUntilIdle()
        assertFalse(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)
        assertEquals(listOf("pl-2"), h.coordinator.pluginLibraryState.value.createdPlaylists.map { it.id })

        // cancelLikedSongsJob() immediately clears isLoadingLikedSongs
        h.coordinator.ensurePluginLikedSongsLoaded(force = false)
        runCurrent()
        likedStarted.await()
        assertTrue(h.coordinator.pluginLibraryState.value.isLoadingLikedSongs)
        h.coordinator.cancelLikedSongsJob()
        advanceUntilIdle()
        assertFalse(h.coordinator.pluginLibraryState.value.isLoadingLikedSongs)

        // Launch albums, artists, subscribed podcasts, recommend podcasts -> bump epoch -> all reset cleanly
        h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
        h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
        h.coordinator.ensurePluginSubscribedPodcastsLoaded(force = false)
        h.coordinator.ensurePluginRecommendPodcastsLoaded(force = false)
        runCurrent()
        alStarted.await()
        arStarted.await()
        subPodStarted.await()
        recPodStarted.await()
        with(h.coordinator.pluginLibraryState.value) {
            assertTrue(isLoadingAlbums)
            assertTrue(isLoadingArtists)
            assertTrue(isLoadingSubscribedPodcasts)
            assertTrue(isLoadingRecommendPodcasts)
        }

        h.sessionCoordinator.activateServerSession(pluginServerId, isLocalFolder = false) {}
        alGate.complete(Result.success(PluginCatalogPage(items = persistentListOf(sampleAlbum("a1")), page = 1, isEnd = true)))
        arGate.complete(Result.success(PluginCatalogPage(items = persistentListOf(sampleArtist("ar1")), page = 1, isEnd = true)))
        subPodGate.complete(Result.success(PluginCatalogPage(items = persistentListOf(samplePodcast("sp1")), page = 1, isEnd = true)))
        recPodGate.complete(Result.success(PluginCatalogPage(items = persistentListOf(samplePodcast("rp1")), page = 1, isEnd = true)))
        advanceUntilIdle()

        with(h.coordinator.pluginLibraryState.value) {
            assertFalse(isLoadingAlbums)
            assertFalse(isLoadingArtists)
            assertFalse(isLoadingSubscribedPodcasts)
            assertFalse(isLoadingRecommendPodcasts)
            assertTrue(savedAlbums.isEmpty())
            assertTrue(followedArtists.isEmpty())
            assertTrue(subscribedPodcasts.isEmpty())
            assertTrue(recommendPodcasts.isEmpty())
        }
    }

    @Test
    fun `custom section loads and cancelPluginLibraryJobs clear all dangling isLoading flags cleanly`() = runTest(StandardTestDispatcher()) {
        val sectionA = PluginLibrarySectionSpec(
            id = "sec-a",
            title = "Section A",
            itemType = PluginItemType.SONG,
            requiresAuth = false,
        )
        val sectionB = PluginLibrarySectionSpec(
            id = "sec-b",
            title = "Section B",
            itemType = PluginItemType.SONG,
            requiresAuth = false,
        )
        val secACalls = AtomicInteger(0)
        val secA1Started = CompletableDeferred<Unit>()
        val secA1Gate = CompletableDeferred<Result<PluginCustomSectionPage>>()
        val secA2Started = CompletableDeferred<Unit>()
        val secA2Gate = CompletableDeferred<Result<PluginCustomSectionPage>>()
        val secBStarted = CompletableDeferred<Unit>()
        val secBGate = CompletableDeferred<Result<PluginCustomSectionPage>>()

        val dailyGate = CompletableDeferred<Result<PluginDailyRecommendSongs>>()
        val plGate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()
        val alGate = CompletableDeferred<Result<PluginCatalogPage<Album>>>()
        val arGate = CompletableDeferred<Result<PluginCatalogPage<Artist>>>()
        val likedGate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
        val subPodGate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()
        val recPodGate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()

        val source = object : ControllableMusicSource(pluginServerId, fullCapabilities) {
            override suspend fun getLibrarySectionItems(
                section: PluginLibrarySectionSpec,
                page: Int,
            ): Result<PluginCustomSectionPage> = when (section.id) {
                "sec-a" -> if (secACalls.incrementAndGet() == 1) {
                    secA1Started.complete(Unit)
                    secA1Gate.await()
                } else {
                    secA2Started.complete(Unit)
                    secA2Gate.await()
                }
                else -> {
                    secBStarted.complete(Unit)
                    secBGate.await()
                }
            }

            override suspend fun getDailyRecommendSongs(): Result<PluginDailyRecommendSongs> = dailyGate.await()
            override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> = plGate.await()
            override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> = alGate.await()
            override suspend fun getUserFollowedArtists(page: Int): Result<PluginCatalogPage<Artist>> = arGate.await()
            override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> = likedGate.await()
            override suspend fun getUserSubscribedPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> = subPodGate.await()
            override suspend fun getRecommendPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> = recPodGate.await()
        }
        val h = createHarness(source)

        // Overlapping force refresh on section A while section B is also loading
        h.coordinator.ensurePluginCustomSectionLoaded(sectionA, force = false)
        h.coordinator.ensurePluginCustomSectionLoaded(sectionB, force = false)
        runCurrent()
        secA1Started.await()
        secBStarted.await()
        assertTrue(h.coordinator.pluginLibraryState.value.customSectionState("sec-a").isLoading)
        assertTrue(h.coordinator.pluginLibraryState.value.customSectionState("sec-b").isLoading)

        h.coordinator.ensurePluginCustomSectionLoaded(sectionA, force = true)
        runCurrent()
        secA2Started.await()
        assertTrue(
            "Cancelling sec-a req1 must not prematurely clear sec-a req2's isLoading",
            h.coordinator.pluginLibraryState.value.customSectionState("sec-a").isLoading,
        )
        assertTrue(h.coordinator.pluginLibraryState.value.customSectionState("sec-b").isLoading)

        secA2Gate.complete(
            Result.success(
                PluginCustomSectionPage(
                    songs = persistentListOf(sampleSong("sec-a-song")),
                    page = 1,
                    isEnd = true,
                ),
            ),
        )
        runCurrent()
        assertFalse(h.coordinator.pluginLibraryState.value.customSectionState("sec-a").isLoading)
        assertNotNull(h.coordinator.pluginLibraryState.value.customSectionState("sec-a").songs.firstOrNull())
        assertTrue(h.coordinator.pluginLibraryState.value.customSectionState("sec-b").isLoading)

        // Start every other loader in parallel, then invoke cancelPluginLibraryJobs()
        h.coordinator.refreshPluginDailyRecommendations()
        h.coordinator.ensurePluginPlaylistsLoaded(force = false)
        h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
        h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
        h.coordinator.ensurePluginLikedSongsLoaded(force = false)
        h.coordinator.ensurePluginSubscribedPodcastsLoaded(force = false)
        h.coordinator.ensurePluginRecommendPodcastsLoaded(force = false)
        runCurrent()

        with(h.coordinator.pluginLibraryState.value) {
            assertTrue(isLoadingDailySongs)
            assertTrue(isLoadingPlaylists)
            assertTrue(isLoadingAlbums)
            assertTrue(isLoadingArtists)
            assertTrue(isLoadingLikedSongs)
            assertTrue(isLoadingSubscribedPodcasts)
            assertTrue(isLoadingRecommendPodcasts)
            assertTrue(customSectionState("sec-b").isLoading)
        }

        h.coordinator.cancelPluginLibraryJobs()
        advanceUntilIdle()

        with(h.coordinator.pluginLibraryState.value) {
            assertFalse(isLoadingDailySongs)
            assertFalse(isLoadingRecent)
            assertFalse(isLoadingPlaylists)
            assertFalse(isLoadingAlbums)
            assertFalse(isLoadingArtists)
            assertFalse(isLoadingLikedSongs)
            assertFalse(isLoadingSubscribedPodcasts)
            assertFalse(isLoadingRecommendPodcasts)
            assertFalse(customSectionState("sec-a").isLoading)
            assertFalse(customSectionState("sec-b").isLoading)
        }
    }
}
