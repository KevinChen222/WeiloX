package com.amplayer.navidrome.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.toListenNowSectionsState
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for v2.0.31 Home visual/behavior upgrades:
 * - Slot 0 exclusive "每日推荐" Hero eyebrow hygiene on plugin feeds
 * - Playlist long-press floating artwork preview & queue/subscribe/detail action dispatch
 * - SWR disk snapshot hydration & preset-governed refresh in [ListenNowLoader]
 * - [PluginLibraryState] recently played albums/playlists tracking & SWR TTL freshness
 */
class PluginSwrAndHomeV31Test {

    private val pluginServerId = ServerId("plugin:demo-stream")

    @After
    fun restoreCachePreset() {
        CacheRuntimePolicy.refreshPreset = CacheRefreshPreset.STANDARD
    }

    private fun samplePlaylist(
        id: String,
        name: String = "Playlist $id",
        coverArtId: String? = "https://example.invalid/pl-$id.jpg",
    ) = Playlist(
        id = id,
        serverId = pluginServerId,
        name = name,
        owner = "Curator",
        songCount = 20,
        coverArtId = coverArtId,
    )

    private fun sampleAlbum(
        id: String,
        title: String = "Album $id",
    ) = Album(
        id = id,
        serverId = pluginServerId,
        title = title,
        displayArtist = "Artist $id",
        coverArtId = "https://example.invalid/al-$id.jpg",
    )

    private fun unusedLibraryRepository(): LibraryRepository =
        Proxy.newProxyInstance(
            LibraryRepository::class.java.classLoader,
            arrayOf(LibraryRepository::class.java),
        ) { _, method, _ ->
            throw AssertionError("Unexpected LibraryRepository.${method.name} call during plugin load")
        } as LibraryRepository

    private fun unusedSubsonicClient(): SubsonicApiClient =
        Proxy.newProxyInstance(
            SubsonicApiClient::class.java.classLoader,
            arrayOf(SubsonicApiClient::class.java),
        ) { _, method, _ ->
            throw AssertionError("Unexpected SubsonicApiClient.${method.name} call during plugin load")
        } as SubsonicApiClient

    private class FakeMusicSource(
        override val serverId: ServerId,
        private val onLoadHomeFeed: suspend () -> Result<PluginHomeShelfFeed>,
    ) : MusicSource {
        override val displayName: String = "Demo Plugin"
        override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT

        override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> = onLoadHomeFeed()

        override suspend fun resolveStream(
            song: Song,
            qualityTier: AudioQualityTier,
            forceRefresh: Boolean,
        ): ResolvedStreamMedia? = null
    }

    private class FakeSourceRegistry(
        private val sourcesById: Map<ServerId, MusicSource>,
    ) : SourceRegistry {
        override val sources: StateFlow<ImmutableList<MusicSource>> =
            MutableStateFlow(persistentListOf(*sourcesById.values.toTypedArray()))

        override fun getSource(serverId: ServerId): MusicSource? = sourcesById[serverId]

        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }

    private class FakeSnapshotStorage(
        var homeSnapshot: PluginSnapshotEntry<PluginHomeShelfFeed>? = null,
    ) : PluginSnapshotStorageController {
        val savedFeeds = mutableListOf<PluginHomeShelfFeed>()

        override suspend fun loadHomeFeedSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginHomeShelfFeed>? =
            homeSnapshot

        override suspend fun saveHomeFeedSnapshot(serverId: ServerId, feed: PluginHomeShelfFeed) {
            savedFeeds += feed
            homeSnapshot = PluginSnapshotEntry(data = feed, savedAtEpochMs = System.currentTimeMillis())
        }
    }

