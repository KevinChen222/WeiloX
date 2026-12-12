package com.amplayer.navidrome.ui.plugin

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.AmPlayerApp
import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupManager
import com.amplayer.navidrome.backup.BackupSectionSelection
import com.amplayer.navidrome.backup.BackupTransfer
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.PlaylistAddResult
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginCustomSearchTab
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.ServerBackupEntry
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.ui.LibraryCountsState
import com.amplayer.navidrome.ui.LibraryOverviewState
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.playlists.PlaylistEditor
import com.amplayer.navidrome.ui.resolveLibraryCategoryCountLabel
import com.amplayer.navidrome.ui.resolveLibraryDisplayedCategories
import java.io.IOException
import java.lang.reflect.Proxy
import java.nio.file.Files
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage1AppFixesTest {

    private val pluginServerId = ServerId.forPlugin("stage1-demo")

    @Test
    fun `PluginSearchState terminates pagination when page 2+ yields zero new items despite isEnd false`() {
        val song1 = Song(id = "s1", serverId = pluginServerId, title = "Song 1", displayArtist = "Artist")
        val song2 = Song(id = "s2", serverId = pluginServerId, title = "Song 2", displayArtist = "Artist")
        val album1 = Album(id = "al1", serverId = pluginServerId, title = "Album 1", displayArtist = "Artist")
        val artist1 = Artist(id = "ar1", serverId = pluginServerId, name = "Artist 1")
        val playlist1 = Playlist(id = "pl1", serverId = pluginServerId, name = "Playlist 1")
        val podcast1 = Podcast(id = "pod1", title = "Podcast 1", serverId = pluginServerId)
        val customTab = PluginCustomSearchTab(id = "custom_songs", title = "Custom", itemType = PluginItemType.SONG)

        // Standard SONG tab: page 1 has [s1, s2], page 2 repeats [s1, s2] with isEnd = false -> songsEnd MUST become true
        val songPage1 = PluginSearchUiState(query = "lofi").mergePage(
            PluginSearchResult(
                query = "lofi",
                type = PluginSearchType.SONG,
                page = 1,
                isEnd = false,
                songs = persistentListOf(song1, song2),
            ),
        )
        assertFalse(songPage1.songsEnd)

        val songPage2Duplicate = songPage1.mergePage(
            PluginSearchResult(
                query = "lofi",
                type = PluginSearchType.SONG,
                page = 2,
                isEnd = false,
                songs = persistentListOf(song2, song1),
            ),
        )
        assertEquals(listOf("s1", "s2"), songPage2Duplicate.songs.map { it.id })
        assertTrue(songPage2Duplicate.songsEnd)

        // Verify ALBUM, ARTIST, PLAYLIST, PODCAST, and PODCAST_EPISODE duplicate-page termination
        val albumState = PluginSearchUiState(query = "q", activeType = PluginSearchType.ALBUM)
            .mergePage(PluginSearchResult("q", PluginSearchType.ALBUM, page = 1, isEnd = false, albums = persistentListOf(album1)))
            .mergePage(PluginSearchResult("q", PluginSearchType.ALBUM, page = 2, isEnd = false, albums = persistentListOf(album1)))
        assertTrue(albumState.albumsEnd)

        val artistState = PluginSearchUiState(query = "q", activeType = PluginSearchType.ARTIST)
            .mergePage(PluginSearchResult("q", PluginSearchType.ARTIST, page = 1, isEnd = false, artists = persistentListOf(artist1)))
            .mergePage(PluginSearchResult("q", PluginSearchType.ARTIST, page = 2, isEnd = false, artists = persistentListOf(artist1)))
        assertTrue(artistState.artistsEnd)

        val playlistState = PluginSearchUiState(query = "q", activeType = PluginSearchType.PLAYLIST)
            .mergePage(PluginSearchResult("q", PluginSearchType.PLAYLIST, page = 1, isEnd = false, playlists = persistentListOf(playlist1)))
            .mergePage(PluginSearchResult("q", PluginSearchType.PLAYLIST, page = 2, isEnd = false, playlists = persistentListOf(playlist1)))
        assertTrue(playlistState.playlistsEnd)

        val podcastState = PluginSearchUiState(query = "q", activeType = PluginSearchType.PODCAST)
            .mergePage(PluginSearchResult("q", PluginSearchType.PODCAST, page = 1, isEnd = false, podcasts = persistentListOf(podcast1)))
            .mergePage(PluginSearchResult("q", PluginSearchType.PODCAST, page = 2, isEnd = false, podcasts = persistentListOf(podcast1)))
        assertTrue(podcastState.podcastsEnd)

        val episodeState = PluginSearchUiState(query = "q", activeType = PluginSearchType.PODCAST_EPISODE)
            .mergePage(PluginSearchResult("q", PluginSearchType.PODCAST_EPISODE, page = 1, isEnd = false, songs = persistentListOf(song1)))
            .mergePage(PluginSearchResult("q", PluginSearchType.PODCAST_EPISODE, page = 2, isEnd = false, songs = persistentListOf(song1)))
        assertTrue(episodeState.podcastEpisodesEnd)

        // Custom search tab duplicate-page termination
        val customPage1 = PluginSearchUiState(
            query = "lofi",
            customTabs = persistentListOf(customTab),
            activeCustomTabId = customTab.id,
        ).mergeCustomTabPage(
            tab = customTab,
            result = PluginSearchResult("lofi", PluginSearchType.SONG, page = 1, isEnd = false, songs = persistentListOf(song1)),
        )
        assertFalse(customPage1.isCurrentTabEnd())

        val customPage2Duplicate = customPage1.mergeCustomTabPage(
            tab = customTab,
            result = PluginSearchResult("lofi", PluginSearchType.SONG, page = 2, isEnd = false, songs = persistentListOf(song1)),
        )
        assertTrue(customPage2Duplicate.isCurrentTabEnd())
    }

    @Test
    fun `PlaylistEditor routes guest plugins and non-track-editable create-with-songs to device playlists`() {
        val library = RecordingDeviceLibrary()
        val track = Song(id = "t1", serverId = pluginServerId, title = "Track 1", displayArtist = "Artist")

        // 1. Guest on a create+edit capable plugin -> must default to and execute deviceOnly = true
        val fullCreateSource = RecordingPluginMusicSource(
            serverId = pluginServerId,
            capabilities = SourceCapabilities(
                supportsPlaylistCreate = true,
                supportsPlaylistEditTracks = true,
            ),
        )
        val guestEditor = PlaylistEditor(
            scope = CoroutineScope(Dispatchers.Unconfined),
            library = library,
            sourceRegistry = SinglePluginRegistry(fullCreateSource),
            isPluginLoggedIn = { false },
        )
        guestEditor.setServer(pluginServerId)
        guestEditor.create(pluginServerId)
        assertTrue(guestEditor.draft.value!!.deviceOnly)
        guestEditor.createNamed("Guest Local Mix")
        assertNull(guestEditor.draft.value)
        assertEquals(0, fullCreateSource.createCalls)
        assertEquals(listOf("Guest Local Mix" to emptyList<Song>()), library.deviceCreated)

        // 2. Logged-in user on supportsPlaylistCreate && !supportsPlaylistEditTracks:
        //    - Empty create() allows online creation;
        //    - add(songs) + newWithSongs() forces deviceOnly = true so tracks are never silently dropped!
        val createOnlySource = RecordingPluginMusicSource(
            serverId = pluginServerId,
            capabilities = SourceCapabilities(
                supportsPlaylistCreate = true,
                supportsPlaylistEditTracks = false,
            ),
        )
        val createOnlyEditor = PlaylistEditor(
            scope = CoroutineScope(Dispatchers.Unconfined),
            library = library,
            sourceRegistry = SinglePluginRegistry(createOnlySource),
            isPluginLoggedIn = { true },
        )
        createOnlyEditor.setServer(pluginServerId)
        assertTrue(createOnlyEditor.canCreateOnline(pluginServerId, hasSongs = false))
        assertFalse(createOnlyEditor.canCreateOnline(pluginServerId, hasSongs = true))

        createOnlyEditor.add(listOf(track))
        createOnlyEditor.newWithSongs()
        assertTrue(createOnlyEditor.draft.value!!.deviceOnly)
        createOnlyEditor.createNamed("Keep My Track")
        assertNull(createOnlyEditor.draft.value)
        assertEquals(0, createOnlySource.createCalls)
        assertEquals("Keep My Track" to listOf(track), library.deviceCreated.last())
    }

    @Test
    fun `PlaylistEditor notifies created plugin playlist immediately and retries only addSongsToPlaylist on partial failure`() {
        val library = RecordingDeviceLibrary()
        val tracks = listOf(
            Song(id = "t1", serverId = pluginServerId, title = "Track 1", displayArtist = "Artist"),
            Song(id = "t2", serverId = pluginServerId, title = "Track 2", displayArtist = "Artist"),
        )
        val pluginSource = RecordingPluginMusicSource(
            serverId = pluginServerId,
            capabilities = SourceCapabilities(
                supportsPlaylistCreate = true,
                supportsPlaylistEditTracks = true,
            ),
        ).apply {
            nextAddError = IOException("transient append timeout")
        }
        val createdCallbacks = mutableListOf<Playlist>()
        val mutatedCallbacks = mutableListOf<String>()
        val editor = PlaylistEditor(
            scope = CoroutineScope(Dispatchers.Unconfined),
            library = library,
            sourceRegistry = SinglePluginRegistry(pluginSource),
            isPluginLoggedIn = { true },
            onPluginPlaylistCreated = { createdCallbacks += it },
            onPluginPlaylistTracksMutated = { _, playlistId, _ -> mutatedCallbacks += playlistId },
        )

        editor.setServer(pluginServerId)
        editor.add(tracks)
        editor.newWithSongs()
        assertFalse(editor.draft.value!!.deviceOnly)

        // Attempt 1: createPlaylist succeeds, addSongsToPlaylist throws
        editor.createNamed("Evening Chill")
        assertEquals(1, pluginSource.createCalls)
        assertEquals(1, pluginSource.addCalls)
        // Must have notified PluginLibraryState immediately so created playlist isn't lost
        assertEquals(1, createdCallbacks.size)
        val createdRemote = createdCallbacks.single()
        assertEquals("remote_pl_1", createdRemote.id)
        val failedDraft = editor.draft.value
        assertNotNull(failedDraft)
        assertEquals(createdRemote, failedDraft!!.createdPluginPlaylist)
        assertNotNull(failedDraft.error)

        // Attempt 2 (user taps Retry): MUST NOT call createPlaylist a second time!
        editor.createNamed("Evening Chill")
        assertNull(editor.draft.value)
        assertEquals(1, pluginSource.createCalls)
        assertEquals(2, pluginSource.addCalls)
        assertEquals(1, createdCallbacks.size)
        assertEquals(listOf("remote_pl_1"), mutatedCallbacks)
    }

    @Test
    fun `BackupTransfer skips ghost plugin servers when local script was excluded and preserves active plugin on plugins-only restore`() = runBlocking {
        val tempDir = Files.createTempDirectory("stage1-backup-test")
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dataStore = PreferenceDataStoreFactory.create(
                scope = dsScope,
                produceFile = { tempDir.resolve("prefs.preferences_pb").toFile() },
            )
            val uiPrefs = AppUiPreferencesRepository(dataStore = dataStore, context = null)
            val ghostPluginId = ServerId.forPlugin("local-excluded")
            val activeUrlPluginId = ServerId.forPlugin("url-beta")
            val secondaryUrlPluginId = ServerId.forPlugin("url-alpha")

            // 1. Ghost-server prevention when local script was omitted from backup
            val ghostBackup = BackupManager.decode(
                BackupManager.encode(
                    AmPlayerBackupPayload(
                        schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
                        exportedAtEpochMs = 1_735_300_000_000L,
                        servers = listOf(
                            BackupManager.withServers(
                                payload = AmPlayerBackupPayload(
                                    schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
                                    exportedAtEpochMs = 1_735_300_000_000L,
                                ),
                                repository = SimpleServerRepo(
                                    listOf(
                                        ServerConfig(
                                            id = ghostPluginId,
                                            name = "Excluded Local Plugin",
                                            primaryUrl = "",
                                            username = "",
                                            kind = ServerKind.PLUGIN,
                                            isActive = true,
                                        ),
                                    ),
                                ),
                            ).servers.single(),
                        ),
                        plugins = listOf(
                            PluginBackupEntry(
                                pluginId = "local-excluded",
                                name = "Excluded Local Plugin",
                                srcUrl = null,
                                localScriptSource = null,
                                localPackageBase64 = null,
                                enabled = true,
                                kind = PluginKind.PRIMARY,
                            ),
                        ),
                    ),
                ),
            ).getOrThrow()

            val existingNas = ServerConfig(
                id = ServerId("nas-1"),
                name = "Home NAS",
                primaryUrl = "https://nas.example.com",
                username = "alice",
                kind = ServerKind.SUBSONIC,
                isActive = true,
            )
            val targetServers1 = SimpleServerRepo(listOf(existingNas))
            val targetPlugins1 = SelectiveInstallPluginManager()
            val transfer1 = BackupTransfer(
                uiPreferences = uiPrefs,
                playback = NoopPlaybackSettingsRepo(),
                lyrics = NoopLyricsPrefsRepo(),
                servers = targetServers1,
                pluginManager = targetPlugins1,
            )
            transfer1.restore(ghostBackup, BackupSectionSelection.All)

            assertFalse(
                "Uninstalled local-only plugin must NOT create a ghost ServerKind.PLUGIN entry",
                targetServers1.currentServers().any { it.id == ghostPluginId },
            )
            assertEquals(existingNas.id, targetServers1.currentActive()?.id)

            // 2. Plugins-only restore with 2 URL plugins preserves which plugin had isActive = true
            val twoPluginsRepo = SimpleServerRepo(
                listOf(
                    ServerConfig(
                        id = secondaryUrlPluginId,
                        name = "Alpha Source",
                        primaryUrl = "",
                        username = "",
                        kind = ServerKind.PLUGIN,
                        isActive = false,
                    ),
                    ServerConfig(
                        id = activeUrlPluginId,
                        name = "Beta Source",
                        primaryUrl = "",
                        username = "",
                        kind = ServerKind.PLUGIN,
                        isActive = true,
                    ),
                ),
            )
            val twoPluginsPayload = BackupManager.decode(
                BackupManager.encode(
                    BackupManager.withServers(
                        payload = AmPlayerBackupPayload(
                            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
                            exportedAtEpochMs = 1_735_300_100_000L,
                            plugins = listOf(
                                PluginBackupEntry(
                                    pluginId = "url-alpha",
                                    name = "Alpha Source",
                                    srcUrl = "https://plugins.example.com/alpha.js",
                                    enabled = true,
                                    kind = PluginKind.PRIMARY,
                                ),
                                PluginBackupEntry(
                                    pluginId = "url-beta",
                                    name = "Beta Source",
                                    srcUrl = "https://plugins.example.com/beta.js",
                                    enabled = true,
                                    kind = PluginKind.PRIMARY,
                                ),
                            ),
                        ),
                        repository = twoPluginsRepo,
                    ),
                ),
            ).getOrThrow()

            val targetServers2 = SimpleServerRepo(emptyList())
            val targetPlugins2 = SelectiveInstallPluginManager()
            val transfer2 = BackupTransfer(
                uiPreferences = uiPrefs,
                playback = NoopPlaybackSettingsRepo(),
                lyrics = NoopLyricsPrefsRepo(),
                servers = targetServers2,
                pluginManager = targetPlugins2,
            )
            transfer2.restore(
                payload = twoPluginsPayload,
                selection = BackupSectionSelection.None.copy(plugins = true),
            )

            assertEquals(2, targetServers2.currentServers().size)
            assertEquals(
                "Plugins-only restore must preserve explicit isActive on the second plugin",
                activeUrlPluginId,
                targetServers2.currentActive()?.id,
            )
        } finally {
            dsScope.cancel()
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `PluginServerSyncBridge prunes orphaned plugin servers and AmPlayerApp has zero field injection`() = runBlocking {
        // Verify AmPlayerApp keeps 0 @Inject fields for :source_sandbox isolatedProcess safety
        val injectedFields = AmPlayerApp::class.java.declaredFields.filter { field ->
            field.isAnnotationPresent(Inject::class.java)
        }
        assertTrue("AmPlayerApp must have 0 @Inject fields, found: $injectedFields", injectedFields.isEmpty())

        val orphanPluginServer = ServerConfig(
            id = ServerId.forPlugin("orphan-ghost"),
            name = "Orphan Ghost",
            primaryUrl = "",
            username = "",
            kind = ServerKind.PLUGIN,
            isActive = true,
        )
        val fallbackSubsonic = ServerConfig(
            id = ServerId("subsonic-main"),
            name = "Subsonic Main",
            primaryUrl = "https://music.example.com",
            username = "bob",
            kind = ServerKind.SUBSONIC,
            isActive = false,
        )
        val repo = SimpleServerRepo(listOf(orphanPluginServer, fallbackSubsonic))
        val pluginManager = SelectiveInstallPluginManager(
            initial = listOf(
                InstalledPlugin(
                    pluginId = "installed-primary",
                    serverId = ServerId.forPlugin("installed-primary"),
                    name = "Installed Primary",
                    srcUrl = "https://plugins.example.com/primary.js",
                    version = "1.0.0",
                    kind = PluginKind.PRIMARY,
                    enabled = true,
                ),
                InstalledPlugin(
                    pluginId = "installed-enhancer",
                    serverId = ServerId.forPlugin("installed-enhancer"),
                    name = "LX Enhancer",
                    srcUrl = "https://plugins.example.com/lx.js",
                    version = "1.0.0",
                    kind = PluginKind.LX_ENHANCER,
                    enabled = true,
                ),
            ),
        )
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        val switchedTargets = mutableListOf<ServerId?>()
        coordinator.registerIsolationListener { next -> switchedTargets += next }

        val bridge = PluginServerSyncBridge(
            pluginManager = pluginManager,
            serverRepository = repo,
            sessionCoordinator = coordinator,
            externalScope = CoroutineScope(Dispatchers.Unconfined),
        )
        bridge.start()

        val finalIds = repo.currentServers().map { it.id }.toSet()
        assertTrue(ServerId.forPlugin("installed-primary") in finalIds)
        assertTrue(fallbackSubsonic.id in finalIds)
        assertFalse("Orphaned plugin server must be pruned", orphanPluginServer.id in finalIds)
        assertFalse("LX enhancer must never register as a selectable ServerConfig", ServerId.forPlugin("installed-enhancer") in finalIds)
        assertTrue("Pruning an active orphan plugin must trigger session switch", fallbackSubsonic.id in switchedTargets)
    }

    @Test
    fun `LibraryScreen keeps PLAYLISTS visible on plugins for device playlists and merges device count`() {
        val order = LibraryCategoryKey.DefaultOrder.toList()
        val searchOnlyPluginCaps = SourceCapabilities(supportsUserPlaylists = false)
        val displayed = resolveLibraryDisplayedCategories(
            normalizedOrder = order,
            workingOrder = order,
            pendingCommittedOrder = null,
            hiddenCategories = emptySet(),
            editMode = false,
            showDownloads = true,
            isPluginSource = true,
            pluginCapabilities = searchOnlyPluginCaps,
        )
        assertTrue(LibraryCategoryKey.PLAYLISTS in displayed)

        val pluginServer = ServerConfig(
            id = pluginServerId,
            name = "Plugin",
            primaryUrl = "",
            username = "",
            kind = ServerKind.PLUGIN,
        )
        val countLabel = resolveLibraryCategoryCountLabel(
            category = LibraryCategoryKey.PLAYLISTS,
            counts = LibraryCountsState(playlistCount = 2),
            overview = LibraryOverviewState(),
            realAlbumCount = 0,
            downloadedCount = 0,
            activeServer = pluginServer,
            pluginLibrary = PluginLibraryState(
                serverId = pluginServerId,
                isLoggedIn = true,
                createdPlaylists = persistentListOf(Playlist("p1", pluginServerId, "Remote 1")),
            ),
        )
        assertEquals("3", countLabel)
    }

    // --- Minimal test doubles ---

    private class RecordingDeviceLibrary : LibraryRepository by unusedProxy() {
        val deviceCreated = mutableListOf<Pair<String, List<Song>>>()

        override suspend fun createDevicePlaylist(
            serverId: ServerId,
            name: String,
            songs: List<Song>,
        ): Result<PlaylistWithSongs> {
            deviceCreated += name to songs
            return Result.success(
                PlaylistWithSongs(
                    playlist = Playlist("device-playlist:${deviceCreated.size}", serverId, name, songCount = songs.size),
                    songs = songs.toImmutableList(),
                ),
            )
        }

        override suspend fun addSongsToDevicePlaylist(
            serverId: ServerId,
            playlistId: String,
            songs: List<Song>,
        ): Result<PlaylistAddResult> = Result.success(PlaylistAddResult(songs.size, 0))
    }

    private class RecordingPluginMusicSource(
        override val serverId: ServerId,
        override val capabilities: SourceCapabilities,
    ) : MusicSource {
        override val displayName: String = "Recording Plugin"
        var createCalls: Int = 0
        var addCalls: Int = 0
        var nextAddError: Throwable? = null

        override suspend fun resolveStream(
            song: Song,
            qualityTier: AudioQualityTier,
            forceRefresh: Boolean,
        ): ResolvedStreamMedia? = null

        override suspend fun createPlaylist(request: PluginPlaylistCreateRequest): Result<Playlist> {
            createCalls++
            return Result.success(
                Playlist(
                    id = "remote_pl_$createCalls",
                    serverId = serverId,
                    name = request.title,
                    isReadOnly = false,
                ),
            )
        }

        override suspend fun addSongsToPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> {
            addCalls++
            val err = nextAddError
            if (err != null) {
                nextAddError = null
                return Result.failure(err)
            }
            return Result.success(Unit)
        }
    }

    private class SinglePluginRegistry(
        private val source: MusicSource,
    ) : SourceRegistry {
        private val flow = MutableStateFlow<ImmutableList<MusicSource>>(persistentListOf(source))
        override val sources: StateFlow<ImmutableList<MusicSource>> = flow.asStateFlow()
        override fun getSource(serverId: ServerId): MusicSource? =
            source.takeIf { it.serverId == serverId }
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }

    private class SelectiveInstallPluginManager(
        initial: List<InstalledPlugin> = emptyList(),
    ) : PluginManager {
        private val _installedPlugins = MutableStateFlow(initial.toImmutableList())
        override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = _installedPlugins.asStateFlow()

        override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> = emptyList()

        override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> {
            val installable = entries.filter { entry ->
                !entry.srcUrl.isNullOrBlank() ||
                    !entry.localScriptSource.isNullOrBlank() ||
                    !entry.localPackageBase64.isNullOrBlank()
            }
            _installedPlugins.value = installable.map { entry ->
                InstalledPlugin(
                    pluginId = entry.pluginId,
                    serverId = ServerId.forPlugin(entry.pluginId),
                    name = entry.name.ifBlank { entry.pluginId },
                    srcUrl = entry.srcUrl,
                    version = entry.version,
                    kind = entry.kind,
                    enabled = entry.enabled,
                )
            }.toImmutableList()
            return Result.success(installable.size)
        }

        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> = error("unused")
        override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> = error("unused")
        override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> = error("unused")
        override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> = error("unused")
        override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = error("unused")
        override suspend fun uninstallPlugin(pluginId: String): Result<Unit> = error("unused")
        override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> = error("unused")
        override suspend fun getUserVariables(pluginId: String): Map<String, String> = emptyMap()
        override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> = error("unused")
        override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> = error("unused")
        override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> = error("unused")
        override suspend fun submitWebAuthCookies(
            pluginId: String,
            cookiesByDomain: Map<String, Map<String, String>>,
            rawCookieHeader: String?,
        ): Result<PluginAuthState> = error("unused")
        override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> = error("unused")
        override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> = error("unused")
    }

    private class SimpleServerRepo(
        initial: List<ServerConfig>,
    ) : ServerRepository by unusedProxy() {
        private val map = LinkedHashMap<ServerId, ServerBackupEntry>().apply {
            initial.forEach { put(it.id, ServerBackupEntry(it, if (it.isSubsonic) "secret" else null)) }
        }
        private val serversFlow = MutableStateFlow(initial.toImmutableList())
        private val activeFlow = MutableStateFlow(initial.firstOrNull { it.isActive })

        override val servers: Flow<ImmutableList<ServerConfig>> = serversFlow
        override val activeServer: Flow<ServerConfig?> = activeFlow

        fun currentServers(): List<ServerConfig> = serversFlow.value
        fun currentActive(): ServerConfig? = activeFlow.value

        private fun syncFlows() {
            val list = map.values.map { it.config }.toImmutableList()
            serversFlow.value = list
            activeFlow.value = list.firstOrNull { it.isActive }
        }

        override suspend fun exportBackupServers(): List<ServerBackupEntry> = map.values.toList()

        override suspend fun restoreBackupServers(entries: List<ServerBackupEntry>) {
            if (entries.isEmpty()) return
            val activeId = entries.firstOrNull { it.config.isActive }?.config?.id ?: entries.first().config.id
            val importedIds = entries.map { it.config.id }.toSet()
            val remaining = map.values.filterNot { it.config.id in importedIds }
            map.clear()
            (entries + remaining).forEach { entry ->
                val updated = entry.copy(config = entry.config.copy(isActive = entry.config.id == activeId))
                map[updated.config.id] = updated
            }
            syncFlows()
        }

        override suspend fun savePluginServer(
            serverId: ServerId,
            name: String,
            activateImmediately: Boolean,
        ): Result<ServerConfig> {
            val existing = map[serverId]?.config
            val shouldActivate = when {
                activateImmediately -> true
                existing != null -> existing.isActive
                else -> map.isEmpty()
            }
            if (shouldActivate) {
                map.replaceAll { _, v -> v.copy(config = v.config.copy(isActive = false)) }
            }
            val cfg = ServerConfig(
                id = serverId,
                name = name,
                primaryUrl = "",
                username = "",
                kind = ServerKind.PLUGIN,
                isActive = shouldActivate,
            )
            map[serverId] = ServerBackupEntry(cfg, null)
            syncFlows()
            return Result.success(cfg)
        }

        override suspend fun setActiveServer(serverId: ServerId) {
            map.replaceAll { id, v -> v.copy(config = v.config.copy(isActive = id == serverId)) }
            syncFlows()
        }

        override suspend fun deleteServer(serverId: ServerId) {
            val wasActive = map.remove(serverId)?.config?.isActive == true
            if (wasActive && map.isNotEmpty()) {
                val firstId = map.keys.first()
                map[firstId] = map[firstId]!!.let { it.copy(config = it.config.copy(isActive = true)) }
            }
            syncFlows()
        }

        override suspend fun getDecryptedSecret(serverId: ServerId): String? = map[serverId]?.credential
    }

    private class NoopPlaybackSettingsRepo : PlaybackSettingsRepository by unusedProxy() {
        private val flow = MutableStateFlow(PlaybackSettings())
        override val settings: Flow<PlaybackSettings> = flow
        override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
            flow.value = transform(flow.value)
        }
        override suspend fun updateCacheSizeLimitMb(limitMb: Int) = Unit
    }

    private class NoopLyricsPrefsRepo : LyricsPreferencesRepository by unusedProxy() {
        private val flow = MutableStateFlow(LyricsPreferences())
        override val preferences: Flow<LyricsPreferences> = flow
        override suspend fun currentPreferences(): LyricsPreferences = flow.value
        override suspend fun setShowTranslation(show: Boolean) = Unit
        override suspend fun setShowRomanization(show: Boolean) = Unit
        override suspend fun setEnableLrcLib(enabled: Boolean) = Unit
        override suspend fun setEnableAmllTtmlDb(enabled: Boolean) = Unit
    }

    companion object {
        private inline fun <reified T : Any> unusedProxy(): T = Proxy.newProxyInstance(
            T::class.java.classLoader,
            arrayOf(T::class.java),
        ) { _, method, _ -> error("Unexpected ${T::class.java.simpleName} call: ${method.name}") } as T
    }
}
