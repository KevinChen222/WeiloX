package com.amplayer.navidrome.ui.browse

import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryDirectorySection
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumSortComparators
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.ArtistDiscographyGrouper
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ArtistReleaseCategory
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginArtistDetail
import com.amplayer.navidrome.core.source.PluginArtistInfo
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.SubsonicArtistInfo2
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.artist.partitionArtistAlbumsAndAppearsOn
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistExtrasCoordinatorTest {

    private val subsonicServerId = ServerId("srv-navidrome")
    private val localServerId = ServerId("local:folder-1")
    private val pluginServerId = ServerId("plugin:demo")

    private fun song(id: String, serverId: ServerId = subsonicServerId) = Song(
        id = id,
        serverId = serverId,
        title = "Song $id",
        displayArtist = "Artist A",
    )

    private fun artist(id: String, name: String = "Artist $id", serverId: ServerId = subsonicServerId) = Artist(
        id = id,
        serverId = serverId,
        name = name,
    )

    private fun album(
        id: String,
        artistId: String? = "ar-1",
        albumArtists: ImmutableList<ArtistRef> = persistentListOf(),
        releaseTypes: ImmutableList<String> = persistentListOf(),
        year: Int? = 2024,
        serverId: ServerId = subsonicServerId,
    ) = Album(
        id = id,
        serverId = serverId,
        title = "Album $id",
        displayArtist = "Artist",
        artistId = artistId,
        albumArtists = albumArtists,
        releaseTypes = releaseTypes,
        year = year,
    )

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
    fun `subsonic online fetches top songs and artistInfo2 concurrently with server-first priority`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val inFlight = AtomicInteger(0)
        val maxObservedConcurrency = AtomicInteger(0)

        fun recordConcurrency() {
            val active = inFlight.incrementAndGet()
            maxObservedConcurrency.updateAndGet { prev -> maxOf(prev, active) }
        }

        val repo = FakeLibraryRepository(
            topSongsByArtist = persistentListOf(song("room-1")),
        )
        val api = FakeSubsonicApiClient(
            topSongsHandler = { _, _, _ ->
                recordConcurrency()
                if (inFlight.get() >= 2) gate.complete(Unit)
                gate.await()
                inFlight.decrementAndGet()
                persistentListOf(song("srv-1"), song("srv-2"), song("srv-1"))
            },
            artistInfo2Handler = { _, _, _ ->
                recordConcurrency()
                if (inFlight.get() >= 2) gate.complete(Unit)
                gate.await()
                inFlight.decrementAndGet()
                SubsonicArtistInfo2(
                    biography = "<p>Indie band &amp; friends. <a href=\"https://last.fm\">Read more on Last.fm</a>.</p>",
                    similarArtists = persistentListOf(
                        artist("ar-1", "Self"),
                        artist("ar-2", "Similar Two"),
                        artist("ar-3", "Similar Three"),
                        artist("ar-2", "Similar Two Dup"),
                    ),
                )
            },
        )
        val coordinator = ArtistExtrasCoordinator(
            scope = backgroundScope,
            libraryRepository = repo,
            subsonicApiClient = api,
            sessionCoordinator = newSessionCoordinator(subsonicServerId),
            sourceRegistry = null,
            isOfflineMode = { false },
        )

        coordinator.ensureLoaded(subsonicServerId, artistId = "ar-1", artistName = "Band A")
        coordinator.awaitPendingForTest()

        val state = coordinator.observeArtistExtras(subsonicServerId, "ar-1").value
        assertEquals(2, maxObservedConcurrency.get())
        assertEquals(listOf("srv-1", "srv-2"), state.topSongs.map { it.id })
        assertEquals(0, repo.getTopSongsCalls)
        assertEquals("Indie band & friends.", state.biography)
        assertEquals(listOf("ar-2", "ar-3"), state.similarArtists.map { it.id })
        assertTrue(state.hasLoaded)
        assertFalse(state.isLoadingTopSongs)
        assertFalse(state.isLoadingInfo)

        // Recomposition / repeat call does not re-fetch redundantly
        coordinator.ensureLoaded(subsonicServerId, artistId = "ar-1", artistName = "Band A")
        coordinator.awaitPendingForTest()
        assertEquals(1, api.getTopSongsCalls)
        assertEquals(1, api.getArtistInfo2Calls)
    }

    @Test
    fun `subsonic empty top songs falls back to Room getTopSongsByArtist`() = runTest {
        val repo = FakeLibraryRepository(
            topSongsByArtist = persistentListOf(song("room-top-1"), song("room-top-2")),
        )
        val api = FakeSubsonicApiClient(
            topSongsHandler = { _, _, _ -> persistentListOf() },
            artistInfo2Handler = { _, _, _ -> SubsonicArtistInfo2(biography = "Bio text") },
        )
        val coordinator = ArtistExtrasCoordinator(
            scope = backgroundScope,
            libraryRepository = repo,
            subsonicApiClient = api,
            sessionCoordinator = newSessionCoordinator(subsonicServerId),
            sourceRegistry = null,
            isOfflineMode = { false },
        )

        coordinator.ensureLoaded(subsonicServerId, artistId = "ar-1", artistName = "Band A")
        coordinator.awaitPendingForTest()

        val state = coordinator.observeArtistExtras(subsonicServerId, "ar-1").value
        assertEquals(1, api.getTopSongsCalls)
        assertEquals(1, repo.getTopSongsCalls)
        assertEquals(listOf("room-top-1", "room-top-2"), state.topSongs.map { it.id })
        assertEquals("Bio text", state.biography)
    }

    @Test
    fun `subsonic getTopSongs failure gracefully falls back to Room`() = runTest {
        val repo = FakeLibraryRepository(
            topSongsByArtist = persistentListOf(song("room-fallback-1")),
        )
        val api = FakeSubsonicApiClient(
            topSongsHandler = { _, _, _ -> throw IOException("timeout") },
            artistInfo2Handler = { _, _, _ -> throw IOException("timeout") },
        )
        val coordinator = ArtistExtrasCoordinator(
            scope = backgroundScope,
            libraryRepository = repo,
            subsonicApiClient = api,
            sessionCoordinator = newSessionCoordinator(subsonicServerId),
            sourceRegistry = null,
            isOfflineMode = { false },
        )

        coordinator.ensureLoaded(subsonicServerId, artistId = "ar-1", artistName = "Band A")
        coordinator.awaitPendingForTest()

        val state = coordinator.observeArtistExtras(subsonicServerId, "ar-1").value
        assertEquals(listOf("room-fallback-1"), state.topSongs.map { it.id })
        assertNull(state.biography)
        assertTrue(state.similarArtists.isEmpty())
    }

    @Test
    fun `subsonic offline uses Room directly with zero network and upgrades once online`() = runTest {
        var offline = true
        val repo = FakeLibraryRepository(
            topSongsByArtist = persistentListOf(song("room-offline-1")),
        )
        val api = FakeSubsonicApiClient(
            topSongsHandler = { _, _, _ -> persistentListOf(song("online-1")) },
            artistInfo2Handler = { _, _, _ -> SubsonicArtistInfo2(biography = "Online bio") },
        )
        val coordinator = ArtistExtrasCoordinator(
            scope = backgroundScope,
            libraryRepository = repo,
            subsonicApiClient = api,
            sessionCoordinator = newSessionCoordinator(subsonicServerId),
            sourceRegistry = null,
            isOfflineMode = { offline },
        )

        coordinator.ensureLoaded(subsonicServerId, artistId = "ar-1", artistName = "Band A")
        coordinator.awaitPendingForTest()
        val offlineState = coordinator.observeArtistExtras(subsonicServerId, "ar-1").value
        assertEquals(0, api.getTopSongsCalls)
        assertEquals(0, api.getArtistInfo2Calls)
        assertEquals(listOf("room-offline-1"), offlineState.topSongs.map { it.id })

        offline = false
        coordinator.ensureLoaded(subsonicServerId, artistId = "ar-1", artistName = "Band A")
        coordinator.awaitPendingForTest()
        val onlineState = coordinator.observeArtistExtras(subsonicServerId, "ar-1").value
        assertEquals(1, api.getTopSongsCalls)
        assertEquals(1, api.getArtistInfo2Calls)
        assertEquals(listOf("online-1"), onlineState.topSongs.map { it.id })
        assertEquals("Online bio", onlineState.biography)
    }

    @Test
    fun `local folder loads Room top songs and appearsOn with zero network calls`() = runTest {
        val repo = FakeLibraryRepository(
            topSongsByArtist = persistentListOf(song("local-1", localServerId)),
            appearsOnAlbums = persistentListOf(album("ao-1", artistId = "other", serverId = localServerId)),
        )
        val api = FakeSubsonicApiClient()
        val coordinator = ArtistExtrasCoordinator(
            scope = backgroundScope,
            libraryRepository = repo,
            subsonicApiClient = api,
            sessionCoordinator = newSessionCoordinator(localServerId),
            sourceRegistry = null,
            isOfflineMode = { false },
        )

        coordinator.ensureLoaded(localServerId, artistId = "local-ar", artistName = "Local Artist")
        coordinator.awaitPendingForTest()

        val state = coordinator.observeArtistExtras(localServerId, "local-ar").value
        val appearsOn = coordinator.observeAppearsOnAlbums(localServerId, "local-ar").first()
        assertEquals(0, api.getTopSongsCalls)
        assertEquals(0, api.getArtistInfo2Calls)
        assertEquals(listOf("local-1"), state.topSongs.map { it.id })
        assertEquals(listOf("ao-1"), appearsOn.map { it.id })
    }

    @Test
    fun `plugin source calls getArtistInfo only when supported and skips topSongs`() = runTest {
        val repo = FakeLibraryRepository(topSongsByArtist = persistentListOf(song("room-x", pluginServerId)))
        val api = FakeSubsonicApiClient()
        val pluginSource = FakePluginMusicSource(
            serverId = pluginServerId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsArtistInfo = true),
            artistInfo = PluginArtistInfo(
                biography = "<b>Plugin bio</b>",
                similarArtists = persistentListOf(
                    artist("p-sim-1", "Sim 1", pluginServerId),
                    artist("p-ar-1", "Self", pluginServerId),
                ),
            ),
        )
        val registry = SingleSourceRegistry(pluginSource)
        val coordinator = ArtistExtrasCoordinator(
            scope = backgroundScope,
            libraryRepository = repo,
            subsonicApiClient = api,
            sessionCoordinator = newSessionCoordinator(pluginServerId),
            sourceRegistry = registry,
            isOfflineMode = { false },
        )

        coordinator.ensureLoaded(pluginServerId, artistId = "p-ar-1", artistName = "Plugin Artist")
        coordinator.awaitPendingForTest()

        val state = coordinator.observeArtistExtras(pluginServerId, "p-ar-1").value
        assertEquals(0, repo.getTopSongsCalls)
        assertEquals(0, api.getTopSongsCalls)
        assertTrue(state.topSongs.isEmpty())
        assertEquals("Plugin bio", state.biography)
        assertEquals(listOf("p-sim-1"), state.similarArtists.map { it.id })
        assertTrue(coordinator.observeAppearsOnAlbums(pluginServerId, "p-ar-1").first().isEmpty())
    }

    @Test
    fun `cache enforces LRU bound and clearAll resets on session switch`() = runTest {
        val repo = FakeLibraryRepository(topSongsByArtist = persistentListOf(song("room-1")))
        val api = FakeSubsonicApiClient()
        val coordinator = ArtistExtrasCoordinator(
            scope = backgroundScope,
            libraryRepository = repo,
            subsonicApiClient = api,
            sessionCoordinator = newSessionCoordinator(subsonicServerId),
            sourceRegistry = null,
            isOfflineMode = { true },
            cacheLimit = BROWSE_DETAIL_CACHE_LIMIT,
        )

        repeat(BROWSE_DETAIL_CACHE_LIMIT + 8) { idx ->
            coordinator.ensureLoaded(subsonicServerId, artistId = "ar-$idx", artistName = "Artist $idx")
        }
        coordinator.awaitPendingForTest()

        assertEquals(BROWSE_DETAIL_CACHE_LIMIT, coordinator.cacheSizeForTest)
        coordinator.clearAll()
        assertEquals(0, coordinator.cacheSizeForTest)
    }

    @Test
    fun `partitionArtistAlbumsAndAppearsOn separates non-primary albums and sorts consistently inside discography groups`() {
        val studioNew = album("a1", artistId = "ar-1", releaseTypes = persistentListOf("album"), year = 2024)
        val studioOld = album("a2", artistId = "ar-1", releaseTypes = persistentListOf("album"), year = 2020)
        val single = album("s1", artistId = "ar-1", releaseTypes = persistentListOf("single"), year = 2023)
        val guestFromGetArtist = album(
            id = "g1",
            artistId = "other-artist",
            albumArtists = persistentListOf(ArtistRef("other-artist", "Other")),
            releaseTypes = persistentListOf("compilation"),
            year = 2022,
        )
        val guestFromRoom = album("g2", artistId = "other-2", year = 2025)
        val duplicateGuest = album("g1", artistId = "other-artist", year = 2022)

        val (primary, appearsOn) = partitionArtistAlbumsAndAppearsOn(
            artistId = "ar-1",
            isPluginSource = false,
            detailAlbums = listOf(studioOld, studioNew, single, guestFromGetArtist),
            roomAppearsOnAlbums = listOf(guestFromRoom, duplicateGuest, studioNew),
        )

        assertEquals(listOf("a2", "a1", "s1"), primary.map { it.id })
        assertEquals(listOf("g1", "g2"), appearsOn.map { it.id })

        val sortedPrimary = AlbumSortComparators.sortArtistAlbums(primary, ArtistAlbumSortOrder.RELEASE_YEAR_DESC)
        val sortedAppearsOn = AlbumSortComparators.sortArtistAlbums(appearsOn, ArtistAlbumSortOrder.RELEASE_YEAR_DESC)
        val sections = ArtistDiscographyGrouper.group(sortedPrimary, sortedAppearsOn)

        assertEquals(
            listOf(ArtistReleaseCategory.ALBUM, ArtistReleaseCategory.SINGLE, ArtistReleaseCategory.APPEARS_ON),
            sections.map { it.category },
        )
        assertEquals(listOf("a1", "a2"), sections[0].albums.map { it.id })
        assertEquals(listOf("s1"), sections[1].albums.map { it.id })
        assertEquals(listOf("g2", "g1"), sections[2].albums.map { it.id })
    }

    @Test
    fun `plugin artist extras clear cached auth capabilities on auth state change and reload cleanly`() = runTest {
        val repo = FakeLibraryRepository()
        val api = FakeSubsonicApiClient()
        var loggedIn = true
        val pluginSource = FakePluginMusicSource(
            serverId = pluginServerId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsArtistInfo = true),
            artistInfoHandler = {
                PluginArtistInfo(
                    biography = if (loggedIn) "Authed bio" else "Guest bio",
                    actions = com.amplayer.navidrome.core.source.PluginArtistActionCapabilities(
                        canPlay = loggedIn,
                        canShare = true,
                        followCapability = com.amplayer.navidrome.core.source.PluginArtistFollowCapability.READ_ONLY,
                        isFollowed = loggedIn,
                    ),
                )
            },
        )
        val coordinator = ArtistExtrasCoordinator(
            scope = backgroundScope,
            libraryRepository = repo,
            subsonicApiClient = api,
            sessionCoordinator = newSessionCoordinator(pluginServerId),
            sourceRegistry = SingleSourceRegistry(pluginSource),
            isOfflineMode = { false },
        )

        coordinator.ensureLoaded(pluginServerId, artistId = "ar-auth", artistName = "Band Auth")
        coordinator.awaitPendingForTest()
        val before = coordinator.observeArtistExtras(pluginServerId, "ar-auth").value
        assertEquals("Authed bio", before.biography)
        assertEquals(true, before.actionCapabilities?.canPlay)
        assertEquals(true, before.actionCapabilities?.isFollowed)

        loggedIn = false
        coordinator.onAuthStateChanged(pluginServerId)
        assertFalse(coordinator.observeArtistExtras(pluginServerId, "ar-auth").value.hasLoaded)

        coordinator.ensureLoaded(pluginServerId, artistId = "ar-auth", artistName = "Band Auth", force = false)
        coordinator.awaitPendingForTest()
        val after = coordinator.observeArtistExtras(pluginServerId, "ar-auth").value
        assertEquals("Guest bio", after.biography)
        assertEquals(false, after.actionCapabilities?.canPlay)
        assertEquals(false, after.actionCapabilities?.isFollowed)
    }

    @Test
    fun `plugin artist avatar hydrates from getArtistInfo, openArtist upgrade, and followedArtists without race loss`() = runTest {
        val repo = FakeLibraryRepository()
        val api = FakeSubsonicApiClient()
        val artistDetailGate = CompletableDeferred<Unit>()
        val latestAlbum = album("al-2026", artistId = "ar-oasis", year = 2026, serverId = pluginServerId)
            .copy(coverArtId = "https://cdn.example.com/album_2026.jpg")
        val pluginSource = FakePluginMusicSource(
            serverId = pluginServerId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsArtistInfo = true),
            artistInfoHandler = { artist ->
                when (artist.id) {
                    "ar-oasis" -> PluginArtistInfo(
                        biography = "Manchester rock band",
                        avatarUrl = "https://cdn.example.com/oasis_photo.jpg",
                    )
                    else -> null
                }
            },
            artistDetailHandler = { artist, _ ->
                if (artist.id == "ar-oasis") {
                    // Wait until getArtistInfo has already hydrated to exercise commit ordering
                    artistDetailGate.await()
                    PluginArtistDetail(
                        artist = artist, // lacks avatar (old plugin without getArtistWorks.artistItem)
                        albums = PluginCatalogPage(items = persistentListOf(latestAlbum), page = 1, isEnd = true),
                    )
                } else {
                    PluginArtistDetail(
                        artist = artist,
                        albums = PluginCatalogPage(items = persistentListOf(latestAlbum), page = 1, isEnd = true),
                    )
                }
            },
        )
        val registry = SingleSourceRegistry(pluginSource)
        val followedAdele = Artist(
            id = "ar-adele",
            serverId = pluginServerId,
            name = "Adele",
            coverArtId = "https://cdn.example.com/adele_followed.jpg",
            artistImageUrl = "https://cdn.example.com/adele_followed.jpg",
        )
        val libraryState = PluginLibraryState(
            serverId = pluginServerId,
            followedArtists = persistentListOf(followedAdele),
        )
        val detailCoordinator = DetailRouteCoordinator(
            scope = backgroundScope,
            activeServer = MutableStateFlow(null),
            libraryRepository = repo,
            subsonicApiClient = api,
            sessionCoordinator = newSessionCoordinator(pluginServerId),
            sourceRegistry = registry,
            isOfflineMode = { false },
            getString = { _, _ -> "" },
            currentPluginLibraryState = { libraryState },
            updatePluginLibraryState = {},
        )

        // 1. Open Oasis via ArtistRef (coverArtId = null); getArtistInfo completes BEFORE getArtistDetail
        detailCoordinator.prepareArtistByRef(pluginServerId, ArtistRef(id = "ar-oasis", name = "Oasis"))
        val oasisKey = DetailRouteKey(pluginServerId, "ar-oasis")
        // Wait for getArtistInfo to hydrate while getArtistDetail is still suspended on artistDetailGate
        detailCoordinator.awaitPendingArtistExtrasForTest()
        val oasisExtras = detailCoordinator.observeArtistExtras(pluginServerId, "ar-oasis").value
        assertTrue("Expected extras loaded, got $oasisExtras", oasisExtras.hasLoaded)
        assertEquals(
            "https://cdn.example.com/oasis_photo.jpg",
            oasisExtras.artistAvatarUrl,
        )
        assertEquals(
            "https://cdn.example.com/oasis_photo.jpg",
            detailCoordinator.artistDetailCache.snapshot(oasisKey, ArtistWithAlbums::artist).summary?.coverArtId,
        )
        artistDetailGate.complete(Unit)
        detailCoordinator.awaitPendingDetailRefreshes()

        val oasisSnapshot = detailCoordinator.artistDetailCache.snapshot(oasisKey, ArtistWithAlbums::artist)
        assertEquals("https://cdn.example.com/oasis_photo.jpg", oasisSnapshot.detail?.artist?.coverArtId)
        assertEquals("https://cdn.example.com/oasis_photo.jpg", oasisSnapshot.detail?.artist?.artistImageUrl)
        assertEquals(listOf("al-2026"), oasisSnapshot.detail?.albums?.map { it.id })

        // 2. Open an artist via ArtistRef (no getArtistInfo avatar), then later openArtist with real avatar upgrades cache
        detailCoordinator.prepareArtistByRef(pluginServerId, ArtistRef(id = "ar-blur", name = "Blur"))
        detailCoordinator.awaitPendingDetailRefreshes()
        detailCoordinator.awaitPendingArtistExtrasForTest()
        val blurKey = DetailRouteKey(pluginServerId, "ar-blur")
        assertNull(detailCoordinator.artistDetailCache.snapshot(blurKey, ArtistWithAlbums::artist).detail?.artist?.coverArtId)

        val blurWithAvatar = Artist(
            id = "ar-blur",
            serverId = pluginServerId,
            name = "Blur",
            coverArtId = "https://cdn.example.com/blur_search.jpg",
            artistImageUrl = "https://cdn.example.com/blur_search.jpg",
        )
        detailCoordinator.openArtist(blurWithAvatar)
        detailCoordinator.awaitPendingDetailRefreshes()
        val upgradedBlur = detailCoordinator.artistDetailCache.snapshot(blurKey, ArtistWithAlbums::artist)
        assertEquals("https://cdn.example.com/blur_search.jpg", upgradedBlur.summary?.coverArtId)
        assertEquals("https://cdn.example.com/blur_search.jpg", upgradedBlur.detail?.artist?.coverArtId)
        assertEquals("https://cdn.example.com/blur_search.jpg", upgradedBlur.detail?.artist?.artistImageUrl)

        // 3. Open followed artist via ArtistRef immediately reuses in-memory followedArtists avatar
        detailCoordinator.prepareArtistByRef(pluginServerId, ArtistRef(id = "ar-adele", name = "Adele"))
        val adeleKey = DetailRouteKey(pluginServerId, "ar-adele")
        assertEquals(
            "https://cdn.example.com/adele_followed.jpg",
            detailCoordinator.artistDetailCache.snapshot(adeleKey, ArtistWithAlbums::artist).summary?.coverArtId,
        )
    }

    private class SingleSourceRegistry(private val source: MusicSource) : SourceRegistry {
        override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(persistentListOf(source))
        override fun getSource(serverId: ServerId): MusicSource? = source.takeIf { it.serverId == serverId }
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }

    private class FakePluginMusicSource(
        override val serverId: ServerId,
        override val capabilities: SourceCapabilities,
        private val artistInfo: PluginArtistInfo? = null,
        private val artistInfoHandler: (suspend (Artist) -> PluginArtistInfo?)? = null,
        private val artistDetailHandler: (suspend (Artist, Int) -> PluginArtistDetail)? = null,
    ) : MusicSource {
        override val displayName: String = "Demo Plugin"
        override suspend fun resolveStream(
            song: Song,
            qualityTier: AudioQualityTier,
            forceRefresh: Boolean,
        ): ResolvedStreamMedia? = null
        override suspend fun getArtistInfo(artist: Artist): Result<PluginArtistInfo?> =
            Result.success(artistInfoHandler?.invoke(artist) ?: artistInfo)
        override suspend fun getArtistDetail(artist: Artist, page: Int): Result<PluginArtistDetail> =
            artistDetailHandler?.let { Result.success(it(artist, page)) } ?: super.getArtistDetail(artist, page)
    }

    private class FakeLibraryRepository(
        private val topSongsByArtist: ImmutableList<Song> = persistentListOf(),
        private val appearsOnAlbums: ImmutableList<Album> = persistentListOf(),
    ) : LibraryRepository {
        var getTopSongsCalls = 0

        override suspend fun getTopSongsByArtist(
            serverId: ServerId,
            artistId: String,
            limit: Int,
        ): ImmutableList<Song> {
            getTopSongsCalls += 1
            return topSongsByArtist.take(limit).toImmutableList()
        }

        override fun observeAppearsOnAlbumsByArtist(
            serverId: ServerId,
            artistId: String,
        ): Flow<ImmutableList<Album>> = flowOf(appearsOnAlbums)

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

    private class FakeSubsonicApiClient(
        private val topSongsHandler: suspend (ServerId, String, Int) -> ImmutableList<Song> = { _, _, _ -> persistentListOf() },
        private val artistInfo2Handler: suspend (ServerId, String, Int) -> SubsonicArtistInfo2 = { _, _, _ -> SubsonicArtistInfo2() },
    ) : SubsonicApiClient {
        var getTopSongsCalls = 0
        var getArtistInfo2Calls = 0

        override suspend fun getTopSongs(serverId: ServerId, artistName: String, count: Int): ImmutableList<Song> {
            getTopSongsCalls += 1
            return topSongsHandler(serverId, artistName, count)
        }

        override suspend fun getArtistInfo2(serverId: ServerId, artistId: String, count: Int): SubsonicArtistInfo2 {
            getArtistInfo2Calls += 1
            return artistInfo2Handler(serverId, artistId, count)
        }

        override suspend fun getOpenSubsonicExtensions(baseUrl: String, fallbackUrl: String?, allowInsecureHttp: Boolean, pinnedCertSha256: String?) = OpenSubsonicCapabilities()
        override suspend fun ping(server: ServerConfig, secret: String) = PingResult()
        override suspend fun ping(serverId: ServerId) = PingResult()
        override suspend fun getAlbumList2(serverId: ServerId, type: AlbumListType, size: Int, offset: Int, genre: String?, musicFolderId: String?, fromYear: Int?, toYear: Int?): ImmutableList<Album> = persistentListOf()
        override suspend fun getAlbum(serverId: ServerId, albumId: String): AlbumWithSongs = error("unused")
        override suspend fun getArtists(serverId: ServerId, musicFolderId: String?): ImmutableList<Artist> = persistentListOf()
        override suspend fun getArtist(serverId: ServerId, artistId: String): ArtistWithAlbums = error("unused")
        override suspend fun getPlaylists(serverId: ServerId, username: String?): ImmutableList<Playlist> = persistentListOf()
        override suspend fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs = error("unused")
        override suspend fun getGenres(serverId: ServerId): ImmutableList<Genre> = persistentListOf()
        override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?): StarredItems = StarredItems()
        override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> = persistentListOf()
        override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?) = IndexesResult()
        override suspend fun search3(serverId: ServerId, query: String, artistCount: Int, artistOffset: Int, albumCount: Int, albumOffset: Int, songCount: Int, songOffset: Int, musicFolderId: String?) = SearchResults()
        override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int): ImmutableList<Song> = persistentListOf()
        override suspend fun getRandomSongs(serverId: ServerId, size: Int, genre: String?, musicFolderId: String?): ImmutableList<Song> = persistentListOf()
        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
    }
}
