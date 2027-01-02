package com.amplayer.navidrome.automation.ui

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.geometry.Rect
import androidx.paging.PagingData
import com.amplayer.navidrome.automation.agent.AppAgentPlaylistBackend
import com.amplayer.navidrome.automation.agent.LOCAL_ACCOUNT_REF
import com.amplayer.navidrome.automation.agent.LOCAL_SOURCE_KIND
import com.amplayer.navidrome.core.automation.agent.AgentMutationLedgerStore
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistToolNames
import com.amplayer.navidrome.core.automation.agent.AgentPluginToolDispatcher
import com.amplayer.navidrome.core.automation.agent.SourcePayloadSessionCache
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.automation.registry.NavigationRegistry
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.session.PlaylistScopeGrantKey
import com.amplayer.navidrome.core.automation.session.PlaylistScopePermissions
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.source.NoOpPluginRateLimitInspector
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.playlists.PluginPlaylistMutationService
import com.amplayer.navidrome.ui.server.ServersAndOnboardingAutomationContributor
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import com.amplayer.navidrome.ui.settings.buildPlaylistGrantSourceEntries
import com.amplayer.navidrome.ui.settings.resolveBackupRestoreOccludedPrefix
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationIssue57AppTest {

    private fun fakePlaybackController(): PlaybackController {
        val state = MutableStateFlow(PlaybackUiState())
        return Proxy.newProxyInstance(
            PlaybackController::class.java.classLoader,
            arrayOf(PlaybackController::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getPlaybackState" -> state
                "getPodcastResumeCheckpoints" -> emptyFlow<Any>()
                else -> null
            }
        } as PlaybackController
    }

    @Test
    fun `SettingsAutomationContributor marks backup credential switches protected and registers restore targets`() {
        val targetRegistry = TargetRegistry.createForTesting(setOf(SettingsAutomationContributor()))

        val serversSwitch = requireNotNull(targetRegistry.findTarget("settings.backup.export.section_servers"))
        val selfHostedCreds = requireNotNull(targetRegistry.findTarget("settings.backup.export.include_self_hosted_credentials"))
        assertTrue(serversSwitch.protectedFromMutation)
        assertTrue(selfHostedCreds.protectedFromMutation)

        val appearanceSwitch = requireNotNull(targetRegistry.findTarget("settings.backup.export.section_appearance"))
        assertFalse(appearanceSwitch.protectedFromMutation)

        val expectedRestoreTargets = listOf(
            "settings.backup.restore.toggle_all",
            "settings.backup.restore.section_appearance",
            "settings.backup.restore.section_audio",
            "settings.backup.restore.section_servers",
            "settings.backup.restore.section_local_folders",
            "settings.backup.restore.section_plugins",
            "settings.backup.restore.cancel",
        )
        for (id in expectedRestoreTargets) {
            assertTrue("Missing target '$id'", targetRegistry.isKnownTarget(id))
        }
        assertFalse(targetRegistry.isKnownTarget("settings.backup.v2_downgrade.dialog"))
    }

    @Test
    fun `resolveBackupRestoreOccludedPrefix tracks onboarding servers and settings dynamically`() {
        assertEquals("onboarding", resolveBackupRestoreOccludedPrefix("onboarding", "settings"))
        assertEquals("onboarding", resolveBackupRestoreOccludedPrefix("onboarding.hub", "settings"))
        assertEquals("servers", resolveBackupRestoreOccludedPrefix("servers", "settings"))
        assertEquals("servers", resolveBackupRestoreOccludedPrefix("servers.plugin.detail", "settings"))
        assertEquals("settings", resolveBackupRestoreOccludedPrefix("settings.backup", "onboarding"))
        assertEquals("onboarding", resolveBackupRestoreOccludedPrefix(null, "onboarding"))
        assertEquals("servers", resolveBackupRestoreOccludedPrefix("", "servers"))
    }

    @Test
    fun `local_folder appears in playlist grants UI and supports session grant plus localized list_sources`() = runTest {
        val localId = ServerId("local:music-1")
        val localServer = ServerConfig(
            id = localId,
            name = "\u672c\u5730 \u00b7 Music",
            primaryUrl = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
            username = "local",
            kind = ServerKind.LOCAL_FOLDER,
            isActive = true,
        )
        val entries = buildPlaylistGrantSourceEntries(
            servers = listOf(localServer),
            installedPlugins = emptyList(),
            activeServerId = localId,
            localAccountLabel = "Local Library",
            localNameResolver = { "Local · Music" },
        )
        assertEquals(1, entries.size)
        val entry = entries.single()
        assertEquals(localId.value, entry.serverId)
        assertEquals(LOCAL_ACCOUNT_REF, entry.accountRef)
        assertEquals("Local · Music", entry.displayName)
        assertEquals("Local Library", entry.accountLabel)
        assertTrue(entry.isActiveSource)
        assertTrue(entry.isLocalSource)
        assertTrue(entry.supportsRead)
        assertTrue(entry.supportsWrite)

        val clock = MonotonicClock { 5_000L }
        val sm = AdbAutomationSessionManager(clock)
        sm.startSession(setOf(AdbAutomationScope.PLAYLIST_READ, AdbAutomationScope.PLAYLIST_WRITE))
        val guard = AutomationLifecycleGuard(sm, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
        }
        val pl = Playlist(id = "pl-1", serverId = localId, name = "Roadtrip", songCount = 2)
        val repo = FakeCatalogRepository(playlists = listOf(pl))
        val serverRepo = FakeServerRepository(listOf(localServer), localServer)
        val session = ServerSessionCoordinator({}, {}, { null }, {}).apply {
            activateServerSession(localId, isLocalFolder = true, onSameServerRefreshReset = {})
        }
        val engine = UiAutomationEngine.createForTesting(
            sm, guard, AutomationRequestRegistry.createForTesting(clock, sm), null, clock,
        )
        val backend = AppAgentPlaylistBackend(
            sourceRegistry = null,
            pluginManager = null,
            rateLimitInspector = NoOpPluginRateLimitInspector,
            mutationService = PluginPlaylistMutationService(sourceRegistry = null),
            serverRepository = serverRepo,
            sessionCoordinator = session,
            lifecycleGuard = guard,
            hostBridge = null,
            uiAutomationEngine = engine,
            libraryRepository = repo,
            displayNameResolver = { "Local · Music" },
        )
        val sources = backend.listSources()
        assertEquals(1, sources.size)
        assertEquals(LOCAL_SOURCE_KIND, sources.single().sourceKind)
        assertEquals("Local · Music", sources.single().name)

        val ledgerDir = Files.createTempDirectory("issue57-ledger").toFile()
        try {
            val dispatcher = AgentPluginToolDispatcher.createForTesting(
                sessionManager = sm,
                lifecycleGuard = guard,
                payloadCache = SourcePayloadSessionCache.createForTesting(sm),
                ledgerStore = AgentMutationLedgerStore.createForTesting(
                    storageFile = File(ledgerDir, AgentMutationLedgerStore.FILE_NAME),
                    wallClockMs = { 5_000L },
                ),
                backend = backend,
            )
            val beforeGrant = dispatcher.invoke(
                AgentPlaylistToolNames.LIST_USER_PLAYLISTS,
                "req-before",
                mapOf("serverId" to localId.value, "accountRef" to LOCAL_ACCOUNT_REF),
            )
            assertFalse(beforeGrant.ok)
            assertEquals(AutomationErrorCodes.SCOPE_DENIED, beforeGrant.errorCode)

            // Grant read/write for local_folder using the exact key produced by AdbPlaylistGrantsCard.
            sm.grantPlaylistScope(
                PlaylistScopeGrantKey(entry.serverId, entry.accountRef),
                PlaylistScopePermissions(canRead = true, canWrite = true),
            )
            val afterGrant = dispatcher.invoke(
                AgentPlaylistToolNames.LIST_USER_PLAYLISTS,
                "req-after",
                mapOf("serverId" to localId.value, "accountRef" to LOCAL_ACCOUNT_REF),
            )
            assertTrue(afterGrant.ok)
            assertTrue(afterGrant.itemsJson.orEmpty().contains("Roadtrip"))
        } finally {
            ledgerDir.deleteRecursively()
        }
    }

    @Test
    fun `Room children helpers return full albums artists songs and playlists for local and full-sync plugins`() = runTest {
        val localId = ServerId("local:device")
        val navidromeId = ServerId.forPlugin("weilox.navidrome@home")
        val localServer = ServerConfig(id = localId, name = "Local", primaryUrl = "content://local", username = "local", kind = ServerKind.LOCAL_FOLDER)
        val navidromeServer = ServerConfig(id = navidromeId, name = "Navidrome", primaryUrl = "https://nd.local", username = "u", kind = ServerKind.PLUGIN)

        val localSongs = List(18) { i -> Song(id = "ls-$i", serverId = localId, title = "Local Track $i", displayArtist = "Artist A") }
        val localAlbums = List(5) { i -> Album(id = "la-$i", serverId = localId, title = "Local Album $i", displayArtist = "Artist A") }
        val localArtists = listOf(
            Artist(id = "lar-2", serverId = localId, name = "Zebra"),
            Artist(id = "lar-1", serverId = localId, name = "Alpha"),
        )
        val ndSongs = List(12) { i -> Song(id = "ns-$i", serverId = navidromeId, title = "ND Track $i", displayArtist = "ND Artist") }
        val ndAlbums = List(4) { i -> Album(id = "na-$i", serverId = navidromeId, title = "ND Album $i", displayArtist = "ND Artist") }
        val ndArtists = listOf(Artist(id = "nar-1", serverId = navidromeId, name = "Beacon"))
        val ndPlaylists = listOf(Playlist(id = "np-1", serverId = navidromeId, name = "Synced Mix", songCount = 12))

        val repo = FakeCatalogRepository(
            songs = localSongs + ndSongs,
            albums = localAlbums + ndAlbums,
            artists = localArtists + ndArtists,
            playlists = ndPlaylists,
        )

        assertEquals(18, AppUiAutomationChildrenProvider.loadRoomSongs(repo, localServer).size)
        assertEquals(5, AppUiAutomationChildrenProvider.loadRoomAlbums(repo, localServer).size)
        assertEquals(listOf("Alpha", "Zebra"), AppUiAutomationChildrenProvider.loadRoomArtists(repo, localServer).map { it.name })
        assertEquals(18, AppUiAutomationChildrenProvider.queryRoomSongCount(repo, localServer))
        assertEquals(2, AppUiAutomationChildrenProvider.queryRoomArtistCount(repo, localServer))

        assertEquals(12, AppUiAutomationChildrenProvider.loadRoomSongs(repo, navidromeServer).size)
        assertEquals(4, AppUiAutomationChildrenProvider.loadRoomAlbums(repo, navidromeServer).size)
        assertEquals(listOf("Beacon"), AppUiAutomationChildrenProvider.loadRoomArtists(repo, navidromeServer).map { it.name })
        assertEquals(listOf("Synced Mix"), AppUiAutomationChildrenProvider.loadRoomPlaylists(repo, navidromeServer).map { it.name })
    }

    @Test
    fun `source switch never returns stale previous-server artists songs albums or playlists`() = runTest {
        val localId = ServerId("local:device")
        val navidromeId = ServerId.forPlugin("weilox.navidrome@home")
        val emptyPluginId = ServerId.forPlugin("weilox.navidrome@empty")
        val navidromeServer = ServerConfig(
            id = navidromeId,
            name = "Navidrome",
            primaryUrl = "https://nd.local",
            username = "u",
            kind = ServerKind.PLUGIN,
        )
        val emptyServer = ServerConfig(
            id = emptyPluginId,
            name = "Empty Navidrome",
            primaryUrl = "https://empty.local",
            username = "u",
            kind = ServerKind.PLUGIN,
        )

        val staleLocalArtists = listOf(
            Artist(id = "ar-1", serverId = localId, name = "Local Artist 1"),
            Artist(id = "ar-2", serverId = localId, name = "Local Artist 2"),
        )
        val staleLocalSongs = listOf(Song(id = "ls-1", serverId = localId, title = "Local Song", displayArtist = "Local Artist"))
        val staleLocalAlbums = listOf(Album(id = "la-1", serverId = localId, title = "Local Album", displayArtist = "Local Artist"))
        val staleLocalPlaylists = listOf(Playlist(id = "lp-1", serverId = localId, name = "Local Mix", songCount = 1))

        val navArtists = listOf(Artist(id = "nd-ar-1", serverId = navidromeId, name = "Navidrome Artist"))
        val navSongs = listOf(Song(id = "nd-s-1", serverId = navidromeId, title = "Navidrome Song", displayArtist = "Navidrome Artist"))
        val navAlbums = listOf(Album(id = "nd-a-1", serverId = navidromeId, title = "Navidrome Album", displayArtist = "Navidrome Artist"))
        val navPlaylists = listOf(Playlist(id = "nd-p-1", serverId = navidromeId, name = "Navidrome Mix", songCount = 1))

        val repo = FakeCatalogRepository(
            songs = staleLocalSongs + navSongs,
            albums = staleLocalAlbums + navAlbums,
            artists = staleLocalArtists + navArtists,
            playlists = staleLocalPlaylists + navPlaylists,
        )

        // Switching from local_folder to Navidrome with stale VM flows must return ONLY Navidrome Room data.
        assertEquals(
            listOf("nd-ar-1"),
            AppUiAutomationChildrenProvider.resolveRoomArtists(repo, navidromeServer, staleLocalArtists).map { it.id },
        )
        assertEquals(
            listOf("nd-s-1"),
            AppUiAutomationChildrenProvider.resolveRoomSongs(repo, navidromeServer, vmCachedSongs = staleLocalSongs).map { it.id },
        )
        assertEquals(
            listOf("nd-a-1"),
            AppUiAutomationChildrenProvider.resolveRoomAlbums(repo, navidromeServer, staleLocalAlbums).map { it.id },
        )
        assertEquals(
            listOf("nd-p-1"),
            AppUiAutomationChildrenProvider.resolveRoomPlaylists(repo, navidromeServer, staleLocalPlaylists).map { it.id },
        )

        // Switching to a server with 0 Room rows must return empty (and count 0), NEVER stale local_folder items.
        assertTrue(AppUiAutomationChildrenProvider.resolveRoomArtists(repo, emptyServer, staleLocalArtists).isEmpty())
        assertTrue(AppUiAutomationChildrenProvider.resolveRoomSongs(repo, emptyServer, vmCachedSongs = staleLocalSongs).isEmpty())
        assertTrue(AppUiAutomationChildrenProvider.resolveRoomAlbums(repo, emptyServer, staleLocalAlbums).isEmpty())
        assertTrue(AppUiAutomationChildrenProvider.resolveRoomPlaylists(repo, emptyServer, staleLocalPlaylists).isEmpty())
        assertEquals(0, AppUiAutomationChildrenProvider.queryRoomArtistCount(repo, emptyServer))
        assertEquals(0, AppUiAutomationChildrenProvider.queryRoomSongCount(repo, emptyServer))
        assertEquals(0, AppUiAutomationChildrenProvider.queryRoomAlbumCount(repo, emptyServer))

        // Even without a LibraryRepository, VM fallbacks filter strictly by activeServer.id.
        assertTrue(AppUiAutomationChildrenProvider.resolveRoomArtists(null, navidromeServer, staleLocalArtists).isEmpty())
        assertTrue(AppUiAutomationChildrenProvider.resolveRoomSongs(null, navidromeServer, vmCachedSongs = staleLocalSongs).isEmpty())
        assertTrue(AppUiAutomationChildrenProvider.resolveRoomAlbums(null, navidromeServer, staleLocalAlbums).isEmpty())
        assertTrue(AppUiAutomationChildrenProvider.resolveRoomPlaylists(null, navidromeServer, staleLocalPlaylists).isEmpty())
    }

    @Test
    fun `gridState scroll container resolution and progressive scroll scan locate offscreen grid targets`() = runTest {
        val gridState = LazyGridState()
        val container = RegisteredScrollContainer(containerId = "library.albums", gridState = gridState)
        val resolved = resolveOwningScrollContainer(
            targetId = "library.albums.item",
            currentPage = "library.albums",
            containers = mapOf("library.albums" to container),
        )
        assertNotNull(resolved)
        assertNotNull(resolved!!.gridState)

        var scrolledPx = 0f
        val outcome = progressiveScrollScanForTarget(
            findTargetBoundsPx = { if (scrolledPx >= 600f) Rect(16f, 200f, 200f, 380f) else null },
            viewportHeightPx = 1000f,
            topInsetPx = 0f,
            bottomInsetPx = 0f,
            imeInsetPx = 0f,
            density = 1f,
            align = null,
            offsetPx = 0f,
            canScrollForward = { scrolledPx < 2000f },
            isAtTop = { scrolledPx == 0f },
            scrollByPx = { delta ->
                scrolledPx += delta
                delta
            },
            scrollToTop = { scrolledPx = 0f },
            awaitFrame = {},
        )
        assertTrue(outcome.found)
        assertTrue(outcome.stepsTaken >= 1)
    }

    @Test
    fun `servers_shares edge uses STEP_OPEN_SHARES and registered overlays occlude background while allowing children`() {
        val contributor = ServersAndOnboardingAutomationContributor()
        val nav = NavigationRegistry.createForTesting(setOf(contributor))
        val sharesEdge = contributor.edges().firstOrNull { it.nodeId == "servers.shares.sheet" }
        assertNotNull(sharesEdge)
        assertEquals(UiNavigationPlanner.STEP_OPEN_SHARES, sharesEdge!!.entryAction)
        assertTrue(nav.hasEdge("servers.shares.sheet"))

        val registry = UiAutomationRegistry()
        val overlayPairs = listOf(
            Triple("player.hifi_dsp.sheet", "player.hifi_dsp.", "player.hifi_dsp.hifi_mono_switch"),
            Triple("home.section_editor.sheet", "home.section_editor.", "home.section_editor.reset"),
            Triple("settings.bottom_bar_editor.sheet", "settings.bottom_bar_editor.", "settings.bottom_bar_editor.reset"),
            Triple("dialog.media_info", "dialog.media_info.", "dialog.media_info"),
            Triple("dialog.artist_picker", "dialog.artist_picker.", "dialog.artist_picker.item"),
            Triple("dialog.song_rating", "dialog.song_rating.", "dialog.song_rating.star"),
            Triple("player.rating.popover", "player.rating.", "player.rating.clear"),
            Triple("app.update.dialog", "app.update.", "app.update.dialog"),
            Triple("adb.plugin_install.confirm", "adb.plugin_install.", "adb.plugin_install.confirm"),
            Triple("library.artist.detail.bio.dialog", "library.artist.detail.bio.dialog", "library.artist.detail.bio.dialog"),
            Triple("servers.quick_route.panel", "servers.quick_route.", "servers.quick_route.auto"),
            Triple("overlay.artwork_viewer", "overlay.artwork_viewer.", "overlay.artwork_viewer.close"),
        )
        for ((overlayId, allowedPrefix, childId) in overlayPairs) {
            val overlay = RegisteredLocalOverlay(
                token = registry.nextToken(),
                overlayId = overlayId,
                occludedTargetPrefix = "*",
                onBack = {},
                allowedTargetPrefixes = listOf(allowedPrefix),
            )
            registry.registerLocalOverlay(overlay)
            assertEquals(overlayId, registry.activeOverlayOrNull())
            assertNotNull("$overlayId must occlude tab.home", registry.occludingOverlayFor("tab.home"))
            assertNull("$overlayId must not occlude own child $childId", registry.occludingOverlayFor(childId))
            registry.unregisterLocalOverlay(overlay)
        }
    }

    private class FakeServerRepository(
        list: List<ServerConfig>,
        active: ServerConfig?,
    ) : ServerRepository {
        override val servers: Flow<ImmutableList<ServerConfig>> = MutableStateFlow(list.toImmutableList())
        override val activeServer: Flow<ServerConfig?> = MutableStateFlow(active)
        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
        override suspend fun setActiveServer(serverId: ServerId) = Unit
        override suspend fun deleteServer(serverId: ServerId) = Unit
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
    }

    private class FakeCatalogRepository(
        private val songs: List<Song> = emptyList(),
        private val albums: List<Album> = emptyList(),
        private val artists: List<Artist> = emptyList(),
        private val playlists: List<Playlist> = emptyList(),
    ) : LibraryRepository {
        override fun observeAllSongs(serverId: ServerId, sortOrder: LibrarySongSortOrder): Flow<ImmutableList<Song>> =
            flowOf(songs.filter { it.serverId == serverId }.toImmutableList())
        override fun observeSongCount(serverId: ServerId): Flow<Int> =
            flowOf(songs.count { it.serverId == serverId })
        override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> =
            flowOf(artists.filter { it.serverId == serverId }.toImmutableList())
        override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> =
            flowOf(playlists.filter { it.serverId == serverId }.toImmutableList())
        override fun observeAlbumCount(serverId: ServerId, musicFolderId: String?): Flow<Int> =
            flowOf(albums.count { it.serverId == serverId })
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> =
            albums.filter { it.serverId == serverId }.take(limit).toImmutableList()
        override suspend fun loadCachedHomeAlbums(serverId: ServerId, type: AlbumListType, musicFolderId: String?, limit: Int): ImmutableList<Album> =
            albums.filter { it.serverId == serverId }.take(limit).toImmutableList()
        override fun pagedAlbums(serverId: ServerId, type: AlbumListType, genre: String?, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun pagedAlbumsByReleaseYear(serverId: ServerId, descending: Boolean, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> = flowOf(null)
        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> = Result.failure(UnsupportedOperationException())
        override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> = flowOf(null)
        override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> = Result.failure(UnsupportedOperationException())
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
    }
}
