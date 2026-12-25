package com.amplayer.navidrome.automation

import androidx.paging.PagingData
import com.amplayer.navidrome.automation.agent.AppAgentPlaylistBackend
import com.amplayer.navidrome.automation.agent.LOCAL_ACCOUNT_REF
import com.amplayer.navidrome.automation.agent.LOCAL_SOURCE_KIND
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistMutationStatus
import com.amplayer.navidrome.core.automation.agent.AgentResolvedTrack
import com.amplayer.navidrome.core.automation.agent.AgentTaskBudget
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.PlaylistAddResult
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.source.NoOpPluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginRateLimitSnapshot
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.playlists.PluginPlaylistMutationService
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAgentLocalPlaylistBackendTest {

    private val localServerId = ServerId("local:device-1")
    private val localServer = ServerConfig(
        id = localServerId,
        name = "On-Device Library",
        primaryUrl = "content://local/music",
        username = "local",
        kind = ServerKind.LOCAL_FOLDER,
        isActive = true,
    )

    @Test
    fun `zero-plugin local folder mode supports listing search and full device playlist CRUD`() = runTest {
        val songA = Song(id = "loc-1", serverId = localServerId, title = "Midnight Rain", displayArtist = "Synth Artist", albumTitle = "Neon")
        val songB = Song(id = "loc-2", serverId = localServerId, title = "Morning Sun", displayArtist = "Acoustic Duo", albumTitle = "Dawn")
        val scannedReadOnly = Playlist(id = "m3u-1", serverId = localServerId, name = "Imported M3U", songCount = 1, isReadOnly = true)
        val repo = InMemoryLocalLibraryRepository(
            songs = listOf(songA, songB),
            initialPlaylists = mutableListOf(PlaylistWithSongs(scannedReadOnly, persistentListOf(songA))),
        )
        val backend = createBackend(repo = repo)

        val sources = backend.listSources()
        assertEquals(1, sources.size)
        val src = sources.single()
        assertEquals(localServerId.value, src.serverId)
        assertEquals(LOCAL_SOURCE_KIND, src.sourceKind)
        assertEquals(LOCAL_ACCOUNT_REF, src.accountRef)
        assertTrue(src.isLoggedIn)
        assertTrue(src.isActive)
        assertTrue(src.canSearch && src.canCreatePlaylist && src.canModifyPlaylistTracks)

        assertEquals(LOCAL_ACCOUNT_REF, backend.currentAccountRef(localServerId.value))
        assertNull(backend.currentAccountRef("local:missing"))

        val searchRes = backend.searchCatalog(localServerId.value, LOCAL_ACCOUNT_REF, "Midnight", 1, 10, AgentTaskBudget())
        assertEquals(listOf("loc-1"), searchRes.tracks.map { it.songId })
        assertFalse(searchRes.hasMore)

        val created = backend.createPlaylist(
            serverId = localServerId.value,
            accountRef = LOCAL_ACCOUNT_REF,
            name = "Late Night",
            initialTracks = listOf(AgentResolvedTrack("loc-1", localServerId.value, LOCAL_ACCOUNT_REF, "Midnight Rain", "Synth Artist")),
            budget = AgentTaskBudget(),
        )
        assertEquals(AgentPlaylistMutationStatus.CREATED, created.status)
        val playlistId = requireNotNull(created.playlistId)
        assertEquals(listOf("loc-1"), created.addedSongIds)

        val listed = backend.listUserPlaylists(localServerId.value, LOCAL_ACCOUNT_REF, 1, 10, AgentTaskBudget())
        assertEquals(2, listed.playlists.size)
        assertFalse(listed.playlists.first { it.playlistId == "m3u-1" }.isEditable)
        assertTrue(listed.playlists.first { it.playlistId == playlistId }.isEditable)

        val modified = backend.modifyPlaylistTracks(
            serverId = localServerId.value,
            accountRef = LOCAL_ACCOUNT_REF,
            playlistId = playlistId,
            addTracks = listOf(
                AgentResolvedTrack("loc-1", localServerId.value, LOCAL_ACCOUNT_REF, "Midnight Rain", "Synth Artist"),
                AgentResolvedTrack("loc-2", localServerId.value, LOCAL_ACCOUNT_REF, "Morning Sun", "Acoustic Duo"),
            ),
            removeSongIds = listOf("loc-1"),
            budget = AgentTaskBudget(),
        )
        assertEquals(AgentPlaylistMutationStatus.COMPLETED, modified.status)
        assertEquals(listOf("loc-2"), modified.addedSongIds)
        assertEquals(listOf("loc-1"), modified.skippedSongIds)
        assertEquals(listOf("loc-1"), modified.removedSongIds)

        val tracksPage = backend.getPlaylistTracks(localServerId.value, LOCAL_ACCOUNT_REF, playlistId, 1, 10, AgentTaskBudget())
        assertEquals(listOf("loc-2"), tracksPage.tracks.map { it.songId })
    }

    @Test
    fun `rate limit checks scope by canonical multi-instance pluginScopeKey`() = runTest {
        val observedScopes = mutableListOf<String>()
        val inspector = object : PluginRateLimitInspector {
            override fun isCoolingDown(pluginId: String, endpointKey: String?): Boolean =
                pluginId == "weilox.navidrome@home"

            override fun rateLimitSnapshot(pluginId: String, endpointKey: String?): PluginRateLimitSnapshot {
                observedScopes += pluginId
                return if (pluginId == "weilox.navidrome@home") {
                    PluginRateLimitSnapshot(pluginId, isCoolingDown = true, remainingCooldownMs = 4_500L, unknownRecovery = false, reason = "429")
                } else {
                    PluginRateLimitSnapshot(pluginId, isCoolingDown = false, remainingCooldownMs = 0L, unknownRecovery = false)
                }
            }
        }
        val backend = createBackend(repo = InMemoryLocalLibraryRepository(), rateLimitInspector = inspector)

        val homeState = backend.isRateLimited("plugin:weilox.navidrome@home")
        val officeState = backend.isRateLimited("plugin:weilox.navidrome@office")
        val localState = backend.isRateLimited(localServerId.value)

        assertTrue(homeState.isCoolingDown)
        assertEquals(4_500L, homeState.remainingCooldownMs)
        assertFalse(officeState.isCoolingDown)
        assertFalse(localState.isCoolingDown)
        assertEquals(listOf("weilox.navidrome@home", "weilox.navidrome@office"), observedScopes)
    }

    private fun createBackend(
        repo: LibraryRepository,
        rateLimitInspector: PluginRateLimitInspector = NoOpPluginRateLimitInspector,
    ): AppAgentPlaylistBackend {
        val clock = MonotonicClock { 1_000L }
        val sm = AdbAutomationSessionManager(clock)
        val guard = AutomationLifecycleGuard(sm, clock)
        val engine = UiAutomationEngine.createForTesting(
            sessionManager = sm,
            lifecycleGuard = guard,
            requestRegistry = AutomationRequestRegistry.createForTesting(clock, sm),
            hostBridge = null,
            clock = clock,
        )
        val session = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        session.activateServerSession(localServerId, isLocalFolder = true, onSameServerRefreshReset = {})
        val serverRepo = object : ServerRepository {
            override val servers: Flow<ImmutableList<ServerConfig>> = MutableStateFlow(persistentListOf(localServer))
            override val activeServer: Flow<ServerConfig?> = MutableStateFlow(localServer)
            override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
            override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
            override suspend fun setActiveServer(serverId: ServerId) = Unit
            override suspend fun deleteServer(serverId: ServerId) = Unit
            override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
            override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
        }
        return AppAgentPlaylistBackend(
            sourceRegistry = null,
            pluginManager = null,
            rateLimitInspector = rateLimitInspector,
            mutationService = PluginPlaylistMutationService(sourceRegistry = null),
            serverRepository = serverRepo,
            sessionCoordinator = session,
            lifecycleGuard = guard,
            hostBridge = null,
            uiAutomationEngine = engine,
            libraryRepository = repo,
        )
    }

    private class InMemoryLocalLibraryRepository(
        private val songs: List<Song> = emptyList(),
        private val initialPlaylists: MutableList<PlaylistWithSongs> = mutableListOf(),
    ) : LibraryRepository {
        private var nextId = 1

        override fun observeAllSongs(serverId: ServerId, sortOrder: LibrarySongSortOrder): Flow<ImmutableList<Song>> =
            flowOf(songs.filter { it.serverId == serverId }.toImmutableList())

        override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> =
            flowOf(initialPlaylists.map { it.playlist }.filter { it.serverId == serverId }.toImmutableList())

        override suspend fun getPlaylistDetail(serverId: ServerId, playlistId: String): PlaylistWithSongs? =
            initialPlaylists.firstOrNull { it.playlist.serverId == serverId && it.playlist.id == playlistId }

        override suspend fun createDevicePlaylist(serverId: ServerId, name: String, songs: List<Song>): Result<PlaylistWithSongs> {
            val id = "device-${nextId++}"
            val pl = Playlist(id = id, serverId = serverId, name = name, songCount = songs.size, isReadOnly = false)
            val detail = PlaylistWithSongs(pl, songs.toImmutableList())
            initialPlaylists += detail
            return Result.success(detail)
        }

        override suspend fun addSongsToDevicePlaylist(serverId: ServerId, playlistId: String, songs: List<Song>): Result<PlaylistAddResult> {
            val idx = initialPlaylists.indexOfFirst { it.playlist.serverId == serverId && it.playlist.id == playlistId }
            if (idx < 0) return Result.failure(IllegalArgumentException("missing"))
            val cur = initialPlaylists[idx]
            val existing = cur.songs.mapTo(HashSet()) { it.id }
            val toAdd = songs.filter { it.id !in existing }
            val updatedSongs = (cur.songs + toAdd).toImmutableList()
            initialPlaylists[idx] = PlaylistWithSongs(cur.playlist.copy(songCount = updatedSongs.size), updatedSongs)
            return Result.success(PlaylistAddResult(addedCount = toAdd.size, skippedCount = songs.size - toAdd.size))
        }

        override suspend fun removeSongsFromDevicePlaylist(serverId: ServerId, playlistId: String, songIds: List<String>): Result<Int> {
            val idx = initialPlaylists.indexOfFirst { it.playlist.serverId == serverId && it.playlist.id == playlistId }
            if (idx < 0) return Result.failure(IllegalArgumentException("missing"))
            val cur = initialPlaylists[idx]
            val removeSet = songIds.toSet()
            val remaining = cur.songs.filter { it.id !in removeSet }.toImmutableList()
            val removed = cur.songs.size - remaining.size
            initialPlaylists[idx] = PlaylistWithSongs(cur.playlist.copy(songCount = remaining.size), remaining)
            return Result.success(removed)
        }

        override fun pagedAlbums(serverId: ServerId, type: AlbumListType, genre: String?, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun pagedAlbumsByReleaseYear(serverId: ServerId, descending: Boolean, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> = flowOf(null)
        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> = flowOf(persistentListOf())
        override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> = flowOf(null)
        override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> = Result.failure(UnsupportedOperationException())
        override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observePlaylistDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> = flowOf(null)
        override suspend fun refreshPlaylistDetail(serverId: ServerId, playlistId: String): Result<PlaylistWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> = flowOf(persistentListOf())
        override suspend fun refreshGenres(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observeStarred(serverId: ServerId): Flow<StarredItems> = flowOf(StarredItems())
        override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> = flowOf(persistentListOf())
        override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> = flowOf(SearchUiResult(query = ""))
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(serverId: ServerId, songs: List<Song>, albums: List<Album>, artists: List<Artist>, genres: List<Genre>, playlists: List<PlaylistWithSongs>) = Unit
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> = persistentListOf()
    }
}
