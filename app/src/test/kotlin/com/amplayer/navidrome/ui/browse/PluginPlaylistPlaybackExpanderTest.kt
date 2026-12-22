package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.PlaylistQuickPlayMode
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.playlist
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
class PluginPlaylistPlaybackExpanderTest {

    private data class PlaySongsCall(
        val songIds: List<String>,
        val startIndex: Int,
        val sourceContext: QueueSourceContext?,
        val shuffle: Boolean,
    )

    private class RecordingPlaybackController {
        val playSongsCalls = CopyOnWriteArrayList<PlaySongsCall>()
        val playNextCalls = CopyOnWriteArrayList<List<String>>()
        val playLaterCalls = CopyOnWriteArrayList<List<String>>()
        val additiveOrder = CopyOnWriteArrayList<String>()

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

    private class QuickPlayPlaylistHarness(
        val base: PluginCoordinatorTestHarness,
        val detailCoordinator: DetailRouteCoordinator,
        val quickPlay: QuickPlayQueueCoordinator,
        val playback: RecordingPlaybackController,
    )

    private fun TestScope.createQuickPlayHarness(
        sources: List<MusicSource>,
        pluginManagerHolder: FakePluginManagerHolder? = null,
    ): QuickPlayPlaylistHarness {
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
        val playback = RecordingPlaybackController()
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
        return QuickPlayPlaylistHarness(base, detailCoordinator, quickPlay, playback)
    }

