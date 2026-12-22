package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.podcast
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellationException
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
class PluginSubscribedPodcastsLoaderTest {

    @Test
    fun `refreshEpisodeResumeMapFromStorage cancels on account switch rejects account 1 checkpoints and merges account 2`() =
        runTest(StandardTestDispatcher()) {
            val acc1ResumeStarted = CompletableDeferred<Unit>()
            val acc1ResumeGate = CompletableDeferred<Map<String, EpisodeResumeProgress>>()
            val acc1ResumeCancelled = CompletableDeferred<Boolean>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val acc2Checkpoint = EpisodeResumeProgress(
                episodeId = "ep-acc2-fresh",
                podcastId = "pod-2",
                positionMs = 60_000L,
                durationMs = 240_000L,
                updatedAtMs = 12_000L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            ).apply {
                onLoadEpisodeResumeMap = {
                    if (pmHolder.accountScopeFor(serverAId) == "acc-1") {
                        acc1ResumeStarted.complete(Unit)
                        try {
                            acc1ResumeGate.await()
                        } catch (ce: CancellationException) {
                            acc1ResumeCancelled.complete(true)
                            throw ce
                        }
                    } else {
                        mapOf("ep-acc2-fresh" to acc2Checkpoint)
                    }
                }
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(FakePluginMusicSource(serverAId, fullCapabilities)),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                startObservers = false,
            )
            try {
                h.coordinator.refreshEpisodeResumeMapFromStorage(serverAId)
                runCurrent()
                acc1ResumeStarted.await()

                // Switch to Account 2 and cancel library jobs -> tracked episodeResumeJob cancels immediately.
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                h.coordinator.cancelPluginLibraryJobs()
                runCurrent()
                assertTrue("cancelPluginLibraryJobs must cancel tracked episodeResumeJob", acc1ResumeCancelled.isCompleted)
                h.coordinator.updateState {
                    PluginLibraryState(
                        serverId = serverAId,
                        authRevision = 2L,
                        isLoggedIn = true,
                        supportsUserAuth = true,
                        capabilities = fullCapabilities,
                    )
                }

                acc1ResumeGate.complete(
                    mapOf(
                        "ep-acc1-private" to EpisodeResumeProgress(
                            episodeId = "ep-acc1-private",
                            podcastId = "pod-1",
                            positionMs = 42_000L,
                            durationMs = 120_000L,
                            updatedAtMs = 9_999L,
                        ),
                    ),
                )
                advanceUntilIdle()

                assertNull(
                    "Account 1 episode resume checkpoint must not leak into Account 2 state",
                    h.coordinator.pluginLibraryState.value.episodeResumeMap["ep-acc1-private"],
                )

                // Account 2 reload merges its own checkpoints cleanly.
                h.coordinator.refreshEpisodeResumeMapFromStorage(serverAId)
                advanceUntilIdle()
                assertEquals(acc2Checkpoint, h.coordinator.pluginLibraryState.value.episodeResumeMap["ep-acc2-fresh"])
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `account switch between state update and snapshot write and authRevision bump before cancel block stale subscribed podcasts`() =
        runTest(StandardTestDispatcher()) {
            val calls = AtomicInteger(0)
            val req1Started = CompletableDeferred<Unit>()
            val req1Gate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()
            val req2Started = CompletableDeferred<Unit>()
            val req2Gate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserSubscribedPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> =
                    if (calls.incrementAndGet() == 1) {
                        req1Started.complete(Unit)
                        req1Gate.await()
                    } else {
                        req2Started.complete(Unit)
                        req2Gate.await()
                    }
            }
            var triggerAccountSwitchOnClock = false
            lateinit var h: PluginCoordinatorTestHarness
            h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                clockMs = {
                    if (triggerAccountSwitchOnClock) {
                        triggerAccountSwitchOnClock = false
                        pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                        h.coordinator.cancelPluginLibraryJobs()
                        h.coordinator.updateState {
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
                startObservers = false,
            )
            try {
                // 1. Account switch at clockMs between state update and snapshot save writes 0 snapshots into Account 2.
                h.coordinator.ensurePluginSubscribedPodcastsLoaded(force = true)
                runCurrent()
                req1Started.await()

                triggerAccountSwitchOnClock = true
                req1Gate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(podcast("acc1-private-pod", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                assertTrue(h.coordinator.pluginLibraryState.value.subscribedPodcasts.isEmpty())
                assertNull(storage.subscribedPodcastsFor(serverAId, "acc-2"))
                assertEquals(0, storage.subscribedPodcastsSaveCalls.get())

                // 2. authRevision bump before observer cancellation blocks stale write for Account 2 -> Account 3.
                h.coordinator.ensurePluginSubscribedPodcastsLoaded(force = true)
                runCurrent()
                req2Started.await()

                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-3", bumpRevision = true)
                req2Gate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(podcast("acc2-stale-pod", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                assertTrue(h.coordinator.pluginLibraryState.value.subscribedPodcasts.isEmpty())
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingSubscribedPodcasts)
                assertNull(storage.subscribedPodcastsFor(serverAId, "acc-3"))
                assertEquals(0, storage.subscribedPodcastsSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `auth-free podcast plugin loads paginates and persists snapshot while auth-required logged-out plugin stays idle`() =
        runTest(StandardTestDispatcher()) {
            val authFreeCalls = AtomicInteger(0)
            val authFreeCaps = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsUserAuth = false,
                supportsPodcasts = true,
                supportsUserSubscribedPodcasts = true,
            )
            val authFreeSource = object : FakePluginMusicSource(serverAId, authFreeCaps) {
                override suspend fun getUserSubscribedPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> {
                    authFreeCalls.incrementAndGet()
                    return when (page) {
                        1 -> Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(podcast("free-pod-1", serverAId)),
                                page = 1,
                                isEnd = false,
                            ),
                        )
                        else -> Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(podcast("free-pod-2", serverAId)),
                                page = 2,
                                isEnd = true,
                            ),
                        )
                    }
                }
            }
            val hFree = createPluginCoordinatorHarness(
                sources = listOf(authFreeSource),
                initialState = PluginLibraryState(
                    serverId = serverAId,
                    authRevision = 1L,
                    isLoggedIn = false,
                    supportsUserAuth = false,
                    capabilities = authFreeCaps,
                ),
            )
            try {
                hFree.coordinator.ensurePluginSubscribedPodcastsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(listOf("free-pod-1"), hFree.coordinator.pluginLibraryState.value.subscribedPodcasts.map { it.id })
                assertTrue(hFree.coordinator.pluginLibraryState.value.subscribedPodcasts.all { it.subscribed })
                assertEquals(1, hFree.snapshotStorage.subscribedPodcastsSaveCalls.get())

                hFree.coordinator.loadMorePluginSubscribedPodcasts()
                advanceUntilIdle()
                assertEquals(
                    listOf("free-pod-1", "free-pod-2"),
                    hFree.coordinator.pluginLibraryState.value.subscribedPodcasts.map { it.id },
                )
                assertTrue(hFree.coordinator.pluginLibraryState.value.subscribedPodcastsEnd)
                assertEquals(1, hFree.snapshotStorage.subscribedPodcastsSaveCalls.get())
                assertEquals(2, authFreeCalls.get())
            } finally {
                hFree.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }

            // Auth-required logged-out plugin must NOT invoke source.
            val authReqCalls = AtomicInteger(0)
            val authReqSource = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserSubscribedPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> {
                    authReqCalls.incrementAndGet()
                    return Result.success(PluginCatalogPage(items = persistentListOf(podcast("unexpected")), page = page, isEnd = true))
                }
            }
            val hAuthReq = createPluginCoordinatorHarness(
                sources = listOf(authReqSource),
                initialState = PluginLibraryState(
                    serverId = serverAId,
                    authRevision = 1L,
                    isLoggedIn = false,
                    supportsUserAuth = true,
                    capabilities = fullCapabilities,
                ),
            )
            try {
                hAuthReq.coordinator.ensurePluginSubscribedPodcastsLoaded(force = true)
                advanceUntilIdle()
                assertEquals(0, authReqCalls.get())
                assertTrue(hAuthReq.coordinator.pluginLibraryState.value.subscribedPodcasts.isEmpty())
            } finally {
                hAuthReq.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `hydrated page 1 background refresh avoids flashing loading and page 2 failure retry and duplicate page halt work cleanly`() =
        runTest(StandardTestDispatcher()) {
            val nowMs = AtomicLong(10_000L)
            val page1Started = CompletableDeferred<Unit>()
            val page1Gate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()
            val page2Attempts = AtomicInteger(0)
            val totalCalls = AtomicInteger(0)

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserSubscribedPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> {
                    totalCalls.incrementAndGet()
                    return when (page) {
                        1 -> {
                            page1Started.complete(Unit)
                            page1Gate.await()
                        }
                        2 -> if (page2Attempts.incrementAndGet() == 1) {
                            Result.failure(PluginSourceException(PluginErrorCode.AUTH_EXPIRED, "session expired"))
                        } else {
                            Result.success(
                                PluginCatalogPage(
                                    items = persistentListOf(podcast("pod-2"), podcast("pod-3")),
                                    page = 2,
                                    isEnd = false,
                                ),
                            )
                        }
                        3 -> Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(podcast("pod-1"), podcast("pod-3")),
                                page = 3,
                                isEnd = false,
                            ),
                        )
                        else -> error("Unexpected page $page")
                    }
                }
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                clockMs = { nowMs.get() },
            )
            try {
                // Hydrated page 1 refresh does not flash loading.
                h.coordinator.updateState {
                    it.mergeSubscribedPodcastsPage(
                        PluginCatalogPage(items = persistentListOf(podcast("hydrated-pod")), page = 1, isEnd = true),
                        savedAtEpochMs = 1L,
                    )
                }
                val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
                nowMs.set(favTtlMs + 10_000L)

                h.coordinator.ensurePluginSubscribedPodcastsLoaded(force = false)
                assertFalse(
                    "Hydrated page 1 refresh must not flash isLoadingSubscribedPodcasts",
                    h.coordinator.pluginLibraryState.value.isLoadingSubscribedPodcasts,
                )
                assertEquals(listOf("hydrated-pod"), h.coordinator.pluginLibraryState.value.subscribedPodcasts.map { it.id })

                runCurrent()
                page1Started.await()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingSubscribedPodcasts)

                page1Gate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(podcast("pod-1"), podcast("pod-2")),
                            page = 1,
                            isEnd = false,
                        ),
                    ),
                )
                advanceUntilIdle()
                assertEquals(listOf("pod-1", "pod-2"), h.coordinator.pluginLibraryState.value.subscribedPodcasts.map { it.id })
                assertEquals(1, h.snapshotStorage.subscribedPodcastsSaveCalls.get())

