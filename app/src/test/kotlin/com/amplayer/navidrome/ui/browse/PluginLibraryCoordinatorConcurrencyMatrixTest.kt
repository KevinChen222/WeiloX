package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCustomSectionPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.ui.ListenNowSectionsState
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.album
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.artist
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.customSection
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.homeFeed
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.playlist
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.podcast
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverB
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverBId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.song
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.ImmutableList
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
class PluginLibraryCoordinatorConcurrencyMatrixTest {

    @Test
    fun `overlapping force-refresh isolates loading error and snapshot across albums artists liked songs podcasts and custom sections`() =
        runTest(StandardTestDispatcher()) {
            val alCalls = AtomicInteger(0)
            val al1Started = CompletableDeferred<Unit>()
            val al1Gate = CompletableDeferred<Result<PluginCatalogPage<Album>>>()
            val al2Started = CompletableDeferred<Unit>()
            val al2Gate = CompletableDeferred<Result<PluginCatalogPage<Album>>>()

            val arCalls = AtomicInteger(0)
            val ar1Started = CompletableDeferred<Unit>()
            val ar1Gate = CompletableDeferred<Result<PluginCatalogPage<Artist>>>()
            val ar2Started = CompletableDeferred<Unit>()
            val ar2Gate = CompletableDeferred<Result<PluginCatalogPage<Artist>>>()

            val lkCalls = AtomicInteger(0)
            val lk1Started = CompletableDeferred<Unit>()
            val lk1Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val lk2Started = CompletableDeferred<Unit>()
            val lk2Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()

            val spCalls = AtomicInteger(0)
            val sp1Started = CompletableDeferred<Unit>()
            val sp1Gate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()
            val sp2Started = CompletableDeferred<Unit>()
            val sp2Gate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()

            val rpCalls = AtomicInteger(0)
            val rp1Started = CompletableDeferred<Unit>()
            val rp1Gate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()
            val rp2Started = CompletableDeferred<Unit>()
            val rp2Gate = CompletableDeferred<Result<PluginCatalogPage<Podcast>>>()

            val csCalls = AtomicInteger(0)
            val cs1Started = CompletableDeferred<Unit>()
            val cs1Gate = CompletableDeferred<Result<PluginCustomSectionPage>>()
            val cs2Started = CompletableDeferred<Unit>()
            val cs2Gate = CompletableDeferred<Result<PluginCustomSectionPage>>()

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> =
                    if (alCalls.incrementAndGet() == 1) {
                        al1Started.complete(Unit)
                        al1Gate.await()
                    } else {
                        al2Started.complete(Unit)
                        al2Gate.await()
                    }

                override suspend fun getUserFollowedArtists(page: Int): Result<PluginCatalogPage<Artist>> =
                    if (arCalls.incrementAndGet() == 1) {
                        ar1Started.complete(Unit)
                        ar1Gate.await()
                    } else {
                        ar2Started.complete(Unit)
                        ar2Gate.await()
                    }

                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> =
                    if (lkCalls.incrementAndGet() == 1) {
                        lk1Started.complete(Unit)
                        lk1Gate.await()
                    } else {
                        lk2Started.complete(Unit)
                        lk2Gate.await()
                    }

                override suspend fun getUserSubscribedPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> =
                    if (spCalls.incrementAndGet() == 1) {
                        sp1Started.complete(Unit)
                        sp1Gate.await()
                    } else {
                        sp2Started.complete(Unit)
                        sp2Gate.await()
                    }

                override suspend fun getRecommendPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> =
                    if (rpCalls.incrementAndGet() == 1) {
                        rp1Started.complete(Unit)
                        rp1Gate.await()
                    } else {
                        rp2Started.complete(Unit)
                        rp2Gate.await()
                    }

                override suspend fun getLibrarySectionItems(
                    section: PluginLibrarySectionSpec,
                    page: Int,
                ): Result<PluginCustomSectionPage> =
                    if (csCalls.incrementAndGet() == 1) {
                        cs1Started.complete(Unit)
                        cs1Gate.await()
                    } else {
                        cs2Started.complete(Unit)
                        cs2Gate.await()
                    }
            }

            val h = createPluginCoordinatorHarness(listOf(source))
            val sec = customSection("sec-overlap")
            try {
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
                h.coordinator.ensurePluginLikedSongsLoaded(force = false)
                h.coordinator.ensurePluginSubscribedPodcastsLoaded(force = false)
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = false)
                h.coordinator.ensurePluginCustomSectionLoaded(sec, force = false)
                runCurrent()
                al1Started.await()
                ar1Started.await()
                lk1Started.await()
                sp1Started.await()
                rp1Started.await()
                cs1Started.await()

