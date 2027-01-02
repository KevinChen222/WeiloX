package com.amplayer.navidrome.ui

import android.content.Intent
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerMode
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.network.SelfSignedCertException
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.SearchResults
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.local.LocalFolderScanSummary
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.local.LocalScanMode
import com.amplayer.navidrome.ui.browse.LocalScanTelemetryStore
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end pure JVM integration tests instantiating the domain-split ViewModels
 * ([ServerSessionViewModel], [LibraryBrowseViewModel], [UiSettingsViewModel]) against
 * in-memory fakes and real [ServerSessionCoordinator] / [PreferenceDataStoreFactory].
 */
class DomainSplitViewModelsTest {

    private val srvA = ServerConfig(
        id = ServerId("srv-a"),
        name = "Server A",
        primaryUrl = "https://a.example.com",
        username = "alice",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        isActive = true,
    )

    private val srvB = ServerConfig(
        id = ServerId("srv-b"),
        name = "Server B",
        primaryUrl = "https://b.example.com",
        username = "bob",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        isActive = false,
    )

    private val localServer = ServerConfig(
        id = ServerId("local-1"),
        name = "Local Music",
        primaryUrl = "file:///sdcard/Music",
        username = "local",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        isActive = false,
        kind = ServerKind.LOCAL_FOLDER,
    )

    @Test
    fun `cold start preserves playback queue and respects online sync concurrency limit of 4`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val serverRepo = FakeServerRepository(initialServers = listOf(srvA))
            val playbackController = FakePlaybackController()
            val localBridge = FakeLocalFolderBridge()
            val libraryRepo = FakeLibraryRepository(callDelayMs = 25L)
            val coordinator = ServerSessionCoordinator(
                disconnectAllConnections = serverRepo::disconnectAllConnections,
                stopLocalWatching = localBridge::stopWatching,
                currentPlaybackServerId = { playbackController.playbackState.value.currentSong?.serverId },
                stopAndClearPlaybackQueue = playbackController::stopAndClearQueue,
            )

            val browseVm = LibraryBrowseViewModel(
                serverRepository = serverRepo,
                libraryRepository = libraryRepo,
                playbackPersistenceRepository = FakePlaybackPersistenceRepository(),
                playbackController = playbackController,
                localFolderLibraryManager = localBridge,
                sessionCoordinator = coordinator,
                scopeOverride = vmScope,
            )

            // Wait for staged refresh to populate both Stage 1 and Stage 2 sections
            withTimeout(5_000L) {
                browseVm.listenNowSections.first { sections ->
                    sections.newestAlbums.isNotEmpty() && sections.frequentAlbums.isNotEmpty()
                }
            }

            assertTrue(
                "Online sync max concurrency must stay <= 4 (observed ${libraryRepo.maxConcurrentCalls.get()})",
                libraryRepo.maxConcurrentCalls.get() <= 4,
            )
            assertEquals("Cold start must NOT call stopAndClearQueue", 0, playbackController.stopAndClearCalls.get())
            assertEquals("Cold start must NOT disconnect startup HTTP connections", 0, serverRepo.disconnectCalls.get())
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `server switch isolates in-flight playAlbumByFetch and clears browse caches exactly once`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val serverRepo = FakeServerRepository(initialServers = listOf(srvA, srvB))
            val songA = Song(
                id = "song-a1",
                serverId = srvA.id,
                title = "Track A1",
                displayArtist = "Artist A",
                albumId = "alb-a1",
                albumTitle = "Album A1",
            )
            val albumA = Album(
                id = "alb-a1",
                serverId = srvA.id,
                title = "Album A1",
                displayArtist = "Artist A",
            )
            val playbackController = FakePlaybackController(
                initialState = PlaybackUiState(
                    currentSong = songA,
                    queueSnapshot = PlaybackQueueSnapshot(
                        items = persistentListOf(PlaybackQueueItem("q1", songA, QueueSection.CURRENT, originalIndex = 0)),
                        currentIndex = 0,
                    ),
                    isPlaying = true,
                ),
            )
            val localBridge = FakeLocalFolderBridge()
            val fetchEntered = CompletableDeferred<Unit>()
            val slowFetchGate = CompletableDeferred<Unit>()
            val libraryRepo = FakeLibraryRepository(
                onRefreshAlbumDetail = { serverId, _ ->
                    if (serverId == srvA.id) {
                        fetchEntered.complete(Unit)
                        slowFetchGate.await()
                        Result.success(AlbumWithSongs(albumA, persistentListOf(songA)))
                    } else {
                        Result.failure(IllegalStateException("offline"))
                    }
                },
            )
            val coordinator = ServerSessionCoordinator(
                disconnectAllConnections = serverRepo::disconnectAllConnections,
                stopLocalWatching = localBridge::stopWatching,
                currentPlaybackServerId = { playbackController.playbackState.value.currentSong?.serverId },
                stopAndClearPlaybackQueue = playbackController::stopAndClearQueue,
            )

