package com.amplayer.navidrome.ui.common

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginShareLinkResult
import com.amplayer.navidrome.core.source.PluginShareTargetType
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import com.amplayer.navidrome.core.subsonic.model.SubsonicShare
import java.io.IOException
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareMediaCoordinatorTest {

    @Test
    fun `online Subsonic song creates server share link and returns ShareLink decision`() = runTest {
        val subsonicServerId = ServerId("srv-1")
        val api = FakeShareSubsonicApiClient(
            onCreateShare = { _, ids, desc ->
                SubsonicShare(
                    id = "sh-1",
                    url = "https://music.example.com/share/sh-1",
                    description = desc,
                )
            },
        )
        val coordinator = ShareMediaCoordinator(api, FakeSourceRegistry())

        val decision = coordinator.resolveShareDecision(
            serverId = subsonicServerId,
            targetType = PluginShareTargetType.SONG,
            itemId = "song-1",
            itemTitle = "Night Drive",
            description = "Night Drive - Synthwave",
            sourcePayloadJson = null,
            isOfflineMode = false,
        )

        assertTrue(decision is ShareResolutionDecision.ShareLink)
        decision as ShareResolutionDecision.ShareLink
        assertEquals("https://music.example.com/share/sh-1", decision.url)
        assertTrue(decision.createdOnServer)
    }

    @Test
    fun `online Subsonic falls back with SERVER_SHARING_DISABLED on error 50 and NETWORK_OR_API_ERROR on IO`() = runTest {
        val subsonicServerId = ServerId("srv-1")
        val disabledCoordinator = ShareMediaCoordinator(
            FakeShareSubsonicApiClient(
                onCreateShare = { _, _, _ ->
                    throw SubsonicApiException(SubsonicApiException.ERROR_NOT_AUTHORIZED, "Sharing disabled")
                },
            ),
            FakeSourceRegistry(),
        )

        val disabledDecision = disabledCoordinator.resolveShareDecision(
            serverId = subsonicServerId,
            targetType = PluginShareTargetType.ALBUM,
            itemId = "alb-1",
            itemTitle = "Album",
            description = "Album - Artist",
            sourcePayloadJson = null,
            isOfflineMode = false,
        )
        assertEquals(
            ShareResolutionDecision.FallbackToText(ShareResolutionDecision.FallbackReason.SERVER_SHARING_DISABLED),
            disabledDecision,
        )

        val networkCoordinator = ShareMediaCoordinator(
            FakeShareSubsonicApiClient(onCreateShare = { _, _, _ -> throw IOException("timeout") }),
            FakeSourceRegistry(),
        )
        val networkDecision = networkCoordinator.resolveShareDecision(
            serverId = subsonicServerId,
            targetType = PluginShareTargetType.PLAYLIST,
            itemId = "pl-1",
            itemTitle = "Mix",
            description = "Mix",
            sourcePayloadJson = null,
            isOfflineMode = false,
        )
        assertEquals(
            ShareResolutionDecision.FallbackToText(ShareResolutionDecision.FallbackReason.NETWORK_OR_API_ERROR),
            networkDecision,
        )
    }

    @Test
    fun `online plugin uses getShareLink hook, falls back to entity shareUrl, and rejects unsafe schemes`() = runTest {
        val pluginServerId = ServerId.forPlugin("demo_share")
        val hookSource = FakePluginSource(
            serverId = pluginServerId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsShareLink = true),
            shareResult = Result.success(
                PluginShareLinkResult(
                    url = "https://plugin.example.com/track/42",
                    title = "Plugin Title",
                    text = "Shared via Plugin",
                ),
            ),
        )
        val hookCoordinator = ShareMediaCoordinator(
            FakeShareSubsonicApiClient(),
            FakeSourceRegistry(hookSource),
        )
        val hookDecision = hookCoordinator.resolveShareDecision(
            serverId = pluginServerId,
            targetType = PluginShareTargetType.SONG,
            itemId = "42",
            itemTitle = "Track 42",
            description = "Track 42 - Artist",
            sourcePayloadJson = """{"id":"42","shareUrl":"https://fallback.example.com/42"}""",
            isOfflineMode = false,
        )
        assertEquals(
            ShareResolutionDecision.ShareLink(
                url = "https://plugin.example.com/track/42",
                title = "Plugin Title",
                text = "Shared via Plugin",
                createdOnServer = false,
            ),
            hookDecision,
        )

        // Plugin without hook uses entity payload shareUrl/webUrl
        val payloadOnlySource = FakePluginSource(
            serverId = pluginServerId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsShareLink = false),
        )
        val payloadCoordinator = ShareMediaCoordinator(
            FakeShareSubsonicApiClient(),
            FakeSourceRegistry(payloadOnlySource),
        )
        val payloadDecision = payloadCoordinator.resolveShareDecision(
            serverId = pluginServerId,
            targetType = PluginShareTargetType.SONG,
            itemId = "42",
            itemTitle = "Track 42",
            description = "Track 42 - Artist",
            sourcePayloadJson = """{"id":"42","webUrl":"https://entity.example.com/42"}""",
            isOfflineMode = false,
        )
        assertEquals(
            ShareResolutionDecision.ShareLink(
                url = "https://entity.example.com/42",
                title = "Track 42",
                text = null,
                createdOnServer = false,
            ),
            payloadDecision,
        )

        // Unsafe javascript: scheme falls back cleanly to text
        val unsafeDecision = payloadCoordinator.resolveShareDecision(
            serverId = pluginServerId,
            targetType = PluginShareTargetType.SONG,
            itemId = "42",
            itemTitle = "Track 42",
            description = "Track 42 - Artist",
            sourcePayloadJson = """{"id":"42","shareUrl":"javascript:alert(1)"}""",
            isOfflineMode = false,
        )
        assertEquals(
            ShareResolutionDecision.FallbackToText(ShareResolutionDecision.FallbackReason.DIRECT_TEXT),
            unsafeDecision,
        )
    }

    @Test
    fun `offline mode and local folder fall back directly to text without hitting network`() = runTest {
        var apiCalled = false
        val coordinator = ShareMediaCoordinator(
            FakeShareSubsonicApiClient(
                onCreateShare = { _, _, _ ->
                    apiCalled = true
                    error("should not be called")
                },
            ),
            FakeSourceRegistry(),
        )

        val offlineDecision = coordinator.resolveShareDecision(
            serverId = ServerId("srv-1"),
            targetType = PluginShareTargetType.SONG,
            itemId = "s-1",
            itemTitle = "Offline Track",
            description = "Offline Track - Artist",
            sourcePayloadJson = null,
            isOfflineMode = true,
        )
        assertEquals(
            ShareResolutionDecision.FallbackToText(ShareResolutionDecision.FallbackReason.OFFLINE_MODE),
            offlineDecision,
        )

        val localDecision = coordinator.resolveShareDecision(
            serverId = ServerId("${ServerId.LOCAL_PREFIX}local-1"),
            targetType = PluginShareTargetType.SONG,
            itemId = "local-song-1",
            itemTitle = "Local Track",
            description = "Local Track - Artist",
            sourcePayloadJson = null,
            isOfflineMode = false,
        )
        assertEquals(
            ShareResolutionDecision.FallbackToText(ShareResolutionDecision.FallbackReason.DIRECT_TEXT),
            localDecision,
        )
        assertEquals(false, apiCalled)
    }

    private class FakeShareSubsonicApiClient(
        private val onCreateShare: suspend (ServerId, List<String>, String?) -> SubsonicShare = { _, _, _ ->
            error("unused")
        },
    ) : SubsonicApiClient {
        override suspend fun createShare(
            serverId: ServerId,
            ids: List<String>,
            description: String?,
            expiresEpochMs: Long?,
        ): SubsonicShare = onCreateShare(serverId, ids, description)

        override suspend fun getOpenSubsonicExtensions(
            baseUrl: String,
            fallbackUrl: String?,
            allowInsecureHttp: Boolean,
            pinnedCertSha256: String?,
        ): OpenSubsonicCapabilities = error("unused")

        override suspend fun ping(server: ServerConfig, secret: String): PingResult = error("unused")
        override suspend fun ping(serverId: ServerId): PingResult = error("unused")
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
        override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?): IndexesResult = IndexesResult()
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
        override suspend fun getRandomSongs(
            serverId: ServerId,
            size: Int,
            genre: String?,
            musicFolderId: String?,
        ): ImmutableList<Song> = persistentListOf()
        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
    }

    private class FakePluginSource(
        override val serverId: ServerId,
        override val capabilities: SourceCapabilities,
        private val shareResult: Result<PluginShareLinkResult?> = Result.success(null),
    ) : MusicSource {
        override val displayName: String = "Fake Plugin"
        override suspend fun resolveStream(
            song: Song,
            qualityTier: AudioQualityTier,
            forceRefresh: Boolean,
        ): ResolvedStreamMedia? = null

        override suspend fun getShareLink(
            targetType: PluginShareTargetType,
            targetId: String,
            targetPayloadJson: String?,
        ): Result<PluginShareLinkResult?> = shareResult
    }

    private class FakeSourceRegistry(
        private val source: MusicSource? = null,
    ) : SourceRegistry {
        override val sources = MutableStateFlow(
            if (source != null) persistentListOf(source) else persistentListOf(),
        )
        override fun getSource(serverId: ServerId): MusicSource? =
            source?.takeIf { it.serverId == serverId }
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }
}