                h.coordinator.ensurePluginSavedAlbumsLoaded(force = true)
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = true)
                h.coordinator.ensurePluginLikedSongsLoaded(force = true)
                h.coordinator.ensurePluginSubscribedPodcastsLoaded(force = true)
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = true)
                h.coordinator.ensurePluginCustomSectionLoaded(sec, force = true)
                runCurrent()
                al2Started.await()
                ar2Started.await()
                lk2Started.await()
                sp2Started.await()
                rp2Started.await()
                cs2Started.await()

                with(h.coordinator.pluginLibraryState.value) {
                    assertTrue(isLoadingAlbums)
                    assertTrue(isLoadingArtists)
                    assertTrue(isLoadingLikedSongs)
                    assertTrue(isLoadingSubscribedPodcasts)
                    assertTrue(isLoadingRecommendPodcasts)
                    assertTrue(customSectionState(sec.id).isLoading)
                    assertNull(savedAlbumsError)
                    assertNull(followedArtistsError)
                    assertNull(likedSongsError)
                    assertNull(subscribedPodcastsError)
                    assertNull(recommendPodcastsError)
                    assertNull(customSectionState(sec.id).errorMessage)
                }

                al2Gate.complete(Result.success(PluginCatalogPage(items = persistentListOf(album("al-B")), page = 1, isEnd = true)))
                ar2Gate.complete(Result.success(PluginCatalogPage(items = persistentListOf(artist("ar-B")), page = 1, isEnd = true)))
                lk2Gate.complete(Result.success(PluginCatalogPage(items = persistentListOf(song("lk-B")), page = 1, isEnd = true)))
                sp2Gate.complete(Result.success(PluginCatalogPage(items = persistentListOf(podcast("sp-B")), page = 1, isEnd = true)))
                rp2Gate.complete(Result.failure(IOException("recommend-B-failed")))
                cs2Gate.complete(Result.failure(IOException("custom-B-failed")))
                advanceUntilIdle()

                with(h.coordinator.pluginLibraryState.value) {
                    assertFalse(isLoadingAlbums)
                    assertFalse(isLoadingArtists)
                    assertFalse(isLoadingLikedSongs)
                    assertFalse(isLoadingSubscribedPodcasts)
                    assertFalse(isLoadingRecommendPodcasts)
                    assertFalse(customSectionState(sec.id).isLoading)
                    assertEquals(listOf("al-B"), savedAlbums.map { it.id })
                    assertEquals(listOf("ar-B"), followedArtists.map { it.id })
                    assertEquals(listOf("lk-B"), likedSongs.map { it.id })
                    assertEquals(listOf("sp-B"), subscribedPodcasts.map { it.id })
                    assertNotNull(recommendPodcastsError)
                    assertNotNull(customSectionState(sec.id).errorMessage)
                }
                assertEquals(listOf("al-B"), h.snapshotStorage.savedAlbumsFor(serverAId, "acc-1")?.data?.items?.map { it.id })
                assertEquals(listOf("ar-B"), h.snapshotStorage.followedArtistsFor(serverAId, "acc-1")?.data?.items?.map { it.id })
                assertEquals(listOf("lk-B"), h.snapshotStorage.likedSongsFor(serverAId, "acc-1")?.data?.items?.map { it.id })
                assertEquals(listOf("sp-B"), h.snapshotStorage.subscribedPodcastsFor(serverAId, "acc-1")?.data?.items?.map { it.id })
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `out-of-order late failure from superseded request cannot clobber newer request loading or error`() =
        runTest(StandardTestDispatcher()) {
            val dailyCalls = AtomicInteger(0)
            val reqAStarted = CompletableDeferred<Unit>()
            val reqAGate = CompletableDeferred<Result<PluginDailyRecommendSongs>>()
            val reqBStarted = CompletableDeferred<Unit>()
            val reqBGate = CompletableDeferred<Result<PluginDailyRecommendSongs>>()

            val dailyOnlyCaps = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsUserAuth = true,
                supportsDailyRecommendSongs = true,
            )
            val source = object : FakePluginMusicSource(serverAId, dailyOnlyCaps) {
                override suspend fun getDailyRecommendSongs(): Result<PluginDailyRecommendSongs> =
                    if (dailyCalls.incrementAndGet() == 1) {
                        reqAStarted.complete(Unit)
                        withContext(NonCancellable) { reqAGate.await() }
                    } else {
                        reqBStarted.complete(Unit)
                        reqBGate.await()
                    }
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            try {
                h.coordinator.launchPluginHomeAccountData(serverAId, h.initialEpoch, force = true)
                runCurrent()
                reqAStarted.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingDailySongs)

                h.coordinator.refreshPluginDailyRecommendations()
                runCurrent()
                reqBStarted.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingDailySongs)

                reqAGate.complete(Result.failure(IOException("stale-A-error")))
                runCurrent()
                assertTrue(
                    "Stale request A finally must not clear request B loading state",
                    h.coordinator.pluginLibraryState.value.isLoadingDailySongs,
                )
                assertNull(
                    "Stale request A failure must not overwrite dailySongsError while B is in flight",
                    h.coordinator.pluginLibraryState.value.dailySongsError,
                )

                reqBGate.complete(Result.success(PluginDailyRecommendSongs(songs = persistentListOf(song("daily-B")))))
                advanceUntilIdle()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingDailySongs)
                assertNull(h.coordinator.pluginLibraryState.value.dailySongsError)
                assertEquals(listOf("daily-B"), h.coordinator.pluginLibraryState.value.dailySongs?.songs?.map { it.id })
                assertEquals(listOf("daily-B"), h.snapshotStorage.dailySongsFor(serverAId, "acc-1")?.data?.songs?.map { it.id })
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `switching server A to B isolates B content error page snapshot and loading from late A responses`() =
        runTest(StandardTestDispatcher()) {
            val aPlaylistsStarted = CompletableDeferred<Unit>()
            val aPlaylistsGate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()
            val aAlbumsStarted = CompletableDeferred<Unit>()
            val aAlbumsGate = CompletableDeferred<Result<PluginCatalogPage<Album>>>()
            val aHomeStarted = CompletableDeferred<Unit>()
            val aHomeGate = CompletableDeferred<Result<PluginHomeShelfFeed>>()

            val bPlaylistsGate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()
            val bAlbumsGate = CompletableDeferred<Result<PluginCatalogPage<Album>>>()

            val sourceA = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> {
                    aHomeStarted.complete(Unit)
                    return withContext(NonCancellable) { aHomeGate.await() }
                }

                override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> {
                    aPlaylistsStarted.complete(Unit)
                    return withContext(NonCancellable) { aPlaylistsGate.await() }
                }

                override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> {
                    aAlbumsStarted.complete(Unit)
                    return withContext(NonCancellable) { aAlbumsGate.await() }
                }
            }

            val sourceB = object : FakePluginMusicSource(serverBId, fullCapabilities) {
                override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> =
                    Result.success(homeFeed("B", serverBId))

                override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> =
                    bPlaylistsGate.await()

                override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> =
                    bAlbumsGate.await()
            }

            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(
                    installedPlugin(serverAId, loggedIn = true, accountId = "userA"),
                    installedPlugin(serverBId, loggedIn = true, accountId = "userB"),
                ),
            )
            val h = createPluginCoordinatorHarness(
                sources = listOf(sourceA, sourceB),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                startObservers = true,
            )
            try {
                runCurrent()
                h.coordinator.launchPluginHomeRefresh(serverA, h.initialEpoch, force = true)
                h.coordinator.ensurePluginPlaylistsLoaded(force = true)
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = true)
                runCurrent()
                aHomeStarted.await()
                aPlaylistsStarted.await()
                aAlbumsStarted.await()

                h.refreshSlot.cancelActive()
                val epochB = h.sessionCoordinator.prepareSwitch(serverBId)
                h.activeServer.value = serverB
                runCurrent()
                h.coordinator.launchPluginHomeRefresh(serverB, epochB, force = true)
                h.coordinator.ensurePluginPlaylistsLoaded(force = true)
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = true)
                runCurrent()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingAlbums)

                aHomeGate.complete(Result.failure(IOException("server-A-home-error")))
                aPlaylistsGate.complete(
                    Result.success(
                        PluginUserPlaylistsPage(
                            created = persistentListOf(playlist("stale-A-pl", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                aAlbumsGate.complete(Result.failure(IOException("server-A-album-error")))
                runCurrent()

                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(serverBId, serverId)
                    assertTrue(isLoadingPlaylists)
                    assertTrue(isLoadingAlbums)
                    assertNull(playlistsError)
                    assertNull(savedAlbumsError)
                    assertEquals(0, playlistsPage)
                    assertEquals(0, albumsPage)
                    assertTrue(createdPlaylists.isEmpty())
                    assertTrue(savedAlbums.isEmpty())
                }
                assertNull(h.coordinator.pluginHomeError.value)
                assertNull(h.snapshotStorage.playlistsFor(serverBId, "userB"))
                assertNull(h.snapshotStorage.playlistsFor(serverAId, "userA"))

                bPlaylistsGate.complete(
                    Result.success(
                        PluginUserPlaylistsPage(
                            created = persistentListOf(playlist("fresh-B-pl", serverBId)),
                            page = 1,
                            isEnd = false,
                        ),
                    ),
                )
                bAlbumsGate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(album("fresh-B-al", serverBId)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(serverBId, serverId)
                    assertFalse(isLoadingPlaylists)
                    assertFalse(isLoadingAlbums)
                    assertEquals(1, playlistsPage)
                    assertEquals(1, albumsPage)
                    assertEquals(listOf("fresh-B-pl"), createdPlaylists.map { it.id })
                    assertEquals(listOf("fresh-B-al"), savedAlbums.map { it.id })
                    assertNull(playlistsError)
                    assertNull(savedAlbumsError)
                }
                assertEquals(
                    listOf("fresh-B-pl"),
                    h.snapshotStorage.playlistsFor(serverBId, "userB")?.data?.created?.map { it.id },
                )
                assertEquals(
                    listOf("fresh-B-al"),
                    h.snapshotStorage.savedAlbumsFor(serverBId, "userB")?.data?.items?.map { it.id },
                )
                assertEquals(
                    listOf("plugin_shelf-B"),
                    h.listenNowSections.value.customSections.map { it.id },
                )
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `same server account switch via startObservers rejects late account 1 results from account 2 state and snapshots`() =
        runTest(StandardTestDispatcher()) {
            val acc1PlaylistsStarted = CompletableDeferred<Unit>()
            val acc1PlaylistsGate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()
            val acc1AlbumsStarted = CompletableDeferred<Unit>()
            val acc1AlbumsGate = CompletableDeferred<Result<PluginCatalogPage<Album>>>()
            val acc2PlaylistsGate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()
            val acc2AlbumsGate = CompletableDeferred<Result<PluginCatalogPage<Album>>>()

            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> =
                    if (pmHolder.accountScopeFor(serverAId) == "acc-1") {
                        acc1PlaylistsStarted.complete(Unit)
                        withContext(NonCancellable) { acc1PlaylistsGate.await() }
                    } else {
                        acc2PlaylistsGate.await()
                    }

                override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> =
                    if (pmHolder.accountScopeFor(serverAId) == "acc-1") {
                        acc1AlbumsStarted.complete(Unit)
                        withContext(NonCancellable) { acc1AlbumsGate.await() }
                    } else {
                        acc2AlbumsGate.await()
                    }
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                startObservers = true,
            )
            try {
                runCurrent()
                h.coordinator.ensurePluginPlaylistsLoaded(force = true)
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = true)
                runCurrent()
                acc1PlaylistsStarted.await()
                acc1AlbumsStarted.await()

                pmHolder.updateAccount(serverAId, loggedIn = false, accountId = null, bumpRevision = true)
                runCurrent()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoggedIn)
                assertEquals(2L, h.coordinator.pluginLibraryState.value.authRevision)

                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                runCurrent()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoggedIn)
                assertEquals(3L, h.coordinator.pluginLibraryState.value.authRevision)

                h.coordinator.ensurePluginPlaylistsLoaded(force = true)
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = true)
                runCurrent()

                acc1PlaylistsGate.complete(
                    Result.success(
                        PluginUserPlaylistsPage(
                            created = persistentListOf(playlist("acc1-secret-pl", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                acc1AlbumsGate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(album("acc1-secret-al", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                runCurrent()

                assertTrue(h.coordinator.pluginLibraryState.value.createdPlaylists.isEmpty())
                assertTrue(h.coordinator.pluginLibraryState.value.savedAlbums.isEmpty())
                assertNull(h.snapshotStorage.playlistsFor(serverAId, "acc-2"))
                assertNull(h.snapshotStorage.savedAlbumsFor(serverAId, "acc-2"))
                assertNull(h.snapshotStorage.playlistsFor(serverAId, "_guest"))

                acc2PlaylistsGate.complete(
                    Result.success(
                        PluginUserPlaylistsPage(
                            created = persistentListOf(playlist("acc2-pl", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                acc2AlbumsGate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(album("acc2-al", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                assertEquals(listOf("acc2-pl"), h.coordinator.pluginLibraryState.value.createdPlaylists.map { it.id })
                assertEquals(listOf("acc2-al"), h.coordinator.pluginLibraryState.value.savedAlbums.map { it.id })
                assertEquals(
                    listOf("acc2-pl"),
                    h.snapshotStorage.playlistsFor(serverAId, "acc-2")?.data?.created?.map { it.id },
                )
                assertEquals(
                    listOf("acc2-al"),
                    h.snapshotStorage.savedAlbumsFor(serverAId, "acc-2")?.data?.items?.map { it.id },
                )
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `home refresh retains hydrated sections with null pluginHomeError on background failure and surfaces error when empty`() =
        runTest(StandardTestDispatcher()) {
            val nowMs = AtomicLong(100_000_000L)
            val failNetwork = AtomicInteger(1)
            val homeGate = CompletableDeferred<Result<PluginHomeShelfFeed>>()
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> =
                    when (failNetwork.get()) {
                        1 -> homeGate.await()
                        2 -> Result.failure(IOException("cold-start-failure"))
                        else -> Result.success(homeFeed("fresh", serverAId))
                    }
            }
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { "acc-1" },
                nowMs = { nowMs.get() },
            ).apply {
                seedHomeFeed(serverAId, "acc-1", homeFeed("cached", serverAId), savedAtMs = 1L)
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                snapshotStorage = storage,
                clockMs = { nowMs.get() },
            )
            try {
                h.coordinator.launchPluginHomeRefresh(serverA, h.initialEpoch, force = false)
                runCurrent()
                assertEquals(listOf("plugin_shelf-cached"), h.listenNowSections.value.customSections.map { it.id })
                assertFalse("SWR background refresh with hydrated home must not show spinner", h.isRefreshing.value)

                homeGate.complete(Result.failure(IOException("background-refresh-failed")))
                advanceUntilIdle()
                assertEquals(listOf("plugin_shelf-cached"), h.listenNowSections.value.customSections.map { it.id })
                assertNull("Hydrated Home must keep pluginHomeError null on background failure", h.coordinator.pluginHomeError.value)
                assertFalse(h.isRefreshing.value)

                h.listenNowSections.value = ListenNowSectionsState()
                failNetwork.set(2)
                h.coordinator.launchPluginHomeRefresh(serverA, h.initialEpoch, force = true)
                advanceUntilIdle()
                assertNotNull("Empty Home must expose pluginHomeError on failure", h.coordinator.pluginHomeError.value)
                assertFalse(h.isRefreshing.value)

                failNetwork.set(3)
                h.coordinator.launchPluginHomeRefresh(serverA, h.initialEpoch, force = true)
                advanceUntilIdle()
                assertNull(h.coordinator.pluginHomeError.value)
                assertEquals(listOf("plugin_shelf-fresh"), h.listenNowSections.value.customSections.map { it.id })
                assertEquals(
                    listOf("shelf-fresh"),
                    storage.homeFeedFor(serverAId, "acc-1")?.data?.sections?.map { it.id },
                )
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `cancelling custom section alpha via force-refresh lets concurrent section beta complete untouched`() =
        runTest(StandardTestDispatcher()) {
            val sectionAlpha = customSection("alpha")
            val sectionBeta = customSection("beta")
            val alphaCalls = AtomicInteger(0)
            val alpha1Started = CompletableDeferred<Unit>()
            val alpha1Gate = CompletableDeferred<Result<PluginCustomSectionPage>>()
            val alpha2Started = CompletableDeferred<Unit>()
            val alpha2Gate = CompletableDeferred<Result<PluginCustomSectionPage>>()
            val betaStarted = CompletableDeferred<Unit>()
            val betaGate = CompletableDeferred<Result<PluginCustomSectionPage>>()

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getLibrarySectionItems(
                    section: PluginLibrarySectionSpec,
                    page: Int,
                ): Result<PluginCustomSectionPage> = when (section.id) {
                    sectionAlpha.id -> if (alphaCalls.incrementAndGet() == 1) {
                        alpha1Started.complete(Unit)
                        alpha1Gate.await()
                    } else {
                        alpha2Started.complete(Unit)
                        alpha2Gate.await()
                    }
                    else -> {
                        betaStarted.complete(Unit)
                        betaGate.await()
                    }
                }
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            try {
                h.coordinator.ensurePluginCustomSectionLoaded(sectionAlpha, force = false)
                h.coordinator.ensurePluginCustomSectionLoaded(sectionBeta, force = false)
                runCurrent()
                alpha1Started.await()
                betaStarted.await()
                assertTrue(h.coordinator.pluginLibraryState.value.customSectionState(sectionAlpha.id).isLoading)
                assertTrue(h.coordinator.pluginLibraryState.value.customSectionState(sectionBeta.id).isLoading)

                h.coordinator.ensurePluginCustomSectionLoaded(sectionAlpha, force = true)
                runCurrent()
                alpha2Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.customSectionState(sectionAlpha.id).isLoading)
                assertTrue(h.coordinator.pluginLibraryState.value.customSectionState(sectionBeta.id).isLoading)

                betaGate.complete(
                    Result.success(
                        PluginCustomSectionPage(
                            songs = persistentListOf(song("beta-1")),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                runCurrent()
                val betaAfterDone = h.coordinator.pluginLibraryState.value.customSectionState(sectionBeta.id)
                assertFalse(betaAfterDone.isLoading)
                assertEquals(listOf("beta-1"), betaAfterDone.songs.map { it.id })
                assertNull(betaAfterDone.errorMessage)
                assertTrue(h.coordinator.pluginLibraryState.value.customSectionState(sectionAlpha.id).isLoading)

                alpha2Gate.complete(Result.failure(IOException("alpha-failed")))
                advanceUntilIdle()
                val alphaAfterFail = h.coordinator.pluginLibraryState.value.customSectionState(sectionAlpha.id)
                assertFalse(alphaAfterFail.isLoading)
                assertNotNull(alphaAfterFail.errorMessage)
                val betaFinal = h.coordinator.pluginLibraryState.value.customSectionState(sectionBeta.id)
                assertEquals(listOf("beta-1"), betaFinal.songs.map { it.id })
                assertNull(betaFinal.errorMessage)
                assertFalse(betaFinal.isLoading)
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `pre-body cancellation cleans up via invokeOnCompletion and in-body cancellation keeps finally plus invokeOnCompletion idempotent`() =
        runTest(StandardTestDispatcher()) {
            val playlistsCalls = AtomicInteger(0)
            val albumsCalls = AtomicInteger(0)
            val artistsCalls = AtomicInteger(0)
            val likedCalls = AtomicInteger(0)
            val subPodCalls = AtomicInteger(0)
            val recPodCalls = AtomicInteger(0)
            val customCalls = AtomicInteger(0)

            val playlistsInBodyStarted = CompletableDeferred<Unit>()
            val playlistsInBodyGate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> {
                    playlistsCalls.incrementAndGet()
                    playlistsInBodyStarted.complete(Unit)
                    return playlistsInBodyGate.await()
                }

                override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> {
                    albumsCalls.incrementAndGet()
                    return Result.success(PluginCatalogPage(page = page, isEnd = true))
                }

                override suspend fun getUserFollowedArtists(page: Int): Result<PluginCatalogPage<Artist>> {
                    artistsCalls.incrementAndGet()
                    return Result.success(PluginCatalogPage(page = page, isEnd = true))
                }

                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> {
                    likedCalls.incrementAndGet()
                    return Result.success(PluginCatalogPage(page = page, isEnd = true))
                }

                override suspend fun getUserSubscribedPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> {
                    subPodCalls.incrementAndGet()
                    return Result.success(PluginCatalogPage(page = page, isEnd = true))
                }

                override suspend fun getRecommendPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> {
                    recPodCalls.incrementAndGet()
                    return Result.success(PluginCatalogPage(page = page, isEnd = true))
                }

                override suspend fun getLibrarySectionItems(
                    section: PluginLibrarySectionSpec,
                    page: Int,
                ): Result<PluginCustomSectionPage> {
                    customCalls.incrementAndGet()
                    return Result.success(PluginCustomSectionPage(page = page, isEnd = true))
                }
            }

            val h = createPluginCoordinatorHarness(listOf(source))
            val sec = customSection("pre-body-sec")
            try {
                h.coordinator.ensurePluginPlaylistsLoaded(force = false)
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
                h.coordinator.ensurePluginLikedSongsLoaded(force = false)
                h.coordinator.ensurePluginSubscribedPodcastsLoaded(force = false)
                h.coordinator.ensurePluginRecommendPodcastsLoaded(force = false)
                h.coordinator.ensurePluginCustomSectionLoaded(sec, force = false)

                with(h.coordinator.pluginLibraryState.value) {
                    assertTrue(isLoadingPlaylists)
                    assertTrue(isLoadingAlbums)
                    assertTrue(isLoadingArtists)
                    assertTrue(isLoadingLikedSongs)
                    assertTrue(isLoadingSubscribedPodcasts)
                    assertTrue(isLoadingRecommendPodcasts)
                    assertTrue(customSectionState(sec.id).isLoading)
                }

                // Cancel queued child jobs before runCurrent() so coroutine bodies and finally blocks never run.
                h.coordinatorScope.coroutineContext[Job]!!.cancelChildren()
                advanceUntilIdle()

                assertEquals(0, playlistsCalls.get())
                assertEquals(0, albumsCalls.get())
                assertEquals(0, artistsCalls.get())
                assertEquals(0, likedCalls.get())
                assertEquals(0, subPodCalls.get())
                assertEquals(0, recPodCalls.get())
                assertEquals(0, customCalls.get())
                with(h.coordinator.pluginLibraryState.value) {
                    assertFalse("invokeOnCompletion must clear isLoadingPlaylists pre-body", isLoadingPlaylists)
                    assertFalse("invokeOnCompletion must clear isLoadingAlbums pre-body", isLoadingAlbums)
                    assertFalse("invokeOnCompletion must clear isLoadingArtists pre-body", isLoadingArtists)
                    assertFalse("invokeOnCompletion must clear isLoadingLikedSongs pre-body", isLoadingLikedSongs)
                    assertFalse("invokeOnCompletion must clear isLoadingSubscribedPodcasts pre-body", isLoadingSubscribedPodcasts)
                    assertFalse("invokeOnCompletion must clear isLoadingRecommendPodcasts pre-body", isLoadingRecommendPodcasts)
                    assertFalse("invokeOnCompletion must clear custom section isLoading pre-body", customSectionState(sec.id).isLoading)
                }

                // Pre-body force-refresh cancels queued job #1; stale invokeOnCompletion must not clear job #2 loading.
                h.coordinator.ensurePluginPlaylistsLoaded(force = false)
                h.coordinator.ensurePluginPlaylistsLoaded(force = true)
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)

                runCurrent()
                playlistsInBodyStarted.await()
                assertEquals(1, playlistsCalls.get())
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)

                h.coordinatorScope.coroutineContext[Job]!!.cancelChildren()
                advanceUntilIdle()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `cancelPluginLibraryJobs and resetSessionState prevent old jobs from reviving stale state or clearing new tasks`() =
        runTest(StandardTestDispatcher()) {
            val plCalls = AtomicInteger(0)
            val pl1Started = CompletableDeferred<Unit>()
            val pl1Gate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()
            val pl2Started = CompletableDeferred<Unit>()
            val pl2Gate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()
            val pl3Started = CompletableDeferred<Unit>()
            val pl3Gate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> =
                    Result.failure(IOException("home-fail"))

                override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> =
                    when (plCalls.incrementAndGet()) {
                        1 -> {
                            pl1Started.complete(Unit)
                            withContext(NonCancellable) { pl1Gate.await() }
                        }
                        2 -> {
                            pl2Started.complete(Unit)
                            pl2Gate.await()
                        }
                        else -> {
                            pl3Started.complete(Unit)
                            withContext(NonCancellable) { pl3Gate.await() }
                        }
                    }
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            try {
                h.coordinator.ensurePluginPlaylistsLoaded(force = false)
                runCurrent()
                pl1Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)

                h.coordinator.cancelPluginLibraryJobs()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)

                h.coordinator.ensurePluginPlaylistsLoaded(force = true)
                runCurrent()
                pl2Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)

                pl1Gate.complete(
                    Result.success(
                        PluginUserPlaylistsPage(
                            created = persistentListOf(playlist("stale-1")),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                runCurrent()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)
                assertTrue(h.coordinator.pluginLibraryState.value.createdPlaylists.isEmpty())

                pl2Gate.complete(
                    Result.success(
                        PluginUserPlaylistsPage(
                            created = persistentListOf(playlist("fresh-2")),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)
                assertEquals(listOf("fresh-2"), h.coordinator.pluginLibraryState.value.createdPlaylists.map { it.id })

                h.coordinator.launchPluginHomeRefresh(serverA, h.initialEpoch, force = true)
                advanceUntilIdle()
                assertNotNull(h.coordinator.pluginHomeError.value)

                h.coordinator.ensurePluginPlaylistsLoaded(force = true)
                runCurrent()
                pl3Started.await()
                assertTrue(pl3Started.isCompleted)

                h.coordinator.resetSessionState()
                assertNull(h.coordinator.pluginHomeError.value)
                assertEquals(PluginLibraryState(), h.coordinator.pluginLibraryState.value)

                pl3Gate.complete(
                    Result.success(
                        PluginUserPlaylistsPage(
                            created = persistentListOf(playlist("revived-3")),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()
                assertEquals(PluginLibraryState(), h.coordinator.pluginLibraryState.value)
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `coordinator pagination preserves page 1 on page 2 failure recovers on retry and halts on duplicate pages`() =
        runTest(StandardTestDispatcher()) {
            val albumPage2Attempts = AtomicInteger(0)
            val customPage2Attempts = AtomicInteger(0)
            val playlistCalls = AtomicInteger(0)

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> =
                    when (page) {
                        1 -> Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(album("al-1"), album("al-2")),
                                page = 1,
                                isEnd = false,
                            ),
                        )
                        2 -> if (albumPage2Attempts.incrementAndGet() == 1) {
                            Result.failure(IOException("page-2-transient-error"))
                        } else {
                            Result.success(
                                PluginCatalogPage(
                                    items = persistentListOf(album("al-2"), album("al-3")),
                                    page = 2,
                                    isEnd = true,
                                ),
                            )
                        }
                        else -> Result.success(PluginCatalogPage(page = page, isEnd = true))
                    }

                override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> {
                    playlistCalls.incrementAndGet()
                    return Result.success(
                        PluginUserPlaylistsPage(
                            created = persistentListOf(playlist("pl-1")),
                            page = page,
                            isEnd = false,
                        ),
                    )
                }

                override suspend fun getLibrarySectionItems(
                    section: PluginLibrarySectionSpec,
                    page: Int,
                ): Result<PluginCustomSectionPage> = when (page) {
                    1 -> Result.success(
                        PluginCustomSectionPage(
                            songs = persistentListOf(song("cs-1")),
                            page = 1,
                            isEnd = false,
                        ),
                    )
                    2 -> if (customPage2Attempts.incrementAndGet() == 1) {
                        Result.failure(IOException("custom-page-2-fail"))
                    } else {
                        Result.success(
                            PluginCustomSectionPage(
                                songs = persistentListOf(song("cs-2")),
                                page = 2,
                                isEnd = true,
                            ),
                        )
                    }
                    else -> Result.success(PluginCustomSectionPage(page = page, isEnd = true))
                }
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            val sec = customSection("paged-sec")
            try {
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(listOf("al-1", "al-2"), h.coordinator.pluginLibraryState.value.savedAlbums.map { it.id })
                assertEquals(1, h.coordinator.pluginLibraryState.value.albumsPage)
                assertFalse(h.coordinator.pluginLibraryState.value.albumsEnd)
                assertEquals(1, h.snapshotStorage.savedAlbumsSaveCalls.get())

                h.coordinator.loadMorePluginSavedAlbums()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("al-1", "al-2"), savedAlbums.map { it.id })
                    assertEquals(1, albumsPage)
                    assertFalse(albumsEnd)
                    assertFalse(isLoadingAlbums)
                    assertNotNull(savedAlbumsError)
                }

                h.coordinator.loadMorePluginSavedAlbums()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("al-1", "al-2", "al-3"), savedAlbums.map { it.id })
                    assertEquals(2, albumsPage)
                    assertTrue(albumsEnd)
                    assertFalse(isLoadingAlbums)
                    assertNull(savedAlbumsError)
                }
                assertEquals(1, h.snapshotStorage.savedAlbumsSaveCalls.get())

                h.coordinator.ensurePluginCustomSectionLoaded(sec, force = false)
                advanceUntilIdle()
                assertEquals(listOf("cs-1"), h.coordinator.pluginLibraryState.value.customSectionState(sec.id).songs.map { it.id })

                h.coordinator.loadMorePluginCustomSection(sec)
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value.customSectionState(sec.id)) {
                    assertEquals(listOf("cs-1"), songs.map { it.id })
                    assertEquals(1, page)
                    assertFalse(isEnd)
                    assertNotNull(errorMessage)
                }

                h.coordinator.loadMorePluginCustomSection(sec)
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value.customSectionState(sec.id)) {
                    assertEquals(listOf("cs-1", "cs-2"), songs.map { it.id })
                    assertEquals(2, page)
                    assertTrue(isEnd)
                    assertNull(errorMessage)
                }

                h.coordinator.ensurePluginPlaylistsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(1, playlistCalls.get())
                assertFalse(h.coordinator.pluginLibraryState.value.playlistsEnd)

                h.coordinator.loadMorePluginPlaylists()
                advanceUntilIdle()
                assertEquals(2, playlistCalls.get())
                assertTrue(h.coordinator.pluginLibraryState.value.playlistsEnd)

                h.coordinator.loadMorePluginPlaylists()
                advanceUntilIdle()
                assertEquals(2, playlistCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `same server account switch rejects delayed recent songs from account 1 and preserves account 2 loading and data`() =
        runTest(StandardTestDispatcher()) {
            val acc1RecentStarted = CompletableDeferred<Unit>()
            val acc1RecentGate = CompletableDeferred<Result<ImmutableList<Song>>>()
            val acc2RecentStarted = CompletableDeferred<Unit>()
            val acc2RecentGate = CompletableDeferred<Result<ImmutableList<Song>>>()
            val recentOnlyCaps = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsUserAuth = true,
                supportsUserRecentSongs = true,
            )

            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val source = object : FakePluginMusicSource(serverAId, recentOnlyCaps) {
                override suspend fun getUserRecentSongs(limit: Int): Result<ImmutableList<Song>> =
                    if (pmHolder.accountScopeFor(serverAId) == "acc-1") {
                        acc1RecentStarted.complete(Unit)
                        withContext(NonCancellable) { acc1RecentGate.await() }
                    } else {
                        acc2RecentStarted.complete(Unit)
                        acc2RecentGate.await()
                    }
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                startObservers = true,
            )
            try {
                runCurrent()
                acc1RecentStarted.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingRecent)

                pmHolder.updateAccount(serverAId, loggedIn = false, accountId = null, bumpRevision = true)
                runCurrent()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoggedIn)
                assertEquals(2L, h.coordinator.pluginLibraryState.value.authRevision)

                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                runCurrent()
                acc2RecentStarted.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoggedIn)
                assertEquals(3L, h.coordinator.pluginLibraryState.value.authRevision)
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingRecent)

                acc1RecentGate.complete(Result.success(persistentListOf(song("acc1-secret-recent", serverAId))))
                runCurrent()
                with(h.coordinator.pluginLibraryState.value) {
                    assertTrue("Delayed account 1 recent response must not clear account 2 loading", isLoadingRecent)
                    assertTrue("Delayed account 1 recent songs must not leak into account 2", recentSongs.isEmpty())
                    assertFalse(hasLoadedRecent)
                }

                acc2RecentGate.complete(Result.success(persistentListOf(song("acc2-recent", serverAId))))
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertFalse(isLoadingRecent)
                    assertTrue(hasLoadedRecent)
                    assertEquals(listOf("acc2-recent"), recentSongs.map { it.id })
                }
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `recent songs delayed response after logout cannot write to logged-out state and resets loading cleanly`() =
        runTest(StandardTestDispatcher()) {
            val recentOnlyCaps = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsUserAuth = true,
                supportsUserRecentSongs = true,
            )
            val obsStarted = CompletableDeferred<Unit>()
            val obsGate = CompletableDeferred<Result<ImmutableList<Song>>>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val obsSource = object : FakePluginMusicSource(serverAId, recentOnlyCaps) {
                override suspend fun getUserRecentSongs(limit: Int): Result<ImmutableList<Song>> {
                    obsStarted.complete(Unit)
                    return withContext(NonCancellable) { obsGate.await() }
                }
            }
            val obsHarness = createPluginCoordinatorHarness(
                sources = listOf(obsSource),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                startObservers = true,
            )
            try {
                runCurrent()
                obsStarted.await()
                assertTrue(obsHarness.coordinator.pluginLibraryState.value.isLoadingRecent)

                pmHolder.updateAccount(serverAId, loggedIn = false, accountId = null, bumpRevision = true)
                runCurrent()
                assertFalse(obsHarness.coordinator.pluginLibraryState.value.isLoggedIn)

                obsGate.complete(Result.success(persistentListOf(song("acc1-after-logout", serverAId))))
                advanceUntilIdle()
                with(obsHarness.coordinator.pluginLibraryState.value) {
                    assertFalse(isLoggedIn)
                    assertFalse(isLoadingRecent)
                    assertFalse(hasLoadedRecent)
                    assertTrue(recentSongs.isEmpty())
                }
            } finally {
                obsHarness.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }

            val directStarted = CompletableDeferred<Unit>()
            val directGate = CompletableDeferred<Result<ImmutableList<Song>>>()
            val directSource = object : FakePluginMusicSource(serverAId, recentOnlyCaps) {
                override suspend fun getUserRecentSongs(limit: Int): Result<ImmutableList<Song>> {
                    directStarted.complete(Unit)
                    return directGate.await()
                }
            }
            val directHarness = createPluginCoordinatorHarness(listOf(directSource))
            try {
                directHarness.coordinator.launchPluginHomeAccountData(serverAId, directHarness.initialEpoch, force = false)
                runCurrent()
                directStarted.await()
                assertTrue(directHarness.coordinator.pluginLibraryState.value.isLoadingRecent)

                directHarness.coordinator.updateState { it.copy(isLoggedIn = false) }
                directGate.complete(Result.success(persistentListOf(song("logged-out-leak", serverAId))))
                advanceUntilIdle()
                with(directHarness.coordinator.pluginLibraryState.value) {
                    assertFalse(isLoggedIn)
                    assertFalse("Logout mid-flight must still clear stale isLoadingRecent", isLoadingRecent)
                    assertFalse(hasLoadedRecent)
                    assertTrue(recentSongs.isEmpty())
                }
            } finally {
                directHarness.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `same server authRevision advance without token bump blocks stale recent write and preserves new account loading`() =
        runTest(StandardTestDispatcher()) {
            val recentOnlyCaps = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsUserAuth = true,
                supportsUserRecentSongs = true,
            )
            val reqStarted = CompletableDeferred<Unit>()
            val reqGate = CompletableDeferred<Result<ImmutableList<Song>>>()
            val source = object : FakePluginMusicSource(serverAId, recentOnlyCaps) {
                override suspend fun getUserRecentSongs(limit: Int): Result<ImmutableList<Song>> {
                    reqStarted.complete(Unit)
                    return reqGate.await()
                }
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            try {
                h.coordinator.launchPluginHomeAccountData(serverAId, h.initialEpoch, force = false)
                runCurrent()
                reqStarted.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingRecent)

                h.coordinator.updateState {
                    it.copy(authRevision = it.authRevision + 1L, isLoggedIn = true, isLoadingRecent = true)
                }
                reqGate.complete(Result.success(persistentListOf(song("stale-rev1-recent", serverAId))))
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertTrue("Stale authRevision finally must not clear newer account loading", isLoadingRecent)
                    assertFalse(hasLoadedRecent)
                    assertTrue(recentSongs.isEmpty())
                }
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `overlapping recent requests crossing completion preserve newer loading and clean up pre-recent cancellation`() =
        runTest(StandardTestDispatcher()) {
            val dailyCalls = AtomicInteger(0)
            val recentCalls = AtomicInteger(0)
            val req1RecentStarted = CompletableDeferred<Unit>()
            val req1RecentGate = CompletableDeferred<Result<ImmutableList<Song>>>()
            val req2DailyStarted = CompletableDeferred<Unit>()
            val req2DailyGate = CompletableDeferred<Result<PluginDailyRecommendSongs>>()
            val req2RecentStarted = CompletableDeferred<Unit>()
            val req2RecentGate = CompletableDeferred<Result<ImmutableList<Song>>>()
            val req3RecentStarted = CompletableDeferred<Unit>()
            val req3RecentGate = CompletableDeferred<Result<ImmutableList<Song>>>()
            val req4DailyStarted = CompletableDeferred<Unit>()
            val req4DailyGate = CompletableDeferred<Result<PluginDailyRecommendSongs>>()

            val dailyAndRecentCaps = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsUserAuth = true,
                supportsDailyRecommendSongs = true,
                supportsUserRecentSongs = true,
            )
            val source = object : FakePluginMusicSource(serverAId, dailyAndRecentCaps) {
                override suspend fun getDailyRecommendSongs(): Result<PluginDailyRecommendSongs> =
                    when (dailyCalls.incrementAndGet()) {
                        1, 3 -> Result.success(PluginDailyRecommendSongs(songs = persistentListOf(song("daily-ok"))))
                        2 -> {
                            req2DailyStarted.complete(Unit)
                            req2DailyGate.await()
                        }
                        else -> {
                            req4DailyStarted.complete(Unit)
                            req4DailyGate.await()
                        }
                    }

                override suspend fun getUserRecentSongs(limit: Int): Result<ImmutableList<Song>> =
                    when (recentCalls.incrementAndGet()) {
                        1 -> {
                            req1RecentStarted.complete(Unit)
                            withContext(NonCancellable) { req1RecentGate.await() }
                        }
                        2 -> {
                            req2RecentStarted.complete(Unit)
                            req2RecentGate.await()
                        }
                        else -> {
                            req3RecentStarted.complete(Unit)
                            withContext(NonCancellable) { req3RecentGate.await() }
                        }
                    }
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            try {
                h.coordinator.launchPluginHomeAccountData(serverAId, h.initialEpoch, force = false)
                runCurrent()
                req1RecentStarted.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingRecent)

                h.coordinator.launchPluginHomeAccountData(serverAId, h.initialEpoch, force = true)
                runCurrent()
                req2DailyStarted.await()

                req1RecentGate.complete(Result.failure(IOException("stale-recent-1-failed")))
                runCurrent()
                assertTrue(
                    "Superseded req1 failure must not clear req2 loading while req2 is still in daily stage",
                    h.coordinator.pluginLibraryState.value.isLoadingRecent,
                )

                req2DailyGate.complete(Result.success(PluginDailyRecommendSongs(songs = persistentListOf(song("daily-2")))))
                runCurrent()
                req2RecentStarted.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingRecent)

                req2RecentGate.complete(Result.success(persistentListOf(song("recent-2", serverAId))))
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertFalse(isLoadingRecent)
                    assertTrue(hasLoadedRecent)
                    assertEquals(listOf("recent-2"), recentSongs.map { it.id })
                }

                h.coordinator.launchPluginHomeAccountData(serverAId, h.initialEpoch, force = true)
                runCurrent()
                req3RecentStarted.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingRecent)

                h.coordinator.launchPluginHomeAccountData(serverAId, h.initialEpoch, force = true)
                runCurrent()
                req4DailyStarted.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingRecent)

                h.coordinatorScope.coroutineContext[Job]!!.cancelChildren()
                req3RecentGate.complete(Result.success(persistentListOf(song("stale-recent-3", serverAId))))
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertFalse("invokeOnCompletion must clear isLoadingRecent when superseded job cancels before recent stage", isLoadingRecent)
                    assertEquals(listOf("recent-2"), recentSongs.map { it.id })
                }
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `stalled cancelled home refresh never blocks forced refresh or source switch from invoking loadHomeFeed`() =
        runTest(StandardTestDispatcher()) {
            val aCalls = AtomicInteger(0)
            val a1Started = CompletableDeferred<Unit>()
            val a1StalledGate = CompletableDeferred<Result<PluginHomeShelfFeed>>()
            val a2Started = CompletableDeferred<Unit>()
            val a2Gate = CompletableDeferred<Result<PluginHomeShelfFeed>>()
            val a3Started = CompletableDeferred<Unit>()
            val a3StalledGate = CompletableDeferred<Result<PluginHomeShelfFeed>>()
            val bCalls = AtomicInteger(0)

            val sourceA = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> = when (aCalls.incrementAndGet()) {
                    1 -> {
                        a1Started.complete(Unit)
                        withContext(NonCancellable) { a1StalledGate.await() }
                    }
                    2 -> {
                        a2Started.complete(Unit)
                        a2Gate.await()
                    }
                    else -> {
                        a3Started.complete(Unit)
                        withContext(NonCancellable) { a3StalledGate.await() }
                    }
                }
            }
            val sourceB = object : FakePluginMusicSource(serverBId, fullCapabilities) {
                override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> {
                    bCalls.incrementAndGet()
                    return Result.success(homeFeed("B-fresh", serverBId))
                }
            }

            val h = createPluginCoordinatorHarness(
                sources = listOf(sourceA, sourceB),
                initialServer = serverA,
                startObservers = false,
            )
            try {
                // 1. Call #1 stalls inside NonCancellable (mimicking blocking Binder IPC).
                h.coordinator.launchPluginHomeRefresh(serverA, h.initialEpoch, force = true)
                runCurrent()
                a1Started.await()
                assertTrue(h.isRefreshing.value)

                // 2. Forced refresh (e.g., user taps Refresh) MUST NOT block behind stalled call #1.
                h.coordinator.launchPluginHomeRefresh(serverA, h.initialEpoch, force = true)
                runCurrent()
                a2Started.await()
                assertEquals(2, aCalls.get())
                assertTrue(h.isRefreshing.value)

                a2Gate.complete(Result.success(homeFeed("A-retry", serverAId)))
                runCurrent()
                assertFalse(h.isRefreshing.value)
                assertEquals(listOf("plugin_shelf-A-retry"), h.listenNowSections.value.customSections.map { it.id })
                assertNull(h.coordinator.pluginHomeError.value)

                // Late failure from stalled call #1 must not clobber A-retry or isRefreshing or pluginHomeError.
                a1StalledGate.complete(Result.failure(IOException("stale-A1-failure")))
                runCurrent()
                assertFalse(h.isRefreshing.value)
                assertEquals(listOf("plugin_shelf-A-retry"), h.listenNowSections.value.customSections.map { it.id })
                assertNull(h.coordinator.pluginHomeError.value)

                // 3. Call #3 stalls on serverA, then user switches to serverB.
                h.coordinator.launchPluginHomeRefresh(serverA, h.initialEpoch, force = true)
                runCurrent()
                a3Started.await()

                h.refreshSlot.cancelActive()
                val epochB = h.sessionCoordinator.prepareSwitch(serverBId)
                h.activeServer.value = serverB
                h.listenNowSections.value = ListenNowSectionsState()
                h.coordinator.launchPluginHomeRefresh(serverB, epochB, force = true)
                runCurrent()

                // Source B's loadHomeFeed must run and populate Home immediately while A3 is still stalled!
                assertEquals(1, bCalls.get())
                assertFalse(h.isRefreshing.value)
                assertEquals(listOf("plugin_shelf-B-fresh"), h.listenNowSections.value.customSections.map { it.id })

                // Releasing stale A3 afterwards must not overwrite B's sections or error state.
                a3StalledGate.complete(Result.success(homeFeed("A-stale-3", serverAId)))
                advanceUntilIdle()
                assertEquals(listOf("plugin_shelf-B-fresh"), h.listenNowSections.value.customSections.map { it.id })
                assertFalse(h.isRefreshing.value)
                assertNull(h.coordinator.pluginHomeError.value)
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `same-version same-digest hot-reload bumping updatedAtEpochMs forces home refresh via startObservers`() =
        runTest(StandardTestDispatcher()) {
            val homeCalls = AtomicInteger(0)
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> {
                    val n = homeCalls.incrementAndGet()
                    return Result.success(homeFeed("reload-$n", serverAId))
                }
            }
            val initialPlugin = installedPlugin(serverAId, loggedIn = true, accountId = "acc-1", version = "1.0.0")
                .copy(contentSha256 = "deadbeef", updatedAtEpochMs = 1_000L)
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(initialPlugin),
                initialAuthRevision = 1L,
            )
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                startObservers = true,
            )
            try {
                advanceUntilIdle()
                assertEquals(1, homeCalls.get())
                assertEquals(listOf("plugin_shelf-reload-1"), h.listenNowSections.value.customSections.map { it.id })

                // Hot-reload same version & same contentSha256, only updatedAtEpochMs bumps.
                pmHolder.installedPluginsFlow.value = persistentListOf(
                    initialPlugin.copy(updatedAtEpochMs = 2_000L),
                )
                advanceUntilIdle()

                assertEquals(
                    "Same-version/same-digest hot-reload must force a fresh loadHomeFeed call",
                    2,
                    homeCalls.get(),
                )
                assertEquals(listOf("plugin_shelf-reload-2"), h.listenNowSections.value.customSections.map { it.id })
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `ListenNowLoader loadPluginSections logs start skip and completion counts`() =
        runTest(StandardTestDispatcher()) {
            val logs = mutableListOf<String>()
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> =
                    Result.success(homeFeed("diag", serverAId))
            }
            val sessionCoordinator = com.amplayer.navidrome.ui.ServerSessionCoordinator(
                disconnectAllConnections = {},
                stopLocalWatching = {},
                currentPlaybackServerId = { null },
                stopAndClearPlaybackQueue = {},
            )
            val epoch = sessionCoordinator.activateServerSession(serverAId, isLocalFolder = false) {}
            val loader = com.amplayer.navidrome.ui.ListenNowLoader(
                libraryRepository = PluginConcurrencyTestFixtures.unusedProxy(),
                sessionCoordinator = sessionCoordinator,
                sourceRegistry = MultiPluginSourceRegistry(listOf(source)),
                snapshotStorage = null,
                onDiagnosticLog = logs::add,
            )

            var sections = ListenNowSectionsState()
            loader.loadPluginSections(
                serverId = serverAId,
                epoch = epoch,
                force = true,
                updateSections = { transform -> sections = transform(sections) },
                onRefreshingChanged = {},
                isRequestCurrent = { false },
            )
            assertTrue(logs.any { it.contains("loadPluginSections start") })
            assertTrue(logs.any { it.contains("loadPluginSections skip(start)") && it.contains("token=false") })
            assertTrue(sections.customSections.isEmpty())

            logs.clear()
            loader.loadPluginSections(
                serverId = serverAId,
                epoch = epoch,
                force = true,
                updateSections = { transform -> sections = transform(sections) },
                onRefreshingChanged = {},
                isRequestCurrent = { true },
            )
            assertTrue(logs.any { it.contains("loadPluginSections start") })
            assertTrue(
                "Completion log must report heroCount and sectionCount: $logs",
                logs.any { it.contains("loadPluginSections complete") && it.contains("heroCount=1") && it.contains("sectionCount=1") },
            )
            assertEquals(1, sections.heroItems.size)
            assertEquals(1, sections.customSections.size)
        }
}
