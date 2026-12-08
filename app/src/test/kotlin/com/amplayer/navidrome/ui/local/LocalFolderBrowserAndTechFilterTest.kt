package com.amplayer.navidrome.ui.local

import android.content.Intent
import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LibraryTechFilter
import com.amplayer.navidrome.core.model.LocalDirectoryListing
import com.amplayer.navidrome.core.model.LocalDirectorySortOrder
import com.amplayer.navidrome.core.model.LocalFolderNodeSummary
import com.amplayer.navidrome.core.model.LocalTechFacets
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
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
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import com.amplayer.navidrome.local.LocalFolderScanSummary
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.LocalFolderSessionBridge
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalFolderBrowserAndTechFilterTest {

    private val localServer = ServerConfig(
        id = ServerId("local-hifi"),
        name = "Local Hi-Fi",
        primaryUrl = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
        username = "local",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        isActive = true,
        kind = ServerKind.LOCAL_FOLDER,
    )

    @Test
    fun `breadcrumbs and navigateUp traverse multi-level folders cleanly`() {
        val rootCrumbs = LocalFolderBrowserLogic.buildBreadcrumbs(
            rootLabel = "全部目录",
            rootDisplayName = "SD Card",
            location = LocalFolderNavLocation(),
        )
        assertEquals(listOf("全部目录"), rootCrumbs.map { it.label })
        assertNull(LocalFolderBrowserLogic.navigateUp(LocalFolderNavLocation()))

        val nested = LocalFolderNavLocation(rootId = "root-1", relativePath = "Jazz/Miles Davis/Kind of Blue")
        val crumbs = LocalFolderBrowserLogic.buildBreadcrumbs("全部目录", "Music", nested)
        assertEquals(listOf("全部目录", "Music", "Jazz", "Miles Davis", "Kind of Blue"), crumbs.map { it.label })
        assertEquals("Jazz/Miles Davis", crumbs[3].relativePath)

        val step1 = LocalFolderBrowserLogic.navigateUp(nested)
        assertEquals(LocalFolderNavLocation("root-1", "Jazz/Miles Davis"), step1)
        val step2 = LocalFolderBrowserLogic.navigateUp(step1!!)
        assertEquals(LocalFolderNavLocation("root-1", "Jazz"), step2)
        val step3 = LocalFolderBrowserLogic.navigateUp(step2!!)
        assertEquals(LocalFolderNavLocation("root-1", ""), step3)
        val step4 = LocalFolderBrowserLogic.navigateUp(step3!!)
        assertEquals(LocalFolderNavLocation(null, ""), step4)
    }

    @Test
    fun `sortSongs switches cleanly between filename and track number`() {
        val trackB = Song(
            id = "s-b",
            serverId = localServer.id,
            title = "Blue in Green",
            displayArtist = "Miles Davis",
            discNumber = 1,
            trackNumber = 3,
            fileName = "01_Alpha.flac",
        )
        val trackA = Song(
            id = "s-a",
            serverId = localServer.id,
            title = "So What",
            displayArtist = "Miles Davis",
            discNumber = 1,
            trackNumber = 1,
            fileName = "03_Zeta.flac",
        )
        val byFile = LocalFolderBrowserLogic.sortSongs(listOf(trackA, trackB), LocalDirectorySortOrder.FILE_NAME)
        assertEquals(listOf("s-b", "s-a"), byFile.map { it.id })

        val byTrack = LocalFolderBrowserLogic.sortSongs(listOf(trackB, trackA), LocalDirectorySortOrder.TRACK_NUMBER)
        assertEquals(listOf("s-a", "s-b"), byTrack.map { it.id })
    }

    @Test
    fun `LibraryBrowseViewModel handles folder navigation locate playing recursive play and tech filter`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val songFlac = Song(
                id = "local-song-1",
                serverId = localServer.id,
                title = "So What",
                displayArtist = "Miles Davis",
                suffix = "flac",
                samplingRateHz = 192_000,
                bitDepth = 24,
                isHiRes = true,
                trackNumber = 1,
                fileName = "01 - So What.flac",
                relativeDirectoryPath = "Jazz/Miles",
            )
            val songDsd = Song(
                id = "local-song-2",
                serverId = localServer.id,
                title = "DSD Test",
                displayArtist = "Artist",
                suffix = "dsf",
                samplingRateHz = 5_644_800,
                bitDepth = 1,
                isHiRes = true,
                trackNumber = 2,
                fileName = "02 - DSD.dsf",
                relativeDirectoryPath = "Jazz/Miles/Bonus",
            )
            val libraryRepo = FakeLocalHiFiLibraryRepository(
                listings = mapOf(
                    (null to "") to LocalDirectoryListing(
                        rootId = null,
                        currentPath = "",
                        folders = persistentListOf(
                            LocalFolderNodeSummary(
                                rootId = "root-1",
                                relativePath = "",
                                parentPath = "",
                                name = "Music",
                                songCount = 0,
                                subfolderCount = 1,
                            ),
                        ),
                    ),
                    ("root-1" to "Jazz/Miles") to LocalDirectoryListing(
                        rootId = "root-1",
                        currentPath = "Jazz/Miles",
                        folders = persistentListOf(
                            LocalFolderNodeSummary(
                                rootId = "root-1",
                                relativePath = "Jazz/Miles/Bonus",
                                parentPath = "Jazz/Miles",
                                name = "Bonus",
                                songCount = 1,
                                subfolderCount = 0,
                            ),
                        ),
                        songs = persistentListOf(songFlac),
                    ),
                ),
                recursiveSongs = mapOf(("root-1" to "Jazz/Miles") to persistentListOf(songFlac, songDsd)),
                songLocations = mapOf("local-song-1" to ("root-1" to "Jazz/Miles")),
                allLocalSongs = listOf(songFlac, songDsd),
                facets = LocalTechFacets(
                    codecs = persistentListOf("FLAC", "DSD"),
                    sampleRatesHz = persistentListOf(192_000, 5_644_800),
                    bitDepths = persistentListOf(1, 24),
                    hasLossless = true,
                    hasHiRes = true,
                ),
            )
            val playbackController = RecordingPlaybackController(
                PlaybackUiState(currentSong = songFlac, isPlaying = true),
            )
            val serverRepo = StaticServerRepo(localServer)
            val localBridge = NoOpLocalBridge()
            val coordinator = ServerSessionCoordinator(
                disconnectAllConnections = {},
                stopLocalWatching = {},
                currentPlaybackServerId = { playbackController.playbackState.value.currentSong?.serverId },
                stopAndClearPlaybackQueue = {},
            )
            val vm = LibraryBrowseViewModel(
                serverRepository = serverRepo,
                subsonicApiClient = NoOpSubsonicApiClient(),
                libraryRepository = libraryRepo,
                playbackPersistenceRepository = NoOpPlaybackPersistence(),
                playbackController = playbackController,
                localFolderLibraryManager = localBridge,
                sessionCoordinator = coordinator,
                scopeOverride = vmScope,
            )

            val collector = vmScope.launch {
                launch { vm.localDirectoryListing.collect {} }
                launch { vm.filteredLocalSongs.collect {} }
                launch { vm.availableLocalTechFacets.collect {} }
            }
            try {
                // Wait for activeServer stateIn to hydrate from serverRepository before invoking actions
                withTimeout(3_000L) {
                    vm.localDirectoryListing.first { it.folders.isNotEmpty() }
                }

                // Locate currently playing track's folder
                vm.locateCurrentPlayingInLocalFolders()
                val located = withTimeout(3_000L) {
                    vm.localDirectoryListing.first { it.currentPath == "Jazz/Miles" && it.songs.isNotEmpty() }
                }
                assertEquals("root-1", located.rootId)
                assertEquals(listOf("local-song-1"), located.songs.map { it.id })

                // Play directory recursively
                vm.playLocalDirectory(includeSubdirectories = true)
                withTimeout(3_000L) {
                    while (playbackController.playedBatches.isEmpty()) kotlinx.coroutines.delay(10L)
                }
                assertEquals(listOf("local-song-1", "local-song-2"), playbackController.playedBatches.last().map { it.id })

                // Back up one level -> root-1 / Jazz
                assertTrue(vm.navigateLocalFolderUp())
                assertEquals(LocalFolderNavLocation("root-1", "Jazz"), vm.localFolderLocation.value)

                // Tech spec filter -> DSD only
                val dsdFacets = withTimeout(3_000L) {
                    vm.availableLocalTechFacets.first { it.codecs.contains("DSD") }
                }
                assertTrue(dsdFacets.hasHiRes)

                vm.updateLocalTechFilter(LibraryTechFilter(codec = "DSD"))
                val filtered = withTimeout(3_000L) {
                    vm.filteredLocalSongs.first { it.size == 1 && it.first().id == "local-song-2" }
                }
                assertEquals("local-song-2", filtered.single().id)
            } finally {
                collector.cancel()
            }
        } finally {
            vmScope.cancel()
        }
    }

    private class FakeLocalHiFiLibraryRepository(
        private val listings: Map<Pair<String?, String>, LocalDirectoryListing>,
        private val recursiveSongs: Map<Pair<String?, String>, ImmutableList<Song>>,
        private val songLocations: Map<String, Pair<String, String>>,
        private val allLocalSongs: List<Song>,
        private val facets: LocalTechFacets,
    ) : LibraryRepository {
        override fun observeLocalDirectoryListing(
            serverId: ServerId,
            rootId: String?,
            relativePath: String,
        ): Flow<LocalDirectoryListing> = flowOf(
            listings[rootId to relativePath] ?: LocalDirectoryListing(rootId, relativePath),
        )

        override suspend fun getLocalDirectorySongsRecursive(
            serverId: ServerId,
            rootId: String?,
            relativePath: String,
        ): ImmutableList<Song> = recursiveSongs[rootId to relativePath] ?: persistentListOf()

        override suspend fun findSongDirectoryLocation(serverId: ServerId, songId: String): Pair<String, String>? =
            songLocations[songId]

        override fun observeLocalSongsFiltered(
            serverId: ServerId,
            filter: LibraryTechFilter,
        ): Flow<ImmutableList<Song>> = flowOf(
            allLocalSongs.filter { filter.matches(it) }.toImmutableList(),
        )

        override fun observeAvailableLocalTechFacets(serverId: ServerId): Flow<LocalTechFacets> = flowOf(facets)

        override fun pagedAlbums(serverId: ServerId, type: AlbumListType, genre: String?, musicFolderId: String?): Flow<PagingData<Album>> =
            flowOf(PagingData.empty())
        override fun pagedAlbumsByReleaseYear(serverId: ServerId, descending: Boolean, musicFolderId: String?): Flow<PagingData<Album>> =
            flowOf(PagingData.empty())
        override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> = flowOf(null)
        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> =
            Result.failure(UnsupportedOperationException())
        override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> = flowOf(persistentListOf())
        override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> = flowOf(null)
        override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> =
            Result.failure(UnsupportedOperationException())
        override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> = flowOf(persistentListOf())
        override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observePlaylistDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> = flowOf(null)
        override suspend fun refreshPlaylistDetail(serverId: ServerId, playlistId: String): Result<PlaylistWithSongs> =
            Result.failure(UnsupportedOperationException())
        override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> = flowOf(persistentListOf())
        override suspend fun refreshGenres(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observeStarred(serverId: ServerId): Flow<StarredItems> = flowOf(StarredItems())
        override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> = flowOf(persistentListOf())
        override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> =
            flowOf(SearchUiResult(query = "", source = SearchSource.OFFLINE_FTS))
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(
            serverId: ServerId,
            songs: List<Song>,
            albums: List<Album>,
            artists: List<Artist>,
            genres: List<Genre>,
            playlists: List<PlaylistWithSongs>,
        ) = Unit
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> =
            persistentListOf()
    }

    private class StaticServerRepo(server: ServerConfig) : ServerRepository {
        override val servers: Flow<ImmutableList<ServerConfig>> = flowOf(persistentListOf(server))
        override val activeServer: Flow<ServerConfig?> = flowOf(server)
        override suspend fun testServerConnection(draft: ServerDraft): Result<Unit> = Result.success(Unit)
        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> =
            Result.failure(UnsupportedOperationException())
        override suspend fun setActiveServer(serverId: ServerId) = Unit
        override suspend fun deleteServer(serverId: ServerId) = Unit
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
        override fun disconnectAllConnections() = Unit
    }

    private class NoOpSubsonicApiClient : SubsonicApiClient {
        override suspend fun getOpenSubsonicExtensions(
            baseUrl: String,
            fallbackUrl: String?,
            allowInsecureHttp: Boolean,
            pinnedCertSha256: String?,
        ): OpenSubsonicCapabilities = OpenSubsonicCapabilities()

        override suspend fun ping(server: ServerConfig, secret: String): PingResult = PingResult(true, "1.16.1")
        override suspend fun ping(serverId: ServerId): PingResult = PingResult(true, "1.16.1")
        override suspend fun getAlbumList2(
            serverId: ServerId,
            type: AlbumListType,
            size: Int,
            offset: Int,
            genre: String?,
            musicFolderId: String?,
            fromYear: Int?,
            toYear: Int?,
        ): ImmutableList<Album> = persistentListOf()
        override suspend fun getAlbum(serverId: ServerId, albumId: String): AlbumWithSongs = error("unused")
        override suspend fun getArtists(serverId: ServerId, musicFolderId: String?): ImmutableList<Artist> = persistentListOf()
        override suspend fun getArtist(serverId: ServerId, artistId: String): ArtistWithAlbums = error("unused")
        override suspend fun getPlaylists(serverId: ServerId, username: String?): ImmutableList<Playlist> = persistentListOf()
        override suspend fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs = error("unused")
        override suspend fun getGenres(serverId: ServerId): ImmutableList<Genre> = persistentListOf()
        override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?): StarredItems = StarredItems()
        override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> = persistentListOf()
        override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?): IndexesResult =
            IndexesResult(lastModifiedEpochMs = 0L)
        override suspend fun search3(
            serverId: ServerId,
            query: String,
            artistCount: Int,
            artistOffset: Int,
            albumCount: Int,
            albumOffset: Int,
            songCount: Int,
            songOffset: Int,
            musicFolderId: String?,
        ): SearchResults = SearchResults()
        override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int): ImmutableList<Song> = persistentListOf()
        override suspend fun getRandomSongs(serverId: ServerId, size: Int, genre: String?, musicFolderId: String?): ImmutableList<Song> = persistentListOf()
        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
    }

    private class NoOpPlaybackPersistence : PlaybackPersistenceRepository {
        override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
        override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
        override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
        override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
        override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = flowOf(persistentListOf())
        override suspend fun setSongStarredLocal(serverId: ServerId, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
    }

    private class NoOpLocalBridge : LocalFolderSessionBridge {
        override fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>> = flowOf(emptyList())
        override suspend fun scanFolder(server: ServerConfig, force: Boolean): Result<LocalFolderScanSummary> =
            Result.success(LocalFolderScanSummary(0, 0, 0, changed = false))
        override fun startWatching(server: ServerConfig, onLibraryUpdated: suspend (LocalFolderScanSummary) -> Unit) = Unit
        override fun stopWatching() = Unit
        override fun clearServerCache(serverId: ServerId) = Unit
        override fun releasePersistableReadPermission(folderUriOrManifest: String) = Unit
        override fun releaseSingleFolderPermission(folderUri: String) = Unit
    }

    private class RecordingPlaybackController(initial: PlaybackUiState) : PlaybackController {
        val playedBatches = CopyOnWriteArrayList<List<Song>>()
        override val playbackState: StateFlow<PlaybackUiState> = MutableStateFlow(initial)
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun playSongs(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean) {
            playedBatches += songs
        }
        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) = Unit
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
