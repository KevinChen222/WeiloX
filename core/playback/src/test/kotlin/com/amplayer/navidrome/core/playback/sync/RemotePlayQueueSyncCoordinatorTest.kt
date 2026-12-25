package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginRemotePlayQueue
import com.amplayer.navidrome.core.source.PluginSavePlayQueueRequest
import com.amplayer.navidrome.core.source.SourceCapabilities
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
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

    private val mirroredServerId = ServerId.forPlugin("weilox.navidrome@home")
    private val localServerId = ServerId("local:folder1")
    private val pluginCapableId = ServerId.forPlugin("cloud_plugin")
    private val pluginUnsupportedId = ServerId.forPlugin("basic_plugin")

    private fun song(id: String, serverId: ServerId = mirroredServerId, isPodcast: Boolean = false): Song = Song(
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
        val fakePersistence = FakePlaybackPersistenceRepository()
        val adopted = mutableListOf<Pair<RemotePlayQueuePrompt, Boolean>>()
        var isPlaying = false
        val nowMs = 10_000L

        val remoteSongs = persistentListOf(song("r1"), song("r2"))
        val source = FakePlayQueueSource(
            serverId = mirroredServerId,
            capabilities = StubMusicSource.NAVIDROME_LIKE_CAPABILITIES,
            remoteQueue = PluginRemotePlayQueue(
                entries = remoteSongs,
                currentSongId = "r2",
                currentIndex = 1,
                positionMs = 42_000L,
                changedEpochMs = 5_000L,
                changedBy = "Feishin",
            ),
        )
        val registry = MapSourceRegistry(mapOf(mirroredServerId to source))

        val coordinator = RemotePlayQueueSyncCoordinator(
            ioScope = backgroundScope,
            sourceRegistry = registry,
            persistenceRepository = fakePersistence,
            capabilitiesProvider = { registry.capabilitiesFor(it) },
            isOfflineModeProvider = { false },
            hasNetworkProvider = { true },
            isLocalPlayingProvider = { isPlaying },
            currentSnapshotProvider = { snapshotOf(emptyList()) },
            currentPositionMsProvider = { 0L },
            activeServerIdProvider = { mirroredServerId },
            localQueueUpdatedAtProvider = { 3_000L },
            onAdoptRemoteQueue = { prompt, autoPlay -> adopted.add(prompt to autoPlay) },
            clockMs = { nowMs },
        )

        isPlaying = true
        val whilePlaying = coordinator.checkRemotePlayQueue(mirroredServerId, autoResumeOnPause = true)
        assertEquals(RemoteQueueDecision.Ignore(RemoteQueueIgnoreReason.LOCAL_PLAYING), whilePlaying)
        assertNull(coordinator.remotePlayQueuePrompt.value)
        assertTrue(adopted.isEmpty())

        isPlaying = false
        source.remoteQueue = source.remoteQueue!!.copy(changedBy = "wEiLoX")
        val selfEcho = coordinator.checkRemotePlayQueue(mirroredServerId, autoResumeOnPause = false)
        assertEquals(RemoteQueueDecision.Ignore(RemoteQueueIgnoreReason.SELF_ECHO), selfEcho)
        assertNull(coordinator.remotePlayQueuePrompt.value)

        val manualPrompt = coordinator.pullRemotePlayQueueNow(mirroredServerId)
        assertNotNull(manualPrompt)
        assertEquals("wEiLoX", coordinator.remotePlayQueuePrompt.value?.changedBy)
        coordinator.dismissRemotePlayQueuePrompt()
        assertNull(coordinator.remotePlayQueuePrompt.value)

        source.remoteQueue = source.remoteQueue!!.copy(changedBy = "Feishin", changedEpochMs = 6_000L)
        val promptDecision = coordinator.checkRemotePlayQueue(mirroredServerId, autoResumeOnPause = false)
        assertTrue(promptDecision is RemoteQueueDecision.ShowPrompt)
        val emitted = coordinator.remotePlayQueuePrompt.value
        assertNotNull(emitted)
        assertEquals("Feishin", emitted!!.changedBy)
        assertEquals(2, emitted.trackCount)
        assertEquals(1, emitted.currentIndex)
        assertEquals(42_000L, emitted.positionMs)
        assertTrue(adopted.isEmpty())

        coordinator.dismissRemotePlayQueuePrompt()
        assertNull(coordinator.remotePlayQueuePrompt.value)
        val repeatCheck = coordinator.checkRemotePlayQueue(mirroredServerId, autoResumeOnPause = false)
        assertEquals(RemoteQueueDecision.Ignore(RemoteQueueIgnoreReason.ALREADY_HANDLED), repeatCheck)

        // Newer queue with autoResumeOnPause = true -> auto-adopts paused & hydrates Room stubs (supportsFullCatalogSync = true)
        source.remoteQueue = source.remoteQueue!!.copy(changedEpochMs = 8_000L, positionMs = 55_000L)
        val autoDecision = coordinator.checkRemotePlayQueue(mirroredServerId, autoResumeOnPause = true)
        assertTrue(autoDecision is RemoteQueueDecision.AutoAdopt)
        assertEquals(1, adopted.size)
        assertEquals(false, adopted.single().second)
        assertEquals(listOf("r1", "r2"), fakePersistence.stubbedSongs.map { it.id })
    }

    @Test
    fun `outbound save debounces rapid mutations, preserves duplicate index, and stops heartbeat on pause`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakePersistence = FakePlaybackPersistenceRepository()
        val source = FakePlayQueueSource(
            serverId = mirroredServerId,
            capabilities = StubMusicSource.NAVIDROME_LIKE_CAPABILITIES,
        )
        val registry = MapSourceRegistry(mapOf(mirroredServerId to source))
        var isPlaying = false
        var posMs = 10_000L
        val localSongs = listOf(song("a"), song("b"), song("a"))
        val snapshot = snapshotOf(localSongs, currentIndex = 2, positionMs = posMs)

        val coordinator = RemotePlayQueueSyncCoordinator(
            ioScope = kotlinx.coroutines.CoroutineScope(dispatcher),
            sourceRegistry = registry,
            persistenceRepository = fakePersistence,
            capabilitiesProvider = { registry.capabilitiesFor(it) },
            isOfflineModeProvider = { false },
            hasNetworkProvider = { true },
            isLocalPlayingProvider = { isPlaying },
            currentSnapshotProvider = { snapshot },
            currentPositionMsProvider = { posMs },
            activeServerIdProvider = { mirroredServerId },
            onAdoptRemoteQueue = { _, _ -> },
            clockMs = { testScheduler.currentTime + 100_000L },
            debounceMs = 2_000L,
            minSaveIntervalMs = 5_000L,
            heartbeatIntervalMs = 45_000L,
        )

        coordinator.onLocalQueueMutated(mirroredServerId)
        advanceTimeBy(1_000L)
        coordinator.onLocalQueueMutated(mirroredServerId)
        advanceTimeBy(2_500L)
        runCurrent()

        assertEquals(1, source.savedRequests.size)
        val firstSave = source.savedRequests.single()
        assertEquals(listOf("a", "b", "a"), firstSave.songs.map { it.id })
        assertEquals(2, firstSave.currentIndex)
        assertEquals(10_000L, firstSave.positionMs)

        isPlaying = true
        coordinator.onPlaybackStateChanged(true)
        runCurrent()
        assertTrue(coordinator.hasActiveHeartbeatForTesting())

        posMs = 55_000L
        advanceTimeBy(45_000L)
        runCurrent()
        assertEquals(2, source.savedRequests.size)
        assertEquals(55_000L, source.savedRequests.last().positionMs)

        isPlaying = false
        posMs = 62_000L
        coordinator.onPlaybackStateChanged(false)
        runCurrent()
        assertFalse(coordinator.hasActiveHeartbeatForTesting())
        assertEquals(3, source.savedRequests.size)
        assertEquals(62_000L, source.savedRequests.last().positionMs)

        advanceTimeBy(180_000L)
        runCurrent()
        assertEquals(3, source.savedRequests.size)
    }

    @Test
    fun `skips local folders, podcasts, offline mode, and unsupported plugins while supporting online-only plugins without Room hydration`() = runTest {
        val fakePersistence = FakePlaybackPersistenceRepository()
        val adopted = mutableListOf<RemotePlayQueuePrompt>()

        val capablePluginSource = FakePlayQueueSource(
            serverId = pluginCapableId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsRemotePlayQueue = true,
                supportsFullCatalogSync = false,
            ),
            remoteQueue = PluginRemotePlayQueue(
                entries = persistentListOf(song("p1", serverId = pluginCapableId)),
                currentIndex = 0,
                currentSongId = "p1",
                positionMs = 18_000L,
                changedEpochMs = 60_000L,
                changedBy = "WebPlayer",
            ),
        )
        val unsupportedPluginSource = FakePlayQueueSource(
            serverId = pluginUnsupportedId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsRemotePlayQueue = false),
        )
        val mirroredSource = FakePlayQueueSource(
            serverId = mirroredServerId,
            capabilities = StubMusicSource.NAVIDROME_LIKE_CAPABILITIES,
        )
        val registry = MapSourceRegistry(
            mapOf(
                pluginCapableId to capablePluginSource,
                pluginUnsupportedId to unsupportedPluginSource,
                mirroredServerId to mirroredSource,
            ),
        )

        var offline = false
        var activeServer = localServerId
        var currentSnapshot = snapshotOf(listOf(song("l1", serverId = localServerId)))

        val coordinator = RemotePlayQueueSyncCoordinator(
            ioScope = backgroundScope,
            sourceRegistry = registry,
            persistenceRepository = fakePersistence,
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

        assertFalse(coordinator.pushOutboundNow(localServerId, forceBypassThrottle = true))

        activeServer = mirroredServerId
        currentSnapshot = snapshotOf(
            listOf(song("ep_101", serverId = mirroredServerId, isPodcast = true)),
            sourceContext = QueueSourceContext("Show", QueueSourceType.PODCAST, "pod1"),
        )
        assertFalse(coordinator.pushOutboundNow(mirroredServerId, forceBypassThrottle = true))
        assertTrue(mirroredSource.savedRequests.isEmpty())

        offline = true
        currentSnapshot = snapshotOf(listOf(song("s1", serverId = mirroredServerId)))
        assertFalse(coordinator.pushOutboundNow(mirroredServerId, forceBypassThrottle = true))
        offline = false

        activeServer = pluginUnsupportedId
        currentSnapshot = snapshotOf(listOf(song("u1", serverId = pluginUnsupportedId)))
        assertFalse(coordinator.pushOutboundNow(pluginUnsupportedId, forceBypassThrottle = true))

        activeServer = pluginCapableId
        currentSnapshot = snapshotOf(listOf(song("p1", serverId = pluginCapableId)))
        assertTrue(coordinator.pushOutboundNow(pluginCapableId, forceBypassThrottle = true))
        assertEquals(1, capablePluginSource.savedRequests.size)
        assertEquals(listOf("p1"), capablePluginSource.savedRequests.single().songs.map { it.id })

        val pluginCheck = coordinator.checkRemotePlayQueue(pluginCapableId, autoResumeOnPause = true)
        assertTrue(pluginCheck is RemoteQueueDecision.AutoAdopt)
        assertEquals(1, adopted.size)
        assertEquals(pluginCapableId, adopted.single().serverId)
        assertTrue("Online-only plugin songs must never be written to Room catalog", fakePersistence.stubbedSongs.isEmpty())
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

    private class FakePlayQueueSource(
        serverId: ServerId,
        capabilities: SourceCapabilities,
        var remoteQueue: PluginRemotePlayQueue? = null,
    ) : StubMusicSource(serverId = serverId, capabilities = capabilities) {
        val savedRequests = mutableListOf<PluginSavePlayQueueRequest>()
        override suspend fun getPlayQueue(): Result<PluginRemotePlayQueue?> = Result.success(remoteQueue)
        override suspend fun savePlayQueue(request: PluginSavePlayQueueRequest): Result<Boolean> {
            savedRequests.add(request)
            return Result.success(true)
        }
    }
}
