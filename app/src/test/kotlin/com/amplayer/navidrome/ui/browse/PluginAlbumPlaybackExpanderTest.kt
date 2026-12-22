package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.ui.AlbumPlaybackNotice
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.album
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverB
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverBId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.song
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.unusedProxy
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.PluginTrackListPaginationState
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
class PluginAlbumPlaybackExpanderTest {

    private data class PlayAlbumCall(
        val albumId: String,
        val songIds: List<String>,
        val startIndex: Int,
        val shuffle: Boolean,
    )

    private class RecordingAlbumPlaybackController {
        val playAlbumCalls = CopyOnWriteArrayList<PlayAlbumCall>()
        val playNextCalls = CopyOnWriteArrayList<List<String>>()
        val playLaterCalls = CopyOnWriteArrayList<List<String>>()
        val additiveOrder = CopyOnWriteArrayList<String>()

        @Suppress("UNCHECKED_CAST")
        val proxy: PlaybackController = Proxy.newProxyInstance(
            PlaybackController::class.java.classLoader,
            arrayOf(PlaybackController::class.java),
        ) { _, method, args ->
            when (method.name) {
                "playAlbum" -> {
                    val album = args[0] as Album
                    val songs = args[1] as List<Song>
                    val startIndex = args[2] as Int
                    val shuffle = args[3] as Boolean
                    playAlbumCalls.add(
                        PlayAlbumCall(
                            albumId = album.id,
                            songIds = songs.map { it.id },
                            startIndex = startIndex,
                            shuffle = shuffle,
                        ),
                    )
                    Unit
                }
                "playNext" -> {
                    val ids = when (val arg = args[0]) {
                        is Song -> listOf(arg.id)
                        is List<*> -> (arg as List<Song>).map { it.id }
                        else -> emptyList()
                    }
                    playNextCalls.add(ids)
                    additiveOrder.add("NEXT:${ids.joinToString(",")}")
                    Unit
                }
                "playLater" -> {
                    val ids = when (val arg = args[0]) {
                        is Song -> listOf(arg.id)
                        is List<*> -> (arg as List<Song>).map { it.id }
                        else -> emptyList()
                    }
                    playLaterCalls.add(ids)
                    additiveOrder.add("LATER:${ids.joinToString(",")}")
                    Unit
                }
                else -> error("Unexpected PlaybackController.${method.name}")
            }
        } as PlaybackController
    }

    private class QuickPlayAlbumHarness(
        val base: PluginCoordinatorTestHarness,
        val detailCoordinator: DetailRouteCoordinator,
        val quickPlay: QuickPlayQueueCoordinator,
        val playback: RecordingAlbumPlaybackController,
    )

    private fun TestScope.createQuickPlayHarness(
        sources: List<MusicSource>,
        pluginManagerHolder: FakePluginManagerHolder? = null,
    ): QuickPlayAlbumHarness {
        val base = createPluginCoordinatorHarness(
            sources = sources,
            initialServer = serverA,
            pluginManagerHolder = pluginManagerHolder,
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
        val playback = RecordingAlbumPlaybackController()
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
        )
        return QuickPlayAlbumHarness(base, detailCoordinator, quickPlay, playback)
    }