    @Test
    fun `plugin home feed strips daily recommendation eyebrow from all hero cards in slots 1 to N`() {
        val radar = samplePlaylist("pl-radar", name = "Private Radar")
        val dailyMix = samplePlaylist("pl-daily-2", name = "Morning Focus")
        val featuredAlbum = sampleAlbum("al-1", title = "Night Lights")

        val feed = PluginHomeShelfFeed(
            heroItems = persistentListOf(
                PluginShelfItem.PlaylistItem(playlist = radar, eyebrow = "每日推荐"),
                PluginShelfItem.AlbumItem(album = featuredAlbum, eyebrow = "官方日推"),
            ),
            dailyRecommendPlaylists = persistentListOf(dailyMix, radar),
            sections = persistentListOf(
                PluginHomeShelfSection(
                    id = "recommended",
                    title = "推荐歌单",
                    items = persistentListOf(PluginShelfItem.PlaylistItem(dailyMix, eyebrow = "每日推荐")),
                ),
            ),
        )

        val mapped = feed.toListenNowSectionsState()
        assertTrue(mapped.heroItems.isNotEmpty())
        assertTrue(mapped.heroItems.none { isDailyRecommendationHeroLabel(it.eyebrow) })
        assertTrue(
            mapped.heroItems.none { item ->
                val overlay = when (item) {
                    is HomeShelfItem.Album -> item.toHeroEditorialOverlay()
                    is HomeShelfItem.Playlist -> item.toHeroEditorialOverlay()
                    is HomeShelfItem.Podcast -> item.toHeroEditorialOverlay()
                    is HomeShelfItem.SongItem -> item.toHeroEditorialOverlay()
                    is HomeShelfItem.ArtistItem -> item.toHeroEditorialOverlay()
                    is HomeShelfItem.GenreItem -> item.toHeroEditorialOverlay()
                    is HomeShelfItem.ArtistRadioItem -> item.toHeroEditorialOverlay()
                }
                isDailyRecommendationHeroLabel(overlay.genreLabel)
            },
        )

        val resolvedHero = resolveListenNowHeroItems(
            listenNow = mapped,
            effectiveNewest = persistentListOf(),
        )
        assertTrue(resolvedHero.none { isDailyRecommendationHeroLabel(it.eyebrow) })
    }

    @Test
    fun `playlist long-press floating preview configures preview card and dispatches queue, subscribe, and detail actions`() {
        val playlist = samplePlaylist("pl-float", name = "Late Night Synth")
        val state = AmContextMenuState()
        val events = mutableListOf<String>()

        val previewCard = AmContextMenuAlbumPreview(
            title = playlist.name,
            subtitle = "Curator · 20 首曲目",
            coverRequest = null,
            sourceArtworkBoundsInRoot = Rect(16f, 120f, 200f, 304f),
            sourceCornerRadiusDp = 10f,
            customCoverFilePath = "/cache/custom/pl-float.jpg",
            onPreviewClick = { liveBounds ->
                events += "preview_open:${playlist.id}:${liveBounds.width.toInt()}"
                false
            },
        )

        state.showPlaylistMenu(
            playlist = playlist,
            anchorYFraction = 0.4f,
            anchorBoundsInRoot = Rect(16f, 120f, 200f, 304f),
            isDarkSurface = true,
            previewCard = previewCard,
            canToggleSubscribe = true,
            isSubscribed = false,
            subscribeLabel = "收藏歌单",
            unsubscribeLabel = "取消收藏歌单",
            accentColor = Color(0xFFFA233B),
            onPlayNow = { events += "play" },
            onShuffle = { events += "shuffle" },
            onPlayNext = { events += "next" },
            onPlayLater = { events += "later" },
            onToggleSubscribe = { events += "subscribe" },
            onOpenDetail = { events += "open" },
        )

        val req = requireNotNull(state.currentRequest)
        assertNull("Floating preview mode must suppress compact menu header", req.header)
        assertSame(previewCard, req.albumPreview)
        assertEquals("/cache/custom/pl-float.jpg", req.albumPreview?.customCoverFilePath)
        assertEquals(true, req.isDarkSurface)

        assertEquals(
            listOf(
                "play_playlist",
                "shuffle_playlist",
                "play_playlist_next",
                "play_playlist_later",
                "toggle_subscribe_playlist",
                "open_playlist",
            ),
            req.actions.map { it.id },
        )
        assertEquals(
            listOf("Play Now", "Shuffle", "Play Next", "Add to Queue", "收藏歌单", "View Playlist Details"),
            req.actions.map { it.label },
        )

        // Dispatch floating preview card tap handoff + all menu actions
        assertFalse(req.albumPreview!!.onPreviewClick!!.invoke(Rect(0f, 0f, 220f, 220f)))
        req.actions.forEach { req.onAction(it) }
        assertEquals(
            listOf("preview_open:pl-float:220", "play", "shuffle", "next", "later", "subscribe", "open"),
            events,
        )

        // Verify subscribed state switches label to "取消收藏歌单"
        val subscribedState = AmContextMenuState()
        subscribedState.showPlaylistMenu(
            playlist = playlist,
            previewCard = previewCard,
            canToggleSubscribe = true,
            isSubscribed = true,
            subscribeLabel = "收藏歌单",
            unsubscribeLabel = "取消收藏歌单",
            onPlayNow = {},
            onShuffle = {},
            onToggleSubscribe = {},
            onOpenDetail = {},
        )
        val subAction = requireNotNull(subscribedState.currentRequest)
            .actions
            .first { it.id == "toggle_subscribe_playlist" }
        assertEquals("取消收藏歌单", subAction.label)
    }