            val sessionVm = ServerSessionViewModel(
                serverRepository = serverRepo,
                libraryRepository = libraryRepo,
                localFolderLibraryManager = localBridge,
                sessionCoordinator = coordinator,
                scopeOverride = vmScope,
            )
            val browseVm = LibraryBrowseViewModel(
                serverRepository = serverRepo,
                libraryRepository = libraryRepo,
                playbackPersistenceRepository = FakePlaybackPersistenceRepository(),
                playbackController = playbackController,
                localFolderLibraryManager = localBridge,
                sessionCoordinator = coordinator,
                scopeOverride = vmScope,
            )

            // Wait for Server A session activation
            withTimeout(3_000L) {
                browseVm.listenNowSections.first { it.newestAlbums.isNotEmpty() }
            }
            assertEquals("Track A1", browseVm.miniPlayerSnapshot.value?.title)

            // Start a slow quick-play fetch on Server A and wait deterministically until it is in flight
            browseVm.playAlbumByFetch(albumA)
            withTimeout(3_000L) { fetchEntered.await() }

            // Switch to Server B BEFORE Server A's quick-play fetch completes
            sessionVm.selectServer(srvB.id)
            withTimeout(3_000L) {
                sessionVm.activeServerId.first { it == srvB.id }
                browseVm.listenNowSections.first { sections ->
                    sections.newestAlbums.any { it.serverId == srvB.id }
                }
            }

            // Release Server A's stale fetch and await full coroutine completion past the commit check
            slowFetchGate.complete(Unit)
            withTimeout(3_000L) { browseVm.awaitPendingPlayFetches() }

            assertEquals("Stale Server A fetch must NOT play on Server B", 0, playbackController.playAlbumCalls.get())
            assertEquals("Cross-server switch must stop Server A playback once", 1, playbackController.stopAndClearCalls.get())
            assertEquals("Cross-server switch must disconnect connections once", 1, serverRepo.disconnectCalls.get())
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `playAlbumByFetch offline fallback and shuffleFavoriteSongs work without UI collectors`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val serverRepo = FakeServerRepository(initialServers = listOf(srvA))
            val favSong = Song(
                id = "fav-1",
                serverId = srvA.id,
                title = "Favorite Track",
                displayArtist = "Fav Artist",
                albumId = "alb-cached",
                albumTitle = "Cached Album",
                isStarred = true,
            )
            val cachedAlbum = Album(
                id = "alb-cached",
                serverId = srvA.id,
                title = "Cached Album",
                displayArtist = "Fav Artist",
            )
            val playbackController = FakePlaybackController()
            val localBridge = FakeLocalFolderBridge()
            val libraryRepo = FakeLibraryRepository(
                cachedAlbumDetails = mapOf(
                    (srvA.id to cachedAlbum.id) to AlbumWithSongs(cachedAlbum, persistentListOf(favSong)),
                ),
                starredSongsByServer = mapOf(srvA.id to persistentListOf(favSong)),
                onRefreshAlbumDetail = { _, _ -> Result.failure(RuntimeException("network offline")) },
            )
            val coordinator = ServerSessionCoordinator(
                disconnectAllConnections = serverRepo::disconnectAllConnections,
                stopLocalWatching = localBridge::stopWatching,
                currentPlaybackServerId = { playbackController.playbackState.value.currentSong?.serverId },
                stopAndClearPlaybackQueue = playbackController::stopAndClearQueue,
            )

            val browseVm = LibraryBrowseViewModel(
                serverRepository = serverRepo,
                libraryRepository = libraryRepo,
                playbackPersistenceRepository = FakePlaybackPersistenceRepository(),
                playbackController = playbackController,
                localFolderLibraryManager = localBridge,
                sessionCoordinator = coordinator,
                scopeOverride = vmScope,
            )

            // Wait until srvA is active in coordinator
            withTimeout(3_000L) {
                while (!coordinator.isActiveServer(srvA.id)) delay(10L)
            }

            // libraryOverview has ZERO collectors, yet shuffleFavoriteSongs must still find & shuffle favorites
            val shuffled = browseVm.shuffleFavoriteSongs(srvA.id)
            assertTrue(shuffled)
            assertEquals(1, playbackController.playSongsCalls.get())

            // Offline playAlbumByFetch falls back to Room observeAlbumDetail
            browseVm.playAlbumByFetch(cachedAlbum)
            withTimeout(2_000L) {
                while (playbackController.playAlbumCalls.get() == 0) delay(10L)
            }
            assertEquals(1, playbackController.playAlbumCalls.get())
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `isSessionReady tracks initial load, addOrUpdateLocalFolder clears cache before save, and inactive local rescan works`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val eventLog = mutableListOf<String>()
            val deferredActive = MutableSharedFlow<ServerConfig?>(replay = 1)
            val serverRepo = FakeServerRepository(
                initialServers = listOf(srvA, localServer),
                customActiveFlow = deferredActive,
                onSaveLocal = { eventLog += "saveLocal" },
            )
            val playbackController = FakePlaybackController()
            val localBridge = FakeLocalFolderBridge(
                onClearCache = { eventLog += "clearCache:${it.value}" },
                onScanFolderWithMode = { srv, mode, force ->
                    eventLog += "scan:${srv.id.value}:mode=${mode.name}:force=$force"
                    Result.success(LocalFolderScanSummary(0, 0, 0, changed = false, mode = mode))
                },
            )
            val libraryRepo = FakeLibraryRepository()
            val coordinator = ServerSessionCoordinator(
                disconnectAllConnections = serverRepo::disconnectAllConnections,
                stopLocalWatching = localBridge::stopWatching,
                currentPlaybackServerId = { playbackController.playbackState.value.currentSong?.serverId },
                stopAndClearPlaybackQueue = playbackController::stopAndClearQueue,
            )

