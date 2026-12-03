package com.amplayer.navidrome.core.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import androidx.media3.exoplayer.ExoPlayer
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.autoplay.AutoplayRadioController
import com.amplayer.navidrome.core.playback.download.DynamicLruCacheEvictor
import com.amplayer.navidrome.core.playback.download.OfflineDownloadManager
import com.amplayer.navidrome.core.playback.download.OfflineStorageDirs
import com.amplayer.navidrome.core.playback.download.StreamCacheController
import com.amplayer.navidrome.core.playback.dsp.AudioEffectSessionBroadcaster
import com.amplayer.navidrome.core.playback.dsp.AudioEffectsManager
import com.amplayer.navidrome.core.playback.dsp.ReplayGainAudioProcessor
import com.amplayer.navidrome.core.playback.lyrics.StatusBarLyricsBridge
import com.amplayer.navidrome.core.playback.media.MediaMetadataMapper
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.playback.sync.BaseStubSubsonicApiClient
import com.amplayer.navidrome.core.playback.sync.InMemorySyncMutationRepository
import com.amplayer.navidrome.core.playback.sync.OfflineSyncScheduler
import com.amplayer.navidrome.core.playback.sync.ScrobbleSubmissionSink
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker
import com.amplayer.navidrome.core.playback.sync.StarSyncManager
import com.amplayer.navidrome.core.playback.timer.SleepTimerController
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.ServerRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
class PlaybackEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val serverA = serverConfig("srv-a")
    private val serverB = serverConfig("srv-b")

    @Test
    fun coldRestore_emptySnapshot_leavesUiAndPlayerEmpty() = runTest {
        val harness = createHarness(testScheduler, initialServer = serverA)
        try {
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            assertTrue(harness.engine.uiState.value.queueSnapshot.items.isEmpty())
            assertTrue(harness.player.currentMediaIds.isEmpty())
            assertEquals(0, harness.player.setMediaItemsCalls)
            assertTrue(harness.persistenceErrors.isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun coldRestore_validSnapshot_loadsUiAndAttachedPlayer() = runTest {
        val snapshotA = snapshot(serverA.id, listOf("a1", "a2"), currentIndex = 1, positionMs = 12_000L)
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            onLoad = { _, serverId -> if (serverId == serverA.id) snapshotA else null },
        )
        try {
            harness.attachPlayer()
            harness.engine.onUiConnectedChanged(true)
            testScheduler.advanceUntilIdle()

            assertEquals(listOf("a1", "a2"), harness.engine.uiState.value.queueSnapshot.items.map { it.song.id })
            assertEquals(1, harness.engine.uiState.value.queueSnapshot.currentIndex)
            assertEquals(12_000L, harness.engine.uiState.value.positionMs)
            assertEquals(listOf("srv-a-a1-0", "srv-a-a2-1"), harness.player.currentMediaIds)
            assertEquals(1, harness.player.lastStartIndex)
            assertEquals(12_000L, harness.player.lastStartPositionMs)
            assertFalse(harness.player.playWhenReady)
            assertEquals(1, harness.persistence.loadCalls(serverA.id))
        } finally {
            harness.close()
        }
    }

    @Test
    fun coldRestore_readError_reportsDiagnosticSkipsRestoreAndAllowsManualPlay() = runTest {
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            onLoad = { _, _ -> throw IOException("SQLite read error") },
        )
        try {
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            assertEquals(1, harness.persistenceErrors.size)
            assertEquals("loadQueueSnapshot(srv-a)", harness.persistenceErrors.single().first)
            assertTrue(harness.persistenceErrors.single().second is IOException)
            assertTrue(harness.engine.uiState.value.queueSnapshot.items.isEmpty())
            assertTrue(harness.player.currentMediaIds.isEmpty())
            assertEquals(0, harness.player.setMediaItemsCalls)

            harness.engine.playSongs(listOf(song(serverA.id, "manual-1")))
            testScheduler.advanceUntilIdle()

            assertEquals(listOf("manual-1"), harness.engine.uiState.value.queueSnapshot.items.map { it.song.id })
            assertEquals(1, harness.player.currentMediaIds.size)
            assertTrue(harness.player.playWhenReady)
        } finally {
            harness.close()
        }
    }

    @Test
    fun coldRestore_cancellation_propagatesWithoutLoggingErrorOrApplyingSnapshot() = runTest {
        val loadEntered = CompletableDeferred<Unit>()
        val loadGate = CompletableDeferred<Unit>()
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            onLoad = { _, _ ->
                loadEntered.complete(Unit)
                loadGate.await()
                throw CancellationException("cancelled read")
            },
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()
            assertTrue(loadEntered.isCompleted)

            // Switching server cancels the active restore coroutine; releasing gate must not report an error.
            harness.servers.setActive(null)
            testScheduler.runCurrent()
            loadGate.complete(Unit)
            testScheduler.advanceUntilIdle()

            assertTrue("Cancellation must not be logged as a persistence error", harness.persistenceErrors.isEmpty())
            assertTrue(harness.engine.uiState.value.queueSnapshot.items.isEmpty())
            assertTrue(harness.player.currentMediaIds.isEmpty())
            assertEquals(0, harness.player.setMediaItemsCalls)
            assertEquals(0, harness.downloadStore.activeSubscriptions(serverA.id))
        } finally {
            harness.close()
        }
    }

    @Test
    fun serverSwitchAtoB_whileARestoreSuspended_staleASnapshotNeverReachesUiOrPlayer() = runTest {
        val loadAEntered = CompletableDeferred<Unit>()
        val loadAGate = CompletableDeferred<Unit>()
        val snapshotA = snapshot(serverA.id, listOf("a1", "a2"), currentIndex = 0, positionMs = 5_000L)
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            onLoad = { _, serverId ->
                if (serverId == serverA.id) {
                    loadAEntered.complete(Unit)
                    loadAGate.await()
                    snapshotA
                } else {
                    null
                }
            },
        )
        try {
            harness.attachPlayer()
            harness.engine.onUiConnectedChanged(true)
            testScheduler.runCurrent()
            assertTrue(loadAEntered.isCompleted)

            // Switch to server B whose persisted queue is empty, leaving memory queue empty.
            harness.servers.setActive(serverB)
            testScheduler.runCurrent()

            // Release A's delayed read; stale A snapshot must NEVER reach UI or ExoPlayer.
            loadAGate.complete(Unit)
            testScheduler.advanceUntilIdle()

            assertTrue(harness.engine.uiState.value.queueSnapshot.items.isEmpty())
            assertTrue(harness.player.currentMediaIds.isEmpty())
            assertTrue(harness.player.loadedHistory.isEmpty())
            assertEquals(0, harness.downloadStore.activeSubscriptions(serverA.id))
            assertEquals(1, harness.downloadStore.activeSubscriptions(serverB.id))
        } finally {
            harness.close()
        }
    }

    @Test
    fun serverSwitchAtoBtoA_whileFirstARestoreSuspended_staleFirstAResultNeverApplies() = runTest {
        val firstAEntered = CompletableDeferred<Unit>()
        val firstAGate = CompletableDeferred<Unit>()
        val staleA1 = snapshot(serverA.id, listOf("stale-a"), currentIndex = 0, positionMs = 1_000L)
        val freshA2 = snapshot(serverA.id, listOf("fresh-a"), currentIndex = 0, positionMs = 9_000L)
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            onLoad = { callIndex, serverId ->
                when {
                    serverId == serverA.id && callIndex == 1 -> {
                        firstAEntered.complete(Unit)
                        firstAGate.await()
                        staleA1
                    }
                    serverId == serverA.id -> freshA2
                    else -> null
                }
            },
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()
            assertTrue(firstAEntered.isCompleted)

            // Rapidly switch A -> B -> A while A's first restore read is still suspended.
            harness.servers.setActive(serverB)
            testScheduler.runCurrent()
            harness.servers.setActive(serverA)
            testScheduler.runCurrent()

            firstAGate.complete(Unit)
            testScheduler.advanceUntilIdle()

            assertEquals(listOf("fresh-a"), harness.engine.uiState.value.queueSnapshot.items.map { it.song.id })
            assertEquals(listOf("srv-a-fresh-a-0"), harness.player.currentMediaIds)
            assertTrue(
                "Stale first-generation A snapshot must never touch ExoPlayer",
                harness.player.loadedHistory.flatten().none { it.contains("stale-a") },
            )
            assertEquals(1, harness.downloadStore.activeSubscriptions(serverA.id))
            assertEquals(0, harness.downloadStore.activeSubscriptions(serverB.id))
        } finally {
            harness.close()
        }
    }

    @Test
    fun manualPlayAndClear_whileRestoreSuspended_protectsManualQueueAndClearedQueue() = runTest {
        val loadEntered = CompletableDeferred<Unit>()
        val loadGate = CompletableDeferred<Unit>()
        val persistedA = snapshot(serverA.id, listOf("old-1", "old-2"), currentIndex = 0, positionMs = 3_000L)
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            onLoad = { _, _ ->
                loadEntered.complete(Unit)
                loadGate.await()
                persistedA
            },
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()
            assertTrue(loadEntered.isCompleted)

            val manualSong = song(serverA.id, "manual-now")
            harness.engine.playSongs(listOf(manualSong))
            testScheduler.runCurrent()

            assertEquals(listOf("manual-now"), harness.engine.uiState.value.queueSnapshot.items.map { it.song.id })

            // Even if user clears the queue (returning items to empty) before the old read returns,
            // the stale persisted snapshot must NOT resurrect the old queue.
            harness.engine.stopAndClearQueue()
            testScheduler.runCurrent()
            assertTrue(harness.engine.uiState.value.queueSnapshot.items.isEmpty())

            loadGate.complete(Unit)
            testScheduler.advanceUntilIdle()

            assertTrue(harness.engine.uiState.value.queueSnapshot.items.isEmpty())
            assertTrue(harness.player.currentMediaIds.isEmpty())
            assertTrue(
                "Persisted snapshot must never reach ExoPlayer after manual queue mutation",
                harness.player.loadedHistory.flatten().none { it.contains("old-1") },
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun manualPlayBeforePlayerAttach_whileRestoreSuspended_winsOverDelayedRestore() = runTest {
        val loadEntered = CompletableDeferred<Unit>()
        val loadGate = CompletableDeferred<Unit>()
        val persistedA = snapshot(serverA.id, listOf("old-before-attach"), currentIndex = 0, positionMs = 2_000L)
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            onLoad = { _, _ ->
                loadEntered.complete(Unit)
                loadGate.await()
                persistedA
            },
        )
        try {
            // Player is NOT attached yet; activeServer triggers cold restore and suspends.
            testScheduler.runCurrent()
            assertTrue(loadEntered.isCompleted)

            // User taps a song before PlaybackService attaches -> queued into pendingServiceActions.
            harness.engine.playSongs(listOf(song(serverA.id, "queued-before-attach")))
            testScheduler.runCurrent()

            // Release delayed cold restore before player attaches: must NOT apply.
            loadGate.complete(Unit)
            testScheduler.advanceUntilIdle()
            assertTrue(harness.engine.uiState.value.queueSnapshot.items.isEmpty())

            // Attach player: pending manual playSongs runs and loads the user's song.
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            assertEquals(
                listOf("queued-before-attach"),
                harness.engine.uiState.value.queueSnapshot.items.map { it.song.id },
            )
            assertEquals(1, harness.player.currentMediaIds.size)
            assertTrue(
                harness.player.loadedHistory.flatten().none { it.contains("old-before-attach") },
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun playSingleSongOnly_clearsQueueEnqueuesSingleSongAndDisablesAutoplay() = runTest {
        val harness = createHarness(testScheduler, initialServer = serverA)
        try {
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            // Seed a multi-song queue with Autoplay enabled
            harness.engine.playSongs(
                songs = listOf(
                    song(serverA.id, "s1"),
                    song(serverA.id, "s2"),
                    song(serverA.id, "s3"),
                ),
                startIndex = 0,
            )
            harness.engine.toggleAutoplay()
            testScheduler.advanceUntilIdle()

            assertEquals(3, harness.engine.uiState.value.queueSnapshot.items.size)
            assertTrue(harness.engine.uiState.value.isAutoplayEnabled)

            // Play a single song only -> clears entire queue, keeps only that song, disables Autoplay
            val targetSong = song(serverA.id, "solo-track")
            harness.engine.playSingleSongOnly(targetSong)
            testScheduler.advanceUntilIdle()

            val state = harness.engine.uiState.value
            assertEquals(listOf("solo-track"), state.queueSnapshot.items.map { it.song.id })
            assertEquals(0, state.queueSnapshot.currentIndex)
            assertFalse(state.isAutoplayEnabled)
            assertFalse(state.queueSnapshot.isAutoplayEnabled)
            assertFalse(state.isShuffleEnabled)
            assertEquals(1, harness.player.currentMediaIds.size)
            assertTrue(harness.player.playWhenReady)
        } finally {
            harness.close()
        }
    }

    private fun createHarness(
        scheduler: TestCoroutineScheduler,
        initialServer: ServerConfig?,
        onLoad: suspend (callIndex: Int, serverId: ServerId) -> PlaybackQueueSnapshot? = { _, _ -> null },
    ): TestHarness {
        val dispatcher = StandardTestDispatcher(scheduler)
        val managerScope = CoroutineScope(SupervisorJob() + dispatcher)
        val scrobbleScope = CoroutineScope(SupervisorJob() + dispatcher)
        val dirs = OfflineStorageDirs(
            offlineDownloadsDir = tempFolder.newFolder("engine_dl_${System.nanoTime()}"),
            streamCacheDir = tempFolder.newFolder("engine_cache_${System.nanoTime()}"),
        )
        val settingsRepo = FakePlaybackSettingsRepository()
        val networkPolicy = FakeNetworkStreamPolicy()
        val persistence = FakePersistenceRepository(onLoad = onLoad)
        val servers = FakeServerRepository(initialServer)
        val downloadStore = TrackingOfflineDownloadStore()
        val streamCacheController = StreamCacheController(EmptyCache(), DynamicLruCacheEvictor(1024 * 1024), dirs)
        val coverArtUrlProvider = object : CoverArtUrlProvider {
            override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
            override suspend fun buildStreamUrl(
                serverId: ServerId,
                songId: String,
                transcodeProfile: TranscodeProfile,
                timeOffsetSec: Int?,
                estimateContentLength: Boolean,
            ): String? = null
            override suspend fun buildDownloadUrl(serverId: ServerId, songId: String): String? = null
        }
        val okHttp = OkHttpClient()
        val offlineDownloadManager = OfflineDownloadManager(
            downloadStore = downloadStore,
            coverArtUrlProvider = coverArtUrlProvider,
            streamingOkHttpClient = okHttp,
            streamCacheController = streamCacheController,
            storageDirs = dirs,
            settingsRepository = settingsRepo,
            networkStreamPolicy = networkPolicy,
            scope = managerScope,
        )
        val apiClient = object : BaseStubSubsonicApiClient() {}
        val noOpLibrary = Proxy.newProxyInstance(
            LibraryRepository::class.java.classLoader,
            arrayOf(LibraryRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "equals" -> false
                "hashCode" -> 0
                "toString" -> "NoOpLibraryRepositoryProxy"
                else -> Unit
            }
        } as LibraryRepository
        val errors = mutableListOf<Pair<String, Throwable>>()
        val engine = PlaybackEngine(
            settingsRepository = settingsRepo,
            networkStreamPolicy = networkPolicy,
            autoplayRadioController = AutoplayRadioController(apiClient),
            mediaMetadataMapper = MediaMetadataMapper(okHttp, coverArtUrlProvider, context = null),
            persistenceRepository = persistence,
            serverRepository = servers,
            sleepTimerController = SleepTimerController(scope = managerScope),
            audioEffectsManager = AudioEffectsManager(
                sessionBroadcaster = object : AudioEffectSessionBroadcaster {
                    override fun openSession(audioSessionId: Int) = Unit
                    override fun closeSession(audioSessionId: Int) = Unit
                },
            ),
            statusBarLyricsBridge = StatusBarLyricsBridge(initialSinks = emptyList()),
            scrobbleTracker = ScrobbleTracker(
                subsonicApiClient = apiClient,
                submissionSink = ScrobbleSubmissionSink { _, _, _ -> },
                scope = scrobbleScope,
            ),
            starSyncManager = StarSyncManager(
                persistenceRepository = persistence,
                syncMutationRepository = InMemorySyncMutationRepository(),
                libraryRepository = noOpLibrary,
                subsonicApiClient = apiClient,
                syncScheduler = OfflineSyncScheduler {},
            ),
            offlineDownloadManager = offlineDownloadManager,
            streamCacheController = streamCacheController,
            syncScheduler = OfflineSyncScheduler {},
            mainDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            elapsedRealtimeNanosProvider = { 1_000_000_000L },
            elapsedRealtimeMsProvider = { 1_000L },
            mediaItemFactory = { item, _, _ ->
                MediaItem.Builder().setMediaId(item.queueItemId).build()
            },
            queuePersistenceErrorLogger = { op, err -> errors += op to err },
        )
        return TestHarness(
            engine = engine,
            servers = servers,
            persistence = persistence,
            downloadStore = downloadStore,
            player = RecordingExoPlayer(),
            persistenceErrors = errors,
            extraScopes = listOf(managerScope, scrobbleScope),
        )
    }

    private class TestHarness(
        val engine: PlaybackEngine,
        val servers: FakeServerRepository,
        val persistence: FakePersistenceRepository,
        val downloadStore: TrackingOfflineDownloadStore,
        val player: RecordingExoPlayer,
        val persistenceErrors: List<Pair<String, Throwable>>,
        private val extraScopes: List<CoroutineScope>,
    ) {
        fun attachPlayer() {
            engine.attachServicePlayer(
                primary = PlayerAudioChain(player.proxy, ReplayGainAudioProcessor()),
                audioAnalytics = null,
                decoderRetry = AudioDecoderRetryState(),
                secondaryPlayerFactory = { PlayerAudioChain(RecordingExoPlayer().proxy, ReplayGainAudioProcessor()) },
                onSessionLayoutChanged = { _, _ -> },
            )
        }

        fun close() {
            engine.releaseForTesting()
            extraScopes.forEach { it.cancel() }
        }
    }

    private class RecordingExoPlayer {
        private val items = mutableListOf<MediaItem>()
        val loadedHistory = mutableListOf<List<String>>()
        var setMediaItemsCalls: Int = 0
            private set
        var lastStartIndex: Int = -1
            private set
        var lastStartPositionMs: Long = 0L
            private set
        var playWhenReady: Boolean = false
            private set
        var repeatMode: Int = Player.REPEAT_MODE_OFF
            private set
        var playbackParameters: PlaybackParameters = PlaybackParameters.DEFAULT
            private set
        var playbackState: Int = Player.STATE_IDLE
            private set

        val currentMediaIds: List<String> get() = items.map { it.mediaId }

        val proxy: ExoPlayer = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java),
        ) { _, method, args ->
            when (method.name) {
                "setMediaItems" -> {
                    @Suppress("UNCHECKED_CAST")
                    val incoming = args[0] as List<MediaItem>
                    items.clear()
                    items.addAll(incoming)
                    setMediaItemsCalls++
                    loadedHistory += incoming.map { it.mediaId }
                    if (args.size >= 3) {
                        lastStartIndex = args[1] as Int
                        lastStartPositionMs = args[2] as Long
                    }
                    Unit
                }
                "clearMediaItems" -> {
                    items.clear()
                    Unit
                }
                "removeMediaItem" -> {
                    val idx = args[0] as Int
                    if (idx in items.indices) items.removeAt(idx)
                    Unit
                }
                "removeMediaItems" -> {
                    val from = (args[0] as Int).coerceIn(0, items.size)
                    val to = (args[1] as Int).coerceIn(from, items.size)
                    items.subList(from, to).clear()
                    Unit
                }
                "addMediaItems" -> {
                    @Suppress("UNCHECKED_CAST")
                    if (args.size == 2) {
                        items.addAll(args[0] as Int, args[1] as List<MediaItem>)
                    } else {
                        items.addAll(args[0] as List<MediaItem>)
                    }
                    Unit
                }
                "getMediaItemCount" -> items.size
                "getMediaItemAt" -> items[args[0] as Int]
                "getCurrentMediaItem" -> items.getOrNull(lastStartIndex)
                "getCurrentMediaItemIndex" -> lastStartIndex.coerceAtLeast(0)
                "getPlayWhenReady" -> playWhenReady
                "setPlayWhenReady" -> {
                    playWhenReady = args[0] as Boolean
                    Unit
                }
                "getRepeatMode" -> repeatMode
                "setRepeatMode" -> {
                    repeatMode = args[0] as Int
                    Unit
                }
                "getPlaybackParameters" -> playbackParameters
                "setPlaybackParameters" -> {
                    playbackParameters = args[0] as PlaybackParameters
                    Unit
                }
                "getPlaybackState" -> playbackState
                "prepare" -> {
                    playbackState = Player.STATE_READY
                    Unit
                }
                "stop" -> {
                    playbackState = Player.STATE_IDLE
                    Unit
                }
                "pause" -> {
                    playWhenReady = false
                    Unit
                }
                "play" -> {
                    playWhenReady = true
                    Unit
                }
                "isPlaying" -> false
                "getCurrentPosition" -> lastStartPositionMs
                "getBufferedPosition" -> 0L
                "getDuration" -> C.TIME_UNSET
                "getAudioSessionId" -> C.AUDIO_SESSION_ID_UNSET
                "getPlaybackSuppressionReason" -> Player.PLAYBACK_SUPPRESSION_REASON_NONE
                "getCurrentTimeline" -> Timeline.EMPTY
                "getCurrentPeriodIndex" -> 0
                "getPlayerError" -> null
                "equals" -> proxy === args[0]
                "hashCode" -> System.identityHashCode(this)
                "toString" -> "RecordingExoPlayer"
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    else -> null
                }
            }
        } as ExoPlayer
    }

    private class FakeServerRepository(initial: ServerConfig?) : ServerRepository {
        private val _servers = MutableStateFlow(listOfNotNull(initial).toImmutableList())
        private val _active = MutableStateFlow(initial)
        override val servers: Flow<ImmutableList<ServerConfig>> = _servers.asStateFlow()
        override val activeServer: Flow<ServerConfig?> = _active.asStateFlow()

        fun setActive(server: ServerConfig?) {
            if (server != null && _servers.value.none { it.id == server.id }) {
                _servers.value = (_servers.value + server).toImmutableList()
            }
            _active.value = server
        }

        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> =
            Result.failure(UnsupportedOperationException())
        override suspend fun saveLocalFolderServer(
            name: String,
            folderUri: String,
            existingId: ServerId?,
        ): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
        override suspend fun setActiveServer(serverId: ServerId) {
            _active.value = _servers.value.firstOrNull { it.id == serverId }
        }
        override suspend fun deleteServer(serverId: ServerId) = Unit
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
    }

    private class FakePersistenceRepository(
        private val onLoad: suspend (callIndex: Int, serverId: ServerId) -> PlaybackQueueSnapshot?,
    ) : PlaybackPersistenceRepository {
        private val loadCounts = ConcurrentHashMap<ServerId, AtomicInteger>()

        fun loadCalls(serverId: ServerId): Int = loadCounts[serverId]?.get() ?: 0

        override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
        override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
        override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? {
            val callIndex = loadCounts.computeIfAbsent(serverId) { AtomicInteger(0) }.incrementAndGet()
            return onLoad(callIndex, serverId)
        }
        override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
        override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = emptyFlow()
        override suspend fun setSongStarredLocal(
            serverId: ServerId,
            songId: String,
            isStarred: Boolean,
            starredAtEpochMs: Long?,
        ) = Unit
    }

    private class TrackingOfflineDownloadStore : OfflineDownloadStore {
        private val state = MutableStateFlow<Map<Pair<ServerId, String>, OfflineDownloadRecord>>(emptyMap())
        private val activeSubs = ConcurrentHashMap<ServerId, AtomicInteger>()

        fun activeSubscriptions(serverId: ServerId): Int = activeSubs[serverId]?.get() ?: 0

        override fun observeAll(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> =
            state.map { map -> map.values.filter { it.serverId == serverId }.toImmutableList() }
                .onStart { activeSubs.computeIfAbsent(serverId) { AtomicInteger(0) }.incrementAndGet() }
                .onCompletion { activeSubs.computeIfAbsent(serverId) { AtomicInteger(0) }.decrementAndGet() }

        override fun observeCompletedSongIds(serverId: ServerId): Flow<Set<String>> = emptyFlow()
        override suspend fun getDownload(serverId: ServerId, songId: String): OfflineDownloadRecord? =
            state.value[serverId to songId]
        override suspend fun upsert(record: OfflineDownloadRecord) {
            state.update { it + ((record.serverId to record.songId) to record) }
        }
        override suspend fun updateProgress(
            serverId: ServerId,
            songId: String,
            bytesDownloaded: Long,
            totalBytes: Long,
            status: DownloadStatus,
        ) = Unit
        override suspend fun markCompleted(
            serverId: ServerId,
            songId: String,
            localFilePath: String,
            totalBytes: Long,
            completedAtEpochMs: Long,
        ) = Unit
        override suspend fun markStatus(
            serverId: ServerId,
            songId: String,
            status: DownloadStatus,
            errorMessage: String?,
        ) = Unit
        override suspend fun delete(serverId: ServerId, songId: String) {
            state.update { it - (serverId to songId) }
        }
        override suspend fun deleteAll(serverId: ServerId) = Unit
    }

    private class FakeNetworkStreamPolicy : NetworkStreamPolicy {
        override val isMetered: StateFlow<Boolean> = MutableStateFlow(false)
    }

    private class FakePlaybackSettingsRepository : PlaybackSettingsRepository {
        private val flow = MutableStateFlow(PlaybackSettings())
        override val settings: Flow<PlaybackSettings> = flow.asStateFlow()
        override suspend fun updateWifiProfile(profile: TranscodeProfile) = Unit
        override suspend fun updateCellularProfile(profile: TranscodeProfile) = Unit
        override suspend fun updateReplayGainMode(mode: ReplayGainMode) = Unit
        override suspend fun updateReplayGainPreAmpDb(preAmpDb: Double) = Unit
        override suspend fun updateCrossfadeDurationSec(seconds: Int) = Unit
        override suspend fun updateCacheSizeLimitMb(limitMb: Int) = Unit
        override suspend fun updateOfflineMode(enabled: Boolean) = Unit
        override suspend fun updateWifiOnlyDownloads(wifiOnly: Boolean) = Unit
        override suspend fun updateOfflineDownloadQuality(quality: OfflineDownloadQuality) = Unit
        override suspend fun updatePlaybackSpeed(speed: Float) = Unit
        override suspend fun updateLockPitch(lockPitch: Boolean) = Unit
        override suspend fun updateStatusBarLyricsEnabled(enabled: Boolean) = Unit
        override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
            flow.update(transform)
        }
    }

    private class EmptyCache : Cache {
        override fun getUid(): Long = 1L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = TreeSet()
        override fun getKeys(): MutableSet<String> = mutableSetOf()
        override fun getCacheSpace(): Long = 0L
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan =
            throw UnsupportedOperationException()
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = null
        override fun startFile(key: String, position: Long, length: Long): File =
            throw UnsupportedOperationException()
        override fun commitFile(file: File, length: Long) = Unit
        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
        override fun removeResource(key: String) = Unit
        override fun removeSpan(span: CacheSpan) = Unit
        override fun isCached(key: String, position: Long, length: Long): Boolean = false
        override fun getCachedLength(key: String, position: Long, length: Long): Long = -length
        override fun getCachedBytes(key: String, position: Long, length: Long): Long = 0L
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) = Unit
        override fun getContentMetadata(key: String): ContentMetadata = DefaultContentMetadata.EMPTY
    }

    private fun serverConfig(id: String): ServerConfig = ServerConfig(
        id = ServerId(id),
        name = "Server $id",
        primaryUrl = "https://$id.example.com",
        username = "tester",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
    )

    private fun song(serverId: ServerId, id: String): Song = Song(
        id = id,
        serverId = serverId,
        title = "Song $id",
        albumId = "alb-$id",
        albumTitle = "Album",
        displayArtist = "Artist",
        durationMs = 180_000L,
    )

    private fun snapshot(
        serverId: ServerId,
        songIds: List<String>,
        currentIndex: Int,
        positionMs: Long,
    ): PlaybackQueueSnapshot {
        val items = songIds.mapIndexed { idx, id ->
            val section = when {
                idx < currentIndex -> QueueSection.HISTORY
                idx == currentIndex -> QueueSection.CURRENT
                else -> QueueSection.CONTINUATION
            }
            PlaybackQueueItem(
                queueItemId = "${serverId.value}-$id-$idx",
                song = song(serverId, id),
                section = section,
                originalIndex = idx,
                addedAtEpochMs = 1_700_000_000_000L + idx,
            )
        }.toImmutableList()

        return PlaybackQueueSnapshot(
            items = items,
            currentIndex = currentIndex,
            positionMs = positionMs,
            repeatMode = RepeatMode.OFF,
            sourceContext = QueueSourceContext(title = "Queue", type = QueueSourceType.ALBUM, sourceId = "src"),
        )
    }
}