    @Test
    fun `ListenNowLoader hydrates fresh plugin disk snapshot immediately without network call`() = runBlocking {
        CacheRuntimePolicy.refreshPreset = CacheRefreshPreset.STANDARD
        val nowMs = AtomicLong(1_000_000L)
        val networkCalls = AtomicInteger(0)
        val cachedPlaylist = samplePlaylist("pl-cached", name = "Cached Discovery")
        val cachedFeed = PluginHomeShelfFeed(
            heroItems = persistentListOf(PluginShelfItem.PlaylistItem(cachedPlaylist)),
        )
        val snapshotStorage = FakeSnapshotStorage(
            homeSnapshot = PluginSnapshotEntry(
                data = cachedFeed,
                savedAtEpochMs = nowMs.get() - 30_000L, // Fresh under STANDARD (10 min)
            ),
        )
        val registry = FakeSourceRegistry(
            mapOf(
                pluginServerId to FakeMusicSource(pluginServerId) {
                    networkCalls.incrementAndGet()
                    Result.success(PluginHomeShelfFeed())
                },
            ),
        )
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        val epoch = coordinator.prepareSwitch(pluginServerId)

        val loader = ListenNowLoader(
            libraryRepository = unusedLibraryRepository(),
            subsonicApiClient = unusedSubsonicClient(),
            sessionCoordinator = coordinator,
            sourceRegistry = registry,
            snapshotStorage = snapshotStorage,
            clockMs = { nowMs.get() },
        )

        val existingRecent = HomeShelfItem.Album(sampleAlbum("al-recent"))
        var currentSections = ListenNowSectionsState(recentItems = persistentListOf(existingRecent))
        val refreshEvents = mutableListOf<Boolean>()

        loader.loadPluginSections(
            serverId = pluginServerId,
            epoch = epoch,
            force = false,
            updateSections = { transform -> currentSections = transform(currentSections) },
            onRefreshingChanged = { refreshEvents += it },
        )

        assertEquals(0, networkCalls.get())
        assertTrue("Fresh snapshot hydration must not trigger spinner", refreshEvents.isEmpty())
        assertEquals(listOf("playlist:pl-cached"), currentSections.heroItems.map { it.stableKey })
        assertEquals(listOf("album:al-recent"), currentSections.recentItems.map { it.stableKey })
    }

    @Test
    fun `ListenNowLoader hydrates stale plugin snapshot on frame 1 and silently SWR refreshes in background`() = runBlocking {
        CacheRuntimePolicy.refreshPreset = CacheRefreshPreset.FAST
        val homeTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.HOME_DYNAMIC_FEED)
        val nowMs = AtomicLong(10_000_000L)
        val networkCalls = AtomicInteger(0)

        val staleFeed = PluginHomeShelfFeed(
            heroItems = persistentListOf(PluginShelfItem.PlaylistItem(samplePlaylist("pl-stale"))),
        )
        val freshFeed = PluginHomeShelfFeed(
            heroItems = persistentListOf(PluginShelfItem.PlaylistItem(samplePlaylist("pl-fresh"))),
        )
        val snapshotStorage = FakeSnapshotStorage(
            homeSnapshot = PluginSnapshotEntry(
                data = staleFeed,
                savedAtEpochMs = nowMs.get() - homeTtlMs - 60_000L, // Stale
            ),
        )
        val observedHeroSnapshots = mutableListOf<List<String>>()
        val registry = FakeSourceRegistry(
            mapOf(
                pluginServerId to FakeMusicSource(pluginServerId) {
                    networkCalls.incrementAndGet()
                    Result.success(freshFeed)
                },
            ),
        )
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        val epoch = coordinator.prepareSwitch(pluginServerId)

        val loader = ListenNowLoader(
            libraryRepository = unusedLibraryRepository(),
            subsonicApiClient = unusedSubsonicClient(),
            sessionCoordinator = coordinator,
            sourceRegistry = registry,
            snapshotStorage = snapshotStorage,
            clockMs = { nowMs.get() },
        )

        var currentSections = ListenNowSectionsState()
        val refreshEvents = mutableListOf<Boolean>()

        loader.loadPluginSections(
            serverId = pluginServerId,
            epoch = epoch,
            force = false,
            updateSections = { transform ->
                currentSections = transform(currentSections)
                observedHeroSnapshots += currentSections.heroItems.map { it.stableKey }
            },
            onRefreshingChanged = { refreshEvents += it },
        )