            val sessionVm = ServerSessionViewModel(
                serverRepository = serverRepo,
                libraryRepository = libraryRepo,
                localFolderLibraryManager = localBridge,
                sessionCoordinator = coordinator,
                scopeOverride = vmScope,
            )
            val browseVm = LibraryBrowseViewModel(
                serverRepository = serverRepo,
                libraryRepository = libraryRepo,
                playbackPersistenceRepository = FakePlaybackPersistenceRepository(),
                playbackController = playbackController,
                localFolderLibraryManager = localBridge,
                sessionCoordinator = coordinator,
                scopeOverride = vmScope,
            )

            // Before DataStore emits its first value, isSessionReady MUST be false
            assertFalse(sessionVm.isSessionReady.value)

            // Emit srvA -> isSessionReady becomes true
            deferredActive.emit(srvA)
            withTimeout(2_000L) {
                sessionVm.isSessionReady.first { it }
                while (!coordinator.isActiveServer(srvA.id)) delay(10L)
            }
            assertTrue(sessionVm.isSessionReady.value)

            // Rescanning an INACTIVE local folder server defaults to INCREMENTAL and supports explicit FULL mode
            browseVm.rescanLocalFolder(localServer)
            withTimeout(2_000L) {
                while ("scan:local-1:mode=INCREMENTAL:force=false" !in eventLog) delay(10L)
            }
            assertTrue("scan:local-1:mode=INCREMENTAL:force=false" in eventLog)

            browseVm.rescanLocalFolder(localServer, LocalScanMode.FULL)
            withTimeout(2_000L) {
                while ("scan:local-1:mode=FULL:force=true" !in eventLog) delay(10L)
            }
            assertTrue("scan:local-1:mode=FULL:force=true" in eventLog)

