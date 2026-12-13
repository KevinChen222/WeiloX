package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.ServerId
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
        assertFalse("DRM streams must never allow audio byte cache", drmStream.allowAudioByteCache)
        assertFalse(drmStream.allowDiskCache)
        assertFalse(drmStream.allowDownload)
        assertFalse(drmStream.allowPreload)
        assertFalse(drmStream.effectiveAllowDownload)
        assertFalse(drmStream.effectiveAllowPreload)

        val hlsClear = ResolvedStreamMedia(
            uri = "https://cdn.example.com/clear.m3u8",
            audioByteCachePolicy = StreamCachePolicy.ALLOW,
        )
        assertEquals(StreamMediaFormat.HLS, hlsClear.effectiveStreamFormat)
        assertFalse(hlsClear.effectiveAllowDownload)
        assertFalse(hlsClear.effectiveAllowPreload)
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
}
