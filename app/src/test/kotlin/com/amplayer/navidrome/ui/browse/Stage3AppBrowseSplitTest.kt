package com.amplayer.navidrome.ui.browse

import android.content.Intent
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.PODCAST_EPISODE_MEDIA_TYPE
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.sync.PodcastResumeCheckpoint
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginArtistDetail
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginCustomSearchTab
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.local.LocalFolderScanSummary
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.HomeSectionSpec
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.ListenNowLoader
import com.amplayer.navidrome.ui.ListenNowSectionsState
import com.amplayer.navidrome.ui.LocalFolderSessionBridge
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.plugin.PluginCustomLibrarySectionState
import com.amplayer.navidrome.ui.plugin.PluginCustomSearchTabResultState
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.PluginPaginatedSlice
import com.amplayer.navidrome.ui.plugin.PluginSearchUiState
import com.amplayer.navidrome.ui.plugin.withPluginLikedOverlay
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage3AppBrowseSplitTest {

    private val pluginServerId = ServerId("plugin:stage3_test")
    private val pluginServer = ServerConfig(
        id = pluginServerId,
        name = "Stage 3 Plugin",
        primaryUrl = "plugin://stage3_test",
        kind = ServerKind.PLUGIN,
        isActive = true,
    )

    private fun song(
        id: String,
        title: String = "Track $id",
        starred: Boolean = false,
        podcastId: String? = null,
    ): Song = Song(
        id = id,
        serverId = pluginServerId,
        title = title,
        displayArtist = "Artist",
        albumTitle = "Album",
        durationMs = 180_000L,
        isStarred = starred,
        sourcePayloadJson = podcastId?.let {
            """{"__weiloxMediaType":"$PODCAST_EPISODE_MEDIA_TYPE","podcastId":"$it","episodeId":"$id"}"""
        },
    )

    private fun playlist(id: String, name: String = "Playlist $id"): Playlist = Playlist(
        id = id,
        serverId = pluginServerId,
        name = name,
        songCount = 5,
    )

    private fun podcast(id: String, subscribed: Boolean = false): Podcast = Podcast(
        id = id,
        serverId = pluginServerId,
        title = "Podcast $id",
        host = "Host",
        episodeCount = 200,
        subscribed = subscribed,
    )

    @Test
    fun `PluginPaginatedSlice terminates on duplicate page 2 and tracks error remediation cleanly`() {
        val initial = PluginPaginatedSlice<Song>().withLoading()
        assertTrue(initial.isLoading)

        val failed = initial.withError("Setup missing", PluginErrorRemediation.CONFIGURE_VARS)
        assertFalse(failed.isLoading)
        assertEquals("Setup missing", failed.errorMessage)
        assertEquals(PluginErrorRemediation.CONFIGURE_VARS, failed.errorRemediation)

        val page1 = failed.mergePage(
            incoming = listOf(song("s1"), song("s2")),
            pageNumber = 1,
            incomingIsEnd = false,
            savedAtEpochMs = 1_000L,
            keySelector = Song::id,
        )
        assertEquals(listOf("s1", "s2"), page1.items.map(Song::id))
        assertFalse(page1.isEnd)
        assertNull(page1.errorMessage)
        assertNull(page1.errorRemediation)

        // Duplicate page 2 returning 0 net-new items with incomingIsEnd=false MUST force isEnd=true!
        val page2Duplicate = page1.mergePage(
            incoming = listOf(song("s1"), song("s2")),
            pageNumber = 2,
            incomingIsEnd = false,
            keySelector = Song::id,
        )
        assertEquals(listOf("s1", "s2"), page2Duplicate.items.map(Song::id))
        assertTrue("Duplicate page 2+ must terminate pagination", page2Duplicate.isEnd)
    }

    @Test
    fun `centralized withPluginLikedOverlay updates ListenNow shelves, CustomLibrarySection, and CustomSearchTabs`() {
        val likedIds = persistentSetOf("s_liked", "ep_liked")

        val homeState = ListenNowSectionsState(
            heroItems = persistentListOf(HomeShelfItem.SongItem(song = song("s_liked", starred = false))),
            customSections = persistentListOf(
                HomeSectionSpec(
                    id = "sec_songs",
                    title = "Hot Tracks",
                    items = persistentListOf(
                        HomeShelfItem.SongItem(song = song("s_liked", starred = false)),
                        HomeShelfItem.SongItem(song = song("s_other", starred = true)),
                    ),
                ),
            ),
        )
        val overlaidHome = homeState.withPluginLikedOverlay(likedIds)
        assertTrue((overlaidHome.heroItems.single() as HomeShelfItem.SongItem).song.isStarred)
        val homeSectionSongs = overlaidHome.customSections.single().items.map {
            (it as HomeShelfItem.SongItem).song
        }
        assertTrue(homeSectionSongs[0].isStarred)
        assertFalse(homeSectionSongs[1].isStarred)

        val customSection = PluginCustomLibrarySectionState(
            songs = persistentListOf(song("s_liked", starred = false), song("s_unliked", starred = true)),
        )
        val overlaidSection = customSection.withPluginLikedOverlay(likedIds)
        assertTrue(overlaidSection.songs[0].isStarred)
        assertFalse(overlaidSection.songs[1].isStarred)

        val customTab = PluginCustomSearchTab(id = "cloud", title = "Cloud", itemType = PluginItemType.SONG)
        val searchState = PluginSearchUiState(
            songs = persistentListOf(song("s_liked", starred = false)),
            podcastEpisodes = persistentListOf(song("ep_liked", starred = false, podcastId = "p1")),
            customTabs = persistentListOf(customTab),
            customTabResults = persistentMapOf(
                "cloud" to PluginCustomSearchTabResultState(
                    songs = persistentListOf(song("s_liked", starred = false), song("s_plain", starred = false)),
                ),
            ),
        )
        val overlaidSearch = searchState.withPluginLikedOverlay(likedIds)
        assertTrue(overlaidSearch.songs.single().isStarred)
        assertTrue(overlaidSearch.podcastEpisodes.single().isStarred)
        assertTrue(overlaidSearch.customTabResults.getValue("cloud").songs[0].isStarred)
        assertFalse(overlaidSearch.customTabResults.getValue("cloud").songs[1].isStarred)
    }

    @Test
    fun `ListenNowLoader preserves visible plugin Home shelves when forced refresh fails or returns empty`(): Unit = runBlocking {
        var shouldFail = true
        val source = object : BaseFakeMusicSource(pluginServerId) {
            override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> =
                if (shouldFail) Result.failure(IllegalStateException("Network down"))
                else Result.success(PluginHomeShelfFeed())
        }
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        val epoch = coordinator.activateServerSession(pluginServerId, isLocalFolder = false) {}
        val loader = ListenNowLoader(
            libraryRepository = unusedProxy(),
            subsonicApiClient = unusedProxy(),
            sessionCoordinator = coordinator,
            sourceRegistry = SingleSourceRegistry(source),
            snapshotStorage = RecordingSnapshotStorage(),
        )

        val existingVisible = ListenNowSectionsState(
            heroItems = persistentListOf(HomeShelfItem.SongItem(song = song("existing_hero"))),
        )
        var currentSections = existingVisible
        var capturedError: Throwable? = null

        loader.loadPluginSections(
            serverId = pluginServerId,
            epoch = epoch,
            force = true,
            hasVisibleSections = { true },
            updateSections = { transform -> currentSections = transform(currentSections) },
            onRefreshingChanged = {},
            onError = { capturedError = it },
        )
        assertEquals(
            "Visible shelves must NOT be wiped to empty on failed pull-to-refresh",
            existingVisible,
            currentSections,
        )
        assertNull("Visible shelves must NOT be replaced by full-page error", capturedError)

        // When no shelves are visible yet, failure IS reported to onError
        loader.loadPluginSections(
            serverId = pluginServerId,
            epoch = epoch,
            force = true,
            hasVisibleSections = { false },
            updateSections = {},
            onRefreshingChanged = {},
            onError = { capturedError = it },
        )
        assertNotNull(capturedError)

        shouldFail = false
        loader.loadPluginSections(
            serverId = pluginServerId,
            epoch = epoch,
            force = true,
            hasVisibleSections = { true },
            updateSections = { transform -> currentSections = transform(currentSections) },
            onRefreshingChanged = {},
            onError = { capturedError = it },
        )
        assertEquals(
            "Visible shelves must NOT be wiped when forced refresh returns empty feed",
            existingVisible,
            currentSections,
        )
    }

    @Test
    fun `LibraryBrowseViewModel writes mutations through to PluginSnapshotStorageController immediately`(): Unit = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val storage = RecordingSnapshotStorage()
            val source = object : BaseFakeMusicSource(pluginServerId) {
                override val capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                    supportsUserAuth = true,
                    supportsUserPlaylists = true,
                    supportsUserLikedSongs = true,
                    supportsSongLikeMutation = true,
                    supportsPlaylistCreate = true,
                    supportsPlaylistDelete = true,
                    supportsPlaylistRename = true,
                    supportsPodcasts = true,
                    supportsUserSubscribedPodcasts = true,
                    supportsCollectionSaveMutation = true,
                )

                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> =
                    Result.success(PluginCatalogPage(items = persistentListOf(song("s1", starred = true)), page = 1, isEnd = true))

                override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> =
                    Result.success(
                        PluginUserPlaylistsPage(
                            created = persistentListOf(playlist("pl_1", "Original")),
                            subscribed = persistentListOf<Playlist>(),
                            page = 1,
                            isEnd = true,
                        ),
                    )

                override suspend fun getUserSubscribedPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> =
                    Result.success(PluginCatalogPage(items = persistentListOf<Podcast>(), page = 1, isEnd = true))

                override suspend fun setSongLiked(song: Song, liked: Boolean): Result<Boolean> = Result.success(liked)
                override suspend fun renamePlaylist(playlist: Playlist, newTitle: String): Result<Playlist> =
                    Result.success(playlist.copy(name = newTitle))
                override suspend fun deletePlaylist(playlist: Playlist): Result<Unit> = Result.success(Unit)
                override suspend fun setCollectionSaved(
                    type: PluginCollectionType,
                    targetId: String,
                    saved: Boolean,
                    targetPayloadJson: String?,
                ): Result<Boolean> = Result.success(saved)
            }

            val playback = RecordingPlaybackController()
            val vm = createPluginViewModel(vmScope, source, storage, playback)

            withTimeout(2_000L) {
                vm.pluginLibraryState.first { it.serverId == pluginServerId && it.isLoggedIn }
            }
            vm.ensurePluginLikedSongsLoaded(force = true)
            vm.ensurePluginPlaylistsLoaded(force = true)
            vm.ensurePluginSubscribedPodcastsLoaded(force = true)
            withTimeout(2_000L) {
                vm.pluginLibraryState.first {
                    it.likedSongs.any { s -> s.id == "s1" } &&
                        it.createdPlaylists.any { p -> p.id == "pl_1" }
                }
            }

            // 1. Like new track -> snapshot immediately reflects ["s2", "s1"]
            vm.toggleFavorite(song("s2", starred = false))
            withTimeout(2_000L) {
                while (storage.lastSavedLikedSongs?.items?.any { it.id == "s2" } != true) delay(10L)
            }
            assertTrue(storage.lastSavedLikedSongs!!.items.any { it.id == "s2" })

            // 2. Create playlist -> snapshot immediately contains pl_created
            vm.onPluginPlaylistCreated(playlist("pl_created", "Fresh List"))
            withTimeout(2_000L) {
                while (storage.lastSavedPlaylists?.created?.any { it.id == "pl_created" } != true) delay(10L)
            }

            // 3. Rename playlist -> snapshot immediately reflects new title
            vm.renamePluginPlaylist(playlist("pl_1", "Original"), "Renamed Title")
            withTimeout(2_000L) {
                while (storage.lastSavedPlaylists?.created?.firstOrNull { it.id == "pl_1" }?.name != "Renamed Title") {
                    delay(10L)
                }
            }

            // 4. Delete playlist -> snapshot immediately drops pl_1
            vm.deletePluginPlaylist(playlist("pl_1", "Renamed Title"))
            withTimeout(2_000L) {
                while (storage.lastSavedPlaylists?.created?.any { it.id == "pl_1" } == true) delay(10L)
            }
            assertFalse(storage.lastSavedPlaylists!!.created.any { it.id == "pl_1" })

            // 5. Subscribe podcast -> snapshot immediately persists pod_9
            vm.toggleSubscribePluginPodcast(podcast("pod_9", subscribed = false))
            withTimeout(2_000L) {
                while (storage.lastSavedPodcasts?.items?.any { it.id == "pod_9" } != true) delay(10L)
            }
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `bounded podcast caches, artist songs pagination, OLDEST_FIRST play latest fix, and zero-tick resume reload`(): Unit = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val storage = RecordingSnapshotStorage().apply {
                resumeMap = mapOf(
                    "ep_resume" to EpisodeResumeProgress(
                        episodeId = "ep_resume",
                        podcastId = "pod_1",
                        positionMs = 45_000L,
                        durationMs = 180_000L,
                        completed = false,
                        updatedAtMs = 9_999L,
                    ),
                )
            }
            val artistWorksCalls = AtomicInteger(0)
            val source = object : BaseFakeMusicSource(pluginServerId) {
                override val capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                    supportsPodcasts = true,
                )

                override suspend fun getPodcastDetail(
                    podcast: Podcast,
                    page: Int,
                    sortOrder: PodcastEpisodeSortOrder,
                ): Result<PluginPodcastDetail> {
                    val episodes = if (sortOrder == PodcastEpisodeSortOrder.OLDEST_FIRST) {
                        persistentListOf(song("ep_1", podcastId = podcast.id), song("ep_20", podcastId = podcast.id))
                    } else {
                        persistentListOf(song("ep_200_newest", podcastId = podcast.id), song("ep_199", podcastId = podcast.id))
                    }
                    return Result.success(
                        PluginPodcastDetail(
                            podcast = podcast,
                            episodes = episodes,
                            page = 1,
                            isEnd = false,
                            totalEpisodeCount = 200,
                        ),
                    )
                }

                override suspend fun getArtistDetail(artist: Artist, page: Int): Result<PluginArtistDetail> =
                    Result.success(
                        PluginArtistDetail(
                            artist = artist,
                            songs = PluginCatalogPage(
                                items = persistentListOf(song("ar_s1")),
                                page = 1,
                                isEnd = false,
                            ),
                            albums = PluginCatalogPage(
                                items = persistentListOf<Album>(),
                                page = 1,
                                isEnd = true,
                            ),
                        ),
                    )

                override suspend fun getArtistWorks(
                    artist: Artist,
                    type: PluginSearchType,
                    page: Int,
                ): Result<PluginSearchResult> {
                    artistWorksCalls.incrementAndGet()
                    return Result.success(
                        PluginSearchResult(
                            query = artist.name,
                            type = PluginSearchType.SONG,
                            page = page,
                            isEnd = true,
                            songs = persistentListOf(song("ar_s2")),
                        ),
                    )
                }
            }

            val playback = RecordingPlaybackController()
            val vm = createPluginViewModel(vmScope, source, storage, playback)
            withTimeout(2_000L) {
                vm.pluginLibraryState.first { it.serverId == pluginServerId }
            }

            // 1. Bounded podcast sort & pagination maps (<= BROWSE_DETAIL_CACHE_LIMIT even after opening 40 distinct podcasts)
            for (i in 1..(BROWSE_DETAIL_CACHE_LIMIT + 8)) {
                val p = podcast("pod_$i")
                vm.openPodcast(p)
                vm.setPodcastSortOrder(pluginServerId, p.id, PodcastEpisodeSortOrder.OLDEST_FIRST)
            }
            vm.awaitPendingDetailRefreshes()
            assertTrue(
                "podcastSortOrders must stay bounded <= $BROWSE_DETAIL_CACHE_LIMIT",
                vm.podcastSortOrderMapSizeForTest <= BROWSE_DETAIL_CACHE_LIMIT,
            )
            assertTrue(
                "podcastPaginationStates must stay bounded <= $BROWSE_DETAIL_CACHE_LIMIT",
                vm.podcastPaginationMapSizeForTest <= BROWSE_DETAIL_CACHE_LIMIT,
            )

            // 2. Under OLDEST_FIRST with hasMoreSongs=true, playPodcastLatestByFetch MUST fetch NEWEST_FIRST
            //    and play ep_200_newest instead of page-1's ep_20!
            val targetPodcast = podcast("pod_${BROWSE_DETAIL_CACHE_LIMIT + 8}")
            vm.playPodcastLatestByFetch(targetPodcast)
            vm.awaitPendingPlayFetches()
            assertEquals("ep_200_newest", playback.lastPlayedSongs.firstOrNull()?.id)

            // 3. Artist songs pagination wires page 1 + loadMorePluginArtistSongs page 2 cleanly
            vm.ensureArtistPrepared(pluginServerId, ArtistRef(id = "art_1", name = "Test Artist"))
            val artistPagination = vm.observePluginArtistPaginationState(pluginServerId, "art_1")
            withTimeout(2_000L) {
                artistPagination.first { it.songs.size == 1 && it.hasMoreSongs }
            }
            vm.loadMorePluginArtistSongs(pluginServerId, "art_1")
            withTimeout(2_000L) {
                artistPagination.first { it.songs.map(Song::id) == listOf("ar_s1", "ar_s2") && !it.hasMoreSongs }
            }
            assertEquals(1, artistWorksCalls.get())

            // 4. Podcast playback position ticks cause 0 VM saveEpisodeResumeProgress calls, live
            //    podcastResumeCheckpoints update episodeResumeMap immediately while playing, and
            //    pausing reloads episodeResumeMap from storage!
            val activeEp = song("ep_resume", podcastId = "pod_1")
            playback.mutablePlaybackState.value = PlaybackUiState(currentSong = activeEp, isPlaying = true, positionMs = 10_000L)
            playback.mutablePlaybackState.value = PlaybackUiState(currentSong = activeEp, isPlaying = true, positionMs = 30_000L)
            delay(60L)
            assertEquals("ViewModel must never call saveEpisodeResumeProgress directly", 0, storage.saveResumeCalls.get())

            playback.mutableCheckpoints.tryEmit(
                PodcastResumeCheckpoint(
                    serverId = pluginServerId,
                    episodeId = "ep_resume",
                    podcastId = "pod_1",
                    positionMs = 30_000L,
                    durationMs = 120_000L,
                    completed = false,
                    updatedAtEpochMs = 1_500L,
                ),
            )
            withTimeout(2_000L) {
                vm.pluginLibraryState.first { it.episodeResumeMap["ep_resume"]?.positionMs == 30_000L }
            }

            playback.mutablePlaybackState.value = PlaybackUiState(currentSong = activeEp, isPlaying = false, positionMs = 45_000L)
            withTimeout(2_000L) {
                vm.pluginLibraryState.first { it.episodeResumeMap["ep_resume"]?.positionMs == 45_000L }
            }
        } finally {
            vmScope.cancel()
        }
    }

    private fun createPluginViewModel(
        vmScope: CoroutineScope,
        source: MusicSource,
        storage: RecordingSnapshotStorage,
        playback: RecordingPlaybackController,
    ): LibraryBrowseViewModel {
        val serverRepo = object : ServerRepository {
            override val servers: Flow<ImmutableList<ServerConfig>> = MutableStateFlow(persistentListOf(pluginServer))
            override val activeServer: Flow<ServerConfig?> = MutableStateFlow(pluginServer)
            override suspend fun testAndSaveServer(draft: ServerDraft) = Result.failure<ServerConfig>(UnsupportedOperationException())
            override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?) = Result.failure<ServerConfig>(UnsupportedOperationException())
            override suspend fun setActiveServer(serverId: ServerId) = Unit
            override suspend fun deleteServer(serverId: ServerId) = Unit
            override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
            override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
        }
        val localBridge = object : LocalFolderSessionBridge {
            override fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>> = flowOf(emptyList())
            override suspend fun scanFolder(server: ServerConfig, force: Boolean) = Result.success(LocalFolderScanSummary(0, 0, 0, false))
            override fun startWatching(server: ServerConfig, onLibraryUpdated: suspend (LocalFolderScanSummary) -> Unit) = Unit
            override fun stopWatching() = Unit
            override fun clearServerCache(serverId: ServerId) = Unit
            override fun releasePersistableReadPermission(folderUriOrManifest: String) = Unit
            override fun releaseSingleFolderPermission(folderUri: String) = Unit
        }
        val libraryRepo: LibraryRepository = Proxy.newProxyInstance(
            LibraryRepository::class.java.classLoader,
            arrayOf(LibraryRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "observePlaylists" -> flowOf(persistentListOf<Playlist>())
                "invalidateSearch" -> Unit
                else -> error("Unexpected LibraryRepository.${method.name} on plugin:*")
            }
        } as LibraryRepository
        val playbackPersistence = object : PlaybackPersistenceRepository {
            override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
            override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
            override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
            override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
            override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = flowOf(persistentListOf())
            override suspend fun setSongStarredLocal(serverId: ServerId, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
        }
        val installedPlugin = InstalledPlugin(
            pluginId = "stage3_test",
            serverId = pluginServerId,
            name = "Stage 3 Plugin",
            capabilities = source.capabilities,
            authSpec = PluginAuthSpec(),
            authState = PluginAuthState(loggedIn = true),
        )
        val pluginsFlow = MutableStateFlow(persistentListOf(installedPlugin))
        val authRevFlow = MutableStateFlow(1L)
        val pluginManager = Proxy.newProxyInstance(
            PluginManager::class.java.classLoader,
            arrayOf(PluginManager::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getInstalledPlugins", "observePlugins" -> pluginsFlow
                "getAuthRevision" -> authRevFlow
                else -> null
            }
        } as PluginManager
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = serverRepo::disconnectAllConnections,
            stopLocalWatching = localBridge::stopWatching,
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = playback::stopAndClearQueue,
        )
        return LibraryBrowseViewModel(
            serverRepository = serverRepo,
            subsonicApiClient = unusedProxy(),
            libraryRepository = libraryRepo,
            playbackPersistenceRepository = playbackPersistence,
            playbackController = playback,
            localFolderLibraryManager = localBridge,
            sessionCoordinator = coordinator,
            scopeOverride = vmScope,
            sourceRegistry = SingleSourceRegistry(source),
            pluginManager = pluginManager,
            snapshotStorageOverride = storage,
        )
    }

    private inline fun <reified T : Any> unusedProxy(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("Unexpected ${T::class.java.simpleName}.${method.name}")
        } as T

    private abstract class BaseFakeMusicSource(override val serverId: ServerId) : MusicSource {
        override val displayName: String = "Stage 3 Fake"
        override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT
        override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> = Result.success(PluginHomeShelfFeed())
        override suspend fun resolveStream(
            song: Song,
            qualityTier: AudioQualityTier,
            forceRefresh: Boolean,
        ): ResolvedStreamMedia? = null
    }

    private class SingleSourceRegistry(private val source: MusicSource) : SourceRegistry {
        override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(persistentListOf(source))
        override fun getSource(serverId: ServerId): MusicSource? = source.takeIf { it.serverId == serverId }
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }

    private class RecordingSnapshotStorage : PluginSnapshotStorageController {
        @Volatile var lastSavedLikedSongs: PluginCatalogPage<Song>? = null
        @Volatile var lastSavedPlaylists: PluginUserPlaylistsPage? = null
        @Volatile var lastSavedPodcasts: PluginCatalogPage<Podcast>? = null
        @Volatile var resumeMap: Map<String, EpisodeResumeProgress> = emptyMap()
        val saveResumeCalls = AtomicInteger(0)

        override suspend fun saveUserLikedSongsSnapshot(serverId: ServerId, page: PluginCatalogPage<Song>) {
            lastSavedLikedSongs = page
        }

        override suspend fun saveUserPlaylistsSnapshot(serverId: ServerId, page: PluginUserPlaylistsPage) {
            lastSavedPlaylists = page
        }

        override suspend fun saveUserSubscribedPodcastsSnapshot(serverId: ServerId, page: PluginCatalogPage<Podcast>) {
            lastSavedPodcasts = page
        }

        override suspend fun loadEpisodeResumeMap(serverId: ServerId): Map<String, EpisodeResumeProgress> = resumeMap

        override suspend fun saveEpisodeResumeProgress(serverId: ServerId, progress: EpisodeResumeProgress) {
            saveResumeCalls.incrementAndGet()
        }
    }

    private class RecordingPlaybackController : PlaybackController {
        val mutablePlaybackState = MutableStateFlow(PlaybackUiState())
        val mutableCheckpoints = MutableSharedFlow<PodcastResumeCheckpoint>(extraBufferCapacity = 4)
        override val playbackState: StateFlow<PlaybackUiState> = mutablePlaybackState.asStateFlow()
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState()).asStateFlow()
        override val podcastResumeCheckpoints: Flow<PodcastResumeCheckpoint> = mutableCheckpoints.asSharedFlow()
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState()).asStateFlow()
        val lastPlayedSongs = CopyOnWriteArrayList<Song>()

        override fun playSongs(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean) {
            lastPlayedSongs.clear()
            lastPlayedSongs.addAll(songs.drop(startIndex))
        }

        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) = Unit
        override fun playSingleSongOnly(song: Song) = Unit
        override fun playNext(song: Song) = Unit
        override fun playNext(songs: List<Song>) = Unit
        override fun playLater(song: Song) = Unit
        override fun playLater(songs: List<Song>) = Unit
        override fun removeQueueItem(queueItemId: String) = Unit
        override fun moveQueueItem(fromIndex: Int, toIndex: Int) = Unit
        override fun skipToQueueIndex(index: Int) = Unit
        override fun togglePlayPause() = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun stopAndClearQueue() = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun skipToNext() = Unit
        override fun skipToPrevious() = Unit
        override fun toggleShuffle() = Unit
        override fun cycleRepeatMode() = Unit
        override fun toggleAutoplay() = Unit
        override fun toggleFavoriteCurrent() = Unit
        override fun toggleFavorite(song: Song) = Unit
        override fun toggleFavoriteAlbum(album: Album) = Unit
        override fun toggleFavoriteArtist(artist: Artist) = Unit
        override fun clearError() = Unit
        override fun startSleepTimer(minutes: Int) = Unit
        override fun startSleepTimerEndOfTrack() = Unit
        override fun cancelSleepTimer() = Unit
        override fun setPlaybackSpeed(speed: Float) = Unit
        override fun setLockPitch(lockPitch: Boolean) = Unit
        override fun setEqEnabled(enabled: Boolean) = Unit
        override fun selectEqPreset(preset: EqPreset) = Unit
        override fun setEqBandLevel(bandIndex: Int, levelMb: Int) = Unit
        override fun createSystemEqualizerIntent(): Intent = Intent()
        override fun setOfflineMode(enabled: Boolean) = Unit
        override fun observeDownloads(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> = flowOf(persistentListOf())
        override fun observeDownloadedSongIds(serverId: ServerId): Flow<Set<String>> = flowOf(emptySet())
        override fun downloadSong(song: Song, quality: OfflineDownloadQuality?) = Unit
        override fun downloadAlbum(album: Album, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun downloadPlaylist(playlist: Playlist, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun pauseDownload(serverId: ServerId, songId: String) = Unit
        override fun resumeDownload(serverId: ServerId, songId: String) = Unit
        override fun retryDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteAllDownloads(serverId: ServerId) = Unit
        override fun getStreamCacheUsedBytes(): Long = 0L
        override fun getOfflineDownloadsUsedBytes(): Long = 0L
        override fun clearStreamCache() = Unit
        override fun updateStreamCacheQuotaMb(limitMb: Int) = Unit
        override fun triggerOfflineSync() = Unit
        override fun setStatusBarLyricsEnabled(enabled: Boolean) = Unit
        override fun updateLiveLyricLine(text: String?) = Unit
    }
}
