package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.queue.DualTierQueueManager
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginPlaybackContinuationContext
import com.amplayer.navidrome.core.source.PluginPlaybackContinuationResult
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverBId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.song
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.unusedProxy
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class QuickPlayQueueCoordinatorTest {

    private class ContinuationPlaybackHarnessController(
        val queue: DualTierQueueManager = DualTierQueueManager(),
        private val deferPlaySongs: Boolean = false,
    ) {
        val stateFlow = MutableStateFlow(PlaybackUiState())
        val appendCalls = CopyOnWriteArrayList<Triple<String, List<String>, QueueSourceContext?>>()
        val playSingleSongOnlyCalls = CopyOnWriteArrayList<String>()
        private val pendingPlayActions = ArrayDeque<() -> Unit>()

        fun flushNextPendingPlay(): Boolean {
            val next = pendingPlayActions.removeFirstOrNull() ?: return false
            next()
            return true
        }

        private fun syncState() {
            val snap = queue.snapshot.value
            stateFlow.value = stateFlow.value.copy(
                currentSong = snap.currentItem?.song,
                queueSnapshot = snap,
            )
        }

        @Suppress("UNCHECKED_CAST")
        val proxy: PlaybackController = Proxy.newProxyInstance(
            PlaybackController::class.java.classLoader,
            arrayOf(PlaybackController::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getPlaybackState" -> stateFlow
                "playSongs" -> {
                    val songs = args[0] as List<Song>
                    val startIndex = args[1] as Int
                    val sourceContext = args[2] as QueueSourceContext?
                    val shuffle = args[3] as Boolean
                    val commit = {
                        queue.setQueue(songs, startIndex, sourceContext, shuffle)
                        syncState()
                    }
                    if (deferPlaySongs) pendingPlayActions.addLast(commit) else commit()
                    Unit
                }
                "playSingleSongOnly" -> {
                    val target = args[0] as Song
                    playSingleSongOnlyCalls.add(target.id)
                    queue.setAutoplayEnabled(false)
                    queue.setQueue(listOf(target), startIndex = 0, sourceContext = null, shuffle = false)
                    syncState()
                    Unit
                }
                "appendContinuationSongs" -> {
                    val expectedId = args[0] as String
                    val songs = args[1] as List<Song>
                    val contextUpdate = args[2] as QueueSourceContext?
                    appendCalls.add(Triple(expectedId, songs.map { it.id }, contextUpdate))
                    queue.appendContinuationSongs(expectedId, songs, contextUpdate)
                    syncState()
                    Unit
                }
                else -> error("Unexpected PlaybackController.${method.name}")
            }
        } as PlaybackController
    }

    private class CoordinatorHarness(
        val base: PluginCoordinatorTestHarness,
        val quickPlay: QuickPlayQueueCoordinator,
        val playback: ContinuationPlaybackHarnessController,
    )

    private fun TestScope.createHarness(
        sources: List<MusicSource>,
        isOfflineMode: () -> Boolean = { false },
        deferPlaySongs: Boolean = false,
    ): CoordinatorHarness {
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
            sessionCoordinator = base.sessionCoordinator,
            sourceRegistry = registry,
            isOfflineMode = isOfflineMode,
            getString = { _, _ -> "err" },
            currentPluginLibraryState = { base.coordinator.pluginLibraryState.value },
            updatePluginLibraryState = base.coordinator::updateState,
            onPluginPlaylistSongCountSynced = base.coordinator::syncPlaylistSongCount,
        )
        val playback = ContinuationPlaybackHarnessController(deferPlaySongs = deferPlaySongs)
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
            clockMs = { 20_000L },
            emitMutationNotice = {},
            isOfflineMode = isOfflineMode,
        )
        return CoordinatorHarness(base, quickPlay, playback)
    }

    @Test
    fun `playSongWithContinuation invokes getPlaybackContinuation hook and appends into CONTINUATION with Autoplay off`() =
        runTest(StandardTestDispatcher()) {
            val capturedContexts = CopyOnWriteArrayList<PluginPlaybackContinuationContext>()
            val albumDetailCalls = AtomicInteger(0)
            val p1 = song("bv1_p1", serverAId).copy(albumId = "bv1", expandAlbumOnSinglePlay = true)
            val p2 = song("bv1_p2", serverAId)
            val p3 = song("bv1_p3", serverAId)
            val expectedCtx = QueueSourceContext("BV1 Multi-P", QueueSourceType.ALBUM, "bv1")

            val source = object : FakePluginMusicSource(
                serverAId,
                fullCapabilities.copy(supportsPlaybackContinuation = true),
            ) {
                override suspend fun getPlaybackContinuation(
                    song: Song,
                    context: PluginPlaybackContinuationContext,
                ): Result<PluginPlaybackContinuationResult> {
                    capturedContexts.add(context)
                    return Result.success(
                        PluginPlaybackContinuationResult(
                            songs = persistentListOf(p1, p2, p3, p2),
                            sourceContext = expectedCtx,
                        ),
                    )
                }

                override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> {
                    albumDetailCalls.incrementAndGet()
                    return super.getAlbumDetail(album, page)
                }
            }

            val h = createHarness(listOf(source))
            try {
                assertFalse(h.playback.queue.currentSnapshot.isAutoplayEnabled)
                h.quickPlay.playSongWithContinuation(p1, entryPoint = "search")
                // P1 plays immediately before async hook returns
                assertEquals(listOf("bv1_p1"), h.playback.queue.currentSnapshot.items.map { it.song.id })

                advanceUntilIdle()
                assertEquals(1, capturedContexts.size)
                assertEquals("search", capturedContexts[0].entryPoint)
                assertEquals(0, albumDetailCalls.get())
                val snap = h.playback.queue.currentSnapshot
                assertEquals(listOf("bv1_p1", "bv1_p2", "bv1_p3"), snap.items.map { it.song.id })
                assertEquals(
                    listOf(QueueSection.CURRENT, QueueSection.CONTINUATION, QueueSection.CONTINUATION),
                    snap.items.map { it.section },
                )
                assertEquals(expectedCtx, snap.sourceContext)
                assertFalse(snap.isAutoplayEnabled)
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `playSongWithContinuation falls back to getAlbumDetail slicing strictly after seed when hook is not exported`() =
        runTest(StandardTestDispatcher()) {
            val p1 = song("p1", serverAId).copy(albumId = "alb-multi", albumTitle = "Multi-P Album", expandAlbumOnSinglePlay = true)
            val p2 = song("p2", serverAId).copy(albumId = "alb-multi", albumTitle = "Multi-P Album", expandAlbumOnSinglePlay = true)
            val p3 = song("p3", serverAId).copy(albumId = "alb-multi", albumTitle = "Multi-P Album", expandAlbumOnSinglePlay = true)
            val p4 = song("p4", serverAId).copy(albumId = "alb-multi", albumTitle = "Multi-P Album", expandAlbumOnSinglePlay = true)

            val source = object : FakePluginMusicSource(
                serverAId,
                fullCapabilities.copy(supportsPlaybackContinuation = false),
            ) {
                override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> =
                    Result.success(
                        PluginAlbumDetail(
                            album = album.copy(title = "Full Multi-P Title"),
                            page = PluginCatalogPage(
                                items = persistentListOf(p1, p2, p3, p4),
                                page = 1,
                                isEnd = true,
                            ),
                            songsIsEnd = true,
                        ),
                    )
            }

            val h = createHarness(listOf(source))
            try {
                // Starting at P2 appends only P3 and P4
                h.quickPlay.playSongWithContinuation(p2, entryPoint = "home")
                advanceUntilIdle()
                val snap = h.playback.queue.currentSnapshot
                assertEquals(listOf("p2", "p3", "p4"), snap.items.map { it.song.id })
                assertEquals(
                    listOf(QueueSection.CURRENT, QueueSection.CONTINUATION, QueueSection.CONTINUATION),
                    snap.items.map { it.section },
                )
                assertEquals(
                    QueueSourceContext("Full Multi-P Title", QueueSourceType.ALBUM, "alb-multi"),
                    snap.sourceContext,
                )

                // Starting at the final part P4 appends nothing
                h.quickPlay.playSongWithContinuation(p4, entryPoint = "home")
                advanceUntilIdle()
                assertEquals(listOf("p4"), h.playback.queue.currentSnapshot.items.map { it.song.id })
                assertNull(h.playback.queue.currentSnapshot.sourceContext)
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `stale continuation responses are dropped on queue replacement and cross-server switch`() =
        runTest(StandardTestDispatcher()) {
            val gate1 = CompletableDeferred<Result<PluginPlaybackContinuationResult>>()
            val started1 = CompletableDeferred<Unit>()
            val gate2 = CompletableDeferred<Result<PluginPlaybackContinuationResult>>()
            val started2 = CompletableDeferred<Unit>()
            val s1 = song("s1", serverAId)
            val s2 = song("s2", serverAId)
            val other = song("other", serverAId)

            val source = object : FakePluginMusicSource(
                serverAId,
                fullCapabilities.copy(supportsPlaybackContinuation = true),
            ) {
                override suspend fun getPlaybackContinuation(
                    song: Song,
                    context: PluginPlaybackContinuationContext,
                ): Result<PluginPlaybackContinuationResult> = when (song.id) {
                    "s1" -> {
                        started1.complete(Unit)
                        gate1.await()
                    }
                    "s2" -> {
                        started2.complete(Unit)
                        gate2.await()
                    }
                    else -> Result.success(PluginPlaybackContinuationResult())
                }
            }

            val h = createHarness(listOf(source))
            try {
                // Case 1: Replaced by playSongs before continuation resolves
                h.quickPlay.playSongWithContinuation(s1, entryPoint = "search")
                runCurrent()
                started1.await()

                h.quickPlay.playSongs(listOf(other))
                gate1.complete(Result.success(PluginPlaybackContinuationResult(persistentListOf(song("stale-1", serverAId)))))
                advanceUntilIdle()
                assertEquals(listOf("other"), h.playback.queue.currentSnapshot.items.map { it.song.id })
                assertTrue(h.playback.appendCalls.isEmpty())

                // Case 2: Cross-server session switch cancels pending continuation
                h.quickPlay.playSongWithContinuation(s2, entryPoint = "search")
                runCurrent()
                started2.await()

                h.base.sessionCoordinator.activateServerSession(
                    nextServerId = serverBId,
                    isLocalFolder = false,
                    onSameServerRefreshReset = {},
                )
                h.quickPlay.cancelForSessionSwitch()
                gate2.complete(Result.success(PluginPlaybackContinuationResult(persistentListOf(song("stale-2", serverAId)))))
                advanceUntilIdle()
                assertEquals(listOf("s2"), h.playback.queue.currentSnapshot.items.map { it.song.id })
                assertTrue(h.playback.appendCalls.isEmpty())
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `playSingleSongOnly stays strictly single-track and never expands continuation`() =
        runTest(StandardTestDispatcher()) {
            val hookCalls = AtomicInteger(0)
            val albumCalls = AtomicInteger(0)
            val track = song("solo-1", serverAId).copy(albumId = "alb-1", expandAlbumOnSinglePlay = true)

            val source = object : FakePluginMusicSource(
                serverAId,
                fullCapabilities.copy(supportsPlaybackContinuation = true),
            ) {
                override suspend fun getPlaybackContinuation(
                    song: Song,
                    context: PluginPlaybackContinuationContext,
                ): Result<PluginPlaybackContinuationResult> {
                    hookCalls.incrementAndGet()
                    return Result.success(PluginPlaybackContinuationResult(persistentListOf(song("p2", serverAId))))
                }

                override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> {
                    albumCalls.incrementAndGet()
                    return super.getAlbumDetail(album, page)
                }
            }

            val h = createHarness(listOf(source))
            try {
                h.quickPlay.playSingleSongOnly(track)
                advanceUntilIdle()
                assertEquals(listOf("solo-1"), h.playback.playSingleSongOnlyCalls)
                assertEquals(listOf("solo-1"), h.playback.queue.currentSnapshot.items.map { it.song.id })
                assertEquals(0, hookCalls.get())
                assertEquals(0, albumCalls.get())
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `playSongWithContinuation awaits async playSongs commit when hook returns immediately`() =
        runTest(StandardTestDispatcher()) {
            val p1 = song("bv1_p1", serverAId)
            val p2 = song("bv1_p2", serverAId)
            val p3 = song("bv1_p3", serverAId)
            val expectedCtx = QueueSourceContext("BV1 Multi-P", QueueSourceType.ALBUM, "bv1")

            val source = object : FakePluginMusicSource(
                serverAId,
                fullCapabilities.copy(supportsPlaybackContinuation = true),
            ) {
                override suspend fun getPlaybackContinuation(
                    song: Song,
                    context: PluginPlaybackContinuationContext,
                ): Result<PluginPlaybackContinuationResult> = Result.success(
                    PluginPlaybackContinuationResult(
                        songs = persistentListOf(p2, p3),
                        sourceContext = expectedCtx,
                    ),
                )
            }

            val h = createHarness(listOf(source), deferPlaySongs = true)
            try {
                // Cold start: playSongs has not committed yet when getPlaybackContinuation resolves.
                h.quickPlay.playSongWithContinuation(p1, entryPoint = "search")
                runCurrent()
                advanceTimeBy(200L)
                runCurrent()
                assertNull(h.playback.stateFlow.value.queueSnapshot.currentItem)
                assertTrue(h.playback.appendCalls.isEmpty())

                // Once PlaybackEngine commits playSongs asynchronously, continuation appends cleanly.
                assertTrue(h.playback.flushNextPendingPlay())
                advanceUntilIdle()
                val firstQueueItemId = h.playback.queue.currentSnapshot.currentItem!!.queueItemId
                assertEquals(1, h.playback.appendCalls.size)
                assertEquals(firstQueueItemId, h.playback.appendCalls[0].first)
                assertEquals(listOf("bv1_p1", "bv1_p2", "bv1_p3"), h.playback.queue.currentSnapshot.items.map { it.song.id })
                assertEquals(
                    listOf(QueueSection.CURRENT, QueueSection.CONTINUATION, QueueSection.CONTINUATION),
                    h.playback.queue.currentSnapshot.items.map { it.section },
                )
                assertEquals(expectedCtx, h.playback.queue.currentSnapshot.sourceContext)

                // Re-playing the same song waits for a new queueItemId rather than matching previousQueueItemId.
                h.quickPlay.playSongWithContinuation(p1, entryPoint = "search")
                runCurrent()
                assertEquals(1, h.playback.appendCalls.size)

                assertTrue(h.playback.flushNextPendingPlay())
                advanceUntilIdle()
                val secondQueueItemId = h.playback.queue.currentSnapshot.currentItem!!.queueItemId
                assertNotEquals(firstQueueItemId, secondQueueItemId)
                assertEquals(2, h.playback.appendCalls.size)
                assertEquals(secondQueueItemId, h.playback.appendCalls[1].first)
                assertEquals(listOf("bv1_p1", "bv1_p2", "bv1_p3"), h.playback.queue.currentSnapshot.items.map { it.song.id })
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `rapid song switch cancels pending async playSongs continuation wait and blocks stale append`() =
        runTest(StandardTestDispatcher()) {
            val s1 = song("s1", serverAId)
            val s1Next = song("s1_p2", serverAId)
            val s2 = song("s2", serverAId)
            val s2Next = song("s2_p2", serverAId)

            val source = object : FakePluginMusicSource(
                serverAId,
                fullCapabilities.copy(supportsPlaybackContinuation = true),
            ) {
                override suspend fun getPlaybackContinuation(
                    song: Song,
                    context: PluginPlaybackContinuationContext,
                ): Result<PluginPlaybackContinuationResult> = when (song.id) {
                    "s1" -> Result.success(PluginPlaybackContinuationResult(persistentListOf(s1Next)))
                    "s2" -> Result.success(PluginPlaybackContinuationResult(persistentListOf(s2Next)))
                    else -> Result.success(PluginPlaybackContinuationResult())
                }
            }

            val h = createHarness(listOf(source), deferPlaySongs = true)
            try {
                // S1 continuation resolves immediately and awaits S1's async playSongs commit.
                h.quickPlay.playSongWithContinuation(s1, entryPoint = "search")
                runCurrent()
                assertTrue(h.playback.appendCalls.isEmpty())

                // Rapid switch to S2 cancels S1's continuation wait before S1 commits.
                h.quickPlay.playSongWithContinuation(s2, entryPoint = "search")
                runCurrent()

                // S1's earlier queued playSongs commits first: neither S1 nor S2 may append to it.
                assertTrue(h.playback.flushNextPendingPlay())
                runCurrent()
                assertEquals(listOf("s1"), h.playback.queue.currentSnapshot.items.map { it.song.id })
                assertTrue(h.playback.appendCalls.isEmpty())

                // S2's playSongs commits next: only S2's continuation appends.
                assertTrue(h.playback.flushNextPendingPlay())
                advanceUntilIdle()
                assertEquals(1, h.playback.appendCalls.size)
                assertEquals(listOf("s2_p2"), h.playback.appendCalls[0].second)
                assertEquals(listOf("s2", "s2_p2"), h.playback.queue.currentSnapshot.items.map { it.song.id })
                assertEquals(
                    listOf(QueueSection.CURRENT, QueueSection.CONTINUATION),
                    h.playback.queue.currentSnapshot.items.map { it.section },
                )
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }
}
