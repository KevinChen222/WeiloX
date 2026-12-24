package com.amplayer.navidrome.ui.common

import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginShareLinkResult
import com.amplayer.navidrome.core.source.PluginShareTargetType
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistShareSupportTest {

    private val pluginServerId = ServerId("plugin:share_demo")
    private val subsonicServerId = ServerId("srv-subsonic")
    private val localServerId = ServerId("local:folder")

    @Test
    fun `resolves artist share link with priority getShareLink then payload then externalUrl then plain text`() = runTest {
        var hookResult: PluginShareLinkResult? = PluginShareLinkResult(
            url = "https://music.example.com/share/artist/ar-1",
            title = "MyGO!!!!!",
        )
        val source = object : MusicSource {
            override val serverId: ServerId = pluginServerId
            override val displayName: String = "Demo"
            override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsShareLink = true)
            override suspend fun resolveStream(song: Song, qualityTier: AudioQualityTier, forceRefresh: Boolean): ResolvedStreamMedia? = null
            override suspend fun getShareLink(
                targetType: PluginShareTargetType,
                targetId: String,
                targetPayloadJson: String?,
            ): Result<PluginShareLinkResult?> {
                assertEquals(PluginShareTargetType.ARTIST, targetType)
                return Result.success(hookResult)
            }
        }
        val registry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(listOf<MusicSource>(source).toImmutableList())
            override fun getSource(serverId: ServerId): MusicSource? = if (serverId == pluginServerId) source else null
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }

        val pluginArtist = Artist(
            id = "ar-1",
            serverId = pluginServerId,
            name = "MyGO!!!!!",
            sourcePayloadJson = """{"id":"ar-1","shareUrl":"https://payload.example.com/artist/ar-1"}""",
        )

        // 1. Plugin getShareLink wins
        val d1 = ArtistShareSupport.resolveArtistShareDecision(
            artist = pluginArtist,
            externalUrl = "https://external.example.com/artist/ar-1",
            isOfflineMode = false,
            sourceRegistry = registry,
        )
        assertTrue(d1 is ShareResolutionDecision.ShareLink)
        assertEquals("https://music.example.com/share/artist/ar-1", (d1 as ShareResolutionDecision.ShareLink).url)

        // 2. Falls back to sourcePayloadJson shareUrl when hook returns null
        hookResult = null
        val d2 = ArtistShareSupport.resolveArtistShareDecision(
            artist = pluginArtist,
            externalUrl = "https://external.example.com/artist/ar-1",
            isOfflineMode = false,
            sourceRegistry = registry,
        )
        assertEquals("https://payload.example.com/artist/ar-1", (d2 as ShareResolutionDecision.ShareLink).url)

        // 3. Falls back to externalUrl when payload has no shareUrl
        val d3 = ArtistShareSupport.resolveArtistShareDecision(
            artist = pluginArtist.copy(sourcePayloadJson = null),
            externalUrl = "https://external.example.com/artist/ar-1",
            isOfflineMode = false,
            sourceRegistry = registry,
        )
        assertEquals("https://external.example.com/artist/ar-1", (d3 as ShareResolutionDecision.ShareLink).url)

        // 4. Rejects non-HTTP(S) externalUrl and falls back to plain text
        val d4 = ArtistShareSupport.resolveArtistShareDecision(
            artist = Artist(id = "ar-sub", serverId = subsonicServerId, name = "Subsonic Artist"),
            externalUrl = "javascript:alert(1)",
            isOfflineMode = false,
            sourceRegistry = registry,
        )
        assertEquals(
            ShareResolutionDecision.FallbackToText(ShareResolutionDecision.FallbackReason.DIRECT_TEXT),
            d4,
        )

        // 5. Local folder always uses direct text
        val d5 = ArtistShareSupport.resolveArtistShareDecision(
            artist = Artist(id = "ar-loc", serverId = localServerId, name = "Local Artist"),
            externalUrl = "https://external.example.com/artist/local",
            isOfflineMode = false,
            sourceRegistry = registry,
        )
        assertEquals(
            ShareResolutionDecision.FallbackToText(ShareResolutionDecision.FallbackReason.DIRECT_TEXT),
            d5,
        )
    }
}
