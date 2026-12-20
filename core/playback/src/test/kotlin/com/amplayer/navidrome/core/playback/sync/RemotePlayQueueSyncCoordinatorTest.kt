package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginArtistDetail
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginRemotePlayQueue
import com.amplayer.navidrome.core.source.PluginSavePlayQueueRequest
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import com.amplayer.navidrome.core.subsonic.model.SubsonicPlayQueue
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemotePlayQueueSyncCoordinatorTest {

    private val subsonicServerId = ServerId("srv-navidrome")
    private val localServerId = ServerId("local:folder1")
    private val pluginCapableId = ServerId.forPlugin("cloud_plugin")
    private val pluginUnsupportedId = ServerId.forPlugin("basic_plugin")

    private fun song(id: String, serverId: ServerId = subsonicServerId, isPodcast: Boolean = false): Song = Song(
        id = if (isPodcast && !id.startsWith("ep_")) "ep_$id" else id,
        serverId = serverId,
        title = "Song $id",
        displayArtist = "Artist",
        durationMs = 200_000L,
    )

    private fun snapshotOf(
        songs: List<Song>,
        currentIndex: Int = if (songs.isEmpty()) -1 else 0,
        positionMs: Long = 0L,
        sourceContext: QueueSourceContext? = null,
    ): PlaybackQueueSnapshot = PlaybackQueueSnapshot(
        items = songs.mapIndexed { idx, s ->
            PlaybackQueueItem(
                queueItemId = "q_$idx",
                song = s,
                section = if (idx == currentIndex) QueueSection.CURRENT else QueueSection.CONTINUATION,
                originalIndex = idx,
            )
        }.toImmutableList(),
        currentIndex = currentIndex,
        positionMs = positionMs,
        sourceContext = sourceContext,
    )

    @Test
    fun `sliceBoundedSyncWindow caps 350 tracks to 200 and remaps currentIndex accurately`() {
        val songs = (0 until 350).map { song("s_$it") }

        val midWindow = RemotePlayQueueSyncPolicy.sliceBoundedSyncWindow(songs, currentIndex = 120, maxItems = 200)
        assertEquals(200, midWindow.songs.size)
        assertEquals(40, midWindow.currentIndex)
        assertEquals("s_120", midWindow.currentSongId)
        assertEquals("s_120", midWindow.songs[midWindow.currentIndex].id)
        assertEquals("s_80", midWindow.songs.first().id)
        assertEquals("s_279", midWindow.songs.last().id)

        val tailWindow = RemotePlayQueueSyncPolicy.sliceBoundedSyncWindow(songs, currentIndex = 340, maxItems = 200)
        assertEquals(200, tailWindow.songs.size)
        assertEquals(190, tailWindow.currentIndex)
        assertEquals("s_340", tailWindow.currentSongId)
        assertEquals("s_150", tailWindow.songs.first().id)
        assertEquals("s_349", tailWindow.songs.last().id)
    }

    @Test
    fun `inbound conflict rules enforce prompt vs autoResumeOnPause, self-echo skip, and never interrupt playing`() = runTest {
        val fakeApi = FakePlayQueueSubsonicClient()
        val fakePersistence = FakePlaybackPersistenceRepository()
        val adopted = mutableListOf<Pair<RemotePlayQueuePrompt, Boolean>>()
        var isPlaying = false
        var nowMs = 10_000L

        val remoteSongs = persistentListOf(song("r1"), song("r2"))
        fakeApi.remoteQueue = SubsonicPlayQueue(
            entries = remoteSongs,
            currentSongId = "r2",
            currentIndex = 1,
            positionMs = 42_000L,
            changedEpochMs = 5_000L,
            changedBy = "Feishin",
        )

        val coordinator = RemotePlayQueueSyncCoordinator(
            ioScope = backgroundScope,
            subsonicApiClient = fakeApi,
            sourceRegistry = null,
            persistenceRepository = fakePersistence,
            serverConfigProvider = { serverConfig(subsonicServerId, indexBasedQueue = false) },
            capabilitiesProvider = { SourceCapabilities.SUBSONIC_DEFAULT },
            isOfflineModeProvider = { false },
            hasNetworkProvider = { true },
            isLocalPlayingProvider = { isPlaying },
            currentSnapshotProvider = { snapshotOf(emptyList()) },
            currentPositionMsProvider = { 0L },
            activeServerIdProvider = { subsonicServerId },
            localQueueUpdatedAtProvider = { 3_000L },
            onAdoptRemoteQueue = { prompt, autoPlay -> adopted.add(prompt to autoPlay) },
            clockMs = { nowMs },
        )

        // 1. Playing locally -> NEVER interrupt, ignore completely
        isPlaying = true
        val whilePlaying = coordinator.checkRemotePlayQueue(subsonicServerId, autoResumeOnPause = true)
        assertEquals(RemoteQueueDecision.Ignore(RemoteQueueIgnoreReason.LOCAL_PLAYING), whilePlaying)
        assertNull(coordinator.remotePlayQueuePrompt.value)
        assertTrue(adopted.isEmpty())

        // 2. Self-echo from WeiloX (case-insensitive) -> ignored automatically
        isPlaying = false
        fakeApi.remoteQueue = fakeApi.remoteQueue!!.copy(changedBy = "wEiLoX")
        val selfEcho = coordinator.checkRemotePlayQueue(subsonicServerId, autoResumeOnPause = false)
        assertEquals(RemoteQueueDecision.Ignore(RemoteQueueIgnoreReason.SELF_ECHO), selfEcho)
        assertNull(coordinator.remotePlayQueuePrompt.value)

        // 3. Manual pull still surfaces WeiloX queue as prompt
        val manualPrompt = coordinator.pullRemotePlayQueueNow(subsonicServerId)
        assertNotNull(manualPrompt)
        assertEquals("wEiLoX", coordinator.remotePlayQueuePrompt.value?.changedBy)
        coordinator.dismissRemotePlayQueuePrompt()
        assertNull(coordinator.remotePlayQueuePrompt.value)

        // 4. Newer queue from Feishin with autoResumeOnPause = false -> emits prompt
        fakeApi.remoteQueue = fakeApi.remoteQueue!!.copy(changedBy = "Feishin", changedEpochMs = 6_000L)
        val promptDecision = coordinator.checkRemotePlayQueue(subsonicServerId, autoResumeOnPause = false)
        assertTrue(promptDecision is RemoteQueueDecision.ShowPrompt)
        val emitted = coordinator.remotePlayQueuePrompt.value
        assertNotNull(emitted)
        assertEquals("Feishin", emitted!!.changedBy)
        assertEquals(2, emitted.trackCount)
        assertEquals(1, emitted.currentIndex)
        assertEquals(42_000L, emitted.positionMs)
        assertTrue(adopted.isEmpty())

        // Dismiss prevents re-prompting for the exact same remote signature
        coordinator.dismissRemotePlayQueuePrompt()
        assertNull(coordinator.remotePlayQueuePrompt.value)
        val repeatCheck = coordinator.checkRemotePlayQueue(subsonicServerId, autoResumeOnPause = false)
        assertEquals(RemoteQueueDecision.Ignore(RemoteQueueIgnoreReason.ALREADY_HANDLED), repeatCheck)

        // 5. Newer queue with autoResumeOnPause = true -> auto-adopts paused & hydrates Room stubs
        fakeApi.remoteQueue = fakeApi.remoteQueue!!.copy(changedEpochMs = 8_000L, positionMs = 55_000L)
        val autoDecision = coordinator.checkRemotePlayQueue(subsonicServerId, autoResumeOnPause = true)
        assertTrue(autoDecision is RemoteQueueDecision.AutoAdopt)
        assertEquals(1, adopted.size)
        assertEquals(false, adopted.single().second) // paused!
        assertEquals(listOf("r1", "r2"), fakePersistence.stubbedSongs.map { it.id })
    }

    @Test
    fun `outbound save debounces rapid mutations, prefers indexBasedQueue v1 when supported, and stops heartbeat on pause`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeApi = FakePlayQueueSubsonicClient()
        val fakePersistence = FakePlaybackPersistenceRepository()
        var isPlaying = false
        var posMs = 10_000L
        val localSongs = listOf(song("a"), song("b"), song("a"))
        var snapshot = snapshotOf(localSongs, currentIndex = 2, positionMs = posMs)

        val coordinator = RemotePlayQueueSyncCoordinator(
            ioScope = kotlinx.coroutines.CoroutineScope(dispatcher),
            subsonicApiClient = fakeApi,
            sourceRegistry = null,
            persistenceRepository = fakePersistence,
            serverConfigProvider = { serverConfig(subsonicServerId, indexBasedQueue = true) },
            capabilitiesProvider = { SourceCapabilities.SUBSONIC_DEFAULT },
            isOfflineModeProvider = { false },
            hasNetworkProvider = { true },
            isLocalPlayingProvider = { isPlaying },
            currentSnapshotProvider = { snapshot },
            currentPositionMsProvider = { posMs },
            activeServerIdProvider = { subsonicServerId },
            onAdoptRemoteQueue = { _, _ -> },
            clockMs = { testScheduler.currentTime + 100_000L },
            debounceMs = 2_000L,
            minSaveIntervalMs = 5_000L,
            heartbeatIntervalMs = 45_000L,
        )

        // Rapid mutations coalesce into 1 savePlayQueueByIndex call
        coordinator.onLocalQueueMutated(subsonicServerId)
        advanceTimeBy(1_000L)
        coordinator.onLocalQueueMutated(subsonicServerId)
        advanceTimeBy(2_500L)
        runCurrent()

        assertEquals(0, fakeApi.savePlayQueueCalls.size)
        assertEquals(1, fakeApi.savePlayQueueByIndexCalls.size)
        val firstSave = fakeApi.savePlayQueueByIndexCalls.single()
        assertEquals(listOf("a", "b", "a"), firstSave.songIds)
        assertEquals(2, firstSave.currentIndex)
        assertEquals(10_000L, firstSave.positionMs)

        // Start playback -> heartbeat active and pushes at 45s
        isPlaying = true
        coordinator.onPlaybackStateChanged(true)
        runCurrent()
        assertTrue(coordinator.hasActiveHeartbeatForTesting())

        posMs = 55_000L
        advanceTimeBy(45_000L)
        runCurrent()
        assertEquals(2, fakeApi.savePlayQueueByIndexCalls.size)
        assertEquals(55_000L, fakeApi.savePlayQueueByIndexCalls.last().positionMs)

        // Pause -> cancels heartbeat (zero timers when paused!) and flushes immediately
        isPlaying = false
        posMs = 62_000L
        coordinator.onPlaybackStateChanged(false)
        runCurrent()
        assertFalse(coordinator.hasActiveHeartbeatForTesting())
        assertEquals(3, fakeApi.savePlayQueueByIndexCalls.size)
        assertEquals(62_000L, fakeApi.savePlayQueueByIndexCalls.last().positionMs)

        // Advancing long time while paused triggers 0 extra saves
        advanceTimeBy(180_000L)
        runCurrent()
        assertEquals(3, fakeApi.savePlayQueueByIndexCalls.size)
    }

    @Test
    fun `skips local folders, podcasts, offline mode, and unsupported plugins while supporting capable plugins without Room hydration`() = runTest {
        val fakeApi = FakePlayQueueSubsonicClient()
        val fakePersistence = FakePlaybackPersistenceRepository()
        val adopted = mutableListOf<RemotePlayQueuePrompt>()

        val pluginSavedRequests = mutableListOf<PluginSavePlayQueueRequest>()
        val capablePluginSource = FakePluginSource(
            serverId = pluginCapableId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsRemotePlayQueue = true),
            remoteQueue = PluginRemotePlayQueue(
                entries = persistentListOf(song("p1", serverId = pluginCapableId)),
                currentIndex = 0,
                currentSongId = "p1",
                positionMs = 18_000L,
                changedEpochMs = 60_000L,
                changedBy = "WebPlayer",
            ),
            onSave = { req -> pluginSavedRequests.add(req); true },
        )
        val unsupportedPluginSource = FakePluginSource(
            serverId = pluginUnsupportedId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsRemotePlayQueue = false),
        )
        val registry = object : SourceRegistry {
            override val sources = MutableStateFlow(persistentListOf<MusicSource>(capablePluginSource, unsupportedPluginSource))
            override fun getSource(serverId: ServerId): MusicSource? = when (serverId) {
                pluginCapableId -> capablePluginSource
                pluginUnsupportedId -> unsupportedPluginSource
                else -> null
            }
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }

        var offline = false
        var activeServer = localServerId
        var currentSnapshot = snapshotOf(listOf(song("l1", serverId = localServerId)))

        val coordinator = RemotePlayQueueSyncCoordinator(
            ioScope = backgroundScope,
            subsonicApiClient = fakeApi,
            sourceRegistry = registry,
            persistenceRepository = fakePersistence,
            serverConfigProvider = { serverConfig(subsonicServerId, indexBasedQueue = false) },
            capabilitiesProvider = { registry.capabilitiesFor(it) },
            isOfflineModeProvider = { offline },
            hasNetworkProvider = { true },
            isLocalPlayingProvider = { false },
            currentSnapshotProvider = { currentSnapshot },
            currentPositionMsProvider = { 5_000L },
            activeServerIdProvider = { activeServer },
            localQueueUpdatedAtProvider = { 1_000L },
            onAdoptRemoteQueue = { prompt, _ -> adopted.add(prompt) },
            clockMs = { 50_000L },
        )

        // Local folder skipped
        assertFalse(coordinator.pushOutboundNow(localServerId, forceBypassThrottle = true))

        // Podcast episode skipped
        activeServer = subsonicServerId
        currentSnapshot = snapshotOf(
            listOf(song("ep_101", serverId = subsonicServerId, isPodcast = true)),
            sourceContext = QueueSourceContext("Show", QueueSourceType.PODCAST, "pod1"),
        )
        assertFalse(coordinator.pushOutboundNow(subsonicServerId, forceBypassThrottle = true))
        assertTrue(fakeApi.savePlayQueueCalls.isEmpty())

        // Offline mode skipped
        offline = true
        currentSnapshot = snapshotOf(listOf(song("s1", serverId = subsonicServerId)))
        assertFalse(coordinator.pushOutboundNow(subsonicServerId, forceBypassThrottle = true))
        offline = false

        // Unsupported plugin skipped
        activeServer = pluginUnsupportedId
        currentSnapshot = snapshotOf(listOf(song("u1", serverId = pluginUnsupportedId)))
        assertFalse(coordinator.pushOutboundNow(pluginUnsupportedId, forceBypassThrottle = true))

        // Capable plugin saves via SourceRegistry.savePlayQueue and adopts via SourceRegistry.getPlayQueue without Room writes
        activeServer = pluginCapableId
        currentSnapshot = snapshotOf(listOf(song("p1", serverId = pluginCapableId)))
        assertTrue(coordinator.pushOutboundNow(pluginCapableId, forceBypassThrottle = true))
        assertEquals(1, pluginSavedRequests.size)
        assertEquals(listOf("p1"), pluginSavedRequests.single().songs.map { it.id })

        val pluginCheck = coordinator.checkRemotePlayQueue(pluginCapableId, autoResumeOnPause = true)
        assertTrue(pluginCheck is RemoteQueueDecision.AutoAdopt)
        assertEquals(1, adopted.size)
        assertEquals(pluginCapableId, adopted.single().serverId)
        assertTrue("Plugin songs must never be written to Room catalog", fakePersistence.stubbedSongs.isEmpty())
    }

    @Test
    fun `duplicate track queue A-B-A at index 2 saves and restores exact second occurrence with indexBasedQueue v1`() = runTest {
        val fakeApi = FakePlayQueueSubsonicClient()
        val fakePersistence = FakePlaybackPersistenceRepository()
        val adopted = mutableListOf<Pair<RemotePlayQueuePrompt, Boolean>>()
        val duplicateQueue = persistentListOf(song("a"), song("b"), song("a"))
        val snapshot = snapshotOf(duplicateQueue, currentIndex = 2, positionMs = 12_000L)

        val coordinator = RemotePlayQueueSyncCoordinator(
            ioScope = backgroundScope,
            subsonicApiClient = fakeApi,
            sourceRegistry = null,
            persistenceRepository = fakePersistence,
            serverConfigProvider = { serverConfig(subsonicServerId, indexBasedQueue = true) },
            capabilitiesProvider = { SourceCapabilities.SUBSONIC_DEFAULT },
            isOfflineModeProvider = { false },
            hasNetworkProvider = { true },
            isLocalPlayingProvider = { false },
            currentSnapshotProvider = { snapshot },
            currentPositionMsProvider = { 12_000L },
            activeServerIdProvider = { subsonicServerId },
            localQueueUpdatedAtProvider = { 1_000L },
            onAdoptRemoteQueue = { prompt, autoPlay -> adopted.add(prompt to autoPlay) },
            clockMs = { 50_000L },
        )

        assertTrue(RemotePlayQueueSyncPolicy.supportsIndexBasedQueue(serverConfig(subsonicServerId, indexBasedQueue = true).capabilities))
        assertTrue(coordinator.pushOutboundNow(subsonicServerId, forceBypassThrottle = true, exactPosition = true))
        assertEquals(0, fakeApi.savePlayQueueCalls.size)
        assertEquals(1, fakeApi.savePlayQueueByIndexCalls.size)
        val saved = fakeApi.savePlayQueueByIndexCalls.single()
        assertEquals(listOf("a", "b", "a"), saved.songIds)
        assertEquals(2, saved.currentIndex)
        assertEquals(12_000L, saved.positionMs)

        // Simulate Navidrome returning the saved index-based queue for another client (or manual pull)
        fakeApi.remoteQueueByIndex = SubsonicPlayQueue(
            entries = duplicateQueue,
            currentSongId = null,
            currentIndex = saved.currentIndex,
            positionMs = saved.positionMs ?: 0L,
            changedEpochMs = 60_000L,
            changedBy = "NavidromeWeb",
        )
        // Legacy endpoint would only know songId="a" and lose duplicate index
        fakeApi.remoteQueue = SubsonicPlayQueue(
            entries = duplicateQueue,
            currentSongId = "a",
            currentIndex = null,
            positionMs = saved.positionMs ?: 0L,
            changedEpochMs = 60_000L,
            changedBy = "NavidromeWeb",
        )

        val decision = coordinator.checkRemotePlayQueue(subsonicServerId, autoResumeOnPause = true)
        assertTrue(decision is RemoteQueueDecision.AutoAdopt)
        assertEquals(1, fakeApi.getPlayQueueByIndexCalls)
        assertEquals(0, fakeApi.getPlayQueueCalls)
        val restored = adopted.single().first
        assertEquals(2, restored.currentIndex)
        assertEquals("a", restored.currentSongId)
        assertEquals(12_000L, restored.positionMs)
        assertEquals(false, adopted.single().second)
    }

    @Test
    fun `falls back to legacy getPlayQueue and savePlayQueue when indexBasedQueue extension is absent`() = runTest {
        val fakeApi = FakePlayQueueSubsonicClient()
        val fakePersistence = FakePlaybackPersistenceRepository()
        val queue = persistentListOf(song("a"), song("b"), song("a"))
        val snapshot = snapshotOf(queue, currentIndex = 2, positionMs = 12_000L)

        // Even if a server advertises an unrelated extension, indexBasedQueue must be strictly required
        val legacyServerConfig = ServerConfig(
            id = subsonicServerId,
            name = "Legacy Server",
            primaryUrl = "https://legacy.example.com",
            username = "listener",
            capabilities = OpenSubsonicCapabilities(
                isOpenSubsonic = true,
                supportedExtensions = persistentMapOf("playQueueByIndex" to persistentListOf(1)),
            ),
        )
        assertFalse(RemotePlayQueueSyncPolicy.supportsIndexBasedQueue(legacyServerConfig.capabilities))
        assertFalse(RemotePlayQueueSyncPolicy.supportsPlayQueueByIndex(legacyServerConfig.capabilities))

        fakeApi.remoteQueue = SubsonicPlayQueue(
            entries = queue,
            currentSongId = "a",
            currentIndex = null,
            positionMs = 12_000L,
            changedEpochMs = 80_000L,
            changedBy = "Feishin",
        )

        val coordinator = RemotePlayQueueSyncCoordinator(
            ioScope = backgroundScope,
            subsonicApiClient = fakeApi,
            sourceRegistry = null,
            persistenceRepository = fakePersistence,
            serverConfigProvider = { legacyServerConfig },
            capabilitiesProvider = { SourceCapabilities.SUBSONIC_DEFAULT },
            isOfflineModeProvider = { false },
            hasNetworkProvider = { true },
            isLocalPlayingProvider = { false },
            currentSnapshotProvider = { snapshot },
            currentPositionMsProvider = { 12_000L },
            activeServerIdProvider = { subsonicServerId },
            localQueueUpdatedAtProvider = { 1_000L },
            onAdoptRemoteQueue = { _, _ -> },
            clockMs = { 50_000L },
        )

        assertTrue(coordinator.pushOutboundNow(subsonicServerId, forceBypassThrottle = true, exactPosition = true))
        assertEquals(1, fakeApi.savePlayQueueCalls.size)
        assertEquals(0, fakeApi.savePlayQueueByIndexCalls.size)
        assertEquals("a", fakeApi.savePlayQueueCalls.single().currentSongId)
        assertEquals(12_000L, fakeApi.savePlayQueueCalls.single().positionMs)

        val decision = coordinator.checkRemotePlayQueue(subsonicServerId, autoResumeOnPause = false)
        assertTrue(decision is RemoteQueueDecision.ShowPrompt)
        assertEquals(1, fakeApi.getPlayQueueCalls)
        assertEquals(0, fakeApi.getPlayQueueByIndexCalls)
        assertEquals(0, (decision as RemoteQueueDecision.ShowPrompt).prompt.currentIndex)
        assertEquals(12_000L, decision.prompt.positionMs)
    }

    private fun serverConfig(id: ServerId, indexBasedQueue: Boolean): ServerConfig = ServerConfig(
        id = id,
        name = "Server",
        primaryUrl = "https://music.example.com",
        username = "listener",
        capabilities = OpenSubsonicCapabilities(
            isOpenSubsonic = true,
            supportedExtensions = if (indexBasedQueue) {
                persistentMapOf(RemotePlayQueueSyncPolicy.EXT_INDEX_BASED_QUEUE to persistentListOf(1))
            } else {
                persistentMapOf()
            },
        ),
    )

    private data class SaveByIdCall(val songIds: List<String>, val currentSongId: String?, val positionMs: Long?)
    private data class SaveByIndexCall(val songIds: List<String>, val currentIndex: Int?, val positionMs: Long?)

    private class FakePlayQueueSubsonicClient : SubsonicApiClient {
        var remoteQueue: SubsonicPlayQueue? = null
        var remoteQueueByIndex: SubsonicPlayQueue? = null
        var getPlayQueueCalls: Int = 0
        var getPlayQueueByIndexCalls: Int = 0
        val savePlayQueueCalls = mutableListOf<SaveByIdCall>()
        val savePlayQueueByIndexCalls = mutableListOf<SaveByIndexCall>()

        override suspend fun getPlayQueue(serverId: ServerId): SubsonicPlayQueue? {
            getPlayQueueCalls++
            return remoteQueue
        }
        override suspend fun getPlayQueueByIndex(serverId: ServerId): SubsonicPlayQueue? {
            getPlayQueueByIndexCalls++
            return remoteQueueByIndex ?: remoteQueue
        }
        override suspend fun savePlayQueue(serverId: ServerId, songIds: List<String>, currentSongId: String?, positionMs: Long?) {
            savePlayQueueCalls.add(SaveByIdCall(songIds, currentSongId, positionMs))
        }
        override suspend fun savePlayQueueByIndex(serverId: ServerId, songIds: List<String>, currentIndex: Int?, positionMs: Long?) {
            savePlayQueueByIndexCalls.add(SaveByIndexCall(songIds, currentIndex, positionMs))
        }

        override suspend fun getOpenSubsonicExtensions(baseUrl: String, fallbackUrl: String?, allowInsecureHttp: Boolean, pinnedCertSha256: String?) = error("unused")
        override suspend fun ping(server: ServerConfig, secret: String): PingResult = error("unused")
        override suspend fun ping(serverId: ServerId): PingResult = error("unused")
        override suspend fun getAlbumList2(serverId: ServerId, type: AlbumListType, size: Int, offset: Int, genre: String?, musicFolderId: String?, fromYear: Int?, toYear: Int?) = error("unused")
        override suspend fun getAlbum(serverId: ServerId, albumId: String): AlbumWithSongs = error("unused")
        override suspend fun getArtists(serverId: ServerId, musicFolderId: String?) = error("unused")
        override suspend fun getArtist(serverId: ServerId, artistId: String): ArtistWithAlbums = error("unused")
        override suspend fun getPlaylists(serverId: ServerId, username: String?) = error("unused")
        override suspend fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs = error("unused")
        override suspend fun getGenres(serverId: ServerId) = error("unused")
        override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?): StarredItems = error("unused")
        override suspend fun getMusicFolders(serverId: ServerId) = error("unused")
        override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?): IndexesResult = error("unused")
        override suspend fun search3(serverId: ServerId, query: String, artistCount: Int, artistOffset: Int, albumCount: Int, albumOffset: Int, songCount: Int, songOffset: Int, musicFolderId: String?): SearchResults = error("unused")
        override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int) = error("unused")
        override suspend fun getRandomSongs(serverId: ServerId, size: Int, genre: String?, musicFolderId: String?) = error("unused")
        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = error("unused")
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = error("unused")
    }

    private class FakePlaybackPersistenceRepository : PlaybackPersistenceRepository {
        val stubbedSongs = mutableListOf<Song>()
        override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
        override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
        override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
        override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
        override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = emptyFlow()
        override suspend fun setSongStarredLocal(serverId: ServerId, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
        override suspend fun ensureSongStubs(songs: List<Song>) {
            stubbedSongs.addAll(songs)
        }
    }

    private class FakePluginSource(
        override val serverId: ServerId,
        override val capabilities: SourceCapabilities,
        private val remoteQueue: PluginRemotePlayQueue? = null,
        private val onSave: (PluginSavePlayQueueRequest) -> Boolean = { true },
    ) : MusicSource {
        override val displayName: String = "Fake Plugin"
        override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> = Result.success(PluginHomeShelfFeed())
        override suspend fun search(query: String, type: PluginSearchType, page: Int): Result<PluginSearchResult> = error("unused")
        override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> = error("unused")
        override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> = error("unused")
        override suspend fun getArtistDetail(artist: Artist, page: Int): Result<PluginArtistDetail> = error("unused")
        override suspend fun resolveStream(song: Song, qualityTier: AudioQualityTier, forceRefresh: Boolean): ResolvedStreamMedia? = null
        override suspend fun getPlayQueue(): Result<PluginRemotePlayQueue?> = Result.success(remoteQueue)
        override suspend fun savePlayQueue(request: PluginSavePlayQueueRequest): Result<Boolean> = Result.success(onSave(request))
    }
}