        assertEquals(1, networkCalls.get())
        assertTrue("Stale SWR refresh keeps UI spinner-free", refreshEvents.isEmpty())
        assertEquals(
            listOf(
                listOf("playlist:pl-stale"),
                listOf("playlist:pl-fresh"),
            ),
            observedHeroSnapshots,
        )
        assertEquals(1, snapshotStorage.savedFeeds.size)
        assertSame(freshFeed, snapshotStorage.savedFeeds.single())

        // Force pull-to-refresh bypasses cache, toggles spinner, and persists latest feed
        loader.loadPluginSections(
            serverId = pluginServerId,
            epoch = epoch,
            force = true,
            updateSections = { transform -> currentSections = transform(currentSections) },
            onRefreshingChanged = { refreshEvents += it },
        )
        assertEquals(2, networkCalls.get())
        assertEquals(listOf(true, false), refreshEvents)
    }

    @Test
    fun `PluginLibraryState tracks deduplicated recent albums and playlists and checks SWR TTL freshness`() {
        val plCreated = samplePlaylist("pl-c1", name = "My Favorites")
        val plSubscribed = samplePlaylist("pl-s1", name = "Indie Vibes")
        val al1 = sampleAlbum("al-1", title = "Horizon")

        var state = PluginLibraryState(serverId = pluginServerId, isLoggedIn = true)
            .withRecentlyPlayedItem(HomeShelfItem.Album(al1))
            .withRecentlyPlayedItem(HomeShelfItem.Playlist(plCreated, eyebrow = ""))
            .withRecentlyPlayedItem(HomeShelfItem.Album(al1)) // Moves al1 to head without duplication

        assertEquals(
            listOf("album:al-1", "playlist:pl-c1"),
            state.recentlyPlayedItems.map { it.stableKey },
        )

        // Hydrating disk snapshot preserves live in-memory recent items ahead of snapshot entries
        state = state.withRecentlyPlayedItems(
            listOf(
                HomeShelfItem.Playlist(plSubscribed, eyebrow = ""),
                HomeShelfItem.Playlist(plCreated, eyebrow = ""),
            ),
        )
        assertEquals(
            listOf("album:al-1", "playlist:pl-c1", "playlist:pl-s1"),
            state.recentlyPlayedItems.map { it.stableKey },
        )

        // Merge playlists/albums/artists/likedSongs with snapshot timestamp & check freshness
        val savedAt = 5_000_000L
        state = state
            .copy(
                dailySongs = PluginDailyRecommendSongs(songs = persistentListOf()),
                hasLoadedDailySongs = true,
                dailySongsSavedAtMs = savedAt,
            )
            .mergePlaylistsPage(
                pageResult = PluginUserPlaylistsPage(
                    created = persistentListOf(plCreated),
                    subscribed = persistentListOf(plSubscribed, plCreated),
                    page = 1,
                    isEnd = true,
                ),
                savedAtEpochMs = savedAt,
            )
            .mergeSavedAlbumsPage(
                pageResult = PluginCatalogPage(
                    items = persistentListOf(al1),
                    page = 1,
                    isEnd = true,
                ),
                savedAtEpochMs = savedAt,
            )
            .mergeFollowedArtistsPage(
                pageResult = PluginCatalogPage(
                    items = persistentListOf(Artist(id = "ar-1", serverId = pluginServerId, name = "Artist One")),
                    page = 1,
                    isEnd = true,
                ),
                savedAtEpochMs = savedAt,
            )

        assertEquals(listOf("pl-c1", "pl-s1"), state.recentAccountPlaylists.map { it.id })
        assertNotNull(state.dailySongs)

        val ttl = 60_000L
        assertTrue(state.isDailySongsFresh(nowEpochMs = savedAt + 10_000L, ttlMs = ttl))
        assertFalse(state.isDailySongsFresh(nowEpochMs = savedAt + ttl + 1L, ttlMs = ttl))
        assertTrue(state.isPlaylistsFresh(nowEpochMs = savedAt + 10_000L, ttlMs = ttl))
        assertFalse(state.isPlaylistsFresh(nowEpochMs = savedAt + ttl + 1L, ttlMs = ttl))
        assertTrue(state.isSavedAlbumsFresh(nowEpochMs = savedAt + 10_000L, ttlMs = ttl))
        assertTrue(state.isFollowedArtistsFresh(nowEpochMs = savedAt + 10_000L, ttlMs = ttl))
    }
}