            // Resetting an existing local folder URI must clearServerCache BEFORE saveLocalFolderServer
            eventLog.clear()
            var savedCalled = false
            sessionVm.addOrUpdateLocalFolder(
                folderUri = "file:///sdcard/NewMusic",
                existingId = localServer.id,
                onSaved = { savedCalled = true },
            )
            withTimeout(2_000L) {
                while (!savedCalled) delay(10L)
            }
            assertEquals(listOf("clearCache:local-1", "saveLocal"), eventLog)
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `cold start local session deduplicates back-to-back onAppForegrounded and records scan telemetry`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        LocalScanTelemetryStore.resetForTesting()
        try {
            val scanCount = java.util.concurrent.atomic.AtomicInteger(0)
            val serverRepo = FakeServerRepository(initialServers = listOf(localServer.copy(isActive = true)))
            val playbackController = FakePlaybackController()
            val localBridge = FakeLocalFolderBridge(
                onScanFolderWithMode = { _, mode, _ ->
                    scanCount.incrementAndGet()
                    Result.success(
                        LocalFolderScanSummary(
                            songCount = 10,
                            albumCount = 2,
                            artistCount = 2,
                            changed = false,
                            mode = mode,
                            durationMs = 17L,
                            parsedFiles = 0,
                            skippedFiles = 10,
                            removedFiles = 0,
                        ),
                    )
                },
            )
            val libraryRepo = FakeLibraryRepository()
            val coordinator = ServerSessionCoordinator(
                disconnectAllConnections = serverRepo::disconnectAllConnections,
                stopLocalWatching = localBridge::stopWatching,
                currentPlaybackServerId = { playbackController.playbackState.value.currentSong?.serverId },
                stopAndClearPlaybackQueue = playbackController::stopAndClearQueue,
            )
            val browseVm = LibraryBrowseViewModel(
                serverRepository = serverRepo,
                libraryRepository = libraryRepo,
                playbackPersistenceRepository = FakePlaybackPersistenceRepository(),
                playbackController = playbackController,
                localFolderLibraryManager = localBridge,
                sessionCoordinator = coordinator,
                scopeOverride = vmScope,
            )

            // Wait for cold-start activateLocalFolderSession scan to run
            withTimeout(2_000L) {
                while (scanCount.get() < 1) delay(10L)
            }
            // Immediate ON_RESUME within < 3_000 ms must be deduplicated
            browseVm.onAppForegrounded()
            delay(100L)
            assertEquals(1, scanCount.get())

            // Telemetry store must reflect the completed incremental scan
            val telemetry = LocalScanTelemetryStore.snapshot()
            assertEquals("incremental", telemetry.mode)
            assertEquals(17L, telemetry.durationMs)
            assertEquals(0, telemetry.parsedFiles)
            assertEquals(10, telemetry.skippedFiles)
            assertEquals(0, telemetry.removedFiles)

            // Explicit manual full rescan bypasses dedupe window
            browseVm.rescanActiveLocalFolder(LocalScanMode.FULL)
            withTimeout(2_000L) {
                while (scanCount.get() < 2) delay(10L)
            }
            assertEquals("full", LocalScanTelemetryStore.snapshot().mode)
        } finally {
            LocalScanTelemetryStore.resetForTesting()
            vmScope.cancel()
        }
    }

    @Test
    fun `UiSettingsViewModel exposes narrow slices and persists UI and playback mutations`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tempFile = File.createTempFile("ui_settings_vm_test", ".preferences_pb")
        tempFile.delete()
        try {
            val dataStore = PreferenceDataStoreFactory.create(
                scope = vmScope,
                produceFile = { tempFile },
            )
            val uiPrefsRepo = AppUiPreferencesRepository(dataStore = dataStore, context = null)
            val playbackSettingsRepo = FakePlaybackSettingsRepository()
            val settingsVm = UiSettingsViewModel(
                uiPreferencesRepository = uiPrefsRepo,
                playbackSettingsRepository = playbackSettingsRepo,
                scopeOverride = vmScope,
            )

            settingsVm.setThemeMode(AmThemeMode.OLED_BLACK)
            settingsVm.setCustomFont("/tmp/myfont.ttf", "MyFont")
            settingsVm.toggleLibraryCategory(LibraryCategoryKey.GENRES)
            settingsVm.recordRecentSearch("Radiohead")
            settingsVm.updateCrossfadeDurationSec(6)
            playbackSettingsRepo.updateOfflineMode(true)

            withTimeout(3_000L) {
                assertEquals(AmThemeMode.OLED_BLACK, settingsVm.themeMode.first { it == AmThemeMode.OLED_BLACK })
                assertEquals("/tmp/myfont.ttf", settingsVm.customFontPath.first { it == "/tmp/myfont.ttf" })
                assertTrue(LibraryCategoryKey.GENRES in settingsVm.hiddenLibraryCategories.first { it.isNotEmpty() })
                assertEquals(listOf("Radiohead"), settingsVm.recentSearches.first { it.isNotEmpty() })
                assertEquals(6, settingsVm.playbackSettings.first { it.crossfadeDurationSec == 6 }.crossfadeDurationSec)
                assertTrue(settingsVm.offlineMode.first { it })
            }
        } finally {
            vmScope.cancel()
            tempFile.delete()
        }
    }

    @Test
    fun `selectAlbumSortOrder routes release-year sorts to Room paging and syncs legacy AlbumListType`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val serverRepo = FakeServerRepository(initialServers = listOf(srvA))
            val playbackController = FakePlaybackController()
            val localBridge = FakeLocalFolderBridge()
            val libraryRepo = FakeLibraryRepository()
            val coordinator = ServerSessionCoordinator(
                disconnectAllConnections = serverRepo::disconnectAllConnections,
                stopLocalWatching = localBridge::stopWatching,
                currentPlaybackServerId = { playbackController.playbackState.value.currentSong?.serverId },
                stopAndClearPlaybackQueue = playbackController::stopAndClearQueue,
            )

            val browseVm = LibraryBrowseViewModel(
                serverRepository = serverRepo,
                libraryRepository = libraryRepo,
                playbackPersistenceRepository = FakePlaybackPersistenceRepository(),
                playbackController = playbackController,
                localFolderLibraryManager = localBridge,
                sessionCoordinator = coordinator,
                scopeOverride = vmScope,
            )

            assertEquals(LibraryAlbumSortOrder.RECENTLY_ADDED, browseVm.selectedAlbumSortOrder.value)
            assertEquals(AlbumListType.NEWEST, browseVm.selectedAlbumListType.value)

            val collectorJob = vmScope.launch {
                browseVm.pagedAlbums.collect {}
            }
            try {
                withTimeout(2_000L) {
                    while (libraryRepo.pagedAlbumRequests.none { it == "type:NEWEST" }) delay(10L)
                }

                browseVm.selectAlbumSortOrder(LibraryAlbumSortOrder.RELEASE_YEAR_DESC)
                assertEquals(LibraryAlbumSortOrder.RELEASE_YEAR_DESC, browseVm.selectedAlbumSortOrder.value)
                withTimeout(2_000L) {
                    while (libraryRepo.pagedAlbumRequests.none { it == "year:desc" }) delay(10L)
                }

                browseVm.selectAlbumSortOrder(LibraryAlbumSortOrder.RELEASE_YEAR_ASC)
                assertEquals(LibraryAlbumSortOrder.RELEASE_YEAR_ASC, browseVm.selectedAlbumSortOrder.value)
                withTimeout(2_000L) {
                    while (libraryRepo.pagedAlbumRequests.none { it == "year:asc" }) delay(10L)
                }

                browseVm.selectAlbumListType(AlbumListType.ALPHABETICAL_BY_NAME)
                assertEquals(LibraryAlbumSortOrder.ALPHABETICAL_BY_NAME, browseVm.selectedAlbumSortOrder.value)
                assertEquals(AlbumListType.ALPHABETICAL_BY_NAME, browseVm.selectedAlbumListType.value)
                withTimeout(2_000L) {
                    while (libraryRepo.pagedAlbumRequests.none { it == "type:ALPHABETICAL_BY_NAME" }) delay(10L)
                }
            } finally {
                collectorJob.cancel()
            }
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `nowPlayingPlaybackState suppresses positionMs and queue position flush ticks while playbackPositionMs tracks every tick`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val serverRepo = FakeServerRepository(initialServers = listOf(srvA))
            val song = Song(
                id = "song-tick",
                serverId = srvA.id,
                title = "Tick Track",
                displayArtist = "Artist A",
                albumId = "alb-tick",
                albumTitle = "Album Tick",
                durationMs = 240_000L,
            )
            val initialQueue = PlaybackQueueSnapshot(
                items = persistentListOf(PlaybackQueueItem("q1", song, QueueSection.CURRENT, originalIndex = 0)),
                currentIndex = 0,
                positionMs = 0L,
            )
            val playbackController = FakePlaybackController(
                initialState = PlaybackUiState(
                    currentSong = song,
                    isPlaying = true,
                    positionMs = 0L,
                    durationMs = 240_000L,
                    queueSnapshot = initialQueue,
                ),
            )
            val localBridge = FakeLocalFolderBridge()
            val coordinator = ServerSessionCoordinator(
                disconnectAllConnections = serverRepo::disconnectAllConnections,
                stopLocalWatching = localBridge::stopWatching,
                currentPlaybackServerId = { playbackController.playbackState.value.currentSong?.serverId },
                stopAndClearPlaybackQueue = playbackController::stopAndClearQueue,
            )

            val browseVm = LibraryBrowseViewModel(
                serverRepository = serverRepo,
                libraryRepository = FakeLibraryRepository(),
                playbackPersistenceRepository = FakePlaybackPersistenceRepository(),
                playbackController = playbackController,
                localFolderLibraryManager = localBridge,
                sessionCoordinator = coordinator,
                scopeOverride = vmScope,
            )

            val nowPlayingEmissions = AtomicInteger(0)
            val positionEmissions = AtomicInteger(0)
            val nowPlayingJob = vmScope.launch {
                browseVm.nowPlayingPlaybackState.collect { nowPlayingEmissions.incrementAndGet() }
            }
            val positionJob = vmScope.launch {
                browseVm.playbackPositionMs.collect { positionEmissions.incrementAndGet() }
            }
            try {
                withTimeout(2_000L) {
                    while (nowPlayingEmissions.get() < 1 || positionEmissions.get() < 1) delay(10L)
                }
                val baselineNowPlaying = nowPlayingEmissions.get()

                // Emit 8 positionMs ticks + queueSnapshot.positionMs flushes + sleepTimer ticks
                for (tick in 1..8) {
                    val posMs = tick * 250L
                    playbackController.updateState { prev ->
                        prev.copy(
                            positionMs = posMs,
                            queueSnapshot = prev.queueSnapshot.copy(positionMs = posMs),
                            sleepTimerState = SleepTimerState(
                                mode = SleepTimerMode.FIXED_DURATION,
                                remainingMs = 60_000L - posMs,
                                totalDurationMs = 60_000L,
                            ),
                        )
                    }
                    delay(10L)
                }

                withTimeout(2_000L) {
                    browseVm.playbackPositionMs.first { it == 2_000L }
                }
                delay(40L)

                assertEquals(
                    "Ticking positionMs / queueSnapshot.positionMs must NOT re-emit nowPlayingPlaybackState",
                    baselineNowPlaying,
                    nowPlayingEmissions.get(),
                )
                assertEquals(0L, browseVm.nowPlayingPlaybackState.value.positionMs)
                assertEquals(2_000L, browseVm.playbackPositionMs.value)

                // Structural playback change (pause) MUST emit on nowPlayingPlaybackState
                playbackController.updateState { it.copy(isPlaying = false) }
                withTimeout(2_000L) {
                    browseVm.nowPlayingPlaybackState.first { !it.isPlaying }
                }
                assertTrue(nowPlayingEmissions.get() > baselineNowPlaying)
            } finally {
                nowPlayingJob.cancel()
                positionJob.cancel()
            }
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `testing existing credentials with TOFU retries the test without saving or switching`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fingerprint = List(32) { "AA" }.joinToString(":")
            val testedDrafts = mutableListOf<ServerDraft>()
            val repository = FakeServerRepository(initialServers = listOf(srvA, srvB), onTestRemote = { draft ->
                testedDrafts += draft
                if (draft.pinnedCertSha256 == fingerprint) {
                    Result.success(Unit)
                } else {
                    Result.failure(SelfSignedCertException(fingerprint, "Test server", "Test CA", IllegalStateException()))
                }
            })
            val viewModel = ServerSessionViewModel(
                serverRepository = repository,
                libraryRepository = FakeLibraryRepository(),
                localFolderLibraryManager = FakeLocalFolderBridge(),
                sessionCoordinator = ServerSessionCoordinator({}, {}, { null }, {}),
                scopeOverride = vmScope,
            )
            withTimeout(3_000) { viewModel.servers.first { it.size == 2 } }
            val draft = ServerDraft(
                id = srvB.id,
                name = srvB.name,
                primaryUrl = srvB.primaryUrl,
                username = srvB.username,
                secret = "",
                fallbackUrls = listOf("https://first.example.com", "https://second.example.com"),
            )
            viewModel.testServerDraft(draft)
            val pending = withTimeout(3_000) { viewModel.formState.first { it.pendingTofuCert != null } }
            assertEquals(true, pending.pendingTofuCert?.testOnly)
            viewModel.confirmPendingTofuCert { error("A connection test must not save") }
            withTimeout(3_000) { viewModel.formState.first { it.connectionTestPassed } }

            assertEquals(listOf(draft, draft.copy(pinnedCertSha256 = fingerprint)), testedDrafts)
            assertEquals(0, repository.remoteSaveCalls.get())
            assertEquals(srvA.id, repository.activeServer.first()?.id)
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `sign out deletes the originally named server only after confirmation`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val repository = FakeServerRepository(listOf(srvA, srvB))
            val viewModel = ServerSessionViewModel(
                serverRepository = repository,
                libraryRepository = FakeLibraryRepository(),
                localFolderLibraryManager = FakeLocalFolderBridge(),
                sessionCoordinator = ServerSessionCoordinator({}, {}, { null }, {}),
                scopeOverride = vmScope,
            )
            withTimeout(3_000) { viewModel.servers.first { it.size == 2 }; viewModel.activeServer.first { it != null } }
            viewModel.signOutActiveServer()
            val cancelled = checkNotNull(viewModel.pendingRemoval.value)
            viewModel.dismissPendingRemoval()
            viewModel.confirmPendingRemoval(cancelled)
            assertEquals(listOf(srvA.id, srvB.id), repository.servers.first().map { it.id })

            viewModel.signOutActiveServer()
            val confirmed = checkNotNull(viewModel.pendingRemoval.value)
            assertEquals(srvA.name, confirmed.name)
            repository.setActiveServer(srvB.id)
            viewModel.confirmPendingRemoval(confirmed)
            val remaining = withTimeout(3_000) { viewModel.servers.first { it.size == 1 } }
            assertEquals(srvB.id, remaining.single().id)
        } finally {
            vmScope.cancel()
        }
    }

    // ---- Lightweight test doubles ----

    private class FakeServerRepository(
        initialServers: List<ServerConfig>,
        customActiveFlow: Flow<ServerConfig?>? = null,
        private val onSaveLocal: () -> Unit = {},
        private val onTestRemote: (ServerDraft) -> Result<Unit> = { Result.failure(UnsupportedOperationException()) },
    ) : ServerRepository {
        private val serversFlow = MutableStateFlow(initialServers.toImmutableList())
        private val activeFlow = MutableStateFlow(initialServers.firstOrNull { it.isActive })
        val disconnectCalls = AtomicInteger(0)
        val remoteSaveCalls = AtomicInteger(0)

        override val servers: Flow<ImmutableList<ServerConfig>> = serversFlow
        override val activeServer: Flow<ServerConfig?> = customActiveFlow ?: activeFlow

        override suspend fun testServerConnection(draft: ServerDraft): Result<Unit> = onTestRemote(draft)

        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> {
            remoteSaveCalls.incrementAndGet()
            return Result.failure(UnsupportedOperationException())
        }

        override suspend fun saveLocalFolderServer(
            name: String,
            folderUri: String,
            existingId: ServerId?,
        ): Result<ServerConfig> {
            onSaveLocal()
            val id = existingId ?: ServerId("local-new")
            val updated = ServerConfig(
                id = id,
                name = name,
                primaryUrl = folderUri,
                username = "local",
                authMode = AuthMode.SUBSONIC_TOKEN_SALT,
                isActive = true,
                kind = ServerKind.LOCAL_FOLDER,
            )
            serversFlow.update { list ->
                (list.filterNot { it.id == id }.map { it.copy(isActive = false) } + updated).toImmutableList()
            }
            activeFlow.value = updated
            return Result.success(updated)
        }

        override suspend fun setActiveServer(serverId: ServerId) {
            serversFlow.update { list -> list.map { it.copy(isActive = it.id == serverId) }.toImmutableList() }
            activeFlow.value = serversFlow.value.firstOrNull { it.id == serverId }
        }

        override suspend fun deleteServer(serverId: ServerId) {
            val remaining = serversFlow.value.filterNot { it.id == serverId }
            val normalized = if (remaining.isNotEmpty() && remaining.none { it.isActive }) {
                remaining.mapIndexed { idx, s -> s.copy(isActive = idx == 0) }
            } else {
                remaining
            }
            serversFlow.value = normalized.toImmutableList()
            activeFlow.value = normalized.firstOrNull { it.isActive }
        }

        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
        override fun disconnectAllConnections() {
            disconnectCalls.incrementAndGet()
        }
    }

    private class FakeLibraryRepository(
        private val cachedAlbumDetails: Map<Pair<ServerId, String>, AlbumWithSongs> = emptyMap(),
        private val starredSongsByServer: Map<ServerId, ImmutableList<Song>> = emptyMap(),
        private val onRefreshAlbumDetail: suspend (ServerId, String) -> Result<AlbumWithSongs> = { _, _ ->
            Result.failure(UnsupportedOperationException())
        },
        private val callDelayMs: Long = 0L,
    ) : LibraryRepository {
        val pagedAlbumRequests = java.util.concurrent.CopyOnWriteArrayList<String>()
        private val inFlightCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val maxConcurrentCalls = java.util.concurrent.atomic.AtomicInteger(0)

        override suspend fun loadHomeAlbumsIfStale(
            serverId: ServerId,
            type: AlbumListType,
            musicFolderId: String?,
            limit: Int,
            force: Boolean,
        ): Result<ImmutableList<Album>> {
            val active = inFlightCalls.incrementAndGet()
            maxConcurrentCalls.updateAndGet { prev -> maxOf(prev, active) }
            return try {
                if (callDelayMs > 0L) kotlinx.coroutines.delay(callDelayMs)
                Result.success(
                    persistentListOf(
                        Album(
                            id = "${serverId.value}-${type.name}-1",
                            serverId = serverId,
                            title = "Album ${type.name}",
                            displayArtist = "Artist",
                        ),
                    ),
                )
            } finally {
                inFlightCalls.decrementAndGet()
            }
        }

        override fun pagedAlbums(serverId: ServerId, type: AlbumListType, genre: String?, musicFolderId: String?): Flow<PagingData<Album>> {
            pagedAlbumRequests += "type:${type.name}"
            return flowOf(PagingData.empty())
        }
        override fun pagedAlbumsByReleaseYear(serverId: ServerId, descending: Boolean, musicFolderId: String?): Flow<PagingData<Album>> {
            pagedAlbumRequests += if (descending) "year:desc" else "year:asc"
            return flowOf(PagingData.empty())
        }
        override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> =
            flowOf(cachedAlbumDetails[serverId to albumId])
        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> =
            onRefreshAlbumDetail(serverId, albumId)
        override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> = flowOf(persistentListOf())
        override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> = flowOf(null)
        override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> =
            Result.failure(UnsupportedOperationException())
        override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> = flowOf(persistentListOf())
        override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observePlaylistDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> = flowOf(null)
        override suspend fun refreshPlaylistDetail(serverId: ServerId, playlistId: String): Result<PlaylistWithSongs> =
            Result.failure(UnsupportedOperationException())
        override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> = flowOf(persistentListOf())
        override suspend fun refreshGenres(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observeStarred(serverId: ServerId): Flow<StarredItems> =
            flowOf(StarredItems(songs = starredSongsByServer[serverId] ?: persistentListOf()))
        override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> = flowOf(persistentListOf())
        override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> =
            flowOf(SearchUiResult(query = "", source = SearchSource.OFFLINE_FTS))
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(
            serverId: ServerId,
            songs: List<Song>,
            albums: List<Album>,
            artists: List<Artist>,
            genres: List<Genre>,
            playlists: List<PlaylistWithSongs>,
        ) = Unit
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> =
            persistentListOf()
    }

    private class FakePlaybackPersistenceRepository : PlaybackPersistenceRepository {
        override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
        override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
        override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
        override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
        override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> =
            flowOf(persistentListOf())
        override suspend fun setSongStarredLocal(serverId: ServerId, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
    }

    private class FakePlaybackController(
        initialState: PlaybackUiState = PlaybackUiState(),
    ) : PlaybackController {
        private val _state = MutableStateFlow(initialState)
        override val playbackState: StateFlow<PlaybackUiState> = _state
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())

        val stopAndClearCalls = AtomicInteger(0)
        val playAlbumCalls = AtomicInteger(0)
        val playSongsCalls = AtomicInteger(0)

        fun updateState(transform: (PlaybackUiState) -> PlaybackUiState) {
            _state.update(transform)
        }

        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun playSongs(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean) {
            playSongsCalls.incrementAndGet()
        }
        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) {
            playAlbumCalls.incrementAndGet()
        }
        override fun playNext(song: Song) = Unit
        override fun playNext(songs: List<Song>) = Unit
        override fun playLater(song: Song) = Unit
        override fun playLater(songs: List<Song>) = Unit
        override fun removeQueueItem(queueItemId: String) = Unit
        override fun moveQueueItem(fromIndex: Int, toIndex: Int) = Unit
        override fun skipToQueueIndex(index: Int) = Unit
        override fun togglePlayPause() = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun stopAndClearQueue() {
            stopAndClearCalls.incrementAndGet()
            _state.value = PlaybackUiState()
        }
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
        override fun setEqEnabled(enabled: Boolean) = Unit
        override fun selectEqPreset(preset: EqPreset) = Unit
        override fun setEqBandLevel(bandIndex: Int, levelMb: Int) = Unit
        override fun createSystemEqualizerIntent(): Intent = Intent()
        override fun setOfflineMode(enabled: Boolean) = Unit
        override fun observeDownloads(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> = flowOf(persistentListOf())
        override fun observeDownloadedSongIds(serverId: ServerId): Flow<Set<String>> = flowOf(emptySet())
        override fun downloadSong(song: Song, quality: OfflineDownloadQuality?) = Unit
        override fun downloadAlbum(album: Album, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun downloadPlaylist(playlist: Playlist, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun pauseDownload(serverId: ServerId, songId: String) = Unit
        override fun resumeDownload(serverId: ServerId, songId: String) = Unit
        override fun retryDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteAllDownloads(serverId: ServerId) = Unit
        override fun getStreamCacheUsedBytes(): Long = 0L
        override fun getOfflineDownloadsUsedBytes(): Long = 0L
        override fun clearStreamCache() = Unit
        override fun updateStreamCacheQuotaMb(limitMb: Int) = Unit
        override fun triggerOfflineSync() = Unit
        override fun setStatusBarLyricsEnabled(enabled: Boolean) = Unit
        override fun updateLiveLyricLine(text: String?) = Unit
    }

    private class FakeLocalFolderBridge(
        private val onClearCache: (ServerId) -> Unit = {},
        private val onScanFolder: suspend (ServerConfig, Boolean) -> Result<LocalFolderScanSummary> = { _, _ ->
            Result.success(LocalFolderScanSummary(0, 0, 0, changed = false))
        },
        private val onScanFolderWithMode: (suspend (ServerConfig, LocalScanMode, Boolean) -> Result<LocalFolderScanSummary>)? = null,
    ) : LocalFolderSessionBridge {
        override fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>> = flowOf(emptyList())
        override suspend fun scanFolder(server: ServerConfig, force: Boolean): Result<LocalFolderScanSummary> =
            onScanFolderWithMode?.invoke(server, if (force) LocalScanMode.FULL else LocalScanMode.INCREMENTAL, force)
                ?: onScanFolder(server, force)
        override suspend fun scanFolder(server: ServerConfig, mode: LocalScanMode, force: Boolean): Result<LocalFolderScanSummary> =
            onScanFolderWithMode?.invoke(server, mode, force) ?: onScanFolder(server, force)
        override fun startWatching(server: ServerConfig, onLibraryUpdated: suspend (LocalFolderScanSummary) -> Unit) = Unit
        override fun stopWatching() = Unit
        override fun clearServerCache(serverId: ServerId) = onClearCache(serverId)
        override fun releasePersistableReadPermission(folderUriOrManifest: String) = Unit
        override fun releaseSingleFolderPermission(folderUri: String) = Unit
    }

    private class FakePlaybackSettingsRepository : PlaybackSettingsRepository {
        private val _settings = MutableStateFlow(PlaybackSettings())
        override val settings: Flow<PlaybackSettings> = _settings

        override suspend fun updateWifiProfile(profile: TranscodeProfile) = _settings.update { it.copy(wifiProfile = profile) }
        override suspend fun updateCellularProfile(profile: TranscodeProfile) = _settings.update { it.copy(cellularProfile = profile) }
        override suspend fun updateReplayGainMode(mode: ReplayGainMode) = _settings.update { it.copy(replayGainMode = mode) }
        override suspend fun updateReplayGainPreAmpDb(preAmpDb: Double) = _settings.update { it.copy(replayGainPreAmpDb = preAmpDb) }
        override suspend fun updateCrossfadeDurationSec(seconds: Int) = _settings.update { it.copy(crossfadeDurationSec = seconds) }
        override suspend fun updateCacheSizeLimitMb(limitMb: Int) = _settings.update { it.copy(cacheSizeLimitMb = limitMb) }
        override suspend fun updateOfflineMode(enabled: Boolean) = _settings.update { it.copy(offlineMode = enabled) }
        override suspend fun updateWifiOnlyDownloads(wifiOnly: Boolean) = _settings.update { it.copy(wifiOnlyDownloads = wifiOnly) }
        override suspend fun updateOfflineDownloadQuality(quality: OfflineDownloadQuality) =
            _settings.update { it.copy(offlineDownloadQuality = quality) }
        override suspend fun updatePlaybackSpeed(speed: Float) = _settings.update { it.copy(playbackSpeed = speed) }
        override suspend fun updateLockPitch(lockPitch: Boolean) = _settings.update { it.copy(lockPitch = lockPitch) }
        override suspend fun updateStatusBarLyricsEnabled(enabled: Boolean) =
            _settings.update { it.copy(statusBarLyricsEnabled = enabled) }
        override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) = _settings.update(transform)
    }
}
