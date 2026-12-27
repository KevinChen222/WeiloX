package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.net.InetAddress
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage2SourceContractsSplitTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `SourceCapabilities serializes flat 56 fields and exposes cohesive grouped views without extra json keys`() {
        val caps = SourceCapabilities(
            playbackBackendMode = PlaybackBackendMode.MEDIA3_URL,
            supportsDownload = true,
            supportsStreamCache = true,
            supportsPreload = true,
            supportsQualityCatalog = true,
            supportsAnimatedArtwork = true,
            supportsPlaybackContinuation = true,
            supportsSearch = true,
            supportsSearchSuggestions = true,
            supportsTopLists = true,
            supportsRecommendSheets = true,
            supportsImportLink = true,
            supportsShareLink = true,
            supportsArtistInfo = true,
            supportsArtistAppearsOn = true,
            supportsArtistSections = true,
            supportsArtistSectionItems = true,
            supportsUserAuth = true,
            supportsUserPlaylists = true,
            supportsSongLikeMutation = true,
            supportsSongRating = true,
            supportsRemotePlayQueue = true,
            supportsCollectionSaveMutation = true,
            supportsPlaylistCreate = true,
            supportsPlaylistRename = true,
            supportsPodcasts = true,
            supportsUserSubscribedPodcasts = true,
            supportsCustomLibrarySections = true,
        )

        val rawJson = json.encodeToString(caps)
        val parsedObj = json.parseToJsonElement(rawJson).jsonObject
        assertEquals(56, parsedObj.size)
        assertFalse("playback" in parsedObj)
        assertFalse("discovery" in parsedObj)
        assertFalse("accountLibrary" in parsedObj)

        val decoded = json.decodeFromString<SourceCapabilities>(rawJson)
        assertEquals(caps, decoded)
        assertTrue(decoded.playback.supportsDownload)
        assertTrue(decoded.playback.supportsQualityCatalog)
        assertTrue(decoded.playback.supportsAnimatedArtwork)
        assertTrue(decoded.playback.supportsPlaybackContinuation)
        assertTrue(decoded.discovery.supportsTopLists)
        assertTrue(decoded.discovery.supportsRecommendSheets)
        assertTrue(decoded.discovery.supportsImportLink)
        assertTrue(decoded.discovery.supportsShareLink)
        assertTrue(decoded.discovery.supportsArtistInfo)
        assertTrue(decoded.discovery.supportsArtistAppearsOn)
        assertTrue(decoded.discovery.supportsArtistSections)
        assertTrue(decoded.discovery.supportsArtistSectionItems)
        assertTrue(decoded.accountLibrary.supportsUserPlaylists)
        assertTrue(decoded.accountLibrary.supportsSongLikeMutation)
        assertTrue(decoded.accountLibrary.supportsSongRating)
        assertTrue(decoded.accountLibrary.supportsRemotePlayQueue)
        assertTrue(decoded.playlistWrite.supportsPlaylistCreate)
        assertTrue(decoded.playlistWrite.supportsPlaylistRename)
        assertTrue(decoded.podcast.supportsPodcasts)
        assertTrue(decoded.podcast.supportsUserSubscribedPodcasts)
        assertTrue(decoded.extensions.supportsCustomLibrarySections)

        assertTrue(SourceCapabilities.SUBSONIC_DEFAULT.supportsShareLink)
        assertTrue(SourceCapabilities.SUBSONIC_DEFAULT.supportsSongRating)
        assertTrue(SourceCapabilities.SUBSONIC_DEFAULT.supportsRemotePlayQueue)
        assertTrue(SourceCapabilities.SUBSONIC_DEFAULT.supportsArtistInfo)
        assertTrue(SourceCapabilities.SUBSONIC_DEFAULT.supportsArtistAppearsOn)
        assertFalse(SourceCapabilities.LOCAL_FOLDER_DEFAULT.supportsShareLink)
        assertTrue(SourceCapabilities.LOCAL_FOLDER_DEFAULT.supportsSongRating)
        assertFalse(SourceCapabilities.LOCAL_FOLDER_DEFAULT.supportsRemotePlayQueue)
        assertFalse(SourceCapabilities.LOCAL_FOLDER_DEFAULT.supportsArtistInfo)
        assertTrue(SourceCapabilities.LOCAL_FOLDER_DEFAULT.supportsArtistAppearsOn)
        assertTrue(SourceCapabilities.LOCAL_FOLDER_DEFAULT.supportsAnimatedArtwork)
        assertFalse(SourceCapabilities.PLUGIN_DEFAULT.supportsShareLink)
        assertFalse(SourceCapabilities.PLUGIN_DEFAULT.supportsAnimatedArtwork)
        assertFalse(SourceCapabilities.PLUGIN_DEFAULT.supportsSongRating)
        assertFalse(SourceCapabilities.PLUGIN_DEFAULT.supportsRemotePlayQueue)
        assertFalse(SourceCapabilities.PLUGIN_DEFAULT.supportsArtistInfo)
        assertFalse(SourceCapabilities.PLUGIN_DEFAULT.supportsArtistAppearsOn)
    }

    @Test
    fun `SourceRegistry facet lookup and 7 newly completed delegation methods forward cleanly`() = runBlocking {
        val pluginServerId = ServerId.forPlugin("facet_demo")
        val missingServerId = ServerId.forPlugin("missing_demo")
        val sampleArtist = Artist(id = "ar_1", serverId = pluginServerId, name = "Artist 1")
        val samplePlaylist = Playlist(
            id = "pl_1",
            serverId = pluginServerId,
            name = "Chart 1",
            songCount = 1,
            durationSec = 180,
        )
        val sampleSong = Song(
            id = "s_1",
            serverId = pluginServerId,
            title = "Song 1",
            displayArtist = "Artist 1",
            albumTitle = "Album 1",
            albumId = "al_1",
            artistId = "ar_1",
            durationMs = 180_000L,
        )

        val fakeSource = object : MusicSource {
            override val serverId: ServerId = pluginServerId
            override val displayName: String = "Facet Demo"
            override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsTopLists = true,
                supportsRecommendSheets = true,
                supportsImportLink = true,
            )

            override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> =
                Result.success(PluginHomeShelfFeed())

            override suspend fun search(query: String, type: PluginSearchType, page: Int): Result<PluginSearchResult> =
                Result.success(PluginSearchResult(query = query, type = type, songs = persistentListOf(sampleSong)))

            override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> =
                Result.failure(UnsupportedOperationException())

            override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> =
                Result.success(
                    PluginPlaylistDetail(
                        playlist = playlist,
                        page = PluginCatalogPage(items = persistentListOf(sampleSong)),
                    ),
                )

            override suspend fun getArtistDetail(artist: Artist, page: Int): Result<PluginArtistDetail> =
                Result.failure(UnsupportedOperationException())

            override suspend fun getArtistInfo(artist: Artist): Result<PluginArtistInfo?> =
                Result.success(
                    PluginArtistInfo(
                        biography = "Bio for ${artist.name}",
                        similarArtists = persistentListOf(artist.copy(id = "ar_2", name = "Artist 2")),
                        musicBrainzId = "mbid-1",
                        externalUrl = "https://music.example/artist/${artist.id}",
                    ),
                )

            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia? = null

            override suspend fun getArtistWorks(
                artist: Artist,
                type: PluginSearchType,
                page: Int,
            ): Result<PluginSearchResult> = Result.success(
                PluginSearchResult(query = artist.name, type = type, songs = persistentListOf(sampleSong)),
            )

            override suspend fun getRecommendSheetTags(): Result<PluginRecommendTagGroups> = Result.success(
                PluginRecommendTagGroups(
                    pinned = persistentListOf(PluginRecommendTag(id = "jazz", title = "Jazz")),
                ),
            )

            override suspend fun getRecommendSheetsByTag(
                tag: PluginRecommendTag?,
                page: Int,
            ): Result<PluginCatalogPage<Playlist>> = Result.success(
                PluginCatalogPage(items = persistentListOf(samplePlaylist), page = page, isEnd = true),
            )

            override suspend fun getTopLists(): Result<ImmutableList<PluginTopListGroup>> = Result.success(
                persistentListOf(PluginTopListGroup(title = "Top", items = persistentListOf(samplePlaylist))),
            )

            override suspend fun getTopListDetail(topList: Playlist, page: Int): Result<PluginPlaylistDetail> =
                Result.success(
                    PluginPlaylistDetail(
                        playlist = topList,
                        page = PluginCatalogPage(items = persistentListOf(sampleSong)),
                    ),
                )

            override suspend fun importMusicSheet(urlLike: String): Result<PlaylistWithSongs> =
                Result.success(PlaylistWithSongs(playlist = samplePlaylist, songs = persistentListOf(sampleSong)))

            override suspend fun importMusicItem(urlLike: String): Result<Song> =
                Result.success(sampleSong)

            override suspend fun getShareLink(
                targetType: PluginShareTargetType,
                targetId: String,
                targetPayloadJson: String?,
            ): Result<PluginShareLinkResult?> = Result.success(
                PluginShareLinkResult(
                    url = "https://music.example/${targetType.wireKey}/$targetId",
                    title = "Shared Item",
                ),
            )

            override suspend fun setSongRating(song: Song, rating: Int): Result<Boolean> =
                Result.success(rating in 0..5)

            override suspend fun getPlayQueue(): Result<PluginRemotePlayQueue?> = Result.success(
                PluginRemotePlayQueue(
                    entries = persistentListOf(sampleSong),
                    currentIndex = 0,
                    currentSongId = sampleSong.id,
                    positionMs = 12_345L,
                    changedEpochMs = 1_775_000_000_000L,
                    changedBy = "WebClient",
                ),
            )

            override suspend fun savePlayQueue(request: PluginSavePlayQueueRequest): Result<Boolean> =
                Result.success(request.songs.isNotEmpty())
        }

        val registry = object : SourceRegistry {
            override val sources = kotlinx.coroutines.flow.MutableStateFlow(persistentListOf<MusicSource>(fakeSource))
            override fun getSource(serverId: ServerId): MusicSource? =
                if (serverId == pluginServerId) fakeSource else null
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }

        assertSame(fakeSource, registry.facet<MusicCatalogSource>(pluginServerId))
        assertSame(fakeSource, registry.facet<MusicAccountLibrarySource>(pluginServerId))
        assertSame(fakeSource, registry.facet<MusicPlaylistWriteSource>(pluginServerId))
        assertSame(fakeSource, registry.facet<MusicPodcastSource>(pluginServerId))
        assertSame(fakeSource, registry.facet<MusicCustomExtensionSource>(pluginServerId))
        assertSame(fakeSource, registry.facet<MusicMediaResolveSource>(pluginServerId))
        assertNull(registry.facet<MusicCatalogSource>(missingServerId))

        assertEquals(
            "s_1",
            registry.getArtistWorks(pluginServerId, sampleArtist, PluginSearchType.SONG, 1).getOrThrow().songs.single().id,
        )
        val artistInfo = registry.getArtistInfo(pluginServerId, sampleArtist).getOrThrow()
        assertEquals("Bio for Artist 1", artistInfo?.biography)
        assertEquals(listOf("ar_2"), artistInfo?.similarArtists?.map(Artist::id))
        assertEquals("mbid-1", artistInfo?.musicBrainzId)
        assertEquals("https://music.example/artist/ar_1", artistInfo?.externalUrl)
        assertEquals("jazz", registry.getRecommendSheetTags(pluginServerId).getOrThrow().pinned.single().id)
        assertEquals(
            "pl_1",
            registry.getRecommendSheetsByTag(pluginServerId, null, 1).getOrThrow().items.single().id,
        )
        assertEquals("Top", registry.getTopLists(pluginServerId).getOrThrow().single().title)
        assertEquals(
            "s_1",
            registry.getTopListDetail(pluginServerId, samplePlaylist, 1).getOrThrow().songs.single().id,
        )
        assertEquals(
            "pl_1",
            registry.importMusicSheet(pluginServerId, "https://music.example/sheet/1").getOrThrow().playlist.id,
        )
        assertEquals(
            "s_1",
            registry.importMusicItem(pluginServerId, "https://music.example/song/1").getOrThrow().id,
        )
        assertEquals(
            "https://music.example/song/s_1",
            registry.getShareLink(pluginServerId, PluginShareTargetType.SONG, "s_1").getOrThrow()?.url,
        )
        assertTrue(registry.setSongRating(pluginServerId, sampleSong, 5).getOrThrow())
        assertEquals(
            "WebClient",
            registry.getPlayQueue(pluginServerId).getOrThrow()?.changedBy,
        )
        assertTrue(
            registry.savePlayQueue(
                pluginServerId,
                PluginSavePlayQueueRequest(songs = listOf(sampleSong), currentIndex = 0, currentSongId = sampleSong.id, positionMs = 5_000L),
            ).getOrThrow(),
        )

        assertTrue(registry.getArtistWorks(missingServerId, sampleArtist, PluginSearchType.SONG, 1).isFailure)
        assertTrue(registry.getArtistInfo(missingServerId, sampleArtist).isFailure)
        assertTrue(registry.getRecommendSheetTags(missingServerId).isFailure)
        assertTrue(registry.getRecommendSheetsByTag(missingServerId, null, 1).isFailure)
        assertTrue(registry.getTopLists(missingServerId).isFailure)
        assertTrue(registry.getTopListDetail(missingServerId, samplePlaylist, 1).isFailure)
        assertTrue(registry.importMusicSheet(missingServerId, "https://music.example/sheet/1").isFailure)
        assertTrue(registry.importMusicItem(missingServerId, "https://music.example/song/1").isFailure)
        assertTrue(registry.getShareLink(missingServerId, PluginShareTargetType.SONG, "s_1").isFailure)
        assertTrue(registry.setSongRating(missingServerId, sampleSong, 4).isFailure)
        assertTrue(registry.getPlayQueue(missingServerId).isFailure)
        assertTrue(
            registry.savePlayQueue(
                missingServerId,
                PluginSavePlayQueueRequest(songs = listOf(sampleSong)),
            ).isFailure,
        )
    }

    @Test
    fun `HostAllowlistMatcher and PluginNetworkPolicy enforce domain allowlist and private IP rules`() {
        val policy = PluginNetworkPolicy(allowedHosts = listOf("*.music.example", "cdn.example")).normalized()
        assertEquals(
            HostAccessDecision.ALLOWED,
            HostAllowlistMatcher.checkHostAccess("api.music.example", policy),
        )
        assertEquals(
            HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST,
            HostAllowlistMatcher.checkHostAccess("evil.example", policy),
        )
        assertEquals(
            HostAccessDecision.BLOCKED_PRIVATE_NETWORK,
            HostAllowlistMatcher.checkHostAccess(
                "api.music.example",
                policy,
                resolvedAddresses = listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))),
            ),
        )
    }
}
