package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.source.PluginCustomSectionPage
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.customSection
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.song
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
class PluginCustomSectionsLoaderTest {

    @Test
    fun `same-section force refresh cancels req1 and late req1 failure does not clear req2 loading or overwrite items`() =
        runTest(StandardTestDispatcher()) {
            val alphaCalls = AtomicInteger(0)
            val req1Started = CompletableDeferred<Unit>()
            val req1Gate = CompletableDeferred<Result<PluginCustomSectionPage>>()
            val req2Started = CompletableDeferred<Unit>()
            val req2Gate = CompletableDeferred<Result<PluginCustomSectionPage>>()

            val sectionAlpha = customSection("alpha")
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getLibrarySectionItems(
                    section: PluginLibrarySectionSpec,
                    page: Int,
                ): Result<PluginCustomSectionPage> =
                    when (alphaCalls.incrementAndGet()) {
                        1 -> {
                            req1Started.complete(Unit)
                            withContext(NonCancellable) { req1Gate.await() }
                        }
                        else -> {
                            req2Started.complete(Unit)
                            req2Gate.await()
                        }
                    }
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            try {
                h.coordinator.ensurePluginCustomSectionLoaded(sectionAlpha, force = false)
                runCurrent()
                req1Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.customSectionState("alpha").isLoading)

                // Force refresh cancels req1 and issues req2.
                h.coordinator.ensurePluginCustomSectionLoaded(sectionAlpha, force = true)
                runCurrent()
                req2Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.customSectionState("alpha").isLoading)

                // Non-force call while req2 is active is deduplicated.
                h.coordinator.ensurePluginCustomSectionLoaded(sectionAlpha, force = false)
                runCurrent()
                assertEquals(2, alphaCalls.get())

                // Late req1 failure + finally must not clear req2 loading or write req1 error.
                req1Gate.complete(Result.failure(IOException("stale-alpha-req1")))
                runCurrent()
                with(h.coordinator.pluginLibraryState.value.customSectionState("alpha")) {
                    assertTrue(isLoading)
                    assertNull(errorMessage)
                    assertTrue(songs.isEmpty())
                }

