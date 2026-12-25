package com.amplayer.navidrome.ui

import android.content.Intent
import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.core.source.PluginUpdateAvailability
import com.amplayer.navidrome.core.source.PluginUpdateResult
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.data.RecentlyPlayedContainerStorage
import com.amplayer.navidrome.data.RecentlyPlayedContainerStore
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.local.LocalFolderScanSummary
import com.amplayer.navidrome.local.LocalFolderStats
import java.io.File
import java.nio.file.Files
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecentlyPlayedRecordingTest {

    private val testDispatcher = StandardTestDispatcher()

    private val pluginServerId = ServerId.forPlugin("recent-guard")
    private val pluginServer = ServerConfig(
        id = pluginServerId,
        name = "Recent Guard Plugin",
        primaryUrl = "plugin://recent-guard",
        username = "",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        kind = ServerKind.PLUGIN,
        isActive = true,
    )

    private val subsonicServerId = ServerId("srv-subsonic-recent")
    private val subsonicServer = ServerConfig(
        id = subsonicServerId,
        name = "Home NAS",
        primaryUrl = "https://nas.example.com",
        username = "listener",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        kind = ServerKind.SUBSONIC,
        isActive = true,
    )

    private val localServerId = ServerId("${ServerId.LOCAL_PREFIX}recent")
    private val localServer = ServerConfig(
        id = localServerId,
        name = "Local FLAC",
        primaryUrl = "content://local-recent",
        username = "local",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        kind = ServerKind.LOCAL_FOLDER,
        isActive = true,
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // -------------------------------------------------------------------------
    // 1. Plugin Source: Browse / Open / Prepare / Refresh / Paginate MUST NOT record
    // -------------------------------------------------------------------------

    @Test
    fun pluginOpeningPreparingRefreshingAndPaginatingNeverRecordsRecentlyPlayed() = runTest(testDispatcher) {
        val existingRecentAlbum = sampleAlbum(pluginServerId, "al-existing", "Already Played LP")
        val browsedPlaylist = samplePlaylist(pluginServerId, "pl-browsed", "Browsed Playlist", songCount = 4)
        val browsedAlbum = sampleAlbum(pluginServerId, "al-browsed", "Browsed Album")

        val plPage1 = sampleSongs(pluginServerId, "pl-browsed-s", 1..2)
        val plPage2 = sampleSongs(pluginServerId, "pl-browsed-s", 3..4)
        val alPage1 = sampleSongs(pluginServerId, "al-browsed-s", 1..2)
        val alPage2 = sampleSongs(pluginServerId, "al-browsed-s", 3..4)

        val source = FakePluginMusicSource(
            serverId = pluginServerId,
            onPlaylistDetail = { pl, page ->
                Result.success(
                    PluginPlaylistDetail(
                        playlist = pl,
                        page = PluginCatalogPage(items = plPage1, page = page, isEnd = false),
                        songsIsEnd = false,
                        songsNextPage = 2,
                    ),
                )
            },
            onPlaylistSongs = { _, page ->
                Result.success(PluginCatalogPage(items = plPage2, page = page, isEnd = true))
            },
            onAlbumDetail = { al, page ->
                Result.success(
                    PluginAlbumDetail(
                        album = al,
                        page = PluginCatalogPage(items = alPage1, page = page, isEnd = false),
                        songsIsEnd = false,
                        songsNextPage = 2,
                    ),
                )
            },
            onAlbumSongs = { _, page ->
                Result.success(PluginCatalogPage(items = alPage2, page = page, isEnd = true))
            },
        )
        val pluginManager = RecordingPluginManager(
            pluginServerId = pluginServerId,
            initialPersistedRecent = persistentListOf(PluginShelfItem.AlbumItem(existingRecentAlbum)),
        )
        val playback = RecordingPlaybackController()
        val vmScope = CoroutineScope(SupervisorJob() + testDispatcher)
        try {
            val vm = createViewModel(
                initialServer = pluginServer,
                allServers = persistentListOf(pluginServer),
                playback = playback,
                scope = vmScope,
                pluginSource = source,
                pluginManager = pluginManager,
            )
            advanceUntilIdle()

            val baselineShelf = buildHomeRecentlyPlayedShelfItems(
                recordedRecentItems = vm.pluginLibraryState.value.recentlyPlayedItems,
            ).map { it.stableKey }
            assertEquals(listOf("album:al-existing"), baselineShelf)

            // Exercise every browse / open / prepare / refresh / pagination path without starting playback
            vm.openPlaylist(browsedPlaylist)
            vm.ensurePlaylistPrepared(pluginServerId, browsedPlaylist.id)
            vm.refreshPlaylistRoute(pluginServerId, browsedPlaylist.id)
            advanceUntilIdle()
            vm.loadMorePluginPlaylistSongs(pluginServerId, browsedPlaylist.id)
            advanceUntilIdle()

            vm.openAlbum(browsedAlbum)
            vm.openAlbumById(pluginServerId, browsedAlbum.id)
            vm.ensureAlbumPrepared(pluginServerId, browsedAlbum.id, fallbackSummary = browsedAlbum)
            vm.refreshAlbumRoute(pluginServerId, browsedAlbum.id)
            advanceUntilIdle()
            vm.loadMorePluginAlbumSongs(pluginServerId, browsedAlbum.id)
            advanceUntilIdle()

            assertEquals(
                "Browsing/loading playlists and albums must never call recordRecentlyPlayedItem",
                0,
                pluginManager.recordedRecentCalls.size,
            )
            assertEquals(
                listOf("album:al-existing"),
                vm.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
            )
            val afterBrowseShelf = buildHomeRecentlyPlayedShelfItems(
                recordedRecentItems = vm.pluginLibraryState.value.recentlyPlayedItems,
            ).map { it.stableKey }
            assertEquals(baselineShelf, afterBrowseShelf)
            assertTrue(playback.playSongsCalls.isEmpty())
            assertTrue(playback.playAlbumCalls.isEmpty())
        } finally {
            vmScope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 2. Plugin Source: Queue-only (PLAY_NEXT / PLAY_LATER) MUST NOT record
    // -------------------------------------------------------------------------

    @Test
    fun pluginQueueOnlyActionsDoNotRecordRecentlyPlayed() = runTest(testDispatcher) {
        val existingRecent = sampleAlbum(pluginServerId, "al-existing", "Already Played LP")
        val queuedPlaylist = samplePlaylist(pluginServerId, "pl-queued", "Queued Mix", songCount = 2)
        val queuedAlbum = sampleAlbum(pluginServerId, "al-queued", "Queued Album")
        val plSongs = sampleSongs(pluginServerId, "pl-q-s", 1..2)
        val alSongs = sampleSongs(pluginServerId, "al-q-s", 1..2)

        val source = FakePluginMusicSource(
            serverId = pluginServerId,
            onPlaylistDetail = { pl, page ->
                Result.success(
                    PluginPlaylistDetail(
                        playlist = pl,
                        page = PluginCatalogPage(items = plSongs, page = page, isEnd = true),
                        songsIsEnd = true,
                    ),
                )
            },
            onAlbumDetail = { al, page ->
                Result.success(
                    PluginAlbumDetail(
                        album = al,
                        page = PluginCatalogPage(items = alSongs, page = page, isEnd = true),
                        songsIsEnd = true,
                    ),
                )
            },
        )
        val pluginManager = RecordingPluginManager(
            pluginServerId = pluginServerId,
            initialPersistedRecent = persistentListOf(PluginShelfItem.AlbumItem(existingRecent)),
        )
        val playback = RecordingPlaybackController()
        val vmScope = CoroutineScope(SupervisorJob() + testDispatcher)
        try {
            val vm = createViewModel(
                initialServer = pluginServer,
                allServers = persistentListOf(pluginServer),
                playback = playback,
                scope = vmScope,
                pluginSource = source,
                pluginManager = pluginManager,
            )
            advanceUntilIdle()

            vm.playPlaylistNextByFetch(queuedPlaylist)
            vm.playPlaylistLaterByFetch(queuedPlaylist)
            vm.playPlaylistByFetch(queuedPlaylist, PlaylistQuickPlayMode.PLAY_NEXT)
            vm.playPlaylistByFetch(queuedPlaylist, PlaylistQuickPlayMode.PLAY_LATER)
            vm.playAlbumByFetch(queuedAlbum, AlbumQuickPlayMode.PLAY_NEXT)
            vm.playAlbumByFetch(queuedAlbum, AlbumQuickPlayMode.PLAY_LATER)
            vm.playAlbumNext(alSongs)
            vm.playAlbumLater(alSongs)
            vm.playNext(plSongs.first())
            vm.playLater(plSongs.last())
            advanceUntilIdle()

            assertTrue("Expected queue-next calls to reach playback controller", playback.playNextCalls.isNotEmpty())
            assertTrue("Expected queue-later calls to reach playback controller", playback.playLaterCalls.isNotEmpty())
            assertEquals(
                "Queueing via PLAY_NEXT / PLAY_LATER must produce 0 recordRecentlyPlayedItem calls",
                0,
                pluginManager.recordedRecentCalls.size,
            )
            assertEquals(
                listOf("album:al-existing"),
                vm.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
            )
        } finally {
            vmScope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 3. Plugin Source: Actual Playback Initiation DOES record at the front
    // -------------------------------------------------------------------------

    @Test
    fun pluginActualPlaybackInitiationRecordsAtFrontOfRecentlyPlayed() = runTest(testDispatcher) {
        val plTapTrack = samplePlaylist(pluginServerId, "pl-tap", "Tap Track Playlist", songCount = 2)
        val albDetailPlay = sampleAlbum(pluginServerId, "al-detail", "Detail Play Album")
        val plHeroPlay = samplePlaylist(pluginServerId, "pl-hero", "Hero Play Playlist", songCount = 2)
        val plMenuShuffle = samplePlaylist(pluginServerId, "pl-shuffle", "Shuffle Playlist", songCount = 2)
        val albHeroPlay = sampleAlbum(pluginServerId, "al-hero", "Hero Play Album")
        val albShuffle = sampleAlbum(pluginServerId, "al-shuffle", "Shuffle Album")
        val emptyPlaylist = samplePlaylist(pluginServerId, "pl-empty", "Empty Playlist", songCount = 0)
        val emptyAlbum = sampleAlbum(pluginServerId, "al-empty", "Empty Album")

        val plSongs = sampleSongs(pluginServerId, "pl-s", 1..2)
        val alSongs = sampleSongs(pluginServerId, "al-s", 1..2)

        val source = FakePluginMusicSource(
            serverId = pluginServerId,
            onPlaylistDetail = { pl, page ->
                val songs = if (pl.id == emptyPlaylist.id) persistentListOf() else plSongs
                Result.success(
                    PluginPlaylistDetail(
                        playlist = pl,
                        page = PluginCatalogPage(items = songs, page = page, isEnd = true),
                        songsIsEnd = true,
                    ),
                )
            },
            onAlbumDetail = { al, page ->
                val songs = if (al.id == emptyAlbum.id) persistentListOf() else alSongs
                Result.success(
                    PluginAlbumDetail(
                        album = al,
                        page = PluginCatalogPage(items = songs, page = page, isEnd = true),
                        songsIsEnd = true,
                    ),
                )
            },
        )
        val pluginManager = RecordingPluginManager(pluginServerId = pluginServerId)
        val playback = RecordingPlaybackController()
        val vmScope = CoroutineScope(SupervisorJob() + testDispatcher)
        try {
            val vm = createViewModel(
                initialServer = pluginServer,
                allServers = persistentListOf(pluginServer),
                playback = playback,
                scope = vmScope,
                pluginSource = source,
                pluginManager = pluginManager,
            )
            advanceUntilIdle()

            // Empty collections must never record
            vm.playPlaylist(emptyPlaylist, emptyList(), startIndex = 0, shuffle = false)
            vm.playAlbum(emptyAlbum, emptyList(), startIndex = 0, shuffle = false)
            vm.playPlaylistByFetch(emptyPlaylist, PlaylistQuickPlayMode.PLAY_NOW)
            vm.playAlbumByFetch(emptyAlbum, AlbumQuickPlayMode.PLAY_NOW)
            advanceUntilIdle()
            assertEquals(0, pluginManager.recordedRecentCalls.size)
            assertTrue(vm.pluginLibraryState.value.recentlyPlayedItems.isEmpty())

            // 1) Tapping a song inside PlaylistDetailScreen
            vm.playPlaylist(plTapTrack, plSongs, startIndex = 1, shuffle = false)
            advanceUntilIdle()
            assertEquals(listOf("playlist:pl-tap"), vm.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey })

            // 2) Tapping Shuffle inside AlbumDetailScreen
            vm.playAlbum(albDetailPlay, alSongs, startIndex = 0, shuffle = true)
            advanceUntilIdle()
            assertEquals(
                listOf("album:al-detail", "playlist:pl-tap"),
                vm.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
            )

            // 3) Home Hero Play button on a playlist card
            vm.playPlaylistByFetch(plHeroPlay, PlaylistQuickPlayMode.PLAY_NOW)
            advanceUntilIdle()
            assertEquals("playlist:pl-hero", vm.pluginLibraryState.value.recentlyPlayedItems.first().stableKey)

            // 4) Context menu Shuffle on a playlist
            vm.playPlaylistByFetch(plMenuShuffle, PlaylistQuickPlayMode.SHUFFLE)
            advanceUntilIdle()
            assertEquals("playlist:pl-shuffle", vm.pluginLibraryState.value.recentlyPlayedItems.first().stableKey)

            // 5) Home Hero Play button on an album card
            vm.playAlbumByFetch(albHeroPlay, AlbumQuickPlayMode.PLAY_NOW)
            advanceUntilIdle()
            assertEquals("album:al-hero", vm.pluginLibraryState.value.recentlyPlayedItems.first().stableKey)

            // 6) Quick Shuffle on an album
            vm.playAlbumByFetch(albShuffle, AlbumQuickPlayMode.SHUFFLE)
            advanceUntilIdle()
            assertEquals("album:al-shuffle", vm.pluginLibraryState.value.recentlyPlayedItems.first().stableKey)

            // 7) Re-playing an earlier playlist promotes it back to index 0 without duplication
            vm.playPlaylist(plTapTrack, plSongs, startIndex = 0, shuffle = false)
            advanceUntilIdle()

            val expectedOrder = listOf(
                "playlist:pl-tap",
                "album:al-shuffle",
                "album:al-hero",
                "playlist:pl-shuffle",
                "playlist:pl-hero",
                "album:al-detail",
            )
            assertEquals(expectedOrder, vm.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey })
            assertEquals(
                expectedOrder,
                buildHomeRecentlyPlayedShelfItems(
                    recordedRecentItems = vm.pluginLibraryState.value.recentlyPlayedItems,
                ).map { it.stableKey },
            )
            assertEquals(7, pluginManager.recordedRecentCalls.size)
        } finally {
            vmScope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 4. Subsonic & Local Sources: Browse & Queue NEVER record; Playback DOES
    // -------------------------------------------------------------------------

    @Test
    fun subsonicBrowseAndQueueNeverRecordWhilePlaybackPromotesAlbumAndPlaylistToFront() = runTest(testDispatcher) {
        val serverRecentAlbum = sampleAlbum(subsonicServerId, "al-srv-old", "Server Old Recent")
        val browsedPlaylist = samplePlaylist(subsonicServerId, "pl-sub-browse", "Browsed NAS Mix", songCount = 2)
        val browsedAlbum = sampleAlbum(subsonicServerId, "al-sub-browse", "Browsed NAS Album")
        val playedPlaylist = samplePlaylist(subsonicServerId, "pl-sub-play", "Played NAS Mix", songCount = 2)
        val playedAlbum = sampleAlbum(subsonicServerId, "al-sub-play", "Played NAS Album")
        val fetchedPlaylist = samplePlaylist(subsonicServerId, "pl-sub-fetch", "Quick Play NAS Mix", songCount = 2)
        val fetchedAlbum = sampleAlbum(subsonicServerId, "al-sub-fetch", "Quick Play NAS Album")

        val playlistSongs = sampleSongs(subsonicServerId, "sub-pl-s", 1..2)
        val albumSongs = sampleSongs(subsonicServerId, "sub-al-s", 1..2)

        val playback = RecordingPlaybackController()
        val vmScope = CoroutineScope(SupervisorJob() + testDispatcher)
        try {
            val vm = createViewModel(
                initialServer = subsonicServer,
                allServers = persistentListOf(subsonicServer),
                playback = playback,
                scope = vmScope,
                subsonicRecentAlbums = persistentListOf(serverRecentAlbum),
                albumDetailsById = mapOf(
                    browsedAlbum.id to AlbumWithSongs(browsedAlbum, albumSongs),
                    playedAlbum.id to AlbumWithSongs(playedAlbum, albumSongs),
                    fetchedAlbum.id to AlbumWithSongs(fetchedAlbum, albumSongs),
                ),
                playlistDetailsById = mapOf(
                    browsedPlaylist.id to PlaylistWithSongs(browsedPlaylist, playlistSongs),
                    playedPlaylist.id to PlaylistWithSongs(playedPlaylist, playlistSongs),
                    fetchedPlaylist.id to PlaylistWithSongs(fetchedPlaylist, playlistSongs),
                ),
            )
            advanceUntilIdle()

            // Baseline Home shelf contains only the server's existing recent album
            val baselineShelf = buildHomeRecentlyPlayedShelfItems(
                recordedRecentItems = vm.listenNowSections.value.recentItems,
                recentAlbums = vm.listenNowSections.value.recentAlbums,
            ).map { it.stableKey }
            assertEquals(listOf("album:al-srv-old"), baselineShelf)

            // Browse/open/prepare/refresh without starting playback -> no change
            vm.openPlaylist(browsedPlaylist)
            vm.ensurePlaylistPrepared(subsonicServerId, browsedPlaylist.id)
            vm.refreshPlaylistRoute(subsonicServerId, browsedPlaylist.id)
            vm.openAlbum(browsedAlbum)
            vm.openAlbumById(subsonicServerId, browsedAlbum.id)
            vm.ensureAlbumPrepared(subsonicServerId, browsedAlbum.id, fallbackSummary = browsedAlbum)
            vm.refreshAlbumRoute(subsonicServerId, browsedAlbum.id)
            advanceUntilIdle()

            // Queue-only actions -> no change
            vm.playPlaylistNextByFetch(browsedPlaylist)
            vm.playPlaylistLaterByFetch(browsedPlaylist)
            vm.playAlbumByFetch(browsedAlbum, AlbumQuickPlayMode.PLAY_NEXT)
            vm.playAlbumByFetch(browsedAlbum, AlbumQuickPlayMode.PLAY_LATER)
            vm.playAlbumNext(albumSongs)
            vm.playAlbumLater(albumSongs)
            advanceUntilIdle()

            assertTrue(
                "Browsing or queueing on Subsonic must leave listenNowSections.recentItems empty",
                vm.listenNowSections.value.recentItems.isEmpty(),
            )
            assertEquals(
                baselineShelf,
                buildHomeRecentlyPlayedShelfItems(
                    recordedRecentItems = vm.listenNowSections.value.recentItems,
                    recentAlbums = vm.listenNowSections.value.recentAlbums,
                ).map { it.stableKey },
            )

            // Play a track from a playlist -> promoted to front
            vm.playPlaylist(playedPlaylist, playlistSongs, startIndex = 1, shuffle = false)
            advanceUntilIdle()
            assertEquals(
                listOf("playlist:pl-sub-play", "album:al-srv-old"),
                buildHomeRecentlyPlayedShelfItems(
                    recordedRecentItems = vm.listenNowSections.value.recentItems,
                    recentAlbums = vm.listenNowSections.value.recentAlbums,
                ).map { it.stableKey },
            )

            // Play an album -> promoted ahead of the previously played playlist
            vm.playAlbum(playedAlbum, albumSongs, startIndex = 0, shuffle = true)
            advanceUntilIdle()
            assertEquals(
                listOf("album:al-sub-play", "playlist:pl-sub-play", "album:al-srv-old"),
                buildHomeRecentlyPlayedShelfItems(
                    recordedRecentItems = vm.listenNowSections.value.recentItems,
                    recentAlbums = vm.listenNowSections.value.recentAlbums,
                ).map { it.stableKey },
            )

            // Quick-play playlist (SHUFFLE) and album (PLAY_NOW) -> each promoted to front
            vm.playPlaylistByFetch(fetchedPlaylist, PlaylistQuickPlayMode.SHUFFLE)
            advanceUntilIdle()
            assertEquals("playlist:pl-sub-fetch", vm.listenNowSections.value.recentItems.first().stableKey)

            vm.playAlbumByFetch(fetchedAlbum, AlbumQuickPlayMode.PLAY_NOW)
            advanceUntilIdle()
            assertEquals(
                listOf(
                    "album:al-sub-fetch",
                    "playlist:pl-sub-fetch",
                    "album:al-sub-play",
                    "playlist:pl-sub-play",
                    "album:al-srv-old",
                ),
                buildHomeRecentlyPlayedShelfItems(
                    recordedRecentItems = vm.listenNowSections.value.recentItems,
                    recentAlbums = vm.listenNowSections.value.recentAlbums,
                ).map { it.stableKey },
            )
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun localFolderBrowseNeverRecordsAndServerSwitchRestoresOnlyPlayedItems() = runTest(testDispatcher) {
        val browsedLocalPlaylist = samplePlaylist(localServerId, "pl-loc-browse", "Browsed Local Mix", songCount = 2)
        val browsedLocalAlbum = sampleAlbum(localServerId, "al-loc-browse", "Browsed Local Album")
        val playedLocalPlaylist = samplePlaylist(localServerId, "pl-loc-play", "Played Local Mix", songCount = 2)
        val playedLocalAlbum = sampleAlbum(localServerId, "al-loc-play", "Played Local Album")
        val localSongs = sampleSongs(localServerId, "loc-s", 1..2)

        val playback = RecordingPlaybackController()
        val activeServerFlow = MutableStateFlow<ServerConfig?>(localServer)
        val sessionCoordinator = newSessionCoordinator(localServerId)
        val vmScope = CoroutineScope(SupervisorJob() + testDispatcher)
        try {
            val vm = createViewModel(
                initialServer = localServer,
                allServers = persistentListOf(localServer, subsonicServer),
                playback = playback,
                scope = vmScope,
                activeServerFlow = activeServerFlow,
                sessionCoordinator = sessionCoordinator,
                albumDetailsById = mapOf(
                    browsedLocalAlbum.id to AlbumWithSongs(browsedLocalAlbum, localSongs),
                    playedLocalAlbum.id to AlbumWithSongs(playedLocalAlbum, localSongs),
                ),
                playlistDetailsById = mapOf(
                    browsedLocalPlaylist.id to PlaylistWithSongs(browsedLocalPlaylist, localSongs),
                    playedLocalPlaylist.id to PlaylistWithSongs(playedLocalPlaylist, localSongs),
                ),
            )
            advanceUntilIdle()

            // Open without playing -> must NOT record
            vm.openPlaylist(browsedLocalPlaylist)
            vm.openAlbum(browsedLocalAlbum)
            advanceUntilIdle()
            assertTrue(vm.listenNowSections.value.recentItems.isEmpty())

            // Play playlist, then play album -> both recorded in most-recent-first order
            vm.playPlaylist(playedLocalPlaylist, localSongs, startIndex = 0, shuffle = false)
            vm.playAlbum(playedLocalAlbum, localSongs, startIndex = 0, shuffle = false)
            advanceUntilIdle()
            assertEquals(
                listOf("album:al-loc-play", "playlist:pl-loc-play"),
                vm.listenNowSections.value.recentItems.map { it.stableKey },
            )

            // Switch away to Subsonic server and back -> restores only played items (never browsed ones)
            sessionCoordinator.prepareSwitch(subsonicServerId)
            activeServerFlow.value = subsonicServer
            advanceUntilIdle()
            assertTrue(vm.listenNowSections.value.recentItems.isEmpty())

            sessionCoordinator.prepareSwitch(localServerId)
            activeServerFlow.value = localServer
            advanceUntilIdle()
            assertEquals(
                listOf("album:al-loc-play", "playlist:pl-loc-play"),
                vm.listenNowSections.value.recentItems.map { it.stableKey },
            )
        } finally {
            vmScope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 5. Home "最近播放" LazyRow Prepend Auto-Scroll Helper
    // -------------------------------------------------------------------------

    @Test
    fun shouldAutoScrollRecentToHeadSnapsOnlyWhenLeadingItemChangesOnSameServer() {
        // Cold start / first emission must not auto-scroll
        assertFalse(
            shouldAutoScrollRecentToHead(
                previousServerId = null,
                previousHeadKey = null,
                currentServerId = pluginServerId,
                currentHeadKey = "playlist:pl-like",
            ),
        )
        // Same leading item (e.g. returned from browsing without playing) must preserve scroll position
        assertFalse(
            shouldAutoScrollRecentToHead(
                previousServerId = pluginServerId,
                previousHeadKey = "playlist:pl-like",
                currentServerId = pluginServerId,
                currentHeadKey = "playlist:pl-like",
            ),
        )
        // Transient empty head must not trigger snap
        assertFalse(
            shouldAutoScrollRecentToHead(
                previousServerId = pluginServerId,
                previousHeadKey = "playlist:pl-like",
                currentServerId = pluginServerId,
                currentHeadKey = null,
            ),
        )
        // First non-empty head after initially empty shelf
        assertFalse(
            shouldAutoScrollRecentToHead(
                previousServerId = pluginServerId,
                previousHeadKey = null,
                currentServerId = pluginServerId,
                currentHeadKey = "playlist:pl-first",
            ),
        )
        // Switching to another server must not treat cross-server head difference as same-server prepend
        assertFalse(
            shouldAutoScrollRecentToHead(
                previousServerId = pluginServerId,
                previousHeadKey = "playlist:pl-like",
                currentServerId = subsonicServerId,
                currentHeadKey = "album:al-srv",
            ),
        )
        // Same server, new playlist or album prepended to index 0 -> must snap LazyRow back to index 0
        assertTrue(
            shouldAutoScrollRecentToHead(
                previousServerId = pluginServerId,
                previousHeadKey = "playlist:pl-like",
                currentServerId = pluginServerId,
                currentHeadKey = "playlist:pl-newly-played",
            ),
        )
        assertTrue(
            shouldAutoScrollRecentToHead(
                previousServerId = subsonicServerId,
                previousHeadKey = "playlist:pl-old",
                currentServerId = subsonicServerId,
                currentHeadKey = "album:al-newly-played",
            ),
        )
    }

    // -------------------------------------------------------------------------
    // 6. Issue #54: Strict Parent-Container Semantics, Liked Songs, & Persistence Across Restarts
    // -------------------------------------------------------------------------

    @Test
    fun playingPlaylistWithTracksFromFiveAlbumsShowsOnlyThatSinglePlaylistCard() = runTest(testDispatcher) {
        val playlist = samplePlaylist(pluginServerId, "pl-5-albums", "Five Album Mix", songCount = 5)
        val unplayedAccountPlaylists = persistentListOf(
            samplePlaylist(pluginServerId, "pl-unplayed-1", "Unplayed Created", songCount = 10),
            samplePlaylist(pluginServerId, "pl-unplayed-2", "Unplayed Subscribed", songCount = 20),
        )
        val fiveAlbumTracks = (1..5).map { idx ->
            Song(
                id = "mix-song-$idx",
                serverId = pluginServerId,
                title = "Mix Track $idx",
                albumId = "al-distinct-$idx",
                albumTitle = "Distinct Album $idx",
                displayArtist = "Artist $idx",
                coverArtId = "cov-distinct-$idx",
                durationMs = 200_000L,
            )
        }.toImmutableList()

        val source = FakePluginMusicSource(
            serverId = pluginServerId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsUserAuth = true,
                supportsUserPlaylists = true,
                supportsUserRecentSongs = true,
            ),
            onPlaylistDetail = { pl, page ->
                Result.success(
                    PluginPlaylistDetail(
                        playlist = pl,
                        page = PluginCatalogPage(items = fiveAlbumTracks, page = page, isEnd = true),
                        songsIsEnd = true,
                    ),
                )
            },
            onAlbumDetail = { al, page ->
                Result.success(PluginAlbumDetail(album = al, page = PluginCatalogPage(page = page, isEnd = true), songsIsEnd = true))
            },
            onUserRecentSongs = { Result.success(fiveAlbumTracks) },
            onUserPlaylists = { page ->
                Result.success(
                    PluginUserPlaylistsPage(
                        created = unplayedAccountPlaylists,
                        page = page,
                        isEnd = true,
                    ),
                )
            },
        )
        val pluginManager = RecordingPluginManager(pluginServerId = pluginServerId, loggedIn = true)
        val playback = RecordingPlaybackController()
        val vmScope = CoroutineScope(SupervisorJob() + testDispatcher)
        try {
            val vm = createViewModel(
                initialServer = pluginServer,
                allServers = persistentListOf(pluginServer),
                playback = playback,
                scope = vmScope,
                pluginSource = source,
                pluginManager = pluginManager,
                roomRecentHistory = fiveAlbumTracks,
            )
            advanceUntilIdle()

            // Before playing anything: even with 5 songs in listening_history & plugin recentSongs
            // and 2 unplayed accountPlaylists, Home Recently Played MUST be completely empty.
            val beforePlay = resolveEffectiveRecentShelfItems(
                recentRecordedItems = vm.pluginLibraryState.value.recentlyPlayedItems,
                listenNowRecentItems = vm.listenNowSections.value.recentItems,
                listenNowRecentAlbums = vm.listenNowSections.value.recentAlbums,
            )
            assertTrue("Expected 0 items before any container playback", beforePlay.isEmpty())

            // Play the playlist containing 5 songs from 5 distinct albums.
            vm.playPlaylist(playlist, fiveAlbumTracks, startIndex = 0, shuffle = false)
            advanceUntilIdle()

            val afterPlay = resolveEffectiveRecentShelfItems(
                recentRecordedItems = vm.pluginLibraryState.value.recentlyPlayedItems,
                listenNowRecentItems = vm.listenNowSections.value.recentItems,
                listenNowRecentAlbums = vm.listenNowSections.value.recentAlbums,
            )
            assertEquals(listOf("playlist:pl-5-albums"), afterPlay.map { it.stableKey })
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun playlistAlbumPodcastOrderSurvivesRestartAndIsolatesByServerIdForLocalAndPlugin() = runTest(testDispatcher) {
        val tempDir: File = Files.createTempDirectory("recent-restart-test").toFile()
        try {
            val localStore = RecentlyPlayedContainerStore(rootDir = tempDir, ioDispatcher = testDispatcher)
            val secondLocalId = ServerId("${ServerId.LOCAL_PREFIX}other")
            val secondLocalServer = localServer.copy(id = secondLocalId, name = "Other Local")

            val playlistA = samplePlaylist(localServerId, "pl-A", "Playlist A", songCount = 2)
            val albumB = sampleAlbum(localServerId, "al-B", "Album B")
            val podcastC = Podcast(
                id = "pod-C",
                title = "Podcast C",
                host = "Host C",
                coverArt = "cov-pod-C",
                serverId = localServerId,
            )
            val songs = sampleSongs(localServerId, "loc-seq", 1..2)
            val otherAlbum = sampleAlbum(secondLocalId, "al-other", "Other Local Album")
            val otherSongs = sampleSongs(secondLocalId, "other-seq", 1..2)

            // Process 1 (Local Folder): Play Playlist A -> Album B -> Podcast C on localServerId,
            // plus an album on secondLocalId to verify serverId isolation.
            val activeFlow1 = MutableStateFlow<ServerConfig?>(localServer)
            val session1 = newSessionCoordinator(localServerId)
            val scope1 = CoroutineScope(SupervisorJob() + testDispatcher)
            try {
                val vm1 = createViewModel(
                    initialServer = localServer,
                    allServers = persistentListOf(localServer, secondLocalServer),
                    playback = RecordingPlaybackController(),
                    scope = scope1,
                    activeServerFlow = activeFlow1,
                    sessionCoordinator = session1,
                    containerStore = localStore,
                    localRecentAlbumsReturnedByRepo = persistentListOf(sampleAlbum(localServerId, "al-unplayed", "Unplayed Newest")),
                )
                advanceUntilIdle()

                // Local Folder must NEVER populate recentAlbums from unplayed AlbumListType.RECENT
                assertTrue(vm1.listenNowSections.value.recentAlbums.isEmpty())

                vm1.playPlaylist(playlistA, songs, startIndex = 0, shuffle = false)
                vm1.playAlbum(albumB, songs, startIndex = 0, shuffle = false)
                vm1.playPodcastEpisodes(podcastC, songs, startIndex = 0)
                advanceUntilIdle()

                assertEquals(
                    listOf("podcast:pod-C", "album:al-B", "playlist:pl-A"),
                    vm1.listenNowSections.value.recentItems.map { it.stableKey },
                )

                session1.prepareSwitch(secondLocalId)
                activeFlow1.value = secondLocalServer
                advanceUntilIdle()
                vm1.playAlbum(otherAlbum, otherSongs, startIndex = 0, shuffle = false)
                advanceUntilIdle()
            } finally {
                scope1.cancel()
            }

            // Process 2 (fresh ViewModel + fresh store instance reading same directory)
            val restartedStore = RecentlyPlayedContainerStore(rootDir = tempDir, ioDispatcher = testDispatcher)
            val activeFlow2 = MutableStateFlow<ServerConfig?>(localServer)
            val session2 = newSessionCoordinator(localServerId)
            val scope2 = CoroutineScope(SupervisorJob() + testDispatcher)
            try {
                val vm2 = createViewModel(
                    initialServer = localServer,
                    allServers = persistentListOf(localServer, secondLocalServer),
                    playback = RecordingPlaybackController(),
                    scope = scope2,
                    activeServerFlow = activeFlow2,
                    sessionCoordinator = session2,
                    containerStore = restartedStore,
                    localRecentAlbumsReturnedByRepo = persistentListOf(sampleAlbum(localServerId, "al-unplayed", "Unplayed Newest")),
                )
                advanceUntilIdle()

                assertEquals(
                    listOf("podcast:pod-C", "album:al-B", "playlist:pl-A"),
                    resolveEffectiveRecentShelfItems(
                        recentRecordedItems = emptyList(),
                        listenNowRecentItems = vm2.listenNowSections.value.recentItems,
                        listenNowRecentAlbums = vm2.listenNowSections.value.recentAlbums,
                    ).map { it.stableKey },
                )

                session2.prepareSwitch(secondLocalId)
                activeFlow2.value = secondLocalServer
                advanceUntilIdle()

                assertEquals(
                    listOf("album:al-other"),
                    vm2.listenNowSections.value.recentItems.map { it.stableKey },
                )
            } finally {
                scope2.cancel()
            }

            // Plugin source restart: Playlist A -> Album B -> Podcast C persists via PluginManager
            val pluginPlaylistA = samplePlaylist(pluginServerId, "pl-pA", "Plugin Playlist A", songCount = 2)
            val pluginAlbumB = sampleAlbum(pluginServerId, "al-pB", "Plugin Album B")
            val pluginPodcastC = Podcast(
                id = "pod-pC",
                title = "Plugin Podcast C",
                host = "Host",
                coverArt = "cov-pod-pC",
                serverId = pluginServerId,
            )
            val pluginSongs = sampleSongs(pluginServerId, "plg-seq", 1..2)
            val pluginManager = RecordingPluginManager(pluginServerId = pluginServerId, loggedIn = true)
            val pluginSource = FakePluginMusicSource(
                serverId = pluginServerId,
                onPlaylistDetail = { pl, page ->
                    Result.success(PluginPlaylistDetail(pl, PluginCatalogPage(pluginSongs, page, true), songsIsEnd = true))
                },
                onAlbumDetail = { al, page ->
                    Result.success(PluginAlbumDetail(al, PluginCatalogPage(pluginSongs, page, true), songsIsEnd = true))
                },
            )
            val pScope1 = CoroutineScope(SupervisorJob() + testDispatcher)
            try {
                val pVm1 = createViewModel(
                    initialServer = pluginServer,
                    allServers = persistentListOf(pluginServer),
                    playback = RecordingPlaybackController(),
                    scope = pScope1,
                    pluginSource = pluginSource,
                    pluginManager = pluginManager,
                )
                advanceUntilIdle()

                pVm1.playPlaylist(pluginPlaylistA, pluginSongs, startIndex = 0, shuffle = false)
                pVm1.playAlbum(pluginAlbumB, pluginSongs, startIndex = 0, shuffle = false)
                pVm1.playPodcastEpisodes(pluginPodcastC, pluginSongs, startIndex = 0)
                advanceUntilIdle()

                assertEquals(
                    listOf("podcast:pod-pC", "album:al-pB", "playlist:pl-pA"),
                    pVm1.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
                )
            } finally {
                pScope1.cancel()
            }

            // Re-create ViewModel against same persisted PluginManager -> hydrates [C, B, A]
            val pScope2 = CoroutineScope(SupervisorJob() + testDispatcher)
            try {
                val pVm2 = createViewModel(
                    initialServer = pluginServer,
                    allServers = persistentListOf(pluginServer),
                    playback = RecordingPlaybackController(),
                    scope = pScope2,
                    pluginSource = pluginSource,
                    pluginManager = pluginManager,
                )
                advanceUntilIdle()

                assertEquals(
                    listOf("podcast:pod-pC", "album:al-pB", "playlist:pl-pA"),
                    pVm2.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
                )
            } finally {
                pScope2.cancel()
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun pluginLikedSongsPlaybackRecordsLikedPlaylistParentContainer() = runTest(testDispatcher) {
        val likedPlaylist = samplePlaylist(pluginServerId, "pl-liked", "Liked Songs", songCount = 2)
        val likedSongs = sampleSongs(pluginServerId, "liked-s", 1..2)
        val source = FakePluginMusicSource(
            serverId = pluginServerId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsUserAuth = true,
                supportsUserPlaylists = true,
                supportsUserLikedSongs = true,
            ),
            onPlaylistDetail = { pl, page ->
                Result.success(PluginPlaylistDetail(pl, PluginCatalogPage(likedSongs, page, true), songsIsEnd = true))
            },
            onAlbumDetail = { al, page ->
                Result.success(PluginAlbumDetail(al, PluginCatalogPage(page = page, isEnd = true), songsIsEnd = true))
            },
            onUserPlaylists = { page ->
                Result.success(PluginUserPlaylistsPage(likedPlaylist = likedPlaylist, page = page, isEnd = true))
            },
            onUserLikedSongs = { page ->
                Result.success(PluginCatalogPage(items = likedSongs, page = page, isEnd = true))
            },
        )
        val pluginManager = RecordingPluginManager(pluginServerId = pluginServerId, loggedIn = true)
        val playback = RecordingPlaybackController()
        val vmScope = CoroutineScope(SupervisorJob() + testDispatcher)
        try {
            val vm = createViewModel(
                initialServer = pluginServer,
                allServers = persistentListOf(pluginServer),
                playback = playback,
                scope = vmScope,
                pluginSource = source,
                pluginManager = pluginManager,
            )
            advanceUntilIdle()

            vm.playPluginLikedSongs(songs = likedSongs, startIndex = 1, shuffle = false)
            advanceUntilIdle()
            assertEquals(listOf("playlist:pl-liked"), vm.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey })
            assertEquals("pl-liked", playback.playSongsCalls.last().sourceContext?.sourceId)

            val shuffled = vm.shuffleFavoriteSongs(pluginServerId)
            advanceUntilIdle()
            assertTrue(shuffled)
            assertEquals(listOf("playlist:pl-liked"), vm.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey })
            assertTrue(playback.playSongsCalls.last().shuffle)
        } finally {
            vmScope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // Fixtures & Test Doubles
    // -------------------------------------------------------------------------

    private fun sampleAlbum(serverId: ServerId, id: String, title: String) = Album(
        id = id,
        serverId = serverId,
        title = title,
        displayArtist = "Test Artist",
        coverArtId = "cov-$id",
        songCount = 2,
    )

    private fun samplePlaylist(
        serverId: ServerId,
        id: String,
        name: String,
        songCount: Int = 2,
    ) = Playlist(
        id = id,
        serverId = serverId,
        name = name,
        songCount = songCount,
        coverArtId = "cov-$id",
    )

    private fun sampleSongs(serverId: ServerId, prefix: String, range: IntRange): ImmutableList<Song> =
        range.map { idx ->
            Song(
                id = "$prefix-$idx",
                serverId = serverId,
                title = "Track #$idx",
                displayArtist = "Test Artist",
                durationMs = 180_000L,
            )
        }.toImmutableList()

    private fun newSessionCoordinator(initialServerId: ServerId): ServerSessionCoordinator =
        ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        ).apply {
            prepareSwitch(initialServerId)
        }

    private fun createViewModel(
        initialServer: ServerConfig,
        allServers: ImmutableList<ServerConfig>,
        playback: RecordingPlaybackController,
        scope: CoroutineScope,
        activeServerFlow: MutableStateFlow<ServerConfig?> = MutableStateFlow(initialServer),
        sessionCoordinator: ServerSessionCoordinator = newSessionCoordinator(initialServer.id),
        pluginSource: MusicSource? = null,
        pluginManager: PluginManager? = null,
        subsonicRecentAlbums: ImmutableList<Album> = persistentListOf(),
        localRecentAlbumsReturnedByRepo: ImmutableList<Album> = persistentListOf(),
        roomRecentHistory: ImmutableList<Song> = persistentListOf(),
        containerStore: RecentlyPlayedContainerStorage? = null,
        albumDetailsById: Map<String, AlbumWithSongs> = emptyMap(),
        playlistDetailsById: Map<String, PlaylistWithSongs> = emptyMap(),
    ): LibraryBrowseViewModel {
        val serverRepo = object : ServerRepository {
            override val servers: Flow<ImmutableList<ServerConfig>> = MutableStateFlow(allServers)
            override val activeServer: Flow<ServerConfig?> = activeServerFlow
            override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> =
                Result.failure(UnsupportedOperationException())
            override suspend fun saveLocalFolderServer(
                name: String,
                folderUri: String,
                existingId: ServerId?,
            ): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
            override suspend fun setActiveServer(serverId: ServerId) = Unit
            override suspend fun deleteServer(serverId: ServerId) = Unit
            override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
            override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
        }

        val libraryRepo = object : LibraryRepository {
            override fun pagedAlbums(
                serverId: ServerId,
                type: AlbumListType,
                genre: String?,
                musicFolderId: String?,
            ): Flow<PagingData<Album>> = flowOf(PagingData.empty())
            override fun pagedAlbumsByReleaseYear(
                serverId: ServerId,
                descending: Boolean,
                musicFolderId: String?,
            ): Flow<PagingData<Album>> = flowOf(PagingData.empty())
            override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> =
                flowOf(albumDetailsById[albumId])
            override suspend fun getAlbumDetail(serverId: ServerId, albumId: String): AlbumWithSongs? =
                albumDetailsById[albumId]
            override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> =
                albumDetailsById[albumId]?.let { Result.success(it) }
                    ?: Result.failure(NoSuchElementException(albumId))
            override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> = flowOf(persistentListOf())
            override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> =
                Result.success(Unit)
            override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> =
                flowOf(null)
            override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> =
                Result.failure(UnsupportedOperationException())
            override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> =
                flowOf(persistentListOf())
            override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> = Result.success(Unit)
            override fun observePlaylistDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> =
                flowOf(playlistDetailsById[playlistId])
            override suspend fun getPlaylistDetail(serverId: ServerId, playlistId: String): PlaylistWithSongs? =
                playlistDetailsById[playlistId]
            override suspend fun refreshPlaylistDetail(serverId: ServerId, playlistId: String): Result<PlaylistWithSongs> =
                playlistDetailsById[playlistId]?.let { Result.success(it) }
                    ?: Result.failure(NoSuchElementException(playlistId))
            override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> = flowOf(persistentListOf())
            override suspend fun refreshGenres(serverId: ServerId): Result<Unit> = Result.success(Unit)
            override fun observeStarred(serverId: ServerId): Flow<StarredItems> = flowOf(StarredItems())
            override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> =
                Result.success(Unit)
            override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> =
                flowOf(persistentListOf())
            override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = Result.success(Unit)
            override fun search(
                serverId: ServerId,
                queryFlow: Flow<String>,
                offlineOnly: Boolean,
                musicFolderId: String?,
            ): Flow<SearchUiResult> = flowOf(SearchUiResult(query = "", source = SearchSource.OFFLINE_FTS))
            override suspend fun clearServerData(serverId: ServerId) = Unit
            override suspend fun replaceLocalFolderLibrary(
                serverId: ServerId,
                songs: List<Song>,
                albums: List<Album>,
                artists: List<Artist>,
                genres: List<Genre>,
                playlists: List<PlaylistWithSongs>,
            ) = Unit
            override suspend fun loadLocalAlbums(
                serverId: ServerId,
                listType: AlbumListType,
                limit: Int,
            ): ImmutableList<Album> =
                if (listType == AlbumListType.RECENT) localRecentAlbumsReturnedByRepo else persistentListOf()
            override suspend fun loadCachedHomeAlbums(
                serverId: ServerId,
                type: AlbumListType,
                musicFolderId: String?,
                limit: Int,
            ): ImmutableList<Album> =
                if (type == AlbumListType.RECENT) subsonicRecentAlbums else persistentListOf()
            override suspend fun loadHomeAlbumsIfStale(
                serverId: ServerId,
                type: AlbumListType,
                musicFolderId: String?,
                limit: Int,
                force: Boolean,
            ): Result<ImmutableList<Album>> =
                Result.success(if (type == AlbumListType.RECENT) subsonicRecentAlbums else persistentListOf())
        }

        val playbackPersistence = object : PlaybackPersistenceRepository {
            override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
            override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
            override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
            override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
            override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> =
                flowOf(roomRecentHistory)
            override suspend fun setSongStarredLocal(
                serverId: ServerId,
                songId: String,
                isStarred: Boolean,
                starredAtEpochMs: Long?,
            ) = Unit
        }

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

        val registry = pluginSource?.let { src ->
            object : SourceRegistry {
                override val sources: StateFlow<ImmutableList<MusicSource>> =
                    MutableStateFlow(persistentListOf(src))
                override fun getSource(serverId: ServerId): MusicSource? =
                    if (serverId == src.serverId) src else null
                override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
            }
        }

        return LibraryBrowseViewModel(
            serverRepository = serverRepo,
            libraryRepository = libraryRepo,
            playbackPersistenceRepository = playbackPersistence,
            playbackController = playback,
            localFolderLibraryManager = localBridge,
            sessionCoordinator = sessionCoordinator,
            scopeOverride = scope,
            sourceRegistry = registry,
            pluginManager = pluginManager,
            recentlyPlayedContainerStore = containerStore,
            fullCatalogSyncStartupDelayMs = 0L,
        )
    }

    private class FakePluginMusicSource(
        override val serverId: ServerId,
        override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
        private val onPlaylistDetail: suspend (Playlist, Int) -> Result<PluginPlaylistDetail>,
        private val onPlaylistSongs: suspend (Playlist, Int) -> Result<PluginCatalogPage<Song>> = { _, page ->
            Result.success(PluginCatalogPage(page = page, isEnd = true))
        },
        private val onAlbumDetail: suspend (Album, Int) -> Result<PluginAlbumDetail>,
        private val onAlbumSongs: suspend (Album, Int) -> Result<PluginCatalogPage<Song>> = { _, page ->
            Result.success(PluginCatalogPage(page = page, isEnd = true))
        },
        private val onUserRecentSongs: suspend (Int) -> Result<ImmutableList<Song>> = { Result.success(persistentListOf()) },
        private val onUserPlaylists: suspend (Int) -> Result<PluginUserPlaylistsPage> = { page ->
            Result.success(PluginUserPlaylistsPage(page = page, isEnd = true))
        },
        private val onUserLikedSongs: suspend (Int) -> Result<PluginCatalogPage<Song>> = { page ->
            Result.success(PluginCatalogPage(page = page, isEnd = true))
        },
    ) : MusicSource {
        override val displayName: String = "Recent Guard Plugin"

        override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> =
            onPlaylistDetail(playlist, page)

        override suspend fun getPlaylistSongs(playlist: Playlist, page: Int): Result<PluginCatalogPage<Song>> =
            onPlaylistSongs(playlist, page)

        override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> =
            onAlbumDetail(album, page)

        override suspend fun getAlbumSongs(album: Album, page: Int): Result<PluginCatalogPage<Song>> =
            onAlbumSongs(album, page)

        override suspend fun getUserRecentSongs(limit: Int): Result<ImmutableList<Song>> =
            onUserRecentSongs(limit)

        override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> =
            onUserPlaylists(page)

        override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> =
            onUserLikedSongs(page)

        override suspend fun resolveStream(
            song: Song,
            qualityTier: AudioQualityTier,
            forceRefresh: Boolean,
        ): ResolvedStreamMedia? = null
    }

    private class RecordingPluginManager(
        pluginServerId: ServerId,
        initialPersistedRecent: ImmutableList<PluginShelfItem> = persistentListOf(),
        loggedIn: Boolean = false,
    ) : PluginManager {
        private val installed = InstalledPlugin(
            pluginId = pluginServerId.pluginIdOrNull ?: "recent-guard",
            serverId = pluginServerId,
            name = "Recent Guard Plugin",
            version = "1.0.0",
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsUserAuth = loggedIn,
                supportsUserPlaylists = loggedIn,
                supportsUserLikedSongs = loggedIn,
                supportsUserRecentSongs = loggedIn,
            ),
            authState = PluginAuthState(loggedIn = loggedIn),
        )
        override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> =
            MutableStateFlow(persistentListOf(installed))

        val recordedRecentCalls = CopyOnWriteArrayList<Pair<ServerId, PluginShelfItem>>()
        private var persistedRecent: ImmutableList<PluginShelfItem> = initialPersistedRecent

        override suspend fun loadRecentlyPlayedItems(
            serverId: ServerId,
        ): PluginSnapshotEntry<ImmutableList<PluginShelfItem>>? =
            if (persistedRecent.isEmpty()) {
                null
            } else {
                PluginSnapshotEntry(data = persistedRecent, savedAtEpochMs = 1_000L)
            }

        override suspend fun recordRecentlyPlayedItem(serverId: ServerId, item: PluginShelfItem) {
            recordedRecentCalls += serverId to item
            val key = shelfKey(item)
            persistedRecent = (listOf(item) + persistedRecent.filterNot { shelfKey(it) == key }).toImmutableList()
        }

        private fun shelfKey(item: PluginShelfItem): String = when (item) {
            is PluginShelfItem.AlbumItem -> "album:${item.album.id}"
            is PluginShelfItem.PlaylistItem -> "playlist:${item.playlist.id}"
            is PluginShelfItem.PodcastItem -> "podcast:${item.podcast.id}"
            is PluginShelfItem.SongItem -> "song:${item.song.id}"
            is PluginShelfItem.ArtistItem -> "artist:${item.artist.id}"
        }

        override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> =
            Result.failure(UnsupportedOperationException())
        override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> =
            Result.failure(UnsupportedOperationException())
        override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> =
            Result.failure(UnsupportedOperationException())
        override suspend fun confirmPluginUpdate(preview: PluginPreviewInfo): Result<PluginImportResult> =
            Result.failure(UnsupportedOperationException())
        override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> =
            Result.failure(UnsupportedOperationException())
        override suspend fun checkPluginUpdateFromUrl(pluginId: String): Result<PluginUpdateResult> =
            Result.success(PluginUpdateResult.UpToDate)
        override suspend fun checkPluginUpdates(force: Boolean): List<PluginUpdateAvailability> = emptyList()
        override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun uninstallPlugin(pluginId: String): Result<Unit> = Result.success(Unit)
        override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> =
            Result.success(Unit)
        override suspend fun getUserVariables(pluginId: String): Map<String, String> = emptyMap()
        override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> =
            Result.success(PluginAuthState())
        override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> =
            Result.failure(UnsupportedOperationException())
        override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> =
            Result.failure(UnsupportedOperationException())
        override suspend fun submitWebAuthCookies(
            pluginId: String,
            cookiesByDomain: Map<String, Map<String, String>>,
            rawCookieHeader: String?,
        ): Result<PluginAuthState> = Result.success(PluginAuthState())
        override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> =
            Result.success(PluginAuthState())
        override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> =
            Result.success(PluginAuthState())
        override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> = emptyList()
        override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = Result.success(0)
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }

    private data class PlaySongsCall(
        val songs: List<Song>,
        val startIndex: Int,
        val sourceContext: QueueSourceContext?,
        val shuffle: Boolean,
    )

    private data class PlayAlbumCall(
        val album: Album,
        val songs: List<Song>,
        val startIndex: Int,
        val shuffle: Boolean,
    )

    private class RecordingPlaybackController : PlaybackController {
        val playSongsCalls = CopyOnWriteArrayList<PlaySongsCall>()
        val playAlbumCalls = CopyOnWriteArrayList<PlayAlbumCall>()
        val playNextCalls = CopyOnWriteArrayList<List<Song>>()
        val playLaterCalls = CopyOnWriteArrayList<List<Song>>()

        override val playbackState: StateFlow<PlaybackUiState> = MutableStateFlow(PlaybackUiState())
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())

        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun playSongs(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean) {
            playSongsCalls += PlaySongsCall(songs, startIndex, sourceContext, shuffle)
        }
        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) {
            playAlbumCalls += PlayAlbumCall(album, songs, startIndex, shuffle)
        }
        override fun playNext(song: Song) { playNextCalls += listOf(song) }
        override fun playNext(songs: List<Song>) { playNextCalls += songs }
        override fun playLater(song: Song) { playLaterCalls += listOf(song) }
        override fun playLater(songs: List<Song>) { playLaterCalls += songs }
        override fun removeQueueItem(queueItemId: String) = Unit
        override fun moveQueueItem(fromIndex: Int, toIndex: Int) = Unit
        override fun skipToQueueIndex(index: Int) = Unit
        override fun togglePlayPause() = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun stopAndClearQueue() = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun skipToNext() = Unit
        override fun skipToPrevious() = Unit
        override fun toggleShuffle() = Unit
        override fun cycleRepeatMode() = Unit
        override fun toggleAutoplay() = Unit
        override fun toggleFavoriteCurrent() = Unit
        override fun toggleFavorite(song: Song) = Unit
        override fun toggleFavoriteAlbum(album: Album) = Unit
        override fun toggleFavoriteArtist(artist: Artist) = Unit
        override fun clearError() = Unit
        override fun startSleepTimer(minutes: Int) = Unit
        override fun startSleepTimerEndOfTrack() = Unit
        override fun cancelSleepTimer() = Unit
        override fun setPlaybackSpeed(speed: Float) = Unit
        override fun setLockPitch(lockPitch: Boolean) = Unit
        override fun setOfflineMode(enabled: Boolean) = Unit
        override fun observeDownloads(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> =
            flowOf(persistentListOf())
        override fun observeDownloadedSongIds(serverId: ServerId): Flow<Set<String>> = flowOf(emptySet())
        override fun downloadSong(song: Song, quality: OfflineDownloadQuality?) = Unit
        override fun downloadAlbum(album: Album, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun downloadPlaylist(playlist: Playlist, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun pauseDownload(serverId: ServerId, songId: String) = Unit
        override fun resumeDownload(serverId: ServerId, songId: String) = Unit
        override fun retryDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteAllDownloads(serverId: ServerId) = Unit
        override fun getOfflineDownloadsUsedBytes(): Long = 0L
        override fun triggerOfflineSync() = Unit
        override fun getStreamCacheUsedBytes(): Long = 0L
        override fun clearStreamCache() = Unit
        override fun updateStreamCacheQuotaMb(limitMb: Int) = Unit
        override fun setEqEnabled(enabled: Boolean) = Unit
        override fun selectEqPreset(preset: EqPreset) = Unit
        override fun setEqBandLevel(bandIndex: Int, levelMb: Int) = Unit
        override fun createSystemEqualizerIntent(): Intent = Intent()
        override fun setStatusBarLyricsEnabled(enabled: Boolean) = Unit
        override fun updateLiveLyricLine(text: String?) = Unit
    }
}
