package com.amplayer.navidrome.ui.common

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginShareCreateOptions
import com.amplayer.navidrome.core.source.PluginShareLinkResult
import com.amplayer.navidrome.core.source.PluginShareTargetType
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import java.io.IOException
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareMediaCoordinatorTest {

    @Test
    fun `online share-managed source creates server share link and returns ShareLink decision`() = runTest {
        val serverId = ServerId.forPlugin("weilox.navidrome@home")
        val source = FakePluginSource(
            serverId = serverId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsShareLink = true,
                supportsShareManagement = true,
            ),
            shareHandler = { _, _, _, _ ->
                Result.success(
                    PluginShareLinkResult(
                        url = "https://music.example.com/share/sh-1",
                        title = "Night Drive",
                        text = "Night Drive - Synthwave",
                    ),
                )
            },
        )
        val coordinator = ShareMediaCoordinator(FakeSourceRegistry(source))

        val decision = coordinator.resolveShareDecision(
            serverId = serverId,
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
    fun `online source falls back with SERVER_SHARING_DISABLED on unsupported and NETWORK_OR_API_ERROR on IO`() = runTest {
        val serverId = ServerId.forPlugin("weilox.navidrome@home")
        val disabledCoordinator = ShareMediaCoordinator(
            FakeSourceRegistry(
                FakePluginSource(
                    serverId = serverId,
                    capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                        supportsShareLink = true,
                        supportsShareManagement = true,
                    ),
                    shareHandler = { _, _, _, _ ->
                        Result.failure(PluginSourceException(PluginErrorCode.UNSUPPORTED, "Sharing disabled"))
                    },
                ),
            ),
        )

        val disabledDecision = disabledCoordinator.resolveShareDecision(
            serverId = serverId,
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
            FakeSourceRegistry(
                FakePluginSource(
                    serverId = serverId,
                    capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsShareLink = true),
                    shareHandler = { _, _, _, _ -> Result.failure(IOException("timeout")) },
                ),
            ),
        )
        val networkDecision = networkCoordinator.resolveShareDecision(
            serverId = serverId,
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
            shareHandler = { _, _, _, _ ->
                Result.success(
                    PluginShareLinkResult(
                        url = "https://plugin.example.com/track/42",
                        title = "Plugin Title",
                        text = "Shared via Plugin",
                    ),
                )
            },
        )
        val hookCoordinator = ShareMediaCoordinator(FakeSourceRegistry(hookSource))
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

        val payloadOnlySource = FakePluginSource(
            serverId = pluginServerId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsShareLink = false),
        )
        val payloadCoordinator = ShareMediaCoordinator(FakeSourceRegistry(payloadOnlySource))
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
        var hookCalled = false
        val remoteId = ServerId.forPlugin("weilox.navidrome@home")
        val coordinator = ShareMediaCoordinator(
            FakeSourceRegistry(
                FakePluginSource(
                    serverId = remoteId,
                    capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsShareLink = true),
                    shareHandler = { _, _, _, _ ->
                        hookCalled = true
                        error("should not be called")
                    },
                ),
            ),
        )

        val offlineDecision = coordinator.resolveShareDecision(
            serverId = remoteId,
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
        assertFalse(hookCalled)
    }

    private class FakePluginSource(
        override val serverId: ServerId,
        override val capabilities: SourceCapabilities,
        private val shareHandler: suspend (
            PluginShareTargetType,
            String,
            String?,
            PluginShareCreateOptions?,
        ) -> Result<PluginShareLinkResult?> = { _, _, _, _ -> Result.success(null) },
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
            options: PluginShareCreateOptions?,
        ): Result<PluginShareLinkResult?> = shareHandler(targetType, targetId, targetPayloadJson, options)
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
