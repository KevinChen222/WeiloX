package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.podcast
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginRecommendPodcastsLoaderTest {

    @Test
    fun `concurrent recommend and subscribed podcasts loads isolate loading items and errors in both directions`() =
        runTest(StandardTestDispatcher()) {
            val recCalls = AtomicInteger(0)
            val rec1Started = CompletableDeferred<Unit>()
            val rec1Gate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()
            val rec2Started = CompletableDeferred<Unit>()
            val rec2Gate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()

            val subStarted = CompletableDeferred<Unit>()
            val subGate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getRecommendPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> =
                    if (recCalls.incrementAndGet() == 1) {
                        rec1Started.complete(Unit)
                        rec1Gate.await()
                    } else {
                        rec2Started.complete(Unit)
                        rec2Gate.await()
                    }

                override suspend fun getUserSubscribedPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> {
                    subStarted.complete(Unit)
                    return subGate.await()
                }
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            try {
                // Launch both loaders concurrently.
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = false)
                h.coordinator.ensurePluginSubscribedPodcastsLoaded(force = false)
                runCurrent()
                rec1Started.await()
                subStarted.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingRecommendPodcasts)
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingSubscribedPodcasts)

                // Recommend #1 fails -> subscribed remains loading with null error.
                rec1Gate.complete(Result.failure(IOException("rec-network-error")))
                runCurrent()
                with(h.coordinator.pluginLibraryState.value) {
                    assertFalse(isLoadingRecommendPodcasts)
                    assertNotNull(recommendPodcastsError)
                    assertTrue(isLoadingSubscribedPodcasts)
                    assertNull(subscribedPodcastsError)
                }

                // Retry recommend while subscribed completes -> neither clobbers the other.
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = true)
                runCurrent()
                rec2Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingRecommendPodcasts)
                assertNull(h.coordinator.pluginLibraryState.value.recommendPodcastsError)

                subGate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(podcast("sub-1")), page = 1, isEnd = true)),
                )
                runCurrent()
                with(h.coordinator.pluginLibraryState.value) {
                    assertFalse(isLoadingSubscribedPodcasts)
                    assertEquals(listOf("sub-1"), subscribedPodcasts.map { it.id })
                    assertTrue(isLoadingRecommendPodcasts)
                }

                rec2Gate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(podcast("rec-1")), page = 1, isEnd = true)),
                )
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertFalse(isLoadingRecommendPodcasts)
                    assertNull(recommendPodcastsError)
                    assertEquals(listOf("rec-1"), recommendPodcasts.map { it.id })
                    assertEquals(listOf("sub-1"), subscribedPodcasts.map { it.id })
                }
                assertEquals(1, h.snapshotStorage.subscribedPodcastsSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `logged-out plugin loads and paginates recommend podcasts cleanly and authRevision switch blocks stale writeback`() =
        runTest(StandardTestDispatcher()) {
            val staleStarted = CompletableDeferred<Unit>()
            val staleGate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = false, accountId = null)),
                initialAuthRevision = 1L,
            )
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getRecommendPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> =
                    when (page) {
                        1 -> Result.success(
                            PluginCatalogPage(items = persistentListOf(podcast("guest-rec-1")), page = 1, isEnd = false),
                        )
                        2 -> Result.success(
                            PluginCatalogPage(items = persistentListOf(podcast("guest-rec-2")), page = 2, isEnd = true),
                        )
                        else -> error("Unexpected page $page")
                    }
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                initialState = PluginLibraryState(
                    serverId = serverAId,
                    authRevision = 1L,
                    isLoggedIn = false,
                    supportsUserAuth = true,
                    capabilities = fullCapabilities,
                ),
            )
            try {
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(listOf("guest-rec-1"), h.coordinator.pluginLibraryState.value.recommendPodcasts.map { it.id })
                assertEquals(1, h.coordinator.pluginLibraryState.value.recommendPodcastsPage)

                h.coordinator.loadMorePluginRecommendPodcasts()
                advanceUntilIdle()
                assertEquals(
                    listOf("guest-rec-1", "guest-rec-2"),
                    h.coordinator.pluginLibraryState.value.recommendPodcasts.map { it.id },
                )
                assertTrue(h.coordinator.pluginLibraryState.value.recommendPodcastsEnd)
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }

            // AuthRevision bump before observer cancellation blocks stale writeback.
            val staleSource = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getRecommendPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> {
                    staleStarted.complete(Unit)
                    return staleGate.await()
                }
            }
            val hStale = createPluginCoordinatorHarness(
                sources = listOf(staleSource),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                initialState = PluginLibraryState(
                    serverId = serverAId,
                    authRevision = 1L,
                    isLoggedIn = false,
                    supportsUserAuth = true,
                    capabilities = fullCapabilities,
                ),
            )
            try {
                hStale.coordinator.ensurePluginRecommendPodcastsLoaded(force = true)
                runCurrent()
                staleStarted.await()

                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                staleGate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(podcast("stale-rec")), page = 1, isEnd = true)),
                )
                advanceUntilIdle()
                assertTrue(hStale.coordinator.pluginLibraryState.value.recommendPodcasts.isEmpty())
                assertFalse(hStale.coordinator.pluginLibraryState.value.isLoadingRecommendPodcasts)
            } finally {
                hStale.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `page 2 failure preserves page 1 retry appends page 2 and duplicate page 3 halts pagination`() =
        runTest(StandardTestDispatcher()) {
            val page2Attempts = AtomicInteger(0)
            val totalCalls = AtomicInteger(0)
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getRecommendPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> {
                    totalCalls.incrementAndGet()
                    return when (page) {
                        1 -> Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(podcast("rec-1"), podcast("rec-2")),
                                page = 1,
                                isEnd = false,
                            ),
                        )
                        2 -> if (page2Attempts.incrementAndGet() == 1) {
                            Result.failure(PluginSourceException(PluginErrorCode.SETUP_REQUIRED, "config missing"))
                        } else {
                            Result.success(
                                PluginCatalogPage(
                                    items = persistentListOf(podcast("rec-2"), podcast("rec-3")),
                                    page = 2,
                                    isEnd = false,
                                ),
                            )
                        }
                        3 -> Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(podcast("rec-1"), podcast("rec-3")),
                                page = 3,
                                isEnd = false,
                            ),
                        )
                        else -> error("Unexpected page $page")
                    }
                }
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            try {
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(listOf("rec-1", "rec-2"), h.coordinator.pluginLibraryState.value.recommendPodcasts.map { it.id })
                assertEquals(1, h.coordinator.pluginLibraryState.value.recommendPodcastsPage)
                assertFalse(h.coordinator.pluginLibraryState.value.recommendPodcastsEnd)

                h.coordinator.loadMorePluginRecommendPodcasts()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("rec-1", "rec-2"), recommendPodcasts.map { it.id })
                    assertEquals(1, recommendPodcastsPage)
                    assertFalse(recommendPodcastsEnd)
                    assertFalse(isLoadingRecommendPodcasts)
                    assertNotNull(recommendPodcastsError)
                    assertEquals(PluginErrorRemediation.CONFIGURE_VARS, recommendPodcastsRemediation)
                }

                h.coordinator.loadMorePluginRecommendPodcasts()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("rec-1", "rec-2", "rec-3"), recommendPodcasts.map { it.id })
                    assertEquals(2, recommendPodcastsPage)
                    assertFalse(recommendPodcastsEnd)
                    assertNull(recommendPodcastsError)
                    assertNull(recommendPodcastsRemediation)
                }

                h.coordinator.loadMorePluginRecommendPodcasts()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("rec-1", "rec-2", "rec-3"), recommendPodcasts.map { it.id })
                    assertEquals(3, recommendPodcastsPage)
                    assertTrue(recommendPodcastsEnd)
                }
                val callsAtEnd = totalCalls.get()
                h.coordinator.loadMorePluginRecommendPodcasts()
                advanceUntilIdle()
                assertEquals("loadMore after recommendPodcastsEnd must be a no-op", callsAtEnd, totalCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `non-force ensureLoaded respects recommendPodcastsPage guard and in-flight dedup while force refreshes page 1`() =
        runTest(StandardTestDispatcher()) {
            val calls = AtomicInteger(0)
            val req1Started = CompletableDeferred<Unit>()
            val req1Gate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getRecommendPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> =
                    if (calls.incrementAndGet() == 1) {
                        req1Started.complete(Unit)
                        req1Gate.await()
                    } else {
                        Result.success(
                            PluginCatalogPage(items = persistentListOf(podcast("rec-forced")), page = 1, isEnd = true),
                        )
                    }
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            try {
                // In-flight dedup.
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = false)
                runCurrent()
                req1Started.await()
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = false)
                runCurrent()
                assertEquals(1, calls.get())

                req1Gate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(podcast("rec-initial")), page = 1, isEnd = true)),
                )
                advanceUntilIdle()
                assertEquals(listOf("rec-initial"), h.coordinator.pluginLibraryState.value.recommendPodcasts.map { it.id })

                // Non-force after recommendPodcastsPage > 0 skips network.
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(1, calls.get())

                // Explicit force=true refreshes page 1.
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = true)
                advanceUntilIdle()
                assertEquals(2, calls.get())
                assertEquals(listOf("rec-forced"), h.coordinator.pluginLibraryState.value.recommendPodcasts.map { it.id })
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `pre-body invokeOnCompletion overlapping force refresh and cancelPluginLibraryJobs isolate recommend podcasts token`() =
        runTest(StandardTestDispatcher()) {
            val calls = AtomicInteger(0)
            val req1Started = CompletableDeferred<Unit>()
            val req1Gate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()
            val req2Started = CompletableDeferred<Unit>()
            val req2Gate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()
            val req3Started = CompletableDeferred<Unit>()
            val req3Gate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getRecommendPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> =
                    when (calls.incrementAndGet()) {
                        1 -> {
                            req1Started.complete(Unit)
                            withContext(NonCancellable) { req1Gate.await() }
                        }
                        2 -> {
                            req2Started.complete(Unit)
                            req2Gate.await()
                        }
                        else -> {
                            req3Started.complete(Unit)
                            withContext(NonCancellable) { req3Gate.await() }
                        }
                    }
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            try {
                // 1. Pre-body cancellation clears isLoadingRecommendPodcasts via invokeOnCompletion (0 source calls).
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = false)
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingRecommendPodcasts)
                h.coordinatorScope.coroutineContext[Job]!!.cancelChildren()
                advanceUntilIdle()
                assertEquals(0, calls.get())
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingRecommendPodcasts)

                // 2. Overlapping force refresh: req2 cancels req1 -> req1 late failure + finally must not clear req2 loading.
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = false)
                runCurrent()
                req1Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingRecommendPodcasts)

                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = true)
                runCurrent()
                req2Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingRecommendPodcasts)

                req1Gate.complete(Result.failure(IOException("stale-req1-error")))
                runCurrent()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingRecommendPodcasts)
                assertNull(h.coordinator.pluginLibraryState.value.recommendPodcastsError)

                req2Gate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(podcast("rec-req2")), page = 1, isEnd = true)),
                )
                advanceUntilIdle()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingRecommendPodcasts)
                assertEquals(listOf("rec-req2"), h.coordinator.pluginLibraryState.value.recommendPodcasts.map { it.id })

                // 3. cancelPluginLibraryJobs invalidates token so late req3 cannot write state.
                h.coordinator.updateState {
                    it.copy(recommendPodcasts = persistentListOf(), recommendPodcastsPage = 0)
                }
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = true)
                runCurrent()
                req3Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingRecommendPodcasts)

                h.coordinator.cancelPluginLibraryJobs()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingRecommendPodcasts)

                req3Gate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(podcast("rec-stale-req3")), page = 1, isEnd = true)),
                )
                advanceUntilIdle()
                assertTrue(h.coordinator.pluginLibraryState.value.recommendPodcasts.isEmpty())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }
}
