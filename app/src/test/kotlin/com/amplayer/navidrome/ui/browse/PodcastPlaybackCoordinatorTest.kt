package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.PODCAST_EPISODE_MEDIA_TYPE
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.PlaylistQuickPlayMode
import com.amplayer.navidrome.ui.PluginMutationNotice
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.playlist
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.podcast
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
class PodcastPlaybackCoordinatorTest {

    private data class PlayPodcastEpisodesCall(
        val podcast: Podcast,
        val episodeIds: List<String>,
        val startIndex: Int,
        val initialPositionMs: Long,
    )

    private data class PlaySongsAtPositionCall(
        val songIds: List<String>,
        val startIndex: Int,
        val sourceContext: QueueSourceContext?,
        val shuffle: Boolean,
        val initialPositionMs: Long,
    )

    private data class PlaySongsCall(
        val songIds: List<String>,
        val startIndex: Int,
        val sourceContext: QueueSourceContext?,
        val shuffle: Boolean,
    )

    private class RecordingPodcastPlaybackController {
        val podcastCalls = CopyOnWriteArrayList<PlayPodcastEpisodesCall>()
        val songsAtPositionCalls = CopyOnWriteArrayList<PlaySongsAtPositionCall>()
        val playSongsCalls = CopyOnWriteArrayList<PlaySongsCall>()