                req2Gate.complete(
                    Result.success(
                        PluginCustomSectionPage(
                            songs = persistentListOf(song("alpha-req2")),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value.customSectionState("alpha")) {
                    assertFalse(isLoading)
                    assertNull(errorMessage)
                    assertEquals(listOf("alpha-req2"), songs.map { it.id })
                    assertEquals(1, page)
                }

                // Non-force after page > 0 skips network.
                h.coordinator.ensurePluginCustomSectionLoaded(sectionAlpha, force = false)
                advanceUntilIdle()
                assertEquals(2, alphaCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `parallel distinct sections alpha and beta isolate force refresh failure and completion`() =
        runTest(StandardTestDispatcher()) {
            val alphaCalls = AtomicInteger(0)
            val betaCalls = AtomicInteger(0)
            val alpha1Started = CompletableDeferred<Unit>()
            val alpha1Gate = CompletableDeferred<Result<PluginCustomSectionPage>>()
            val alpha2Started = CompletableDeferred<Unit>()
            val alpha2Gate = CompletableDeferred<Result<PluginCustomSectionPage>>()
            val betaStarted = CompletableDeferred<Unit>()
            val betaGate = CompletableDeferred<Result<PluginCustomSectionPage>>()

            val sectionAlpha = customSection("alpha")
            val sectionBeta = customSection("beta")
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getLibrarySectionItems(
                    section: PluginLibrarySectionSpec,
                    page: Int,
                ): Result<PluginCustomSectionPage> = when (section.id) {
                    "alpha" -> if (alphaCalls.incrementAndGet() == 1) {
                        alpha1Started.complete(Unit)
                        alpha1Gate.await()
                    } else {
                        alpha2Started.complete(Unit)
                        alpha2Gate.await()
                    }
                    "beta" -> {
                        betaCalls.incrementAndGet()
                        betaStarted.complete(Unit)
                        betaGate.await()
                    }
                    else -> error("Unexpected section ${section.id}")
                }
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            try {
                h.coordinator.ensurePluginCustomSectionLoaded(sectionAlpha, force = false)
                h.coordinator.ensurePluginCustomSectionLoaded(sectionBeta, force = false)
                runCurrent()
                alpha1Started.await()
                betaStarted.await()
                assertTrue(h.coordinator.pluginLibraryState.value.customSectionState("alpha").isLoading)
                assertTrue(h.coordinator.pluginLibraryState.value.customSectionState("beta").isLoading)

                // Force refresh alpha -> beta stays active and untouched.
                h.coordinator.ensurePluginCustomSectionLoaded(sectionAlpha, force = true)
                runCurrent()
                alpha2Started.await()
                assertEquals(2, alphaCalls.get())
                assertEquals(1, betaCalls.get())
                assertTrue(h.coordinator.pluginLibraryState.value.customSectionState("beta").isLoading)

                // Alpha #2 fails -> beta remains loading with null error.
                alpha2Gate.complete(
                    Result.failure(PluginSourceException(PluginErrorCode.SETUP_REQUIRED, "alpha missing config")),
                )
                runCurrent()
                with(h.coordinator.pluginLibraryState.value) {
                    assertFalse(customSectionState("alpha").isLoading)
                    assertNotNull(customSectionState("alpha").errorMessage)
                    assertEquals(PluginErrorRemediation.CONFIGURE_VARS, customSectionState("alpha").errorRemediation)
                    assertTrue(customSectionState("beta").isLoading)
                    assertNull(customSectionState("beta").errorMessage)
                }

                // Beta completes cleanly without clearing alpha's error.
                betaGate.complete(
                    Result.success(
                        PluginCustomSectionPage(
                            songs = persistentListOf(song("beta-1")),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertFalse(customSectionState("beta").isLoading)
                    assertEquals(listOf("beta-1"), customSectionState("beta").songs.map { it.id })
                    assertNotNull(customSectionState("alpha").errorMessage)
                    assertTrue(customSectionState("alpha").songs.isEmpty())
                }
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `global cancelPluginLibraryJobs followed by rebuilding same section prevents old completion from clearing or overwriting rebuilt job`() =
        runTest(StandardTestDispatcher()) {
            val alphaCalls = AtomicInteger(0)
            val alphaOldStarted = CompletableDeferred<Unit>()
            val alphaOldGate = CompletableDeferred<Result<PluginCustomSectionPage>>()
            val alphaRebuiltStarted = CompletableDeferred<Unit>()
            val alphaRebuiltGate = CompletableDeferred<Result<PluginCustomSectionPage>>()

            val betaOldStarted = CompletableDeferred<Unit>()
            val betaOldGate = CompletableDeferred<Result<PluginCustomSectionPage>>()

            val sectionAlpha = customSection("alpha")
            val sectionBeta = customSection("beta")
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getLibrarySectionItems(
                    section: PluginLibrarySectionSpec,
                    page: Int,
                ): Result<PluginCustomSectionPage> = when (section.id) {
                    "alpha" -> if (alphaCalls.incrementAndGet() == 1) {
                        alphaOldStarted.complete(Unit)
                        withContext(NonCancellable) { alphaOldGate.await() }
                    } else {
                        alphaRebuiltStarted.complete(Unit)
                        alphaRebuiltGate.await()
                    }
                    "beta" -> {
                        betaOldStarted.complete(Unit)
                        withContext(NonCancellable) { betaOldGate.await() }
                    }
                    else -> error("Unexpected section ${section.id}")
                }
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            try {
                h.coordinator.ensurePluginCustomSectionLoaded(sectionAlpha, force = false)
                h.coordinator.ensurePluginCustomSectionLoaded(sectionBeta, force = false)
                runCurrent()
                alphaOldStarted.await()
                betaOldStarted.await()
                assertTrue(h.coordinator.pluginLibraryState.value.customSectionState("alpha").isLoading)
                assertTrue(h.coordinator.pluginLibraryState.value.customSectionState("beta").isLoading)

                // Global cancel clears loading flags, bumps all tokens, and clears activeJobs before cancelling.
                h.coordinator.cancelPluginLibraryJobs()
                assertFalse(h.coordinator.pluginLibraryState.value.customSectionState("alpha").isLoading)
                assertFalse(h.coordinator.pluginLibraryState.value.customSectionState("beta").isLoading)

                // Immediately rebuild alpha before old jobs finish their NonCancellable cleanup.
                h.coordinator.ensurePluginCustomSectionLoaded(sectionAlpha, force = false)
                runCurrent()
                alphaRebuiltStarted.await()
                assertTrue(h.coordinator.pluginLibraryState.value.customSectionState("alpha").isLoading)

                // Late completions from old alpha and beta must not revive stale items, clear rebuilt loading,
                // or remove rebuilt alpha's activeJobs entry.
                alphaOldGate.complete(
                    Result.success(
                        PluginCustomSectionPage(
                            songs = persistentListOf(song("stale-alpha-old")),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                betaOldGate.complete(
                    Result.success(
                        PluginCustomSectionPage(
                            songs = persistentListOf(song("stale-beta-old")),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                runCurrent()
                with(h.coordinator.pluginLibraryState.value) {
                    assertTrue(customSectionState("alpha").isLoading)
                    assertTrue(customSectionState("alpha").songs.isEmpty())
                    assertFalse(customSectionState("beta").isLoading)
                    assertTrue(customSectionState("beta").songs.isEmpty())
                }

                // Rebuilt alpha must still be tracked as active so non-force dedup prevents a duplicate launch.
                h.coordinator.ensurePluginCustomSectionLoaded(sectionAlpha, force = false)
                runCurrent()
                assertEquals(2, alphaCalls.get())

                alphaRebuiltGate.complete(
                    Result.success(
                        PluginCustomSectionPage(
                            songs = persistentListOf(song("fresh-alpha-rebuilt")),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value.customSectionState("alpha")) {
                    assertFalse(isLoading)
                    assertEquals(listOf("fresh-alpha-rebuilt"), songs.map { it.id })
                    assertEquals(1, page)
                }
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `same-name section across accounts blocks stale Account 1 writeback and enforces requiresAuth gating`() =
        runTest(StandardTestDispatcher()) {
            // 1. Account 1 -> Account 2 switch via startObservers(): Account 1 late result never leaks into Account 2.
            val observerCalls = AtomicInteger(0)
            val acc1Started = CompletableDeferred<Unit>()
            val acc1Gate = CompletableDeferred<Result<PluginCustomSectionPage>>()
            val authSection = customSection("same-id", requiresAuth = true)

            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val observerSource = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getLibrarySectionItems(
                    section: PluginLibrarySectionSpec,
                    page: Int,
                ): Result<PluginCustomSectionPage> =
                    if (observerCalls.incrementAndGet() == 1) {
                        acc1Started.complete(Unit)
                        withContext(NonCancellable) { acc1Gate.await() }
                    } else {
                        Result.success(
                            PluginCustomSectionPage(
                                songs = persistentListOf(song("acc2-song")),
                                page = 1,
                                isEnd = true,
                            ),
                        )
                    }
            }
            val hObserver = createPluginCoordinatorHarness(
                sources = listOf(observerSource),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                initialState = PluginLibraryState(
                    serverId = serverAId,
                    authRevision = 1L,
                    isLoggedIn = true,
                    supportsUserAuth = true,
                    capabilities = fullCapabilities,
                ),
            )
            try {
                hObserver.coordinator.startObservers()
                runCurrent()

                hObserver.coordinator.ensurePluginCustomSectionLoaded(authSection, force = true)
                runCurrent()
                acc1Started.await()

                // Switch to Account 2 (authRevision 1 -> 2).
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                runCurrent()
                assertEquals(2L, hObserver.coordinator.pluginLibraryState.value.authRevision)

                // Account 1 late response arrives after account switch.
                acc1Gate.complete(
                    Result.success(
                        PluginCustomSectionPage(
                            songs = persistentListOf(song("acc1-leaked-song")),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                runCurrent()
                with(hObserver.coordinator.pluginLibraryState.value.customSectionState("same-id")) {
                    assertTrue(songs.isEmpty())
                    assertFalse(isLoading)
                }

                // Account 2 loads same-id cleanly.
                hObserver.coordinator.ensurePluginCustomSectionLoaded(authSection, force = false)
                advanceUntilIdle()
                assertEquals(
                    listOf("acc2-song"),
                    hObserver.coordinator.pluginLibraryState.value.customSectionState("same-id").songs.map { it.id },
                )
            } finally {
                hObserver.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }

            // 2. Pre-observer authRevision race (without startObservers()): currentAuthRevision guard rejects stale writeback.
            val raceStarted = CompletableDeferred<Unit>()
            val raceGate = CompletableDeferred<Result<PluginCustomSectionPage>>()
            val publicSection = customSection("same-id", requiresAuth = false)
            val pmRace = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val raceSource = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getLibrarySectionItems(
                    section: PluginLibrarySectionSpec,
                    page: Int,
                ): Result<PluginCustomSectionPage> {
                    raceStarted.complete(Unit)
                    return raceGate.await()
                }
            }
            val hRace = createPluginCoordinatorHarness(
                sources = listOf(raceSource),
                initialServer = serverA,
                pluginManagerHolder = pmRace,
                initialState = PluginLibraryState(
                    serverId = serverAId,
                    authRevision = 1L,
                    isLoggedIn = true,
                    supportsUserAuth = true,
                    capabilities = fullCapabilities,
                ),
            )
            try {
                hRace.coordinator.ensurePluginCustomSectionLoaded(publicSection, force = false)
                runCurrent()
                raceStarted.await()

                pmRace.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                raceGate.complete(
                    Result.success(
                        PluginCustomSectionPage(
                            songs = persistentListOf(song("stale-pre-observer")),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()
                with(hRace.coordinator.pluginLibraryState.value.customSectionState("same-id")) {
                    assertTrue(songs.isEmpty())
                    assertFalse(isLoading)
                }
            } finally {
                hRace.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }

            // 3. Logged-out gating: requiresAuth=true makes 0 calls, requiresAuth=false loads normally.
            val loggedOutCalls = AtomicInteger(0)
            val loggedOutSource = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getLibrarySectionItems(
                    section: PluginLibrarySectionSpec,
                    page: Int,
                ): Result<PluginCustomSectionPage> {
                    loggedOutCalls.incrementAndGet()
                    return Result.success(
                        PluginCustomSectionPage(
                            songs = persistentListOf(song("public-song")),
                            page = 1,
                            isEnd = true,
                        ),
                    )
                }
            }
            val hLoggedOut = createPluginCoordinatorHarness(
                sources = listOf(loggedOutSource),
                initialServer = serverA,
                initialState = PluginLibraryState(
                    serverId = serverAId,
                    authRevision = 1L,
                    isLoggedIn = false,
                    supportsUserAuth = true,
                    capabilities = fullCapabilities,
                ),
            )
            try {
                hLoggedOut.coordinator.ensurePluginCustomSectionLoaded(authSection, force = true)
                advanceUntilIdle()
                assertEquals(0, loggedOutCalls.get())
                assertTrue(hLoggedOut.coordinator.pluginLibraryState.value.customSectionState("same-id").songs.isEmpty())

                hLoggedOut.coordinator.ensurePluginCustomSectionLoaded(publicSection, force = false)
                advanceUntilIdle()
                assertEquals(1, loggedOutCalls.get())
                assertEquals(
                    listOf("public-song"),
                    hLoggedOut.coordinator.pluginLibraryState.value.customSectionState("same-id").songs.map { it.id },
                )
            } finally {
                hLoggedOut.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `page 2 failure preserves page 1 retry appends page 2 duplicate page 3 halts pagination and pre-body cancel clears loading`() =
        runTest(StandardTestDispatcher()) {
            val page2Attempts = AtomicInteger(0)
            val totalCalls = AtomicInteger(0)
            val sec = customSection("paged-custom")
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getLibrarySectionItems(
                    section: PluginLibrarySectionSpec,
                    page: Int,
                ): Result<PluginCustomSectionPage> {
                    totalCalls.incrementAndGet()
                    return when (page) {
                        1 -> Result.success(
                            PluginCustomSectionPage(
                                songs = persistentListOf(song("cs-1"), song("cs-2")),
                                page = 1,
                                isEnd = false,
                            ),
                        )
                        2 -> if (page2Attempts.incrementAndGet() == 1) {
                            Result.failure(PluginSourceException(PluginErrorCode.AUTH_EXPIRED, "session expired"))
                        } else {
                            Result.success(
                                PluginCustomSectionPage(
                                    songs = persistentListOf(song("cs-2"), song("cs-3")),
                                    page = 2,
                                    isEnd = false,
                                ),
                            )
                        }
                        3 -> Result.success(
                            PluginCustomSectionPage(
                                songs = persistentListOf(song("cs-1"), song("cs-3")),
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
                // Pre-body cancellation clears loading via invokeOnCompletion with 0 source calls.
                h.coordinator.ensurePluginCustomSectionLoaded(sec, force = false)
                assertTrue(h.coordinator.pluginLibraryState.value.customSectionState(sec.id).isLoading)
                h.coordinatorScope.coroutineContext[Job]!!.cancelChildren()
                advanceUntilIdle()
                assertEquals(0, totalCalls.get())
                assertFalse(h.coordinator.pluginLibraryState.value.customSectionState(sec.id).isLoading)

                // Page 1 succeeds.
                h.coordinator.ensurePluginCustomSectionLoaded(sec, force = false)
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value.customSectionState(sec.id)) {
                    assertEquals(listOf("cs-1", "cs-2"), songs.map { it.id })
                    assertEquals(1, page)
                    assertFalse(isEnd)
                    assertFalse(isLoading)
                }

                // Page 2 fails -> preserves page 1 and populates structured error/remediation.
                h.coordinator.loadMorePluginCustomSection(sec)
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value.customSectionState(sec.id)) {
                    assertEquals(listOf("cs-1", "cs-2"), songs.map { it.id })
                    assertEquals(1, page)
                    assertFalse(isEnd)
                    assertFalse(isLoading)
                    assertNotNull(errorMessage)
                    assertEquals(PluginErrorRemediation.SIGN_IN, errorRemediation)
                }

                // Retry page 2 appends deduplicated items and clears error.
                h.coordinator.loadMorePluginCustomSection(sec)
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value.customSectionState(sec.id)) {
                    assertEquals(listOf("cs-1", "cs-2", "cs-3"), songs.map { it.id })
                    assertEquals(2, page)
                    assertFalse(isEnd)
                    assertNull(errorMessage)
                    assertNull(errorRemediation)
                }

                // Duplicate page 3 halts pagination with isEnd=true.
                h.coordinator.loadMorePluginCustomSection(sec)
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value.customSectionState(sec.id)) {
                    assertEquals(listOf("cs-1", "cs-2", "cs-3"), songs.map { it.id })
                    assertEquals(3, page)
                    assertTrue(isEnd)
                }

                // Subsequent loadMore at isEnd=true is a no-op.
                val callsAtEnd = totalCalls.get()
                h.coordinator.loadMorePluginCustomSection(sec)
                advanceUntilIdle()
                assertEquals("loadMore after isEnd must be a no-op", callsAtEnd, totalCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }
}
