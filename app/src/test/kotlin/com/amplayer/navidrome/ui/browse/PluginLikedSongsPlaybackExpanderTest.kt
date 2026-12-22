package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverB
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverBId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.song
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.unusedProxy
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginLikedSongsPlaybackExpanderTest {

    private data class PlaySongsCall(
        val songIds: List<String>,
        val startIndex: Int,
        val sourceContext: QueueSourceContext?,
        val shuffle: Boolean,
    )

    private class RecordingLikedPlaybackController {
        val playSongsCalls = CopyOnWriteArrayList<PlaySongsCall>()

        @Suppress("UNCHECKED_CAST")
        val proxy: PlaybackController = Proxy.newProxyInstance(
            PlaybackController::class.java.classLoader,
            arrayOf(PlaybackController::class.java),
        ) { _, method, args ->
            when (method.name) {
                "playSongs" -> {
                    val songs = args[0] as List<Song>
                    val startIndex = args[1] as Int
                    val sourceContext = args[2] as QueueSourceContext?
                    val shuffle = args[3] as Boolean
                    playSongsCalls.add(
                        PlaySongsCall(
                            songIds = songs.map { it.id },
                            startIndex = startIndex,
                            sourceContext = sourceContext,
                            shuffle = shuffle,
                        ),
                    )
                    Unit
                }
                else -> error("Unexpected PlaybackController.${method.name}")
            }
        } as PlaybackController
    }

    private class QuickPlayLikedHarness(
        val base: PluginCoordinatorTestHarness,
        val quickPlay: QuickPlayQueueCoordinator,
        val playback: RecordingLikedPlaybackController,
    )

    private fun TestScope.createQuickPlayHarness(
        sources: List<MusicSource>,
        pluginManagerHolder: FakePluginManagerHolder? = null,
        snapshotStorage: AccountScopedFakeSnapshotStorage = AccountScopedFakeSnapshotStorage(
            resolveAccountScope = { sid -> pluginManagerHolder?.accountScopeFor(sid) ?: "acc-1" },
        ),
        clockMs: () -> Long = { 10_000L },
    ): QuickPlayLikedHarness {
        val base = createPluginCoordinatorHarness(
            sources = sources,
            initialServer = serverA,
            pluginManagerHolder = pluginManagerHolder,
            snapshotStorage = snapshotStorage,
            clockMs = clockMs,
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
        val playback = RecordingLikedPlaybackController()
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
            clockMs = clockMs,
            emitMutationNotice = {},
        )
        return QuickPlayLikedHarness(base, quickPlay, playback)
    }

    @Test
    fun `cold multi-page expansion writes page 1 snapshot once resumes partial state halts on duplicate page 3 and handles empty or page 2 failure`() =
        runTest(StandardTestDispatcher()) {
            // 1. Cold expansion: page 1 -> page 2 -> duplicate page 3 halts; page-1 snapshot persisted exactly once.
            val page1Calls = AtomicInteger(0)
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> = when (page) {
                    1 -> {
                        page1Calls.incrementAndGet()
                        Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(song("l1"), song("l2")),
                                page = 1,
                                isEnd = false,
                            ),
                        )
                    }
                    2 -> Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(song("l2"), song("l3")),
                            page = 2,
                            isEnd = false,
                        ),
                    )
                    3 -> Result.success(
                        // Repeated earlier page with isEnd=false must halt pagination cleanly.
                        PluginCatalogPage(
                            items = persistentListOf(song("l1"), song("l3")),
                            page = 3,
                            isEnd = false,
                        ),
                    )
                    else -> error("Unexpected page $page")
                }
            }
            val h = createQuickPlayHarness(listOf(source))
            try {
                val started = h.quickPlay.shuffleFavoriteSongs(serverAId)
                advanceUntilIdle()

                assertTrue(started)
                assertEquals(1, page1Calls.get())
                assertEquals(1, h.base.snapshotStorage.likedSongsSaveCalls.get())
                assertEquals(
                    listOf("l1", "l2"),
                    h.base.snapshotStorage.likedSongsFor(serverAId, "acc-1")?.data?.items?.map { it.id },
                )
                assertEquals(1, h.playback.playSongsCalls.size)
                assertEquals(listOf("l1", "l2", "l3"), h.playback.playSongsCalls[0].songIds)
                assertTrue(h.playback.playSongsCalls[0].shuffle)
                assertFalse(h.base.coordinator.pluginLibraryState.value.isLoadingLikedSongs)
                assertTrue(h.base.coordinator.pluginLibraryState.value.likedSongsEnd)
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }

            // 2. Partial already-loaded state resumption via playPluginLikedSongs skips page 1 and preserves startIndex.
            val partialP1Calls = AtomicInteger(0)
            val partialP2Calls = AtomicInteger(0)
            val partialSource = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> = when (page) {
                    1 -> {
                        partialP1Calls.incrementAndGet()
                        error("Page 1 must not be re-fetched when already loaded")
                    }
                    2 -> {
                        partialP2Calls.incrementAndGet()
                        Result.success(
                            PluginCatalogPage(items = persistentListOf(song("p2-1")), page = 2, isEnd = true),
                        )
                    }
                    else -> error("Unexpected page $page")
                }
            }
            val hPartial = createQuickPlayHarness(listOf(partialSource))
            try {
                val page1Songs = persistentListOf(song("p1-1"), song("p1-2"))
                hPartial.base.coordinator.updateState {
                    it.mergeLikedSongsPage(
                        PluginCatalogPage(items = page1Songs, page = 1, isEnd = false),
                        savedAtEpochMs = 5_000L,
                    )
                }

                hPartial.quickPlay.playPluginLikedSongs(songs = page1Songs, startIndex = 1, shuffle = false)
                advanceUntilIdle()

                assertEquals(0, partialP1Calls.get())
                assertEquals(1, partialP2Calls.get())
                assertEquals(1, hPartial.playback.playSongsCalls.size)
                assertEquals(listOf("p1-1", "p1-2", "p2-1"), hPartial.playback.playSongsCalls[0].songIds)
                assertEquals(1, hPartial.playback.playSongsCalls[0].startIndex)
                assertFalse(hPartial.playback.playSongsCalls[0].shuffle)
                assertFalse(hPartial.base.coordinator.pluginLibraryState.value.isLoadingLikedSongs)
            } finally {
                hPartial.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }

            // 3. Page-2 failure preserves page-1 tracks, clears isLoadingLikedSongs, and commits playback.
            val failP2Source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> = when (page) {
                    1 -> Result.success(
                        PluginCatalogPage(items = persistentListOf(song("f1"), song("f2")), page = 1, isEnd = false),
                    )
                    2 -> Result.failure(IOException("liked-page2-fail"))
                    else -> error("Unexpected page $page")
                }
            }
            val hFailP2 = createQuickPlayHarness(listOf(failP2Source))
            try {
                val started = hFailP2.quickPlay.shuffleFavoriteSongs(serverAId)
                advanceUntilIdle()

                assertTrue(started)
                assertEquals(1, hFailP2.playback.playSongsCalls.size)
                assertEquals(listOf("f1", "f2"), hFailP2.playback.playSongsCalls[0].songIds)
                assertFalse(hFailP2.base.coordinator.pluginLibraryState.value.isLoadingLikedSongs)
            } finally {
                hFailP2.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }

            // 4. Empty liked songs returns false from shuffleFavoriteSongs with 0 playback commits.
            val emptySource = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> =
                    Result.success(PluginCatalogPage(items = persistentListOf(), page = 1, isEnd = true))
            }
            val hEmpty = createQuickPlayHarness(listOf(emptySource))
            try {
                val started = hEmpty.quickPlay.shuffleFavoriteSongs(serverAId)
                advanceUntilIdle()

                assertFalse(started)
                assertEquals(0, hEmpty.playback.playSongsCalls.size)
            } finally {
                hEmpty.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `source switch and same-server re-login at clockMs or mid-page-2 abort with zero stale writes or playback commits`() =
        runTest(StandardTestDispatcher()) {
            // 1. Source switch A -> B mid-page-2 expansion.
            val switchP2Started = CompletableDeferred<Unit>()
            val switchP2Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val sourceA = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> = when (page) {
                    1 -> Result.success(
                        PluginCatalogPage(items = persistentListOf(song("a1")), page = 1, isEnd = false),
                    )
                    else -> {
                        switchP2Started.complete(Unit)
                        withContext(NonCancellable) { switchP2Gate.await() }
                    }
                }
            }
            val sourceB = FakePluginMusicSource(serverBId, fullCapabilities)
            val hSwitch = createQuickPlayHarness(listOf(sourceA, sourceB))
            try {
                val deferred = async { hSwitch.quickPlay.shuffleFavoriteSongs(serverAId) }
                runCurrent()
                switchP2Started.await()

                hSwitch.base.sessionCoordinator.prepareSwitch(serverBId)
                hSwitch.base.activeServer.value = serverB
                switchP2Gate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(song("a2-stale")), page = 2, isEnd = true)),
                )
                advanceUntilIdle()

                assertFalse(deferred.await())
                assertEquals(0, hSwitch.playback.playSongsCalls.size)
                assertEquals(listOf("a1"), hSwitch.base.coordinator.pluginLibraryState.value.likedSongs.map { it.id })
            } finally {
                hSwitch.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }

            // 2. Same-server re-login triggered at clockMs() between page-1 return and state/snapshot write.
            val p1Started = CompletableDeferred<Unit>()
            val p1Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val pmClock = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storageClock = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmClock.accountScopeFor(sid) },
            )
            val clockSource = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> {
                    p1Started.complete(Unit)
                    return p1Gate.await()
                }
            }
            var triggerSwitchOnClock = false
            lateinit var hClock: QuickPlayLikedHarness
            hClock = createQuickPlayHarness(
                sources = listOf(clockSource),
                pluginManagerHolder = pmClock,
                snapshotStorage = storageClock,
                clockMs = {
                    if (triggerSwitchOnClock) {
                        triggerSwitchOnClock = false
                        pmClock.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                        hClock.base.coordinator.updateState {
                            PluginLibraryState(
                                serverId = serverAId,
                                authRevision = 2L,
                                isLoggedIn = true,
                                supportsUserAuth = true,
                                capabilities = fullCapabilities,
                            )
                        }
                    }
                    20_000L
                },
            )
            try {
                val shuffleDeferred = async { hClock.quickPlay.shuffleFavoriteSongs(serverAId) }
                runCurrent()
                p1Started.await()

                triggerSwitchOnClock = true
                p1Gate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(song("acc1-private-like")),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                assertFalse(shuffleDeferred.await())
                assertEquals(0, hClock.playback.playSongsCalls.size)
                assertTrue(hClock.base.coordinator.pluginLibraryState.value.likedSongs.isEmpty())
                assertNull(storageClock.likedSongsFor(serverAId, "acc-2"))
                assertEquals(0, storageClock.likedSongsSaveCalls.get())
            } finally {
                hClock.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }

            // 3. Same-server re-login mid-page-2 expansion aborts cleanly with zero stale writes or playback commits.
            val p2Started = CompletableDeferred<Unit>()
            val p2Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val pmP2 = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val p2Source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> {
                    p2Started.complete(Unit)
                    return withContext(NonCancellable) { p2Gate.await() }
                }
            }
            val hP2 = createQuickPlayHarness(listOf(p2Source), pluginManagerHolder = pmP2)
            try {
                val page1 = persistentListOf(song("acc1-p1"))
                hP2.base.coordinator.updateState {
                    it.mergeLikedSongsPage(
                        PluginCatalogPage(items = page1, page = 1, isEnd = false),
                        savedAtEpochMs = 5_000L,
                    )
                }

                hP2.quickPlay.playPluginLikedSongs(songs = page1, startIndex = 0, shuffle = false)
                runCurrent()
                p2Started.await()

                pmP2.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                hP2.base.coordinator.updateState {
                    PluginLibraryState(
                        serverId = serverAId,
                        authRevision = 2L,
                        isLoggedIn = true,
                        supportsUserAuth = true,
                        capabilities = fullCapabilities,
                    )
                }
                p2Gate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(song("acc1-stale-p2")), page = 2, isEnd = true)),
                )
                advanceUntilIdle()

                assertEquals(0, hP2.playback.playSongsCalls.size)
                assertTrue(hP2.base.coordinator.pluginLibraryState.value.likedSongs.isEmpty())
            } finally {
                hP2.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `slow liked-songs replace superseded by direct playSongs never steals playback queue`() =
        runTest(StandardTestDispatcher()) {
            val slowStarted = CompletableDeferred<Unit>()
            val slowGate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> {
                    slowStarted.complete(Unit)
                    return withContext(NonCancellable) { slowGate.await() }
                }
            }
            val h = createQuickPlayHarness(listOf(source))
            try {
                val page1 = persistentListOf(song("liked-1"), song("liked-2"))
                h.base.coordinator.updateState {
                    it.mergeLikedSongsPage(
                        PluginCatalogPage(items = page1, page = 1, isEnd = false),
                        savedAtEpochMs = 5_000L,
                    )
                }

                // Launch slow liked-songs expansion (startIndex=1).
                h.quickPlay.playPluginLikedSongs(songs = page1, startIndex = 1, shuffle = false)
                runCurrent()
                slowStarted.await()
                assertTrue(h.base.coordinator.pluginLibraryState.value.isLoadingLikedSongs)

                // User taps another song directly -> commits immediately and supersedes liked-songs expansion.
                h.quickPlay.playSongs(songs = listOf(song("target-b1"), song("target-b2")), startIndex = 1, shuffle = true)
                runCurrent()
                assertEquals(1, h.playback.playSongsCalls.size)
                assertEquals(listOf("target-b1", "target-b2"), h.playback.playSongsCalls[0].songIds)
                assertEquals(1, h.playback.playSongsCalls[0].startIndex)
                assertTrue(h.playback.playSongsCalls[0].shuffle)

                // Slow liked-songs expansion completes late -> must never steal queue; loading flag clears.
                slowGate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(song("liked-3")), page = 2, isEnd = true)),
                )
                advanceUntilIdle()

                assertEquals(1, h.playback.playSongsCalls.size)
                assertEquals(listOf("target-b1", "target-b2"), h.playback.playSongsCalls[0].songIds)
                assertFalse(h.base.coordinator.pluginLibraryState.value.isLoadingLikedSongs)
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `expansion cancels active library liked-songs load before expanding without leaving dangling loading flag`() =
        runTest(StandardTestDispatcher()) {
            val libraryCallStarted = CompletableDeferred<Unit>()
            val libraryCallCancelled = CompletableDeferred<Unit>()
            val libraryGate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val callCount = AtomicInteger(0)

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> =
                    if (callCount.incrementAndGet() == 1) {
                        libraryCallStarted.complete(Unit)
                        try {
                            libraryGate.await()
                        } catch (ce: CancellationException) {
                            libraryCallCancelled.complete(Unit)
                            throw ce
                        }
                    } else {
                        Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(song("expanded-1"), song("expanded-2")),
                                page = 1,
                                isEnd = true,
                            ),
                        )
                    }
            }
            val h = createQuickPlayHarness(listOf(source))
            try {
                // Start background library liked-songs load (in flight, isLoadingLikedSongs=true).
                h.base.coordinator.ensurePluginLikedSongsLoaded(force = false)
                runCurrent()
                libraryCallStarted.await()
                assertTrue(h.base.coordinator.pluginLibraryState.value.isLoadingLikedSongs)

                // Start playback expansion -> must cancel library liked-songs load and finish cleanly.
                val started = h.quickPlay.shuffleFavoriteSongs(serverAId)
                advanceUntilIdle()

                assertTrue(libraryCallCancelled.isCompleted)
                assertTrue(started)
                assertFalse(h.base.coordinator.pluginLibraryState.value.isLoadingLikedSongs)
                assertEquals(1, h.playback.playSongsCalls.size)
                assertEquals(listOf("expanded-1", "expanded-2"), h.playback.playSongsCalls[0].songIds)
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }
}