        @Suppress("UNCHECKED_CAST")
        val proxy: PlaybackController = Proxy.newProxyInstance(
            PlaybackController::class.java.classLoader,
            arrayOf(PlaybackController::class.java),
        ) { _, method, args ->
            when (method.name) {
                "playPodcastEpisodes" -> {
                    val pod = args[0] as Podcast
                    val episodes = args[1] as List<Song>
                    val startIndex = args[2] as Int
                    val initialPositionMs = args[3] as Long
                    podcastCalls.add(
                        PlayPodcastEpisodesCall(
                            podcast = pod,
                            episodeIds = episodes.map { it.id },
                            startIndex = startIndex,
                            initialPositionMs = initialPositionMs,
                        ),
                    )
                    Unit
                }
                "playSongsAtPosition" -> {
                    val songs = args[0] as List<Song>
                    val startIndex = args[1] as Int
                    val sourceContext = args[2] as QueueSourceContext?
                    val shuffle = args[3] as Boolean
                    val initialPositionMs = args[4] as Long
                    songsAtPositionCalls.add(
                        PlaySongsAtPositionCall(
                            songIds = songs.map { it.id },
                            startIndex = startIndex,
                            sourceContext = sourceContext,
                            shuffle = shuffle,
                            initialPositionMs = initialPositionMs,
                        ),
                    )
                    Unit
                }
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

    private class PodcastQuickPlayHarness(
        val base: PluginCoordinatorTestHarness,
        val detailCoordinator: DetailRouteCoordinator,
        val quickPlay: QuickPlayQueueCoordinator,
        val playback: RecordingPodcastPlaybackController,
        val notices: CopyOnWriteArrayList<PluginMutationNotice>,
    )

    private fun episodeSong(
        id: String,
        serverId: ServerId = serverAId,
        podcastId: String? = null,
        podcastTitle: String = "",
        durationMs: Long = 300_000L,
    ): Song = Song(
        id = id,
        serverId = serverId,
        title = "Episode $id",
        displayArtist = "Host $id",
        albumTitle = "Show Album $id",
        durationMs = durationMs,
        sourcePayloadJson = podcastId?.let {
            """{"__weiloxMediaType":"$PODCAST_EPISODE_MEDIA_TYPE","podcastId":"$it","podcastTitle":"$podcastTitle","episodeId":"$id"}"""
        },
    )

    private fun TestScope.createPodcastHarness(
        sources: List<MusicSource>,
        pluginManagerHolder: FakePluginManagerHolder? = null,
    ): PodcastQuickPlayHarness {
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
        val playback = RecordingPodcastPlaybackController()
        val notices = CopyOnWriteArrayList<PluginMutationNotice>()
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
            emitMutationNotice = { notices.add(it) },
            getString = { _, _ -> "podcast-load-failed" },
        )
        return PodcastQuickPlayHarness(base, detailCoordinator, quickPlay, playback, notices)
    }

    @Test
    fun `playPodcastEpisodes clamps startIndex normalizes null serverId forwards resume position records recent and ignores empty list`() =
        runTest(StandardTestDispatcher()) {
            val h = createPodcastHarness(listOf(FakePluginMusicSource(serverAId, fullCapabilities)))
            try {
                val ep1 = episodeSong("ep-1", podcastId = "pod-1")
                val ep2 = episodeSong("ep-2", podcastId = "pod-1")
                h.base.coordinator.updateState {
                    it.withEpisodeResumeMapMerged(
                        mapOf(
                            "ep-2" to EpisodeResumeProgress(
                                episodeId = "ep-2",
                                podcastId = "pod-1",
                                positionMs = 45_000L,
                                durationMs = 300_000L,
                                updatedAtMs = 1_000L,
                                completed = false,
                            ),
                        ),
                    )
                }

                // Empty list must be a complete no-op.
                val podWithoutServer = Podcast(id = "pod-1", serverId = null, title = "Show 1")
                h.quickPlay.playPodcastEpisodes(podWithoutServer, emptyList(), startIndex = 0)
                advanceUntilIdle()
                assertTrue(h.playback.podcastCalls.isEmpty())
                assertTrue(h.base.coordinator.pluginLibraryState.value.recentlyPlayedItems.isEmpty())

                // Out-of-bounds startIndex clamps to lastIndex (1 -> ep-2), normalizes null serverId, forwards 45s resume.
                h.quickPlay.playPodcastEpisodes(podWithoutServer, listOf(ep1, ep2), startIndex = 99)
                advanceUntilIdle()

                assertEquals(1, h.playback.podcastCalls.size)
                val call = h.playback.podcastCalls.single()
                assertEquals(serverAId, call.podcast.serverId)
                assertEquals(listOf("ep-1", "ep-2"), call.episodeIds)
                assertEquals(1, call.startIndex)
                assertEquals(45_000L, call.initialPositionMs)
                assertEquals(
                    listOf("podcast:pod-1"),
                    h.base.coordinator.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
                )
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `playPodcastEpisode handles explicit fallback derived metadata podcast and metadata-less playSongsAtPosition fallback`() =
        runTest(StandardTestDispatcher()) {
            val h = createPodcastHarness(listOf(FakePluginMusicSource(serverAId, fullCapabilities)))
            try {
                val epWithMeta = episodeSong("ep-meta", podcastId = "pod-derived", podcastTitle = "Derived Show")
                val epPlain = episodeSong("ep-plain", podcastId = null)
                h.base.coordinator.updateState {
                    it.withEpisodeResumeMapMerged(
                        mapOf(
                            "ep-meta" to EpisodeResumeProgress(
                                episodeId = "ep-meta",
                                podcastId = "pod-derived",
                                positionMs = 25_000L,
                                durationMs = 300_000L,
                                updatedAtMs = 1_000L,
                                completed = false,
                            ),
                            "ep-plain" to EpisodeResumeProgress(
                                episodeId = "ep-plain",
                                podcastId = "",
                                positionMs = 60_000L,
                                durationMs = 300_000L,
                                updatedAtMs = 1_000L,
                                completed = false,
                            ),
                        ),
                    )
                }

                // (a) Explicit fallbackPodcast takes precedence.
                val explicitPod = podcast("pod-explicit", serverAId)
                h.quickPlay.playPodcastEpisode(epWithMeta, fallbackPodcast = explicitPod)
                advanceUntilIdle()
                assertEquals(1, h.playback.podcastCalls.size)
                assertEquals("pod-explicit", h.playback.podcastCalls[0].podcast.id)
                assertEquals(25_000L, h.playback.podcastCalls[0].initialPositionMs)
                assertEquals(
                    listOf("podcast:pod-explicit"),
                    h.base.coordinator.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
                )

                // (b) Derived Podcast from episode.podcastEpisodeMeta when fallbackPodcast is null.
                h.quickPlay.playPodcastEpisode(epWithMeta, fallbackPodcast = null)
                advanceUntilIdle()
                assertEquals(2, h.playback.podcastCalls.size)
                assertEquals("pod-derived", h.playback.podcastCalls[1].podcast.id)
                assertEquals("Derived Show", h.playback.podcastCalls[1].podcast.title)
                assertEquals(25_000L, h.playback.podcastCalls[1].initialPositionMs)
                assertEquals(
                    listOf("podcast:pod-derived", "podcast:pod-explicit"),
                    h.base.coordinator.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
                )

                // (c) No metadata and no fallbackPodcast -> falls back to playSongsAtPosition with QueueSourceType.PODCAST
                //     and does NOT record a podcast entry in recentlyPlayedItems.
                val recentBeforePlain = h.base.coordinator.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey }
                h.quickPlay.playPodcastEpisode(epPlain, fallbackPodcast = null)
                advanceUntilIdle()
                assertEquals(2, h.playback.podcastCalls.size)
                assertEquals(1, h.playback.songsAtPositionCalls.size)
                val fallbackCall = h.playback.songsAtPositionCalls.single()
                assertEquals(listOf("ep-plain"), fallbackCall.songIds)
                assertEquals(QueueSourceType.PODCAST, fallbackCall.sourceContext?.type)
                assertEquals("ep-plain", fallbackCall.sourceContext?.sourceId)
                assertFalse(fallbackCall.shuffle)
                assertEquals(60_000L, fallbackCall.initialPositionMs)
                assertEquals(
                    recentBeforePlain,
                    h.base.coordinator.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
                )
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `playPodcastLatestByFetch covers cache fast paths partial OLDEST_FIRST remote fetch cache miss and failure notice`() =
        runTest(StandardTestDispatcher()) {
            val newestFetchCalls = AtomicInteger(0)
            val podNewestCached = podcast("pod-newest-cached", serverAId)
            val podOldestComplete = podcast("pod-oldest-complete", serverAId)
            val podOldestPartial = podcast("pod-oldest-partial", serverAId)
            val podMiss = podcast("pod-miss", serverAId)
            val podFail = podcast("pod-fail", serverAId)

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getPodcastDetail(
                    podcast: Podcast,
                    page: Int,
                    sortOrder: PodcastEpisodeSortOrder,
                ): Result<PluginPodcastDetail> {
                    if (sortOrder == PodcastEpisodeSortOrder.NEWEST_FIRST) {
                        newestFetchCalls.incrementAndGet()
                    }
                    return when (podcast.id to sortOrder) {
                        "pod-oldest-complete" to PodcastEpisodeSortOrder.OLDEST_FIRST -> Result.success(
                            PluginPodcastDetail(
                                podcast = podcast,
                                episodes = persistentListOf(
                                    episodeSong("o-ep-1", podcastId = podcast.id),
                                    episodeSong("o-ep-2", podcastId = podcast.id),
                                ),
                                page = 1,
                                isEnd = true,
                            ),
                        )
                        "pod-oldest-partial" to PodcastEpisodeSortOrder.OLDEST_FIRST -> Result.success(
                            PluginPodcastDetail(
                                podcast = podcast,
                                episodes = persistentListOf(
                                    episodeSong("o-old-1", podcastId = podcast.id),
                                    episodeSong("o-old-2", podcastId = podcast.id),
                                ),
                                page = 1,
                                isEnd = false,
                                nextPage = 2,
                            ),
                        )
                        "pod-oldest-partial" to PodcastEpisodeSortOrder.NEWEST_FIRST -> Result.success(
                            PluginPodcastDetail(
                                podcast = podcast,
                                episodes = persistentListOf(
                                    episodeSong("ep-latest-200", podcastId = podcast.id),
                                    episodeSong("ep-199", podcastId = podcast.id),
                                ),
                                page = 1,
                                isEnd = false,
                                nextPage = 2,
                            ),
                        )
                        "pod-miss" to PodcastEpisodeSortOrder.NEWEST_FIRST -> Result.success(
                            PluginPodcastDetail(
                                podcast = podcast,
                                episodes = persistentListOf(episodeSong("ep-miss-latest", podcastId = podcast.id)),
                                page = 1,
                                isEnd = true,
                            ),
                        )
                        "pod-fail" to PodcastEpisodeSortOrder.NEWEST_FIRST ->
                            Result.failure(IOException("podcast-network-error"))
                        else -> error("Unexpected remote getPodcastDetail(${podcast.id}, $sortOrder)")
                    }
                }
            }
            val h = createPodcastHarness(listOf(source))
            try {
                h.base.coordinator.updateState {
                    it.withEpisodeResumeMapMerged(
                        mapOf(
                            "ep-latest-200" to EpisodeResumeProgress(
                                episodeId = "ep-latest-200",
                                podcastId = podOldestPartial.id,
                                positionMs = 33_000L,
                                durationMs = 300_000L,
                                updatedAtMs = 1_000L,
                                completed = false,
                            ),
                            "ep-miss-latest" to EpisodeResumeProgress(
                                episodeId = "ep-miss-latest",
                                podcastId = podMiss.id,
                                positionMs = 18_000L,
                                durationMs = 300_000L,
                                updatedAtMs = 1_000L,
                                completed = false,
                            ),
                        ),
                    )
                }

                // 1. NEWEST_FIRST cache hit -> plays index 0 with 0 NEWEST_FIRST remote fetches.
                val newestKey = DetailRouteKey(serverAId, podNewestCached.id)
                h.detailCoordinator.podcastDetailCache.putDetail(
                    key = newestKey,
                    detail = PluginPodcastDetail(
                        podcast = podNewestCached,
                        episodes = persistentListOf(
                            episodeSong("n-ep-2", podcastId = podNewestCached.id),
                            episodeSong("n-ep-1", podcastId = podNewestCached.id),
                        ),
                        page = 1,
                        isEnd = false,
                    ),
                    extractSummary = PluginPodcastDetail::podcast,
                )
                h.quickPlay.playPodcastLatestByFetch(podNewestCached)
                advanceUntilIdle()
                assertEquals(0, newestFetchCalls.get())
                assertEquals(1, h.playback.podcastCalls.size)
                assertEquals(0, h.playback.podcastCalls[0].startIndex)
                assertEquals(listOf("n-ep-2", "n-ep-1"), h.playback.podcastCalls[0].episodeIds)

                // 2. OLDEST_FIRST complete cache (!hasMoreSongs) -> plays lastIndex with 0 NEWEST_FIRST remote fetches.
                h.detailCoordinator.setPodcastSortOrder(serverAId, podOldestComplete.id, PodcastEpisodeSortOrder.OLDEST_FIRST)
                advanceUntilIdle()
                h.quickPlay.playPodcastLatestByFetch(podOldestComplete)
                advanceUntilIdle()
                assertEquals(0, newestFetchCalls.get())
                assertEquals(2, h.playback.podcastCalls.size)
                assertEquals(1, h.playback.podcastCalls[1].startIndex)

                // 3. OLDEST_FIRST partial cache (hasMoreSongs=true) -> fetches NEWEST_FIRST page 1,
                //    does NOT overwrite OLDEST_FIRST cache, plays episode 0 with 33s resume.
                val oldestPartialKey = DetailRouteKey(serverAId, podOldestPartial.id)
                h.detailCoordinator.setPodcastSortOrder(serverAId, podOldestPartial.id, PodcastEpisodeSortOrder.OLDEST_FIRST)
                advanceUntilIdle()
                h.quickPlay.playPodcastLatestByFetch(podOldestPartial)
                advanceUntilIdle()
                assertEquals(1, newestFetchCalls.get())
                assertEquals(3, h.playback.podcastCalls.size)
                assertEquals(listOf("ep-latest-200", "ep-199"), h.playback.podcastCalls[2].episodeIds)
                assertEquals(0, h.playback.podcastCalls[2].startIndex)
                assertEquals(33_000L, h.playback.podcastCalls[2].initialPositionMs)
                assertEquals(
                    listOf("o-old-1", "o-old-2"),
                    h.detailCoordinator.podcastDetailCache
                        .snapshot(oldestPartialKey, PluginPodcastDetail::podcast)
                        .detail
                        ?.episodes
                        ?.map { it.id },
                )

                // 4. Cache miss (default NEWEST_FIRST) -> populates cache & pagination, records recent, plays with resume.
                val missKey = DetailRouteKey(serverAId, podMiss.id)
                h.quickPlay.playPodcastLatestByFetch(podMiss)
                advanceUntilIdle()
                assertEquals(2, newestFetchCalls.get())
                assertEquals(4, h.playback.podcastCalls.size)
                assertEquals(listOf("ep-miss-latest"), h.playback.podcastCalls[3].episodeIds)
                assertEquals(18_000L, h.playback.podcastCalls[3].initialPositionMs)
                assertEquals(
                    listOf("ep-miss-latest"),
                    h.detailCoordinator.podcastDetailCache
                        .snapshot(missKey, PluginPodcastDetail::podcast)
                        .detail
                        ?.episodes
                        ?.map { it.id },
                )
                assertTrue(h.detailCoordinator.podcastPaginationSnapshot(missKey)?.songsIsEnd == true)
                assertEquals("podcast:pod-miss", h.base.coordinator.pluginLibraryState.value.recentlyPlayedItems.first().stableKey)

                // 5. Failed fetch emits error notice without touching playback.
                h.quickPlay.playPodcastLatestByFetch(podFail)
                advanceUntilIdle()
                assertEquals(3, newestFetchCalls.get())
                assertEquals(4, h.playback.podcastCalls.size)
                assertEquals(1, h.notices.size)
                assertTrue(h.notices.single().isError)
                assertEquals("podcast-load-failed", h.notices.single().message)
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `cross-playback superseding authRevision bump and source switch prevent stale podcast or music hijacks`() =
        runTest(StandardTestDispatcher()) {
            // 1. Slow playPodcastLatestByFetch superseded by direct playSongs -> stale podcast must not hijack queue.
            val slowPodStarted = CompletableDeferred<Unit>()
            val slowPodGate = CompletableDeferred<Result<PluginPodcastDetail>>()
            val slowMusicStarted = CompletableDeferred<Unit>()
            val slowMusicGate = CompletableDeferred<Result<PluginPlaylistDetail>>()
            val podSlow = podcast("pod-slow", serverAId)
            val podAuth = podcast("pod-auth", serverAId)
            val podSwitch = podcast("pod-switch", serverAId)
            val plSlow = playlist("pl-slow-music", serverAId)

            val authStarted = CompletableDeferred<Unit>()
            val authGate = CompletableDeferred<Result<PluginPodcastDetail>>()
            val switchStarted = CompletableDeferred<Unit>()
            val switchGate = CompletableDeferred<Result<PluginPodcastDetail>>()

            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val sourceA = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getPodcastDetail(
                    podcast: Podcast,
                    page: Int,
                    sortOrder: PodcastEpisodeSortOrder,
                ): Result<PluginPodcastDetail> = when (podcast.id) {
                    "pod-slow" -> {
                        slowPodStarted.complete(Unit)
                        withContext(NonCancellable) { slowPodGate.await() }
                    }
                    "pod-auth" -> {
                        authStarted.complete(Unit)
                        withContext(NonCancellable) { authGate.await() }
                    }
                    "pod-switch" -> {
                        switchStarted.complete(Unit)
                        withContext(NonCancellable) { switchGate.await() }
                    }
                    else -> error("Unexpected podcast ${podcast.id}")
                }

                override suspend fun getPlaylistDetail(
                    playlist: Playlist,
                    page: Int,
                ): Result<PluginPlaylistDetail> {
                    slowMusicStarted.complete(Unit)
                    return withContext(NonCancellable) { slowMusicGate.await() }
                }
            }
            val sourceB = FakePluginMusicSource(serverBId, fullCapabilities)
            val h = createPodcastHarness(listOf(sourceA, sourceB), pluginManagerHolder = pmHolder)
            try {
                // Case 1: Slow podcast A superseded by direct music playback B.
                h.quickPlay.playPodcastLatestByFetch(podSlow)
                runCurrent()
                slowPodStarted.await()

                h.quickPlay.playSongs(listOf(song("music-b1")))
                runCurrent()
                assertEquals(1, h.playback.playSongsCalls.size)
                assertEquals(listOf("music-b1"), h.playback.playSongsCalls[0].songIds)

                slowPodGate.complete(
                    Result.success(
                        PluginPodcastDetail(
                            podcast = podSlow,
                            episodes = persistentListOf(episodeSong("stale-pod-ep", podcastId = podSlow.id)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()
                assertEquals(0, h.playback.podcastCalls.size)
                assertNull(
                    h.detailCoordinator.podcastDetailCache
                        .snapshot(DetailRouteKey(serverAId, podSlow.id), PluginPodcastDetail::podcast)
                        .detail,
                )
                assertTrue(h.base.coordinator.pluginLibraryState.value.recentlyPlayedItems.isEmpty())
                assertTrue(h.notices.isEmpty())

                // Case 2: Slow music fetch superseded by direct playPodcastEpisodes -> stale music must not hijack podcast.
                h.quickPlay.playPlaylistByFetch(plSlow, PlaylistQuickPlayMode.PLAY_NOW)
                runCurrent()
                slowMusicStarted.await()

                val directPod = podcast("pod-direct", serverAId)
                h.quickPlay.playPodcastEpisodes(directPod, listOf(episodeSong("direct-ep", podcastId = directPod.id)))
                runCurrent()
                assertEquals(1, h.playback.podcastCalls.size)

                slowMusicGate.complete(
                    Result.success(
                        PluginPlaylistDetail(
                            playlist = plSlow,
                            page = PluginCatalogPage(items = persistentListOf(song("stale-music-1")), page = 1, isEnd = true),
                            songsIsEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()
                assertEquals(1, h.playback.playSongsCalls.size)
                assertEquals(listOf("music-b1"), h.playback.playSongsCalls[0].songIds)

                // Case 3: Same-server authRevision bump during slow playPodcastLatestByFetch blocks commit & failure notice.
                h.quickPlay.playPodcastLatestByFetch(podAuth)
                runCurrent()
                authStarted.await()

                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                h.base.coordinator.updateState {
                    PluginLibraryState(
                        serverId = serverAId,
                        authRevision = 2L,
                        isLoggedIn = true,
                        supportsUserAuth = true,
                        capabilities = fullCapabilities,
                    )
                }
                authGate.complete(Result.failure(IOException("acc1-late-failure")))
                advanceUntilIdle()
                assertEquals(1, h.playback.podcastCalls.size)
                assertTrue(h.notices.isEmpty())
                assertNull(
                    h.detailCoordinator.podcastDetailCache
                        .snapshot(DetailRouteKey(serverAId, podAuth.id), PluginPodcastDetail::podcast)
                        .detail,
                )

                // Case 4: Source switch (A -> B) during slow playPodcastLatestByFetch blocks commit, cache, recent, notice.
                h.quickPlay.playPodcastLatestByFetch(podSwitch)
                runCurrent()
                switchStarted.await()

                h.base.sessionCoordinator.prepareSwitch(serverBId)
                h.base.activeServer.value = serverB
                switchGate.complete(
                    Result.success(
                        PluginPodcastDetail(
                            podcast = podSwitch,
                            episodes = persistentListOf(episodeSong("switch-stale-ep", podcastId = podSwitch.id)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()
                assertEquals(1, h.playback.podcastCalls.size)
                assertNull(
                    h.detailCoordinator.podcastDetailCache
                        .snapshot(DetailRouteKey(serverAId, podSwitch.id), PluginPodcastDetail::podcast)
                        .detail,
                )
                assertTrue(h.notices.isEmpty())
            } finally {
                h.base.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }
}
