package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceContractsTest {

    @Test
    fun audioQualityTierWireKeyAndMusicFreeAliasesRoundTrip() {
        for (tier in AudioQualityTier.entries) {
            assertEquals(tier, AudioQualityTier.fromWireKey(tier.wireKey))
            assertEquals(tier, AudioQualityTier.fromWireKey(tier.name))
        }
        assertEquals(AudioQualityTier.LOSSLESS, AudioQualityTier.fromWireKey("super"))
        assertEquals(AudioQualityTier.LOSSLESS, AudioQualityTier.fromWireKey("flac"))
        assertEquals(AudioQualityTier.HI_RES, AudioQualityTier.fromWireKey("flac24bit"))
        assertEquals(AudioQualityTier.HI_RES, AudioQualityTier.fromWireKey("hi-res"))
        assertEquals(AudioQualityTier.HIGH, AudioQualityTier.fromWireKey("320k"))
        assertEquals(AudioQualityTier.STANDARD, AudioQualityTier.fromMusicFreeKey("unknown-tier"))
        assertNull(AudioQualityTier.fromWireKey("   "))
    }

    @Test
    fun resolvedStreamMediaEnforcesCachePolicyPreviewAndExpirySafetyWindow() {
        val cacheable = ResolvedStreamMedia(
            uri = "https://cdn.example.invalid/stream.flac",
            headers = mapOf("Referer" to "https://example.invalid/"),
            expiresAtMs = 100_000L,
            actualQuality = AudioQualityTier.LOSSLESS,
            isPreview = false,
            cachePolicy = StreamCachePolicy.ALLOW,
            mimeType = "audio/flac",
        )
        assertTrue(cacheable.allowDiskCache)
        assertFalse(cacheable.isExpiredAt(nowEpochMs = 89_999L, safetyWindowMs = 10_000L))
        assertTrue(cacheable.isExpiredAt(nowEpochMs = 90_000L, safetyWindowMs = 10_000L))

        val preview = cacheable.copy(isPreview = true)
        assertFalse(preview.allowDiskCache)

        val noStore = cacheable.copy(cachePolicy = StreamCachePolicy.NO_STORE)
        assertFalse(noStore.allowDiskCache)

        val neverExpiring = cacheable.copy(expiresAtMs = null)
        assertFalse(neverExpiring.isExpiredAt(nowEpochMs = Long.MAX_VALUE / 2))

        assertThrows(IllegalArgumentException::class.java) {
            ResolvedStreamMedia(uri = "   ")
        }
    }

    @Test
    fun sourceCapabilitiesDefaultsReflectBackendConstraints() {
        assertEquals(PlaybackBackendMode.MEDIA3_URL, SourceCapabilities.SUBSONIC_DEFAULT.playbackBackendMode)
        assertTrue(SourceCapabilities.SUBSONIC_DEFAULT.supportsFullCatalogSync)
        assertTrue(SourceCapabilities.SUBSONIC_DEFAULT.supportsStreamCache)

        assertFalse(SourceCapabilities.PLUGIN_DEFAULT.supportsFullCatalogSync)
        assertFalse(SourceCapabilities.PLUGIN_DEFAULT.supportsStreamCache)
        assertTrue(SourceCapabilities.PLUGIN_DEFAULT.supportsDsp)

        val drm = SourceCapabilities.DELEGATED_DRM_DEFAULT
        assertTrue(drm.isDelegatedDrm)
        assertFalse(drm.supportsDownload)
        assertFalse(drm.supportsStreamCache)
        assertFalse(drm.supportsPreload)
        assertFalse(drm.supportsDsp)
        assertFalse(drm.supportsBitPerfectOutput)
        assertFalse(drm.supportsCrossfade)
    }

    @Test
    fun sourceRegistryCapabilitiesForHandlesSubsonicLocalAndPluginIds() {
        val pluginServerId = ServerId.forPlugin("demo")
        val customCaps = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsHomeFeed = true,
            supportsLyrics = true,
        )
        val fakeSource = object : MusicSource {
            override val serverId: ServerId = pluginServerId
            override val displayName: String = "Demo"
            override val capabilities: SourceCapabilities = customCaps
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia? = null
        }
        val registry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> =
                MutableStateFlow(persistentListOf(fakeSource))

            override fun getSource(serverId: ServerId): MusicSource? =
                if (serverId == pluginServerId) fakeSource else null

            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }

        assertEquals(SourceCapabilities.SUBSONIC_DEFAULT, registry.capabilitiesFor(ServerId("nas-1")))
        assertEquals(SourceCapabilities.LOCAL_FOLDER_DEFAULT, registry.capabilitiesFor(ServerId("local:main")))
        assertEquals(customCaps, registry.capabilitiesFor(pluginServerId))
        assertNull(registry.capabilitiesFor(ServerId.forPlugin("unregistered")))
    }

    @Test
    fun pluginAuthSpecAndSearchTypeAndBackupEntryContracts() {
        val authSpec = PluginAuthSpec(
            userVariables = persistentListOf(
                PluginUserVariableSpec(key = "token", name = "Token", hint = "Optional", secret = true),
            ),
            webAuth = PluginWebAuthSpec(
                loginUrl = "https://auth.example.invalid/login",
                cookieDomains = persistentListOf("example.invalid"),
                requiredCookies = persistentListOf("SESSION"),
                captureCookies = persistentListOf("SESSION", "CSRF"),
                targetCookieVariable = "cookie",
            ),
            qrAuth = PluginQrAuthSpec(pollIntervalMs = 2_000L),
            supportsAuthStatus = true,
            supportsLogout = true,
        )
        assertTrue(authSpec.hasAnyAuthMethod)
        assertTrue(authSpec.hasUserVariables)
        assertTrue(authSpec.hasWebAuth)
        assertTrue(authSpec.hasQrAuth)
        assertFalse(PluginAuthSpec().hasAnyAuthMethod)

        assertThrows(IllegalArgumentException::class.java) {
            PluginQrAuthSpec(pollIntervalMs = 100L)
        }

        assertEquals(PluginSearchType.SONG, PluginSearchType.fromMusicFreeKey("music"))
        assertEquals(PluginSearchType.PLAYLIST, PluginSearchType.fromMusicFreeKey("sheet"))
        assertEquals(PluginSearchType.ALBUM, PluginSearchType.fromMusicFreeKey("album"))
        assertEquals(PluginSearchType.ARTIST, PluginSearchType.fromMusicFreeKey("artist"))

        val entry = PluginBackupEntry(
            pluginId = "demo-source",
            name = "Demo Source",
            srcUrl = "https://plugins.example.invalid/demo.js",
            version = "1.0.0",
            enabled = true,
            attachedEnhancerId = "demo-enhancer",
            kind = PluginKind.PRIMARY,
        )
        val encoded = Json.encodeToString(entry)
        assertEquals(entry, Json.decodeFromString<PluginBackupEntry>(encoded))

        val serverId = ServerId.forPlugin("demo")
        val album = Album(id = "a1", serverId = serverId, title = "Album", displayArtist = "Artist")
        val playlist = Playlist(id = "p1", serverId = serverId, name = "Playlist")
        val feed = PluginHomeShelfFeed(
            heroItems = persistentListOf(PluginShelfItem.PlaylistItem(playlist, eyebrow = "FEATURED")),
            sections = persistentListOf(
                PluginHomeShelfSection(
                    id = "sec-1",
                    title = "Charts",
                    items = persistentListOf(PluginShelfItem.AlbumItem(album)),
                ),
            ),
        )
        assertFalse(feed.isEmpty)
        assertTrue(PluginHomeShelfFeed().isEmpty)
    }

    @Test
    fun pluginRequestPolicyDefaultsClampingSerializationAndCapabilityMerge() {
        val defaultPolicy = PluginRequestPolicy.DEFAULT
        assertEquals(3, defaultPolicy.maxConcurrentRequests)
        assertEquals(0L, defaultPolicy.minRequestIntervalMs)
        assertTrue(defaultPolicy.respectRetryAfter)
        assertNull(defaultPolicy.allowPreload)
        assertNull(defaultPolicy.allowDownload)
        assertFalse(defaultPolicy.isCustom)

        // Clamping helpers enforce 1..8 concurrency and 0..5000ms pacing bounds
        assertEquals(1, PluginRequestPolicy.clampMaxConcurrentRequests(0))
        assertEquals(1, PluginRequestPolicy.clampMaxConcurrentRequests(-5))
        assertEquals(8, PluginRequestPolicy.clampMaxConcurrentRequests(64))
        assertEquals(0L, PluginRequestPolicy.clampMinRequestIntervalMs(-100L))
        assertEquals(5_000L, PluginRequestPolicy.clampMinRequestIntervalMs(30_000L))

        val clampedLow = PluginRequestPolicy.createClamped(
            maxConcurrentRequests = 0,
            minRequestIntervalMs = -10L,
            respectRetryAfter = false,
            allowPreload = false,
            allowDownload = false,
        )
        assertEquals(1, clampedLow.maxConcurrentRequests)
        assertEquals(0L, clampedLow.minRequestIntervalMs)
        assertFalse(clampedLow.respectRetryAfter)
        assertEquals(false, clampedLow.allowPreload)
        assertEquals(false, clampedLow.allowDownload)
        assertTrue(clampedLow.isCustom)

        val rawOutOfBounds = PluginRequestPolicy(
            maxConcurrentRequests = 99,
            minRequestIntervalMs = 99_999L,
            respectRetryAfter = true,
            allowPreload = false,
            allowDownload = null,
        )
        assertEquals(8, rawOutOfBounds.effectiveMaxConcurrentRequests)
        assertEquals(5_000L, rawOutOfBounds.effectiveMinRequestIntervalMs)
        val normalized = rawOutOfBounds.normalized()
        assertEquals(8, normalized.maxConcurrentRequests)
        assertEquals(5_000L, normalized.minRequestIntervalMs)

        // Serialization round-trip
        val encoded = Json.encodeToString(clampedLow)
        assertEquals(clampedLow, Json.decodeFromString<PluginRequestPolicy>(encoded))

        // Capability merge respects non-null overrides and preserves untouched flags
        val baseCaps = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsPreload = true,
            supportsDownload = true,
        )
        val merged = rawOutOfBounds.applyTo(baseCaps)
        assertFalse(merged.supportsPreload)
        assertTrue(merged.supportsDownload)

        // InstalledPlugin and PluginPreviewInfo default cleanly to PluginRequestPolicy.DEFAULT
        val serverId = ServerId.forPlugin("demo-source")
        val installed = InstalledPlugin(pluginId = "demo-source", serverId = serverId, name = "Demo")
        assertEquals(PluginRequestPolicy.DEFAULT, installed.requestPolicy)
        val preview = PluginPreviewInfo(
            pluginId = "demo-source",
            name = "Demo",
            sourceCode = "module.exports = {};",
            sha256Digest = "deadbeef",
        )
        assertEquals(PluginRequestPolicy.DEFAULT, preview.requestPolicy)
    }
}