    @Test
    fun `multi-page album expansion resumes cached page 1 halts on duplicate page 3 and emits notice on empty album`() =
        runTest(StandardTestDispatcher()) {
            val detailCalls = AtomicInteger(0)
            val alPaged = album("al-paged", serverAId).copy(songCount = 10)
            val alCached = album("al-cached", serverAId).copy(songCount = 5)
            val alEmpty = album("al-empty", serverAId).copy(songCount = 0)

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getAlbumDetail(
                    album: Album,
                    page: Int,
                ): Result<PluginAlbumDetail> {
                    detailCalls.incrementAndGet()
                    return when (album.id) {
                        "al-paged" -> Result.success(
                            PluginAlbumDetail(
                                album = album,
                                page = PluginCatalogPage(
                                    items = persistentListOf(song("t1"), song("t2")),
                                    page = 1,
                                    isEnd = false,
                                ),
                                songsIsEnd = false,
                                songsNextPage = 2,
                            ),
                        )
                        "al-empty" -> Result.success(
                            PluginAlbumDetail(
                                album = album,
                                page = PluginCatalogPage(items = persistentListOf(), page = 1, isEnd = true),
                                songsIsEnd = true,
                            ),
                        )
                        else -> error("Unexpected getAlbumDetail(${album.id})")
                    }
                }

                override suspend fun getAlbumSongs(
                    album: Album,
                    page: Int,
                ): Result<PluginCatalogPage<Song>> = when (album.id to page) {
                    "al-paged" to 2 -> Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(song("t2"), song("t3")),
                            page = 2,
                            isEnd = false,
                        ),
                    )
                    "al-paged" to 3 -> Result.success(
                        // Duplicate page with isEnd=false must halt pagination cleanly.
                        PluginCatalogPage(
                            items = persistentListOf(song("t1"), song("t3")),
                            page = 3,
                            isEnd = false,
                        ),
                    )
                    "al-cached" to 2 -> Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(song("c3")),
                            page = 2,
                            isEnd = true,
                        ),
                    )
                    else -> error("Unexpected getAlbumSongs(${album.id}, page=$page)")
                }
            }
            val h = createQuickPlayHarness(listOf(source))
            try {
                // 1. Cold multi-page expansion halting cleanly on duplicate page 3.
                h.quickPlay.playAlbumByFetch(alPaged, AlbumQuickPlayMode.PLAY_NOW)
                advanceUntilIdle()

                assertEquals(1, h.playback.playAlbumCalls.size)
                assertEquals(listOf("t1", "t2", "t3"), h.playback.playAlbumCalls[0].songIds)
                assertEquals(0, h.playback.playAlbumCalls[0].startIndex)
                assertFalse(h.playback.playAlbumCalls[0].shuffle)
                val pagedKey = DetailRouteKey(serverAId, alPaged.id)
                val pagedPag = h.detailCoordinator.albumPaginationSnapshot(pagedKey)
                assertTrue(pagedPag?.songsIsEnd == true)
                assertFalse(pagedPag?.isLoadingMoreSongs == true)
                assertEquals(
                    3,
                    h.detailCoordinator.albumDetailCache.snapshot(pagedKey, AlbumWithSongs::album).detail?.album?.songCount,
                )

                // 2. Cached page-1 resumption via playAlbum(initialSongs, startIndex=1) skips getAlbumDetail.
                val cachedKey = DetailRouteKey(serverAId, alCached.id)
                val cachedPage1 = persistentListOf(song("c1"), song("c2"))
                h.detailCoordinator.albumDetailCache.putDetail(
                    key = cachedKey,
                    detail = AlbumWithSongs(album = alCached, songs = cachedPage1),
                    extractSummary = AlbumWithSongs::album,
                )
                h.detailCoordinator.updateAlbumPaginationState(cachedKey) {
                    PluginTrackListPaginationState(songsPage = 1, songsIsEnd = false, songsNextPage = 2)
                }
                val detailCallsBeforeCached = detailCalls.get()
                h.quickPlay.playAlbum(alCached, cachedPage1, startIndex = 1, shuffle = false)
                advanceUntilIdle()

                assertEquals(detailCallsBeforeCached, detailCalls.get())
                assertEquals(2, h.playback.playAlbumCalls.size)
                assertEquals(listOf("c1", "c2", "c3"), h.playback.playAlbumCalls[1].songIds)
                assertEquals(1, h.playback.playAlbumCalls[1].startIndex)
                assertTrue(h.detailCoordinator.albumPaginationSnapshot(cachedKey)?.songsIsEnd == true)

                // 3. Empty album detail emits AlbumPlaybackNotice and makes zero playAlbum calls.
                val noticeDeferred = CompletableDeferred<AlbumPlaybackNotice>()
                val noticeJob = launch {
                    noticeDeferred.complete(h.quickPlay.albumPlaybackNotices.first())
                }
                h.quickPlay.playAlbumByFetch(alEmpty, AlbumQuickPlayMode.PLAY_NOW)
                advanceUntilIdle()

                assertEquals(2, h.playback.playAlbumCalls.size)
                assertTrue(noticeDeferred.isCompleted)
                assertEquals(AlbumPlaybackNotice.LoadFailed, noticeDeferred.await())
                noticeJob.cancel()
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `page 2 failure preserves page 1 album tracks clears isLoadingMoreSongs and commits playback cleanly`() =
        runTest(StandardTestDispatcher()) {
            val al = album("al-fail-p2", serverAId).copy(songCount = 20)
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getAlbumDetail(
                    album: Album,
                    page: Int,
                ): Result<PluginAlbumDetail> = Result.success(
                    PluginAlbumDetail(
                        album = album,
                        page = PluginCatalogPage(
                            items = persistentListOf(song("p1-1"), song("p1-2")),
                            page = 1,
                            isEnd = false,
                        ),
                        songsIsEnd = false,
                        songsNextPage = 2,
                    ),
                )

                override suspend fun getAlbumSongs(
                    album: Album,
                    page: Int,
                ): Result<PluginCatalogPage<Song>> = Result.failure(IOException("album-page2-fail"))
            }
            val h = createQuickPlayHarness(listOf(source))
            try {
                h.quickPlay.playAlbumByFetch(al, AlbumQuickPlayMode.PLAY_NOW)
                advanceUntilIdle()

                assertEquals(1, h.playback.playAlbumCalls.size)
                assertEquals(listOf("p1-1", "p1-2"), h.playback.playAlbumCalls[0].songIds)
                val key = DetailRouteKey(serverAId, al.id)
                val pagination = h.detailCoordinator.albumPaginationSnapshot(key)
                assertFalse(pagination?.isLoadingMoreSongs == true)
                assertFalse(pagination?.songsIsEnd == true)
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `source switch and same-server re-login mid-expansion abort with zero stale album cache writes or playback commits`() =
        runTest(StandardTestDispatcher()) {
            // 1. Source switch A -> B mid-page-2 expansion.
            val p2Started = CompletableDeferred<Unit>()
            val p2Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val alSwitch = album("al-switch", serverAId).copy(songCount = 8)
            val sourceA = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getAlbumDetail(
                    album: Album,
                    page: Int,
                ): Result<PluginAlbumDetail> = Result.success(
                    PluginAlbumDetail(
                        album = album,
                        page = PluginCatalogPage(items = persistentListOf(song("a1")), page = 1, isEnd = false),
                        songsIsEnd = false,
                        songsNextPage = 2,
                    ),
                )

                override suspend fun getAlbumSongs(
                    album: Album,
                    page: Int,
                ): Result<PluginCatalogPage<Song>> {
                    p2Started.complete(Unit)
                    return withContext(NonCancellable) { p2Gate.await() }
                }
            }
            val sourceB = FakePluginMusicSource(serverBId, fullCapabilities)
            val hSwitch = createQuickPlayHarness(listOf(sourceA, sourceB))
            try {
                hSwitch.quickPlay.playAlbumByFetch(alSwitch, AlbumQuickPlayMode.PLAY_NOW)
                runCurrent()
                p2Started.await()

                hSwitch.base.sessionCoordinator.prepareSwitch(serverBId)
                hSwitch.base.activeServer.value = serverB
                p2Gate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(song("a2-stale")), page = 2, isEnd = true)),
                )
                advanceUntilIdle()

                assertEquals(0, hSwitch.playback.playAlbumCalls.size)
                assertEquals(
                    listOf("a1"),
                    hSwitch.detailCoordinator.albumDetailCache
                        .snapshot(DetailRouteKey(serverAId, alSwitch.id), AlbumWithSongs::album)
                        .detail
                        ?.songs
                        ?.map { it.id },
                )
            } finally {
                hSwitch.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }

            // 2. Same-server re-login (authRevision bump) mid-page-1 and mid-page-2.
            val reloginP1Started = CompletableDeferred<Unit>()
            val reloginP1Gate = CompletableDeferred<Result<PluginAlbumDetail>>()
            val reloginP2Started = CompletableDeferred<Unit>()
            val reloginP2Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val alReloginP1 = album("al-relogin-p1", serverAId)
            val alReloginP2 = album("al-relogin-p2", serverAId)
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val reloginSource = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getAlbumDetail(
                    album: Album,
                    page: Int,
                ): Result<PluginAlbumDetail> {
                    reloginP1Started.complete(Unit)
                    return withContext(NonCancellable) { reloginP1Gate.await() }
                }

                override suspend fun getAlbumSongs(
                    album: Album,
                    page: Int,
                ): Result<PluginCatalogPage<Song>> {
                    reloginP2Started.complete(Unit)
                    return withContext(NonCancellable) { reloginP2Gate.await() }
                }
            }
            val hRelogin = createQuickPlayHarness(listOf(reloginSource), pluginManagerHolder = pmHolder)
            try {
                // Case 2a: re-login during cold page-1 fetch.
                hRelogin.quickPlay.playAlbumByFetch(alReloginP1, AlbumQuickPlayMode.PLAY_NOW)
                runCurrent()
                reloginP1Started.await()

                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                hRelogin.base.coordinator.updateState {
                    PluginLibraryState(
                        serverId = serverAId,
                        authRevision = 2L,
                        isLoggedIn = true,
                        supportsUserAuth = true,
                        capabilities = fullCapabilities,
                    )
                }
                reloginP1Gate.complete(
                    Result.success(
                        PluginAlbumDetail(
                            album = alReloginP1,
                            page = PluginCatalogPage(items = persistentListOf(song("acc1-al-s1")), page = 1, isEnd = true),
                            songsIsEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                assertEquals(0, hRelogin.playback.playAlbumCalls.size)
                assertNull(
                    hRelogin.detailCoordinator.albumDetailCache
                        .snapshot(DetailRouteKey(serverAId, alReloginP1.id), AlbumWithSongs::album)
                        .detail,
                )

                // Case 2b: re-login during page-2 expansion from cached page 1.
                val p2Key = DetailRouteKey(serverAId, alReloginP2.id)
                hRelogin.detailCoordinator.albumDetailCache.putDetail(
                    key = p2Key,
                    detail = AlbumWithSongs(album = alReloginP2, songs = persistentListOf(song("acc2-p1"))),
                    extractSummary = AlbumWithSongs::album,
                )
                hRelogin.detailCoordinator.updateAlbumPaginationState(p2Key) {
                    PluginTrackListPaginationState(songsPage = 1, songsIsEnd = false, songsNextPage = 2)
                }
                hRelogin.quickPlay.playAlbum(alReloginP2, listOf(song("acc2-p1")), startIndex = 0)
                runCurrent()
                reloginP2Started.await()

                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-3", bumpRevision = true)
                hRelogin.base.coordinator.updateState {
                    PluginLibraryState(
                        serverId = serverAId,
                        authRevision = 3L,
                        isLoggedIn = true,
                        supportsUserAuth = true,
                        capabilities = fullCapabilities,
                    )
                }
                reloginP2Gate.complete(
                    Result.success(
                        PluginCatalogPage(items = persistentListOf(song("acc2-stale-p2")), page = 2, isEnd = true),
                    ),
                )
                advanceUntilIdle()

                assertEquals(0, hRelogin.playback.playAlbumCalls.size)
                assertEquals(
                    listOf("acc2-p1"),
                    hRelogin.detailCoordinator.albumDetailCache
                        .snapshot(p2Key, AlbumWithSongs::album)
                        .detail
                        ?.songs
                        ?.map { it.id },
                )
            } finally {
                hRelogin.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `slow album A replace expansion superseded by album B never steals playback queue`() =
        runTest(StandardTestDispatcher()) {
            val alA = album("al-slow-a", serverAId).copy(songCount = 6)
            val alB = album("al-fast-b", serverAId).copy(songCount = 2)
            val slowAStarted = CompletableDeferred<Unit>()
            val slowAGate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getAlbumDetail(
                    album: Album,
                    page: Int,
                ): Result<PluginAlbumDetail> = when (album.id) {
                    "al-fast-b" -> Result.success(
                        PluginAlbumDetail(
                            album = album,
                            page = PluginCatalogPage(
                                items = persistentListOf(song("b1"), song("b2")),
                                page = 1,
                                isEnd = true,
                            ),
                            songsIsEnd = true,
                        ),
                    )
                    else -> error("Unexpected getAlbumDetail(${album.id})")
                }

                override suspend fun getAlbumSongs(
                    album: Album,
                    page: Int,
                ): Result<PluginCatalogPage<Song>> {
                    slowAStarted.complete(Unit)
                    return withContext(NonCancellable) { slowAGate.await() }
                }
            }
            val h = createQuickPlayHarness(listOf(source))
            try {
                val keyA = DetailRouteKey(serverAId, alA.id)
                val page1A = persistentListOf(song("a1"), song("a2"))
                h.detailCoordinator.albumDetailCache.putDetail(
                    key = keyA,
                    detail = AlbumWithSongs(album = alA, songs = page1A),
                    extractSummary = AlbumWithSongs::album,
                )
                h.detailCoordinator.updateAlbumPaginationState(keyA) {
                    PluginTrackListPaginationState(songsPage = 1, songsIsEnd = false, songsNextPage = 2)
                }

                h.quickPlay.playAlbum(alA, page1A, startIndex = 1, shuffle = false)
                runCurrent()
                slowAStarted.await()

                h.quickPlay.playAlbumByFetch(alB, AlbumQuickPlayMode.PLAY_NOW)
                runCurrent()
                assertEquals(1, h.playback.playAlbumCalls.size)
                assertEquals("al-fast-b", h.playback.playAlbumCalls[0].albumId)
                assertEquals(listOf("b1", "b2"), h.playback.playAlbumCalls[0].songIds)

                slowAGate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(song("a3")), page = 2, isEnd = true)),
                )
                advanceUntilIdle()

                assertEquals(1, h.playback.playAlbumCalls.size)
                assertEquals("al-fast-b", h.playback.playAlbumCalls[0].albumId)
                assertFalse(h.detailCoordinator.albumPaginationSnapshot(keyA)?.isLoadingMoreSongs == true)
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `additive album PLAY_NEXT and PLAY_LATER do not cancel replace intent and commit strictly in click order`() =
        runTest(StandardTestDispatcher()) {
            val alReplace = album("al-replace", serverAId)
            val alNext = album("al-next", serverAId)
            val alLater = album("al-later", serverAId)

            val replaceStarted = CompletableDeferred<Unit>()
            val replaceGate = CompletableDeferred<Result<PluginAlbumDetail>>()
            val nextStarted = CompletableDeferred<Unit>()
            val nextGate = CompletableDeferred<Result<PluginAlbumDetail>>()

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getAlbumDetail(
                    album: Album,
                    page: Int,
                ): Result<PluginAlbumDetail> = when (album.id) {
                    "al-replace" -> {
                        replaceStarted.complete(Unit)
                        replaceGate.await()
                    }
                    "al-next" -> {
                        nextStarted.complete(Unit)
                        nextGate.await()
                    }
                    "al-later" -> Result.success(
                        PluginAlbumDetail(
                            album = album,
                            page = PluginCatalogPage(items = persistentListOf(song("later-1")), page = 1, isEnd = true),
                            songsIsEnd = true,
                        ),
                    )
                    else -> error("Unexpected album ${album.id}")
                }
            }
            val h = createQuickPlayHarness(listOf(source))
            try {
                h.quickPlay.playAlbumByFetch(alReplace, AlbumQuickPlayMode.SHUFFLE)
                runCurrent()
                replaceStarted.await()

                h.quickPlay.playAlbumByFetch(alNext, AlbumQuickPlayMode.PLAY_NEXT)
                h.quickPlay.playAlbumByFetch(alLater, AlbumQuickPlayMode.PLAY_LATER)
                runCurrent()
                nextStarted.await()

                assertEquals(0, h.playback.playNextCalls.size)
                assertEquals(0, h.playback.playLaterCalls.size)

                nextGate.complete(
                    Result.success(
                        PluginAlbumDetail(
                            album = alNext,
                            page = PluginCatalogPage(items = persistentListOf(song("next-1")), page = 1, isEnd = true),
                            songsIsEnd = true,
                        ),
                    ),
                )
                runCurrent()
                assertEquals(1, h.playback.playNextCalls.size)
                assertEquals(1, h.playback.playLaterCalls.size)
                assertEquals(listOf("NEXT:next-1", "LATER:later-1"), h.playback.additiveOrder)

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
                assertEquals("al-replace", h.playback.playAlbumCalls[0].albumId)
                assertEquals(listOf("rep-1", "rep-2"), h.playback.playAlbumCalls[0].songIds)
                assertTrue(h.playback.playAlbumCalls[0].shuffle)
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }
}