    @Test
    fun `multi-page expansion preserves page 1 duplicates resumes cached page 1 halts on duplicate page and handles empty playlist`() =
        runTest(StandardTestDispatcher()) {
            val detailCalls = AtomicInteger(0)
            val songsCalls = AtomicInteger(0)
            val plDup = playlist("pl-dup", serverAId, songCount = 10)
            val plCached = playlist("pl-cached", serverAId, songCount = 5)
            val plEmpty = playlist("pl-empty", serverAId, songCount = 0)

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getPlaylistDetail(
                    playlist: Playlist,
                    page: Int,
                ): Result<PluginPlaylistDetail> {
                    detailCalls.incrementAndGet()
                    return when (playlist.id) {
                        "pl-dup" -> Result.success(
                            PluginPlaylistDetail(
                                playlist = playlist,
                                // Intentional duplicate track "s1" inside page 1 must be preserved in exact order.
                                page = PluginCatalogPage(
                                    items = persistentListOf(song("s1"), song("s2"), song("s1")),
                                    page = 1,
                                    isEnd = false,
                                ),
                                songsIsEnd = false,
                                songsNextPage = 2,
                            ),
                        )
                        "pl-empty" -> Result.success(
                            PluginPlaylistDetail(
                                playlist = playlist,
                                page = PluginCatalogPage(items = persistentListOf(), page = 1, isEnd = true),
                                songsIsEnd = true,
                            ),
                        )
                        else -> error("Unexpected getPlaylistDetail(${playlist.id})")
                    }
                }

                override suspend fun getPlaylistSongs(
                    playlist: Playlist,
                    page: Int,
                ): Result<PluginCatalogPage<Song>> {
                    songsCalls.incrementAndGet()
                    return when (playlist.id to page) {
                        "pl-dup" to 2 -> Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(song("s2"), song("s3")),
                                page = 2,
                                isEnd = false,
                            ),
                        )
                        "pl-dup" to 3 -> Result.success(
                            // Repeated earlier page with isEnd=false must halt pagination cleanly.
                            PluginCatalogPage(
                                items = persistentListOf(song("s1"), song("s3")),
                                page = 3,
                                isEnd = false,
                            ),
                        )
                        "pl-cached" to 2 -> Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(song("c3")),
                                page = 2,
                                isEnd = true,
                            ),
                        )
                        else -> error("Unexpected getPlaylistSongs(${playlist.id}, page=$page)")
                    }
                }
            }
            val h = createQuickPlayHarness(listOf(source))
            try {
                h.base.coordinator.updateState {
                    it.mergePlaylistsPage(
                        PluginUserPlaylistsPage(
                            created = persistentListOf(plDup, plCached),
                            page = 1,
                            isEnd = true,
                        ),
                        savedAtEpochMs = 5_000L,
                    )
                }

                // 1. Cold fetch with intentional page-1 duplicate and duplicate page-3 halt.
                h.quickPlay.playPlaylistByFetch(plDup, PlaylistQuickPlayMode.PLAY_NOW)
                advanceUntilIdle()

                assertEquals(1, h.playback.playSongsCalls.size)
                assertEquals(listOf("s1", "s2", "s1", "s3"), h.playback.playSongsCalls[0].songIds)
                assertEquals(0, h.playback.playSongsCalls[0].startIndex)
                assertFalse(h.playback.playSongsCalls[0].shuffle)
                val dupKey = DetailRouteKey(serverAId, "pl-dup")
                val dupPag = h.detailCoordinator.playlistPaginationSnapshot(dupKey)
                assertTrue(dupPag?.songsIsEnd == true)
                assertFalse(dupPag?.isLoadingMoreSongs == true)
                assertEquals(
                    4,
                    h.base.coordinator.pluginLibraryState.value.createdPlaylists.first { it.id == "pl-dup" }.songCount,
                )

                // 2. Cached page-1 resumption via playPlaylist(initialSongs, startIndex=1) skips getPlaylistDetail.
                val cachedKey = DetailRouteKey(serverAId, "pl-cached")
                val cachedPage1 = persistentListOf(song("c1"), song("c2"))
                h.detailCoordinator.playlistDetailCache.putDetail(
                    key = cachedKey,
                    detail = PlaylistWithSongs(playlist = plCached, songs = cachedPage1),
                    extractSummary = PlaylistWithSongs::playlist,
                )
                h.detailCoordinator.updatePlaylistPaginationState(cachedKey) {
                    PluginTrackListPaginationState(songsPage = 1, songsIsEnd = false, songsNextPage = 2)
                }
                val detailCallsBeforeCached = detailCalls.get()
                h.quickPlay.playPlaylist(plCached, cachedPage1, startIndex = 1, shuffle = false)
                advanceUntilIdle()

                assertEquals(detailCallsBeforeCached, detailCalls.get())
                assertEquals(2, h.playback.playSongsCalls.size)
                assertEquals(listOf("c1", "c2", "c3"), h.playback.playSongsCalls[1].songIds)
                assertEquals(1, h.playback.playSongsCalls[1].startIndex)
                assertTrue(h.detailCoordinator.playlistPaginationSnapshot(cachedKey)?.songsIsEnd == true)

                // 3. Empty playlist returns cleanly with zero extra playSongs calls.
                h.quickPlay.playPlaylistByFetch(plEmpty, PlaylistQuickPlayMode.PLAY_NOW)
                advanceUntilIdle()
                assertEquals(2, h.playback.playSongsCalls.size)
                assertTrue(h.detailCoordinator.playlistPaginationSnapshot(DetailRouteKey(serverAId, "pl-empty"))?.songsIsEnd == true)
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `page 2 failure preserves page 1 tracks clears isLoadingMoreSongs and commits playback cleanly`() =
        runTest(StandardTestDispatcher()) {
            val pl = playlist("pl-fail-p2", serverAId, songCount = 25)
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getPlaylistDetail(
                    playlist: Playlist,
                    page: Int,
                ): Result<PluginPlaylistDetail> = Result.success(
                    PluginPlaylistDetail(
                        playlist = playlist,
                        page = PluginCatalogPage(
                            items = persistentListOf(song("p1-1"), song("p1-2")),
                            page = 1,
                            isEnd = false,
                        ),
                        songsIsEnd = false,
                        songsNextPage = 2,
                    ),
                )

                override suspend fun getPlaylistSongs(
                    playlist: Playlist,
                    page: Int,
                ): Result<PluginCatalogPage<Song>> = Result.failure(IOException("page2-network-failure"))
            }
            val h = createQuickPlayHarness(listOf(source))
            try {
                h.base.coordinator.updateState {
                    it.mergePlaylistsPage(
                        PluginUserPlaylistsPage(created = persistentListOf(pl), page = 1, isEnd = true),
                        savedAtEpochMs = 5_000L,
                    )
                }

                h.quickPlay.playPlaylistByFetch(pl, PlaylistQuickPlayMode.PLAY_NOW)
                advanceUntilIdle()

                assertEquals(1, h.playback.playSongsCalls.size)
                assertEquals(listOf("p1-1", "p1-2"), h.playback.playSongsCalls[0].songIds)
                val key = DetailRouteKey(serverAId, pl.id)
                val pagination = h.detailCoordinator.playlistPaginationSnapshot(key)
                assertFalse(pagination?.isLoadingMoreSongs == true)
                assertFalse(pagination?.songsIsEnd == true)
                assertEquals(
                    25,
                    h.base.coordinator.pluginLibraryState.value.createdPlaylists.single().songCount,
                )
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `source switch and same-server re-login mid-expansion abort with zero stale cache counts or playback commits`() =
        runTest(StandardTestDispatcher()) {
            // 1. Source switch A -> B mid-page-2 expansion.
            val p2Started = CompletableDeferred<Unit>()
            val p2Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val plSwitch = playlist("pl-switch", serverAId, songCount = 10)
            val sourceA = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getPlaylistDetail(
                    playlist: Playlist,
                    page: Int,
                ): Result<PluginPlaylistDetail> = Result.success(
                    PluginPlaylistDetail(
                        playlist = playlist,
                        page = PluginCatalogPage(items = persistentListOf(song("a1")), page = 1, isEnd = false),
                        songsIsEnd = false,
                        songsNextPage = 2,
                    ),
                )

                override suspend fun getPlaylistSongs(
                    playlist: Playlist,
                    page: Int,
                ): Result<PluginCatalogPage<Song>> {
                    p2Started.complete(Unit)
                    return withContext(NonCancellable) { p2Gate.await() }
                }
            }
            val sourceB = FakePluginMusicSource(serverBId, fullCapabilities)
            val hSwitch = createQuickPlayHarness(listOf(sourceA, sourceB))
            try {
                hSwitch.quickPlay.playPlaylistByFetch(plSwitch, PlaylistQuickPlayMode.PLAY_NOW)
                runCurrent()
                p2Started.await()

                hSwitch.base.sessionCoordinator.prepareSwitch(serverBId)
                hSwitch.base.activeServer.value = serverB
                p2Gate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(song("a2-stale")), page = 2, isEnd = true)),
                )
                advanceUntilIdle()

                assertEquals(0, hSwitch.playback.playSongsCalls.size)
                val cachedAfterSwitch = hSwitch.detailCoordinator.playlistDetailCache
                    .snapshot(DetailRouteKey(serverAId, plSwitch.id), PlaylistWithSongs::playlist)
                    .detail
                assertEquals(listOf("a1"), cachedAfterSwitch?.songs?.map { it.id })
            } finally {
                hSwitch.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }

            // 2. Same-server re-login (authRevision 1 -> 2) mid-page-1 AND mid-page-2.
            val reloginP1Started = CompletableDeferred<Unit>()
            val reloginP1Gate = CompletableDeferred<Result<PluginPlaylistDetail>>()
            val reloginP2Started = CompletableDeferred<Unit>()
            val reloginP2Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val plReloginP1 = playlist("pl-relogin-p1", serverAId, songCount = 5)
            val plReloginP2 = playlist("pl-relogin-p2", serverAId, songCount = 50)
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val reloginSource = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getPlaylistDetail(
                    playlist: Playlist,
                    page: Int,
                ): Result<PluginPlaylistDetail> {
                    reloginP1Started.complete(Unit)
                    return withContext(NonCancellable) { reloginP1Gate.await() }
                }

                override suspend fun getPlaylistSongs(
                    playlist: Playlist,
                    page: Int,
                ): Result<PluginCatalogPage<Song>> {
                    reloginP2Started.complete(Unit)
                    return withContext(NonCancellable) { reloginP2Gate.await() }
                }
            }
            val hRelogin = createQuickPlayHarness(listOf(reloginSource), pluginManagerHolder = pmHolder)
            try {
                // Case 2a: re-login during cold page-1 fetch.
                hRelogin.quickPlay.playPlaylistByFetch(plReloginP1, PlaylistQuickPlayMode.PLAY_NOW)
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
                        createdPlaylists = persistentListOf(plReloginP1.copy(songCount = 77)),
                        playlistsPage = 1,
                    )
                }
                reloginP1Gate.complete(
                    Result.success(
                        PluginPlaylistDetail(
                            playlist = plReloginP1.copy(songCount = 2),
                            page = PluginCatalogPage(items = persistentListOf(song("acc1-s1")), page = 1, isEnd = true),
                            songsIsEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                assertEquals(0, hRelogin.playback.playSongsCalls.size)
                assertNull(
                    hRelogin.detailCoordinator.playlistDetailCache
                        .snapshot(DetailRouteKey(serverAId, plReloginP1.id), PlaylistWithSongs::playlist)
                        .detail,
                )
                assertEquals(
                    77,
                    hRelogin.base.coordinator.pluginLibraryState.value.createdPlaylists.single().songCount,
                )

                // Case 2b: re-login during page-2 expansion from cached page 1.
                val p2Key = DetailRouteKey(serverAId, plReloginP2.id)
                hRelogin.detailCoordinator.playlistDetailCache.putDetail(
                    key = p2Key,
                    detail = PlaylistWithSongs(playlist = plReloginP2, songs = persistentListOf(song("acc2-p1"))),
                    extractSummary = PlaylistWithSongs::playlist,
                )
                hRelogin.detailCoordinator.updatePlaylistPaginationState(p2Key) {
                    PluginTrackListPaginationState(songsPage = 1, songsIsEnd = false, songsNextPage = 2)
                }
                hRelogin.quickPlay.playPlaylist(plReloginP2, listOf(song("acc2-p1")), startIndex = 0)
                runCurrent()
                reloginP2Started.await()

                // Re-login to Account 3 (authRevision 2 -> 3).
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-3", bumpRevision = true)
                hRelogin.base.coordinator.updateState {
                    PluginLibraryState(
                        serverId = serverAId,
                        authRevision = 3L,
                        isLoggedIn = true,
                        supportsUserAuth = true,
                        capabilities = fullCapabilities,
                        createdPlaylists = persistentListOf(plReloginP2.copy(songCount = 50)),
                        playlistsPage = 1,
                    )
                }
                reloginP2Gate.complete(
                    Result.success(
                        PluginCatalogPage(items = persistentListOf(song("acc2-stale-p2")), page = 2, isEnd = true),
                    ),
                )
                advanceUntilIdle()

                assertEquals(0, hRelogin.playback.playSongsCalls.size)
                assertEquals(
                    50,
                    hRelogin.base.coordinator.pluginLibraryState.value.createdPlaylists.single().songCount,
                )
                assertEquals(
                    listOf("acc2-p1"),
                    hRelogin.detailCoordinator.playlistDetailCache
                        .snapshot(p2Key, PlaylistWithSongs::playlist)
                        .detail
                        ?.songs
                        ?.map { it.id },
                )
            } finally {
                hRelogin.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `slow playlist A replace expansion superseded by tapping playlist B never steals playback queue`() =
        runTest(StandardTestDispatcher()) {
            val plA = playlist("pl-slow-a", serverAId, songCount = 6)
            val plB = playlist("pl-fast-b", serverAId, songCount = 2)
            val slowAStarted = CompletableDeferred<Unit>()
            val slowAGate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getPlaylistDetail(
                    playlist: Playlist,
                    page: Int,
                ): Result<PluginPlaylistDetail> = when (playlist.id) {
                    "pl-fast-b" -> Result.success(
                        PluginPlaylistDetail(
                            playlist = playlist,
                            page = PluginCatalogPage(
                                items = persistentListOf(song("b1"), song("b2")),
                                page = 1,
                                isEnd = true,
                            ),
                            songsIsEnd = true,
                        ),
                    )
                    else -> error("Unexpected getPlaylistDetail(${playlist.id})")
                }

                override suspend fun getPlaylistSongs(
                    playlist: Playlist,
                    page: Int,
                ): Result<PluginCatalogPage<Song>> {
                    slowAStarted.complete(Unit)
                    return withContext(NonCancellable) { slowAGate.await() }
                }
            }
            val h = createQuickPlayHarness(listOf(source))
            try {
                val keyA = DetailRouteKey(serverAId, plA.id)
                val page1A = persistentListOf(song("a1"), song("a2"))
                h.detailCoordinator.playlistDetailCache.putDetail(
                    key = keyA,
                    detail = PlaylistWithSongs(playlist = plA, songs = page1A),
                    extractSummary = PlaylistWithSongs::playlist,
                )
                h.detailCoordinator.updatePlaylistPaginationState(keyA) {
                    PluginTrackListPaginationState(songsPage = 1, songsIsEnd = false, songsNextPage = 2)
                }

                // Tap playlist A (starts slow page-2 expansion).
                h.quickPlay.playPlaylist(plA, page1A, startIndex = 1, shuffle = false)
                runCurrent()
                slowAStarted.await()

                // User taps playlist B -> commits immediately and supersedes playlist A.
                h.quickPlay.playPlaylistByFetch(plB, PlaylistQuickPlayMode.PLAY_NOW)
                runCurrent()
                assertEquals(1, h.playback.playSongsCalls.size)
                assertEquals(listOf("b1", "b2"), h.playback.playSongsCalls[0].songIds)
                assertEquals("pl-fast-b", h.playback.playSongsCalls[0].sourceContext?.sourceId)

                // Slow playlist A completes late -> must never steal playback queue; loading flag clears.
                slowAGate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(song("a3")), page = 2, isEnd = true)),
                )
                advanceUntilIdle()

                assertEquals(1, h.playback.playSongsCalls.size)
                assertEquals("pl-fast-b", h.playback.playSongsCalls[0].sourceContext?.sourceId)
                assertFalse(h.detailCoordinator.playlistPaginationSnapshot(keyA)?.isLoadingMoreSongs == true)
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `additive PLAY_NEXT and PLAY_LATER do not cancel replace intent and commit strictly in click order`() =
        runTest(StandardTestDispatcher()) {
            val plReplace = playlist("pl-replace", serverAId, songCount = 2)
            val plNext = playlist("pl-next", serverAId, songCount = 1)
            val plLater = playlist("pl-later", serverAId, songCount = 1)

            val replaceStarted = CompletableDeferred<Unit>()
            val replaceGate = CompletableDeferred<Result<PluginPlaylistDetail>>()
            val nextStarted = CompletableDeferred<Unit>()
            val nextGate = CompletableDeferred<Result<PluginPlaylistDetail>>()

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getPlaylistDetail(
                    playlist: Playlist,
                    page: Int,
                ): Result<PluginPlaylistDetail> = when (playlist.id) {
                    "pl-replace" -> {
                        replaceStarted.complete(Unit)
                        replaceGate.await()
                    }
                    "pl-next" -> {
                        nextStarted.complete(Unit)
                        nextGate.await()
                    }
                    "pl-later" -> Result.success(
                        PluginPlaylistDetail(
                            playlist = playlist,
                            page = PluginCatalogPage(items = persistentListOf(song("later-1")), page = 1, isEnd = true),
                            songsIsEnd = true,
                        ),
                    )
                    else -> error("Unexpected playlist ${playlist.id}")
                }
            }
            val h = createQuickPlayHarness(listOf(source))
            try {
                // Start replace intent (SHUFFLE).
                h.quickPlay.playPlaylistByFetch(plReplace, PlaylistQuickPlayMode.SHUFFLE)
                runCurrent()
                replaceStarted.await()

                // Launch additive PLAY_NEXT (slow) followed by PLAY_LATER (fast).
                h.quickPlay.playPlaylistByFetch(plNext, PlaylistQuickPlayMode.PLAY_NEXT)
                h.quickPlay.playPlaylistByFetch(plLater, PlaylistQuickPlayMode.PLAY_LATER)
                runCurrent()
                nextStarted.await()

                // PLAY_LATER finished fetching first but must wait for PLAY_NEXT to preserve click order.
                assertEquals(0, h.playback.playNextCalls.size)
                assertEquals(0, h.playback.playLaterCalls.size)

                // Complete PLAY_NEXT -> both additive intents commit in click order (NEXT then LATER).
                nextGate.complete(
                    Result.success(
                        PluginPlaylistDetail(
                            playlist = plNext,
                            page = PluginCatalogPage(items = persistentListOf(song("next-1")), page = 1, isEnd = true),
                            songsIsEnd = true,
                        ),
                    ),
                )
                runCurrent()
                assertEquals(1, h.playback.playNextCalls.size)
                assertEquals(1, h.playback.playLaterCalls.size)
                assertEquals(listOf("NEXT:next-1", "LATER:later-1"), h.playback.additiveOrder)

                // Replace intent must still be alive and commit cleanly when its fetch resolves.
                replaceGate.complete(
                    Result.success(
                        PluginPlaylistDetail(
                            playlist = plReplace,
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

                assertEquals(1, h.playback.playSongsCalls.size)
                assertEquals(listOf("rep-1", "rep-2"), h.playback.playSongsCalls[0].songIds)
                assertTrue(h.playback.playSongsCalls[0].shuffle)
                assertEquals("pl-replace", h.playback.playSongsCalls[0].sourceContext?.sourceId)
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }
}
