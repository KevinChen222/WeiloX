package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.PODCAST_EPISODE_MEDIA_TYPE
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.queue.DualTierQueueManager
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.PlaylistQuickPlayMode
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.album
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.playlist
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverBId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.song
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.unusedProxy
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class QuickPlayAppendQueueTest {

    private data class IntentWrite(
        val serverId: ServerId,
        val songIds: List<String>,
        val outcome: String,
    )

    private class QueueBackedPlaybackController(
        val queue: DualTierQueueManager = DualTierQueueManager(),
    ) {
        val stateFlow = MutableStateFlow(PlaybackUiState())
        val playNextCalls = CopyOnWriteArrayList<List<String>>()
        val playLaterCalls = CopyOnWriteArrayList<List<String>>()
        val playAlbumCalls = CopyOnWriteArrayList<List<String>>()
        val playSongsCalls = CopyOnWriteArrayList<List<String>>()
        val playSingleSongOnlyCalls = CopyOnWriteArrayList<String>()
        val additiveOrder = CopyOnWriteArrayList<String>()

        fun seedQueue(songs: List<Song>, startIndex: Int = 0) {
            val snap = queue.setQueue(songs = songs, startIndex = startIndex)
            stateFlow.value = stateFlow.value.copy(
                currentSong = snap.items.getOrNull(snap.currentIndex)?.song,
                queueSnapshot = snap,
            )
        }

        private fun syncState() {
            val snap = queue.snapshot.value
            stateFlow.value = stateFlow.value.copy(
                currentSong = snap.items.getOrNull(snap.currentIndex)?.song,
                queueSnapshot = snap,
            )
        }

        fun queueSongIds(): List<String> = queue.snapshot.value.items.map { it.song.id }

        @Suppress("UNCHECKED_CAST")
        val proxy: PlaybackController = Proxy.newProxyInstance(
            PlaybackController::class.java.classLoader,
            arrayOf(PlaybackController::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getPlaybackState" -> stateFlow
                "playNext" -> {
                    val songs = when (val arg = args[0]) {
                        is Song -> listOf(arg)
                        is List<*> -> arg as List<Song>
                        else -> emptyList()
                    }
                    playNextCalls.add(songs.map { it.id })
                    additiveOrder.add("NEXT:${songs.joinToString(",") { it.id }}")
                    queue.playNext(songs)
                    syncState()
                    Unit
                }
                "playLater" -> {
                    val songs = when (val arg = args[0]) {
                        is Song -> listOf(arg)
                        is List<*> -> arg as List<Song>
                        else -> emptyList()
                    }
                    playLaterCalls.add(songs.map { it.id })
                    additiveOrder.add("LATER:${songs.joinToString(",") { it.id }}")
                    queue.playLater(songs)
                    syncState()
                    Unit
                }
                "playAlbum" -> {
                    val songs = args[1] as List<Song>
                    val startIndex = args[2] as Int
                    val shuffle = args[3] as Boolean
                    playAlbumCalls.add(songs.map { it.id })
                    queue.setQueue(songs = songs, startIndex = startIndex, shuffle = shuffle)
                    syncState()
                    Unit
                }
                "playSongs" -> {
                    val songs = args[0] as List<Song>
                    val startIndex = args[1] as Int
                    val shuffle = args[3] as Boolean
                    playSongsCalls.add(songs.map { it.id })
                    queue.setQueue(songs = songs, startIndex = startIndex, shuffle = shuffle)
                    syncState()
                    Unit
                }
                "playSingleSongOnly" -> {
                    val s = args[0] as Song
                    playSingleSongOnlyCalls.add(s.id)
                    queue.setQueue(songs = listOf(s), startIndex = 0)
                    syncState()
                    Unit
                }
                "enqueueSongIfCurrent" -> {
                    val s = args[0] as Song
                    val next = args[1] as Boolean
                    val isCurrent = args[2] as () -> Boolean
                    if (isCurrent()) {
                        if (next) {
                            playNextCalls.add(listOf(s.id))
                            additiveOrder.add("NEXT:${s.id}")
                            queue.playNext(listOf(s))
                        } else {
                            playLaterCalls.add(listOf(s.id))
                            additiveOrder.add("LATER:${s.id}")
                            queue.playLater(listOf(s))
                        }
                        syncState()
                    }
                    Unit
                }
                else -> error("Unexpected PlaybackController.${method.name}")
            }
        } as PlaybackController
    }

    private class AppendQueueHarness(
        val base: PluginCoordinatorTestHarness,
        val quickPlay: QuickPlayQueueCoordinator,
        val playback: QueueBackedPlaybackController,
        val intentWrites: CopyOnWriteArrayList<IntentWrite>,
    )

    private fun podcastEpisode(id: String, serverId: ServerId = serverAId): Song =
        song(id, serverId).copy(
            sourcePayloadJson = """{"__weiloxMediaType":"$PODCAST_EPISODE_MEDIA_TYPE","podcastId":"pod-1","episodeId":"$id"}""",
        )

    private fun TestScope.createAppendHarness(
        sources: List<MusicSource> = listOf(FakePluginMusicSource(serverAId, fullCapabilities)),
        onRecordIntents: (suspend (ServerId, List<String>, String) -> Unit)? = null,
    ): AppendQueueHarness {
        val base = createPluginCoordinatorHarness(
            sources = sources,
            initialServer = serverA,
            startObservers = false,
        )
        val registry = MultiPluginSourceRegistry(sources)
        val detailCoordinator = DetailRouteCoordinator(
            scope = base.coordinatorScope,
            activeServer = base.activeServer,
            libraryRepository = unusedProxy<LibraryRepository>(),
            subsonicApiClient = unusedProxy<SubsonicApiClient>(),
            sessionCoordinator = base.sessionCoordinator,
            sourceRegistry = registry,
            isOfflineMode = { false },
            getString = { _, _ -> "formatted-error" },
            currentPluginLibraryState = { base.coordinator.pluginLibraryState.value },
            updatePluginLibraryState = base.coordinator::updateState,
            onPluginPlaylistSongCountSynced = base.coordinator::syncPlaylistSongCount,
        )
        val playback = QueueBackedPlaybackController()
        val intentWrites = CopyOnWriteArrayList<IntentWrite>()
        val quickPlay = QuickPlayQueueCoordinator(
            scope = base.coordinatorScope,
            activeServer = base.activeServer,
            libraryRepository = unusedProxy<LibraryRepository>(),
            playbackController = playback.proxy,
            sessionCoordinator = base.sessionCoordinator,
            listenNowSections = base.listenNowSections,
            detailCoordinator = detailCoordinator,
            pluginCoordinator = base.coordinator,
            sourceRegistry = registry,
            snapshotStorage = base.snapshotStorage,
            dailyRecommendationStore = null,
            clockMs = { 10_000L },
            emitMutationNotice = {},
            intentDispatcher = StandardTestDispatcher(testScheduler),
            recordPlayNextIntents = { sid, ids, outcome ->
                onRecordIntents?.invoke(sid, ids, outcome)
                intentWrites.add(IntentWrite(sid, ids, outcome))
            },
        )
        return AppendQueueHarness(base, quickPlay, playback, intentWrites)
    }

    @Test
    fun `consecutive playLater x2 appends in FIFO priority order with exact call counts and zero intent writes`() =
        runTest(StandardTestDispatcher()) {
            val h = createAppendHarness()
            try {
                h.playback.seedQueue(listOf(song("cur"), song("cont-1")))

                h.quickPlay.playLater(song("s1"))
                h.quickPlay.playLater(song("s2"))
                advanceUntilIdle()

                assertEquals(2, h.playback.playLaterCalls.size)
                assertEquals(listOf(listOf("s1"), listOf("s2")), h.playback.playLaterCalls)
                assertEquals(listOf("cur", "s1", "s2", "cont-1"), h.playback.queueSongIds())
                assertTrue(h.intentWrites.isEmpty())
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `consecutive playNext x2 inserts at head of priority tier with exact call counts and PLAY_NEXT intent writes`() =
        runTest(StandardTestDispatcher()) {
            val h = createAppendHarness()
            try {
                h.playback.seedQueue(listOf(song("cur"), song("cont-1")))

                h.quickPlay.playNext(song("s1"))
                h.quickPlay.playNext(song("s2"))
                advanceUntilIdle()

                assertEquals(2, h.playback.playNextCalls.size)
                assertEquals(listOf(listOf("s1"), listOf("s2")), h.playback.playNextCalls)
                assertEquals(listOf("cur", "s2", "s1", "cont-1"), h.playback.queueSongIds())
                assertEquals(
                    listOf(
                        IntentWrite(serverAId, listOf("s1"), DailyRecommendationListenEventEntity.PLAY_NEXT),
                        IntentWrite(serverAId, listOf("s2"), DailyRecommendationListenEventEntity.PLAY_NEXT),
                    ),
                    h.intentWrites,
                )
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `interleaved additive playNext playLater playAlbumNext playAlbumLater do not cancel in-flight replace and ignore empty lists`() =
        runTest(StandardTestDispatcher()) {
            val replaceStarted = CompletableDeferred<Unit>()
            val replaceGate = CompletableDeferred<Result<PluginAlbumDetail>>()
            val alReplace = album("al-replace", serverAId)
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> {
                    replaceStarted.complete(Unit)
                    return replaceGate.await()
                }
            }
            val h = createAppendHarness(sources = listOf(source))
            try {
                h.playback.seedQueue(listOf(song("cur"), song("cont-1")))

                // Start async replace-queue fetch.
                h.quickPlay.playAlbumByFetch(alReplace, AlbumQuickPlayMode.PLAY_NOW)
                runCurrent()
                replaceStarted.await()

                // Empty list no-ops and interleaved additive operations must not cancel the replace fetch.
                h.quickPlay.playAlbumNext(emptyList())
                h.quickPlay.playAlbumLater(emptyList())
                h.quickPlay.playNext(song("n1"))
                h.quickPlay.playLater(song("l1"))
                h.quickPlay.playAlbumNext(listOf(song("an1"), song("an2")))
                h.quickPlay.playAlbumLater(listOf(song("al1")))
                runCurrent()

                assertEquals(2, h.playback.playNextCalls.size)
                assertEquals(2, h.playback.playLaterCalls.size)
                assertEquals(
                    listOf("cur", "an1", "an2", "n1", "l1", "al1", "cont-1"),
                    h.playback.queueSongIds(),
                )

                // Async replace fetch completes cleanly and replaces the queue.
                replaceGate.complete(
                    Result.success(
                        PluginAlbumDetail(
                            album = alReplace,
                            page = PluginCatalogPage(
                                items = persistentListOf(song("rep-1"), song("rep-2")),
                                page = 1,
                                isEnd = true,
                            ),
                            songsIsEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()
                assertEquals(1, h.playback.playAlbumCalls.size)
                assertEquals(listOf("rep-1", "rep-2"), h.playback.queueSongIds())

                // Direct replace actions (playSongs / playSingleSongOnly) also replace cleanly.
                h.quickPlay.playSongs(listOf(song("direct-1"), song("direct-2")))
                assertEquals(listOf("direct-1", "direct-2"), h.playback.queueSongIds())
                h.quickPlay.playSingleSongOnly(song("solo-1"))
                assertEquals(listOf("solo-1"), h.playback.queueSongIds())
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `async additive fetches commit strictly in click order across out-of-order completion and failure release without cancelling PLAY_NOW`() =
        runTest(StandardTestDispatcher()) {
            val alReplace = album("al-replace", serverAId)
            val alNextA = album("al-next-a", serverAId)
            val plFailF = playlist("pl-fail-f", serverAId)
            val alLaterB = album("al-later-b", serverAId)

            val replaceStarted = CompletableDeferred<Unit>()
            val replaceGate = CompletableDeferred<Result<PluginAlbumDetail>>()
            val nextAStarted = CompletableDeferred<Unit>()
            val nextAGate = CompletableDeferred<Result<PluginAlbumDetail>>()

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> =
                    when (album.id) {
                        "al-replace" -> {
                            replaceStarted.complete(Unit)
                            replaceGate.await()
                        }
                        "al-next-a" -> {
                            nextAStarted.complete(Unit)
                            nextAGate.await()
                        }
                        "al-later-b" -> Result.success(
                            PluginAlbumDetail(
                                album = album,
                                page = PluginCatalogPage(items = persistentListOf(song("b1")), page = 1, isEnd = true),
                                songsIsEnd = true,
                            ),
                        )
                        else -> error("Unexpected album ${album.id}")
                    }

                override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> =
                    Result.failure(IOException("transient-playlist-error"))
            }
            val h = createAppendHarness(sources = listOf(source))
            try {
                h.playback.seedQueue(listOf(song("cur"), song("cont-1")))

                // Start concurrent PLAY_NOW replace fetch.
                h.quickPlay.playAlbumByFetch(alReplace, AlbumQuickPlayMode.PLAY_NOW)
                runCurrent()
                replaceStarted.await()

                // Launch slow A (PLAY_NEXT), failing F (PLAY_LATER), and fast B (PLAY_LATER).
                h.quickPlay.playAlbumByFetch(alNextA, AlbumQuickPlayMode.PLAY_NEXT)
                h.quickPlay.playPlaylistByFetch(plFailF, PlaylistQuickPlayMode.PLAY_LATER)
                h.quickPlay.playAlbumByFetch(alLaterB, AlbumQuickPlayMode.PLAY_LATER)
                runCurrent()
                nextAStarted.await()

                // Fast B must wait behind slow A to preserve click order.
                assertTrue(h.playback.additiveOrder.isEmpty())

                // Release slow A -> A commits first, failing F releases chain cleanly, then B commits second.
                nextAGate.complete(
                    Result.success(
                        PluginAlbumDetail(
                            album = alNextA,
                            page = PluginCatalogPage(items = persistentListOf(song("a1")), page = 1, isEnd = true),
                            songsIsEnd = true,
                        ),
                    ),
                )
                runCurrent()
                assertEquals(listOf("NEXT:a1", "LATER:b1"), h.playback.additiveOrder)
                assertEquals(listOf("cur", "a1", "b1", "cont-1"), h.playback.queueSongIds())

                // Concurrent PLAY_NOW replace fetch must still be alive and commit cleanly.
                replaceGate.complete(
                    Result.success(
                        PluginAlbumDetail(
                            album = alReplace,
                            page = PluginCatalogPage(items = persistentListOf(song("rep-1")), page = 1, isEnd = true),
                            songsIsEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()
                assertEquals(1, h.playback.playAlbumCalls.size)
                assertEquals(listOf("rep-1"), h.playback.queueSongIds())
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `recordPlayNextIntent filters podcasts deduplicates caps at 12 groups by server swallows transient errors and rethrows CancellationException`() =
        runTest(StandardTestDispatcher()) {
            // 1. Podcast filtering, deduplication, 12-track cap, and multi-server grouping.
            val h = createAppendHarness()
            try {
                // Podcast-only playAlbumNext produces zero intent writes.
                h.quickPlay.playAlbumNext(listOf(podcastEpisode("pod-ep-1"), podcastEpisode("pod-ep-2")))
                advanceUntilIdle()
                assertTrue(h.intentWrites.isEmpty())

                // Mix of podcasts, duplicate (serverA, s1), 10 serverA songs, and 5 serverB songs -> capped at 12 total.
                val mixed = buildList {
                    add(podcastEpisode("pod-skip"))
                    add(song("a-1", serverAId))
                    add(song("a-1", serverAId)) // duplicate on serverA
                    for (i in 2..10) add(song("a-$i", serverAId))
                    for (i in 1..5) add(song("b-$i", serverBId))
                }
                h.quickPlay.playAlbumNext(mixed)
                advanceUntilIdle()

                assertEquals(2, h.intentWrites.size)
                val byServer = h.intentWrites.associateBy { it.serverId }
                assertEquals((1..10).map { "a-$it" }, byServer[serverAId]?.songIds)
                assertEquals(listOf("b-1", "b-2"), byServer[serverBId]?.songIds)
                assertTrue(h.intentWrites.all { it.outcome == DailyRecommendationListenEventEntity.PLAY_NEXT })
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }

            // 2. Transient IOException on first server group is swallowed so second server group still executes.
            val hErr = createAppendHarness(
                onRecordIntents = { sid, _, _ ->
                    if (sid == serverAId) throw IOException("transient-store-failure")
                },
            )
            try {
                hErr.quickPlay.playAlbumNext(listOf(song("a-1", serverAId), song("b-1", serverBId)))
                advanceUntilIdle()
                assertEquals(
                    listOf(IntentWrite(serverBId, listOf("b-1"), DailyRecommendationListenEventEntity.PLAY_NEXT)),
                    hErr.intentWrites,
                )
            } finally {
                hErr.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }

            // 3. CancellationException propagates immediately and stops subsequent server groups.
            val serverBCalled = AtomicInteger(0)
            val hCancel = createAppendHarness(
                onRecordIntents = { sid, _, _ ->
                    if (sid == serverAId) throw CancellationException("job-cancelled")
                    serverBCalled.incrementAndGet()
                },
            )
            try {
                hCancel.quickPlay.playAlbumNext(listOf(song("a-1", serverAId), song("b-1", serverBId)))
                advanceUntilIdle()
                assertEquals(0, serverBCalled.get())
                assertTrue(hCancel.intentWrites.isEmpty())
            } finally {
                hCancel.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `enqueueDailyRecommendation records PLAY_NEXT only when next is true and reports unavailable on cross-server mismatch`() =
        runTest(StandardTestDispatcher()) {
            val h = createAppendHarness()
            try {
                h.playback.seedQueue(listOf(song("cur-a", serverAId), song("cont-a", serverAId)))
                val unavailableCount = AtomicInteger(0)

                // next = true -> enqueues via playNext and records PLAY_NEXT intent.
                h.quickPlay.enqueueDailyRecommendation(
                    isCurrent = { true },
                    serverId = serverAId,
                    next = true,
                    fetch = { song("reco-next", serverAId) },
                    onUnavailable = { unavailableCount.incrementAndGet() },
                )
                advanceUntilIdle()
                assertEquals(0, unavailableCount.get())
                assertEquals(listOf("cur-a", "reco-next", "cont-a"), h.playback.queueSongIds())
                assertEquals(
                    listOf(IntentWrite(serverAId, listOf("reco-next"), DailyRecommendationListenEventEntity.PLAY_NEXT)),
                    h.intentWrites,
                )

                // next = false -> enqueues via playLater WITHOUT recording a PLAY_NEXT intent.
                h.quickPlay.enqueueDailyRecommendation(
                    isCurrent = { true },
                    serverId = serverAId,
                    next = false,
                    fetch = { song("reco-later", serverAId) },
                    onUnavailable = { unavailableCount.incrementAndGet() },
                )
                advanceUntilIdle()
                assertEquals(0, unavailableCount.get())
                assertEquals(listOf("cur-a", "reco-next", "reco-later", "cont-a"), h.playback.queueSongIds())
                assertEquals(1, h.intentWrites.size)

                // Cross-server queue mismatch (queue on serverB while daily reco targets serverA) -> invokes onUnavailable.
                h.playback.seedQueue(listOf(song("cur-b", serverBId)))
                h.quickPlay.enqueueDailyRecommendation(
                    isCurrent = { true },
                    serverId = serverAId,
                    next = true,
                    fetch = { song("reco-mismatch", serverAId) },
                    onUnavailable = { unavailableCount.incrementAndGet() },
                )
                advanceUntilIdle()
                assertEquals(1, unavailableCount.get())
                assertEquals(listOf("cur-b"), h.playback.queueSongIds())
                assertEquals(1, h.intentWrites.size)

                // Fetch failure -> invokes onUnavailable without enqueueing.
                h.playback.seedQueue(listOf(song("cur-a2", serverAId)))
                h.quickPlay.enqueueDailyRecommendation(
                    isCurrent = { true },
                    serverId = serverAId,
                    next = true,
                    fetch = { throw IOException("reco-fetch-failed") },
                    onUnavailable = { unavailableCount.incrementAndGet() },
                )
                advanceUntilIdle()
                assertEquals(2, unavailableCount.get())
                assertEquals(listOf("cur-a2"), h.playback.queueSongIds())
                assertEquals(1, h.intentWrites.size)
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }
}
