package com.amplayer.navidrome.ui.browse

import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryDirectorySection
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DetailRouteCoordinatorAlbumMetadataMergeTest {

    private val pluginServerId = ServerId("plugin:online_meta_test")

    private fun newSessionCoordinator(serverId: ServerId): ServerSessionCoordinator {
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        coordinator.activateServerSession(serverId, isLocalFolder = false, onSameServerRefreshReset = {})
        return coordinator
    }

    private fun song(id: String, albumId: String = "al_1") = Song(
        id = id,
        serverId = pluginServerId,
        title = "Track $id",
        albumId = albumId,
        albumTitle = "Glass Horizon",
        displayArtist = "Aurora Synth",
        durationMs = 200_000L,
    )

    @Test
    fun `seedOrMergeSummary prevents stub overwrite upgrades stub with rich album and preserves metadata across pagination`() = runTest {
        val nowMs = AtomicLong(1_000L)
        val richSummary = Album(
            id = "al_1",
            serverId = pluginServerId,
            title = "Glass Horizon",
            displayArtist = "Aurora Synth",
            coverArtId = "https://img.example.com/al_1.jpg",
            year = 2026,
            genres = persistentListOf("Electronic", "Ambient"),
            songCount = 3,
            durationSec = 600,
            copyright = "℗ 2026 Aurora Records\n© 2026 Aurora Publishing",
            recordLabel = "Aurora Records",
            catalogNumber = "ASR-001",
            releaseVersion = "Deluxe Edition",
            originalReleaseDate = "2026-03-15",
            releaseTypes = persistentListOf("album"),
            discTitles = persistentMapOf(1 to "Disc One", 2 to "Disc Two"),
            description = "Paragraph one.\n\nParagraph two.",
            isExplicit = true,
        )
        val minimalStub = Album(
            id = "al_1",
            serverId = pluginServerId,
            title = "al_1",
            displayArtist = "",
        )

        var page2Calls = 0
        val source = object : MusicSource {
            override val serverId: ServerId = pluginServerId
            override val displayName: String = "Online Meta Test"
            override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsFullCatalogSync = false,
            )

            override suspend fun resolveStream(song: Song, qualityTier: AudioQualityTier, forceRefresh: Boolean): ResolvedStreamMedia? = null

            override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> {
                // Simulate a partial remote detail response that omits description/copyright/isExplicit/recordLabel.
                val partialAlbum = Album(
                    id = album.id,
                    serverId = pluginServerId,
                    title = "Glass Horizon",
                    displayArtist = "Aurora Synth",
                    songCount = 3,
                )
                return Result.success(
                    PluginAlbumDetail(
                        album = partialAlbum,
                        page = PluginCatalogPage(items = persistentListOf(song("s_1"), song("s_2")), page = 1, isEnd = false),
                        songsIsEnd = false,
                        songsNextPage = 2,
                    ),
                )
            }

            override suspend fun getAlbumSongs(album: Album, page: Int): Result<PluginCatalogPage<Song>> {
                page2Calls++
                return Result.success(
                    PluginCatalogPage(items = persistentListOf(song("s_3")), page = page, isEnd = true),
                )
            }
        }

        val registry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(persistentListOf(source))
            override fun getSource(serverId: ServerId): MusicSource? = source.takeIf { it.serverId == serverId }
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }
        var libraryState = PluginLibraryState(
            serverId = pluginServerId,
            isLoggedIn = false,
            capabilities = source.capabilities,
        )
        val coordScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
        val coordinator = DetailRouteCoordinator(
            scope = coordScope,
            activeServer = MutableStateFlow(null),
            libraryRepository = NoOpLibraryRepository(),
            sessionCoordinator = newSessionCoordinator(pluginServerId),
            sourceRegistry = registry,
            isOfflineMode = { false },
            getString = { _, _ -> "" },
            currentPluginLibraryState = { libraryState },
            updatePluginLibraryState = { transform -> libraryState = transform(libraryState) },
            clockMs = { nowMs.get() },
        )

        val key = DetailRouteKey(pluginServerId, "al_1")

        // 1. Seed minimal stub first, then openAlbum with rich summary -> upgrades stub cleanly.
        coordinator.prepareAlbumById(pluginServerId, "al_1", fallbackSummary = minimalStub)
        coordinator.openAlbum(richSummary)
        coordinator.awaitPendingDetailRefreshes()

        // 2. Subsequent minimal stub must NEVER overwrite rich cached metadata.
        coordinator.prepareAlbumById(pluginServerId, "al_1", fallbackSummary = minimalStub)
        coordinator.awaitPendingDetailRefreshes()

        val afterPage1 = coordinator.albumDetailCache.snapshot(key, AlbumWithSongs::album).detail
        assertNotNull(afterPage1)
        assertEquals(2, afterPage1!!.songs.size)
        assertEquals("Glass Horizon", afterPage1.album.title)
        assertEquals("Paragraph one.\n\nParagraph two.", afterPage1.album.description)
        assertEquals(true, afterPage1.album.isExplicit)
        assertEquals("℗ 2026 Aurora Records\n© 2026 Aurora Publishing", afterPage1.album.copyright)
        assertEquals("Aurora Records", afterPage1.album.recordLabel)
        assertEquals("Deluxe Edition", afterPage1.album.releaseVersion)
        assertEquals(listOf("Electronic", "Ambient"), afterPage1.album.genres)
        assertEquals(listOf("album"), afterPage1.album.releaseTypes)
        assertEquals(mapOf(1 to "Disc One", 2 to "Disc Two"), afterPage1.album.discTitles)

        // 3. Paginating page > 1 appends tracks and NEVER wipes page-1 album metadata.
        val beforePage2Pagination = coordinator.albumPaginationSnapshot(key)
        assertNotNull(beforePage2Pagination)
        assertEquals(2, beforePage2Pagination!!.nextSongsPageToLoad)
        coordinator.loadMorePluginAlbumSongs(pluginServerId, "al_1")
        advanceUntilIdle()
        assertEquals(1, page2Calls)

        val afterPage2 = coordinator.albumDetailCache.snapshot(key, AlbumWithSongs::album).detail
        assertNotNull(afterPage2)
        assertEquals(listOf("s_1", "s_2", "s_3"), afterPage2!!.songs.map { it.id })
        assertEquals(3, afterPage2.album.songCount)
        assertEquals("Paragraph one.\n\nParagraph two.", afterPage2.album.description)
        assertEquals(true, afterPage2.album.isExplicit)
        assertEquals("℗ 2026 Aurora Records\n© 2026 Aurora Publishing", afterPage2.album.copyright)
        assertEquals("Aurora Records", afterPage2.album.recordLabel)
        assertEquals("Deluxe Edition", afterPage2.album.releaseVersion)
        assertEquals(listOf("Electronic", "Ambient"), afterPage2.album.genres)
        assertEquals(listOf("album"), afterPage2.album.releaseTypes)
        assertEquals(mapOf(1 to "Disc One", 2 to "Disc Two"), afterPage2.album.discTitles)
        } finally {
            coordScope.cancel()
        }
    }

    private class NoOpLibraryRepository : LibraryRepository {
        override suspend fun refreshDirectoryIfStale(serverId: ServerId, section: LibraryDirectorySection, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override suspend fun reconcileStarred(serverId: ServerId, musicFolderId: String?, afterQueueDrain: Boolean): Result<Unit> = Result.success(Unit)
        override fun pagedAlbums(serverId: ServerId, type: AlbumListType, genre: String?, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun pagedAlbumsByReleaseYear(serverId: ServerId, descending: Boolean, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> = flowOf(null)
        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> = flowOf(persistentListOf())
        override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> = flowOf(null)
        override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> = Result.failure(UnsupportedOperationException())
        override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> = flowOf(persistentListOf())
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
