package com.amplayer.navidrome.ui.browse

import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryDirectorySection
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginArtistInfo
import com.amplayer.navidrome.core.source.PluginArtistSectionKind
import com.amplayer.navidrome.core.source.PluginArtistSectionSpec
import com.amplayer.navidrome.core.source.PluginArtistSectionsResult
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginCustomSectionPage
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.RouteDetailStateCache
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.customSection
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.podcast
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.song
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginListSwrCachingTest {

    private fun newSessionCoordinator(activeServerId: ServerId): ServerSessionCoordinator {
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        coordinator.activateServerSession(
            nextServerId = activeServerId,
            isLocalFolder = activeServerId.isLocalFolderId,
            onSameServerRefreshReset = {},
        )
        return coordinator
    }

    @Test
    fun `PluginCustomSectionsLoader reuses fresh cache, silently revalidates stale without skeleton, and preserves content on transient error`() =
        runTest(StandardTestDispatcher()) {
            val nowMs = AtomicLong(1_000L)
            val calls = AtomicInteger(0)
            var gate: CompletableDeferred<Result<PluginCustomSectionPage>>? = null
            val section = customSection("featured-charts")

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getLibrarySectionItems(
                    section: PluginLibrarySectionSpec,
                    page: Int,
                ): Result<PluginCustomSectionPage> {
                    val c = calls.incrementAndGet()
                    gate?.let { return it.await() }
                    return Result.success(
                        PluginCustomSectionPage(songs = persistentListOf(song("chart-v$c")), page = 1, isEnd = true),
                    )
                }
            }
            val h = createPluginCoordinatorHarness(sources = listOf(source), clockMs = { nowMs.get() })
            try {
                // 1. Initial load populates section
                h.coordinator.ensurePluginCustomSectionLoaded(section, force = false)
                advanceUntilIdle()
                assertEquals(1, calls.get())
                assertEquals(listOf("chart-v1"), h.coordinator.pluginLibraryState.value.customSectionState(section.id).songs.map { it.id })

                // 2. Reopen inside fresh TTL -> 0 network calls
                nowMs.addAndGet(RouteDetailStateCache.FRESH_TTL_MS - 10_000L)
                h.coordinator.ensurePluginCustomSectionLoaded(section, force = false)
                advanceUntilIdle()
                assertEquals(1, calls.get())

                // 3. Advance past fresh TTL -> silent SWR refresh keeps content visible with isLoading = false
                nowMs.addAndGet(20_000L)
                val swrGate = CompletableDeferred<Result<PluginCustomSectionPage>>()
                gate = swrGate
                h.coordinator.ensurePluginCustomSectionLoaded(section, force = false)
                runCurrent()
                val duringSwr = h.coordinator.pluginLibraryState.value.customSectionState(section.id)
                assertFalse("Silent SWR refresh must not flash skeleton", duringSwr.isLoading)
                assertEquals(listOf("chart-v1"), duringSwr.songs.map { it.id })

                swrGate.complete(
                    Result.success(PluginCustomSectionPage(songs = persistentListOf(song("chart-v2")), page = 1, isEnd = true)),
                )
                advanceUntilIdle()
                assertEquals(2, calls.get())
                assertEquals(listOf("chart-v2"), h.coordinator.pluginLibraryState.value.customSectionState(section.id).songs.map { it.id })

                // 4. Transient error during silent SWR preserves existing list and avoids error screen
                nowMs.addAndGet(RouteDetailStateCache.FRESH_TTL_MS + 5_000L)
                val errGate = CompletableDeferred<Result<PluginCustomSectionPage>>()
                gate = errGate
                h.coordinator.ensurePluginCustomSectionLoaded(section, force = false)
                runCurrent()
                errGate.complete(Result.failure(IOException("transient timeout")))
                advanceUntilIdle()
                val afterErr = h.coordinator.pluginLibraryState.value.customSectionState(section.id)
                assertEquals(3, calls.get())
                assertEquals(listOf("chart-v2"), afterErr.songs.map { it.id })
                assertNull(afterErr.errorMessage)
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `PluginRecommendPodcastsLoader skips fresh reopen and silently revalidates stale without skeleton`() =
        runTest(StandardTestDispatcher()) {
            val nowMs = AtomicLong(2_000L)
            val calls = AtomicInteger(0)
            var gate: CompletableDeferred<Result<PluginCatalogPage<Podcast>>>? = null

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getRecommendPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> {
                    val c = calls.incrementAndGet()
                    gate?.let { return it.await() }
                    return Result.success(PluginCatalogPage(items = persistentListOf(podcast("rec-v$c")), page = 1, isEnd = true))
                }
            }
            val h = createPluginCoordinatorHarness(sources = listOf(source), clockMs = { nowMs.get() })
            try {
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(1, calls.get())
                assertEquals(listOf("rec-v1"), h.coordinator.pluginLibraryState.value.recommendPodcasts.map { it.id })

                // Fresh hit -> 0 network calls
                nowMs.addAndGet(60_000L)
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(1, calls.get())

                // Stale hit -> silent background refresh with isLoadingRecommendPodcasts = false
                nowMs.addAndGet(RouteDetailStateCache.FRESH_TTL_MS)
                val swrGate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()
                gate = swrGate
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = false)
                runCurrent()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingRecommendPodcasts)
                assertEquals(listOf("rec-v1"), h.coordinator.pluginLibraryState.value.recommendPodcasts.map { it.id })

                swrGate.complete(Result.success(PluginCatalogPage(items = persistentListOf(podcast("rec-v2")), page = 1, isEnd = true)))
                advanceUntilIdle()
                assertEquals(2, calls.get())
                assertEquals(listOf("rec-v2"), h.coordinator.pluginLibraryState.value.recommendPodcasts.map { it.id })
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `PluginArtistSectionsCoordinator and ArtistExtrasCoordinator support fresh skip and silent stale revalidation`() = runTest {
        val nowMs = AtomicLong(1_000L)
        val sectionsCalls = AtomicInteger(0)
        val infoCalls = AtomicInteger(0)
        var sectionsGate: CompletableDeferred<Unit>? = null
        var infoGate: CompletableDeferred<Unit>? = null

        val artist = Artist(id = "ar-1", serverId = serverAId, name = "Artist One")
        val source = object : MusicSource {
            override val serverId: ServerId = serverAId
            override val displayName: String = "Demo"
            override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsArtistInfo = true,
                supportsArtistSections = true,
            )
            override suspend fun resolveStream(song: Song, qualityTier: AudioQualityTier, forceRefresh: Boolean): ResolvedStreamMedia? = null
            override suspend fun getArtistSections(artist: Artist): Result<PluginArtistSectionsResult?> {
                val c = sectionsCalls.incrementAndGet()
                sectionsGate?.await()
                return Result.success(
                    PluginArtistSectionsResult(
                        sections = persistentListOf(
                            PluginArtistSectionSpec(
                                id = "top",
                                kind = PluginArtistSectionKind.TOP_SONGS,
                                title = "Top V$c",
                                itemType = PluginItemType.SONG,
                                items = persistentListOf(PluginShelfItem.SongItem(song("top-v$c"))),
                                isEnd = true,
                            ),
                        ),
                    ),
                )
            }
            override suspend fun getArtistInfo(artist: Artist): Result<PluginArtistInfo?> {
                val c = infoCalls.incrementAndGet()
                infoGate?.await()
                return Result.success(PluginArtistInfo(biography = "Bio V$c"))
            }
        }
        val registry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(persistentListOf(source))
            override fun getSource(serverId: ServerId): MusicSource? = source.takeIf { it.serverId == serverId }
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }
        val session = newSessionCoordinator(serverAId)
        val sectionsCoord = PluginArtistSectionsCoordinator(
            scope = this,
            sessionCoordinator = session,
            sourceRegistry = registry,
            isOfflineMode = { false },
            clockMs = { nowMs.get() },
        )
        val extrasCoord = ArtistExtrasCoordinator(
            scope = this,
            libraryRepository = NoOpLibraryRepository(),
            sessionCoordinator = session,
            sourceRegistry = registry,
            isOfflineMode = { false },
            clockMs = { nowMs.get() },
        )

        sectionsCoord.ensureLoaded(serverAId, artist)
        extrasCoord.ensureLoaded(serverAId, artist.id, artist.name, artist)
        sectionsCoord.awaitPendingForTest()
        extrasCoord.awaitPendingForTest()
        assertEquals(1, sectionsCalls.get())
        assertEquals(1, infoCalls.get())

        // Inside fresh window -> 0 network calls
        nowMs.addAndGet(30_000L)
        sectionsCoord.ensureLoaded(serverAId, artist)
        extrasCoord.ensureLoaded(serverAId, artist.id, artist.name, artist)
        sectionsCoord.awaitPendingForTest()
        extrasCoord.awaitPendingForTest()
        assertEquals(1, sectionsCalls.get())
        assertEquals(1, infoCalls.get())

        // Past fresh window -> keeps Loaded / Bio visible with 0 loading skeleton while silently refreshing
        nowMs.addAndGet(RouteDetailStateCache.FRESH_TTL_MS)
        val sGate = CompletableDeferred<Unit>()
        val iGate = CompletableDeferred<Unit>()
        sectionsGate = sGate
        infoGate = iGate

        sectionsCoord.ensureLoaded(serverAId, artist)
        extrasCoord.ensureLoaded(serverAId, artist.id, artist.name, artist)
        testScheduler.runCurrent()

        val secStateDuringSwr = sectionsCoord.observeArtistSections(serverAId, artist.id).value
        assertTrue("Sections must remain Loaded during SWR", secStateDuringSwr is PluginArtistSectionsLoadState.Loaded)
        assertEquals("Top V1", (secStateDuringSwr as PluginArtistSectionsLoadState.Loaded).result.sections.first().title)

        val extrasDuringSwr = extrasCoord.observeArtistExtras(serverAId, artist.id).value
        assertFalse("Extras must not flash loading during SWR", extrasDuringSwr.isLoadingInfo)
        assertEquals("Bio V1", extrasDuringSwr.biography)

        sGate.complete(Unit)
        iGate.complete(Unit)
        sectionsCoord.awaitPendingForTest()
        extrasCoord.awaitPendingForTest()

        assertEquals(2, sectionsCalls.get())
        assertEquals(2, infoCalls.get())
        assertEquals(
            "Top V2",
            (sectionsCoord.observeArtistSections(serverAId, artist.id).value as PluginArtistSectionsLoadState.Loaded).result.sections.first().title,
        )
        assertEquals("Bio V2", extrasCoord.observeArtistExtras(serverAId, artist.id).value.biography)
    }

    @Test
    fun `DetailRouteCoordinator onPluginAuthStateChanged isolates detail caches across accounts on same server`() = runTest {
        val nowMs = AtomicLong(1_000L)
        val serverBId = ServerId("plugin:other-source")
        val albumCalls = AtomicInteger(0)
        val albA = Album(id = "alb-1", serverId = serverAId, title = "Account A Album", displayArtist = "Artist", songCount = 1)
        val albB = Album(id = "alb-1", serverId = serverBId, title = "Server B Album", displayArtist = "Artist", songCount = 1)

        val sourceA = object : MusicSource {
            override val serverId: ServerId = serverAId
            override val displayName: String = "SourceA"
            override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT
            override suspend fun resolveStream(song: Song, qualityTier: AudioQualityTier, forceRefresh: Boolean): ResolvedStreamMedia? = null
            override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> {
                val c = albumCalls.incrementAndGet()
                return Result.success(
                    PluginAlbumDetail(
                        album = album.copy(title = "Fetched #$c"),
                        page = PluginCatalogPage(items = persistentListOf(song("s-$c")), page = 1, isEnd = true),
                    ),
                )
            }
        }
        val registry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(persistentListOf(sourceA))
            override fun getSource(serverId: ServerId): MusicSource? = sourceA.takeIf { it.serverId == serverId }
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }
        var libState = PluginLibraryState(serverId = serverAId, isLoggedIn = true, authRevision = 1L)
        val coordinator = DetailRouteCoordinator(
            scope = backgroundScope,
            activeServer = MutableStateFlow(serverA),
            libraryRepository = NoOpLibraryRepository(),
            sessionCoordinator = newSessionCoordinator(serverAId),
            sourceRegistry = registry,
            isOfflineMode = { false },
            getString = { _, _ -> "" },
            currentPluginLibraryState = { libState },
            updatePluginLibraryState = { libState = it(libState) },
            clockMs = { nowMs.get() },
        )

        coordinator.openAlbum(albA)
        coordinator.awaitPendingDetailRefreshes()
        coordinator.albumDetailCache.putDetail(
            DetailRouteKey(serverBId, albB.id),
            AlbumWithSongs(albB, persistentListOf(song("sb-1"))),
            AlbumWithSongs::album,
        )
        assertEquals(1, albumCalls.get())
        assertTrue(coordinator.albumDetailCache.hasDetail(DetailRouteKey(serverAId, albA.id)))

        // Auth change on serverA evicts serverA's cache without touching serverB
        libState = libState.copy(authRevision = 2L)
        coordinator.onPluginAuthStateChanged(serverAId)
        assertFalse(coordinator.albumDetailCache.hasDetail(DetailRouteKey(serverAId, albA.id)))
        assertTrue(coordinator.albumDetailCache.hasDetail(DetailRouteKey(serverBId, albB.id)))

        // Reopening albA under Account 2 fetches fresh data
        coordinator.openAlbum(albA)
        coordinator.awaitPendingDetailRefreshes()
        assertEquals(2, albumCalls.get())
        assertEquals("Fetched #2", coordinator.albumDetailCache.snapshot(DetailRouteKey(serverAId, albA.id), AlbumWithSongs::album).detail?.album?.title)
    }

    @Test
    fun `SearchBrowseCoordinator reuses fresh query snapshot with zero network, silently revalidates stale, and isolates auth`() =
        runTest(StandardTestDispatcher()) {
            val nowMs = AtomicLong(1_000L)
            val authRevision = AtomicLong(1L)
            val searchCalls = mutableMapOf<String, Int>()
            val activeServer = MutableStateFlow<ServerConfig?>(serverA)
            val session = newSessionCoordinator(serverAId)

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun search(query: String, type: PluginSearchType, page: Int): Result<PluginSearchResult> {
                    val count = (searchCalls[query] ?: 0) + 1
                    searchCalls[query] = count
                    return Result.success(
                        PluginSearchResult(
                            query = query,
                            type = type,
                            page = page,
                            isEnd = true,
                            songs = persistentListOf(song("$query-v$count")),
                        ),
                    )
                }
            }
            val registry = object : SourceRegistry {
                override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(listOf<MusicSource>(source).toImmutableList())
                override fun getSource(serverId: ServerId): MusicSource? = source.takeIf { it.serverId == serverId }
                override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
            }
            val coordScope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + StandardTestDispatcher(testScheduler),
            )
            val coord = SearchBrowseCoordinator(
                scope = coordScope,
                activeServer = activeServer,
                libraryRepository = NoOpLibraryRepository(),
                sessionCoordinator = session,
                sourceRegistry = registry,
                getString = { _, _ -> "" },
                authRevisionProvider = { authRevision.get() },
                clockMs = { nowMs.get() },
            )
            coord.startObservers()
            try {

            // 1. Search "alpha" -> fetches once
            coord.updateSearchQuery("alpha")
            advanceTimeBy(400L)
            advanceUntilIdle()
            assertEquals(1, searchCalls["alpha"])
            assertEquals(listOf("alpha-v1"), coord.pluginSearchState.value.songs.map { it.id })

            // 2. Search "beta" -> fetches once
            coord.updateSearchQuery("beta")
            advanceTimeBy(400L)
            advanceUntilIdle()
            assertEquals(1, searchCalls["beta"])

            // 3. Re-enter "alpha" within fresh TTL -> instant restore, 0 network calls, 0 loading spinner!
            nowMs.addAndGet(30_000L)
            coord.updateSearchQuery("alpha")
            runCurrent()
            assertFalse(coord.pluginSearchState.value.isLoadingInitial)
            assertEquals(listOf("alpha-v1"), coord.pluginSearchState.value.songs.map { it.id })
            advanceTimeBy(400L)
            advanceUntilIdle()
            assertEquals(1, searchCalls["alpha"])

            // 4. Advance past fresh TTL, switch away & back to "alpha" -> instant stale render + silent refresh in-place
            coord.updateSearchQuery("beta")
            advanceUntilIdle()
            assertEquals("beta", coord.pluginSearchState.value.query)
            nowMs.addAndGet(RouteDetailStateCache.FRESH_TTL_MS + 10_000L)
            coord.updateSearchQuery("alpha")
            advanceUntilIdle()
            assertEquals(2, searchCalls["alpha"])
            assertEquals(listOf("alpha-v2"), coord.pluginSearchState.value.songs.map { it.id })

            // 5. Explicit refreshSearch invalidates cached snapshot and reloads
            coord.refreshSearch()
            advanceUntilIdle()
            assertEquals(3, searchCalls["alpha"])
            assertEquals(listOf("alpha-v3"), coord.pluginSearchState.value.songs.map { it.id })

            // 6. Auth revision change isolates cached snapshots
            authRevision.set(2L)
            coord.onPluginAuthStateChanged(serverAId)
            coord.updateSearchQuery("beta")
            advanceTimeBy(400L)
            advanceUntilIdle()
            assertEquals(2, searchCalls["beta"])
            } finally {
                coordScope.coroutineContext[Job]?.cancel()
            }
        }

    private class NoOpLibraryRepository : LibraryRepository {
        override suspend fun refreshDirectoryIfStale(serverId: ServerId, section: LibraryDirectorySection, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override suspend fun reconcileStarred(serverId: ServerId, musicFolderId: String?, afterQueueDrain: Boolean): Result<Unit> = Result.success(Unit)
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