                // Page 2 failure preserves page 1 + sets error & remediation.
                h.coordinator.loadMorePluginSubscribedPodcasts()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("pod-1", "pod-2"), subscribedPodcasts.map { it.id })
                    assertEquals(1, subscribedPodcastsPage)
                    assertFalse(subscribedPodcastsEnd)
                    assertFalse(isLoadingSubscribedPodcasts)
                    assertNotNull(subscribedPodcastsError)
                    assertEquals(PluginErrorRemediation.SIGN_IN, subscribedPodcastsRemediation)
                }

                // Retry page 2 appends pod-3 without overwriting page-1 snapshot.
                h.coordinator.loadMorePluginSubscribedPodcasts()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("pod-1", "pod-2", "pod-3"), subscribedPodcasts.map { it.id })
                    assertEquals(2, subscribedPodcastsPage)
                    assertFalse(subscribedPodcastsEnd)
                    assertNull(subscribedPodcastsError)
                    assertNull(subscribedPodcastsRemediation)
                }
                assertEquals(1, h.snapshotStorage.subscribedPodcastsSaveCalls.get())
                assertEquals(
                    listOf("pod-1", "pod-2"),
                    h.snapshotStorage.subscribedPodcastsFor(serverAId, "acc-1")?.data?.items?.map { it.id },
                )

                // Duplicate page 3 halts pagination.
                h.coordinator.loadMorePluginSubscribedPodcasts()
                advanceUntilIdle()
                assertTrue(h.coordinator.pluginLibraryState.value.subscribedPodcastsEnd)
                val callsAtEnd = totalCalls.get()
                h.coordinator.loadMorePluginSubscribedPodcasts()
                advanceUntilIdle()
                assertEquals("loadMore after subscribedPodcastsEnd must be a no-op", callsAtEnd, totalCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `pre-body invokeOnCompletion overlapping force refresh and cancelPluginLibraryJobs isolate subscribed podcasts without touching recommend podcasts`() =
        runTest(StandardTestDispatcher()) {
            val calls = AtomicInteger(0)
            val req1Started = CompletableDeferred<Unit>()
            val req1Gate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()
            val req2Started = CompletableDeferred<Unit>()
            val req2Gate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()
            val req3Started = CompletableDeferred<Unit>()
            val req3Gate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()

            val resumeStarted = CompletableDeferred<Unit>()
            val resumeGate = CompletableDeferred<Map<String, EpisodeResumeProgress>>()

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserSubscribedPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> =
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
            val storage = AccountScopedFakeSnapshotStorage(resolveAccountScope = { "acc-1" }).apply {
                onLoadEpisodeResumeMap = {
                    resumeStarted.complete(Unit)
                    withContext(NonCancellable) { resumeGate.await() }
                }
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                snapshotStorage = storage,
            )
            try {
                // Seed recommendPodcasts to prove subscribed podcasts loader never disturbs recommendPodcasts.
                h.coordinator.updateState {
                    it.mergeRecommendPodcastsPage(
                        PluginCatalogPage(items = persistentListOf(podcast("rec-keep-1")), page = 1, isEnd = true),
                    )
                }

                // 1. Pre-body cancellation clears isLoadingSubscribedPodcasts via invokeOnCompletion (0 source calls).
                h.coordinator.ensurePluginSubscribedPodcastsLoaded(force = false)
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingSubscribedPodcasts)
                h.coordinatorScope.coroutineContext[Job]!!.cancelChildren()
                advanceUntilIdle()
                assertEquals(0, calls.get())
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingSubscribedPodcasts)
                assertEquals(listOf("rec-keep-1"), h.coordinator.pluginLibraryState.value.recommendPodcasts.map { it.id })

                // 2. Overlapping force refresh: req2 cancels req1 -> req1 late failure + finally must not clear req2 loading.
                h.coordinator.ensurePluginSubscribedPodcastsLoaded(force = false)
                runCurrent()
                req1Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingSubscribedPodcasts)

                h.coordinator.ensurePluginSubscribedPodcastsLoaded(force = true)
                runCurrent()
                req2Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingSubscribedPodcasts)

                req1Gate.complete(Result.failure(IOException("stale-req1-error")))
                runCurrent()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingSubscribedPodcasts)
                assertNull(h.coordinator.pluginLibraryState.value.subscribedPodcastsError)

                req2Gate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(podcast("sub-req2")), page = 1, isEnd = true)),
                )
                advanceUntilIdle()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingSubscribedPodcasts)
                assertEquals(listOf("sub-req2"), h.coordinator.pluginLibraryState.value.subscribedPodcasts.map { it.id })

                // 3. cancelPluginLibraryJobs invalidates both subscribed-podcasts and episode-resume tokens cleanly.
                h.coordinator.updateState {
                    it.copy(subscribedPodcasts = persistentListOf(), subscribedPodcastsPage = 0, subscribedPodcastsSavedAtMs = 0L)
                }
                h.coordinator.ensurePluginSubscribedPodcastsLoaded(force = true)
                h.coordinator.refreshEpisodeResumeMapFromStorage(serverAId)
                runCurrent()
                req3Started.await()
                resumeStarted.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingSubscribedPodcasts)

                h.coordinator.cancelPluginLibraryJobs()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingSubscribedPodcasts)

                val savesBeforeLate = storage.subscribedPodcastsSaveCalls.get()
                req3Gate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(podcast("sub-stale-req3")), page = 1, isEnd = true)),
                )
                resumeGate.complete(
                    mapOf(
                        "ep-stale" to EpisodeResumeProgress(
                            episodeId = "ep-stale",
                            podcastId = "pod-1",
                            positionMs = 10_000L,
                            durationMs = 60_000L,
                            updatedAtMs = 1_000L,
                        ),
                    ),
                )
                advanceUntilIdle()
                assertTrue(h.coordinator.pluginLibraryState.value.subscribedPodcasts.isEmpty())
                assertNull(h.coordinator.pluginLibraryState.value.episodeResumeMap["ep-stale"])
                assertEquals(savesBeforeLate, storage.subscribedPodcastsSaveCalls.get())
                assertEquals(listOf("rec-keep-1"), h.coordinator.pluginLibraryState.value.recommendPodcasts.map { it.id })
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }
}
