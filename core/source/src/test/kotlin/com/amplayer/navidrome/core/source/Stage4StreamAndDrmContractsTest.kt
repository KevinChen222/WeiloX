package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage4StreamAndDrmContractsTest {

    @Test
    fun streamMediaFormatInfersHlsDashAndProgressiveAccurately() {
        assertEquals(StreamMediaFormat.HLS, StreamMediaFormat.fromWireKey("hls"))
        assertEquals(StreamMediaFormat.DASH, StreamMediaFormat.fromWireKey("mpd"))
        assertEquals(StreamMediaFormat.PROGRESSIVE, StreamMediaFormat.fromWireKey("progressive"))
        assertNull(StreamMediaFormat.fromWireKey("unknown-format"))

        assertEquals(
            StreamMediaFormat.HLS,
            StreamMediaFormat.infer(null, "application/x-mpegURL", "https://cdn.example.com/audio"),
        )
        assertEquals(
            StreamMediaFormat.HLS,
            StreamMediaFormat.infer(StreamMediaFormat.PROGRESSIVE, "application/vnd.apple.mpegurl; charset=utf-8", "https://cdn.example.com/a"),
        )
        assertEquals(
            StreamMediaFormat.HLS,
            StreamMediaFormat.infer(StreamMediaFormat.PROGRESSIVE, null, "https://cdn.example.com/master.m3u8?token=abc"),
        )
        assertEquals(
            StreamMediaFormat.DASH,
            StreamMediaFormat.infer(StreamMediaFormat.PROGRESSIVE, "application/dash+xml", "https://cdn.example.com/manifest"),
        )
        assertEquals(
            StreamMediaFormat.DASH,
            StreamMediaFormat.infer(StreamMediaFormat.PROGRESSIVE, null, "https://cdn.example.com/stream.mpd#frag"),
        )
        assertEquals(
            StreamMediaFormat.PROGRESSIVE,
            StreamMediaFormat.infer(StreamMediaFormat.PROGRESSIVE, "audio/mp4", "http://127.0.0.1:17861/audio/ticket.m4a"),
        )
        // Explicit HLS/DASH always overrides ambiguous MIME/URI
        assertEquals(
            StreamMediaFormat.DASH,
            StreamMediaFormat.infer(StreamMediaFormat.DASH, "audio/mp4", "https://cdn.example.com/track.m4a"),
        )
    }

    @Test
    fun drmSchemeAndResolvedStreamMediaEnforceNoCacheNoDownloadNoPreload() {
        assertEquals(PluginDrmScheme.WIDEVINE, PluginDrmScheme.fromWireKey("widevine"))
        assertEquals(PluginDrmScheme.WIDEVINE, PluginDrmScheme.fromWireKey("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"))
        assertEquals(PluginDrmScheme.CLEARKEY, PluginDrmScheme.fromWireKey("clearkey"))
        assertEquals(PluginDrmScheme.CLEARKEY, PluginDrmScheme.fromWireKey("clear-key"))
        assertNull(PluginDrmScheme.fromWireKey("playready"))

        val drmStream = ResolvedStreamMedia(
            uri = "https://cdn.example.com/track/master.m3u8",
            audioByteCachePolicy = StreamCachePolicy.ALLOW,
            drm = PluginDrmConfig(
                scheme = PluginDrmScheme.WIDEVINE,
                licenseUrl = "https://license.example.com/wv",
                multiSession = true,
            ),
        )
        assertEquals(StreamMediaFormat.HLS, drmStream.effectiveStreamFormat)
        assertFalse("DRM streams must never allow plaintext audio byte cache", drmStream.allowAudioByteCache)
        assertFalse(drmStream.allowDiskCache)
        assertFalse(drmStream.allowUrlCache)
        assertFalse(drmStream.allowDownload)
        assertFalse(drmStream.effectiveAllowDownload)
        assertFalse(drmStream.effectiveAllowPreload)
        assertTrue("DRM HLS defaults to allowing next-track adaptive prewarm", drmStream.allowPreload)
        assertTrue(drmStream.effectiveAllowAdaptivePrewarm)
        assertTrue("DRM HLS with ALLOW policy permits encrypted-ciphertext-only segment cache", drmStream.allowEncryptedSegmentCache)

        val hlsClear = ResolvedStreamMedia(
            uri = "https://cdn.example.com/clear.m3u8",
            audioByteCachePolicy = StreamCachePolicy.ALLOW,
        )
        assertEquals(StreamMediaFormat.HLS, hlsClear.effectiveStreamFormat)
        assertFalse(hlsClear.effectiveAllowDownload)
        assertFalse(hlsClear.effectiveAllowPreload)
        assertTrue(hlsClear.effectiveAllowAdaptivePrewarm)
        assertFalse("Clear HLS must not route into DRM encrypted segment cache", hlsClear.allowEncryptedSegmentCache)
    }

    @Test
    fun loopbackHostClassificationAndAllowlistIsolation() {
        assertTrue(HostAllowlistMatcher.isLoopbackHost("127.0.0.1"))
        assertTrue(HostAllowlistMatcher.isLoopbackHost("127.0.1.5"))
        assertTrue(HostAllowlistMatcher.isLoopbackHost("localhost"))
        assertTrue(HostAllowlistMatcher.isLoopbackHost("::1"))
        assertTrue(HostAllowlistMatcher.isLoopbackHost("[::1]"))
        assertFalse(HostAllowlistMatcher.isLoopbackHost("192.168.1.10"))
        assertFalse(HostAllowlistMatcher.isLoopbackHost("cdn.example.com"))

        val helperPolicy = PluginNetworkPolicy(
            allowedHosts = listOf("127.0.0.1", "api.example.com"),
            allowPrivateNetwork = true,
        )
        assertEquals(HostAccessDecision.ALLOWED, HostAllowlistMatcher.checkHostAccess("127.0.0.1", helperPolicy))

        val privateDisabledPolicy = PluginNetworkPolicy(
            allowedHosts = listOf("127.0.0.1", "api.example.com"),
            allowPrivateNetwork = false,
        )
        assertEquals(
            HostAccessDecision.BLOCKED_PRIVATE_NETWORK,
            HostAllowlistMatcher.checkHostAccess("127.0.0.1", privateDisabledPolicy),
        )

        val otherPluginPolicy = PluginNetworkPolicy(
            allowedHosts = listOf("api.example.com"),
            allowPrivateNetwork = true,
        )
        assertEquals(
            HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST,
            HostAllowlistMatcher.checkHostAccess("127.0.0.1", otherPluginPolicy),
        )
    }

    @Test
    fun localHelperUnavailableExceptionProvidesBilingualMessages() {
        val zh = PluginLocalHelperUnavailableException.localizedMessage("zh-CN")
        val en = PluginLocalHelperUnavailableException.localizedMessage("en-US")
        assertEquals("连接不到本机播放助手，请打开助手或检查配对码", zh)
        assertEquals(
            "Cannot connect to the local playback helper. Open the helper app or check the pairing code.",
            en,
        )
        val defaultResolver = object : PluginDrmLicenseResolver {
            override suspend fun acquireDrmLicense(
                serverId: ServerId,
                request: PluginDrmLicenseRequest,
            ): Result<ByteArray> = Result.success(byteArrayOf(1, 2, 3))
        }
        assertTrue(defaultResolver.supports(ServerId.forPlugin("demo")))
        assertFalse(defaultResolver.supports(ServerId("subsonic-1")))
    }

    @Test
    fun drmLicenseRequestPreservesDefaultsAndOptionalPerKeyFields() {
        val minimal = PluginDrmLicenseRequest(
            scheme = PluginDrmScheme.WIDEVINE,
            keyRequestBase64 = "Y2hhbGxlbmdl",
        )
        assertNull(minimal.defaultUrl)
        assertEquals("initial", minimal.requestType)
        assertNull(minimal.contextJson)
        assertNull(minimal.licenseUrl)
        assertNull(minimal.keyServerUrl)
        assertNull(minimal.initDataBase64)
        assertTrue(minimal.keyIds.isEmpty())

        val detailed = PluginDrmLicenseRequest(
            scheme = PluginDrmScheme.WIDEVINE,
            keyRequestBase64 = "Y2hhbGxlbmdl",
            defaultUrl = "https://key.example.com/license",
            requestType = "renewal",
            contextJson = """{"track":"t1"}""",
            licenseUrl = "https://stream-license.example.com/wv",
            keyServerUrl = "https://key.example.com/license",
            initDataBase64 = "cHNzaC1ieXRlcw==",
            keyIds = listOf("00112233445566778899aabbccddeeff"),
        )
        assertEquals("https://stream-license.example.com/wv", detailed.licenseUrl)
        assertEquals("https://key.example.com/license", detailed.keyServerUrl)
        assertEquals("cHNzaC1ieXRlcw==", detailed.initDataBase64)
        assertEquals(listOf("00112233445566778899aabbccddeeff"), detailed.keyIds)
    }

    @Test
    fun deviceAudioCapabilitiesSerializesAndStreamResolutionHintsDelegatesCompatibly() = runBlocking {
        val defaults = DeviceAudioCapabilities()
        assertTrue(defaults.supportedMimeTypes.isEmpty())
        assertFalse(defaults.supportsDolbyAtmos)
        assertFalse(defaults.supportsAc3)
        assertFalse(defaults.supportsEac3)
        assertFalse(defaults.supportsAlac)
        assertTrue(defaults.drmSchemes.isEmpty())

        val capabilities = DeviceAudioCapabilities(
            supportedMimeTypes = listOf("audio/alac", "audio/eac3", "audio/eac3-joc", "audio/mp4a-latm"),
            supportsDolbyAtmos = true,
            supportsAc3 = false,
            supportsEac3 = true,
            supportsAlac = true,
            drmSchemes = listOf("clearkey", "widevine"),
        )
        val json = Json { encodeDefaults = true }
        val encoded = json.encodeToString(capabilities)
        val decoded = json.decodeFromString<DeviceAudioCapabilities>(encoded)
        assertEquals(capabilities, decoded)

        val hints = StreamResolutionHints(
            forceRefresh = true,
            deviceAudioCapabilities = capabilities,
            excludeCodecs = listOf(" AUDIO/EAC3-JOC ", "audio/ac3", "", "audio/eac3-joc"),
            preferCompatibleAudio = true,
        )
        assertEquals(listOf("audio/ac3", "audio/eac3-joc"), hints.normalizedExcludeCodecs())

        val serverId = ServerId.forPlugin("compat_demo")
        val song = Song(
            id = "s1",
            serverId = serverId,
            title = "Compat Song",
            displayArtist = "Artist",
        )
        var capturedResolverForceRefresh: Boolean? = null
        val legacyResolver = object : StreamUrlResolver {
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia {
                capturedResolverForceRefresh = forceRefresh
                return ResolvedStreamMedia(uri = "https://cdn.example.com/compat.m4a", actualQuality = qualityTier)
            }
        }
        val resolverResult = legacyResolver.resolveStream(song, AudioQualityTier.LOSSLESS, hints)
        assertEquals("https://cdn.example.com/compat.m4a", resolverResult?.uri)
        assertEquals(true, capturedResolverForceRefresh)

        var capturedSourceForceRefresh: Boolean? = null
        val legacySource = object : MusicSource {
            override val serverId: ServerId = serverId
            override val displayName: String = "Compat Source"
            override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT

            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia {
                capturedSourceForceRefresh = forceRefresh
                return ResolvedStreamMedia(uri = "https://cdn.example.com/source-compat.m4a", actualQuality = qualityTier)
            }
        }
        val sourceResult = legacySource.resolveStream(song, AudioQualityTier.HI_RES, hints)
        assertEquals("https://cdn.example.com/source-compat.m4a", sourceResult?.uri)
        assertEquals(true, capturedSourceForceRefresh)
    }
}
