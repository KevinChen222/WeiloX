package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalResult
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogLimits
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamMediaFormat
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginMediaDelegateDrmPolicyTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val serverId = ServerId.forPlugin("drm_policy_test")
    private val policy = PluginNetworkPolicy(
        allowedHosts = listOf("cdn.example.com", "license.example.com"),
        allowPrivateNetwork = false,
    )
    private val song = Song(
        id = "song-1",
        serverId = serverId,
        title = "DRM Test Song",
        displayArtist = "Artist",
    )

    private fun delegateReturning(rawJson: String): PluginMediaDelegate {
        val fakeEngine = object : PluginJsEngine {
            override suspend fun evaluate(request: PluginJsEvalRequest): PluginJsEvalResult =
                PluginJsEvalResult(ok = true, resultJson = rawJson)

            override fun cancelPluginTasks(pluginId: String) = Unit
            override fun cancelAll() = Unit
            override fun close() = Unit
        }
        val invoker = PluginMethodInvoker(
            jsEngine = fakeEngine,
            limits = PluginWatchdogLimits(),
            encryptedStorage = null,
            languageProvider = { "en" },
            json = json,
        )
        return PluginMediaDelegate(
            invoker = invoker,
            payloadCodec = PluginPayloadCodec(json),
            clockMs = { 1_000_000L },
        )
    }

    @Test
    fun drmHlsDefaultsAllowAdaptivePrewarmAndEncryptedSegmentCacheWhileEnforcingDrmRedlines() = runBlocking {
        val delegate = delegateReturning(
            """
            {
              "url": "https://cdn.example.com/hls/master.m3u8?token=ephemeral",
              "streamFormat": "hls",
              "cacheControl": "allow",
              "allowDownload": true,
              "drm": {
                "scheme": "widevine",
                "licenseUrl": "https://license.example.com/wv"
              }
            }
            """.trimIndent(),
        )

        val resolved = delegate.getMediaSource(
            pluginId = "drm_policy_test",
            scriptCode = "",
            userVariables = emptyMap(),
            song = song,
            qualityTier = AudioQualityTier.LOSSLESS,
            networkPolicy = policy,
        )
        assertNotNull(resolved)
        resolved!!
        assertEquals(StreamCachePolicy.NO_STORE, resolved.cachePolicy)
        assertFalse("Signed .m3u8 URL must never be URL-cached", resolved.allowUrlCache)
        assertEquals(StreamCachePolicy.ALLOW, resolved.audioByteCachePolicy)
        assertFalse("Plaintext SimpleCache must stay disabled for DRM", resolved.allowAudioByteCache)
        assertFalse(resolved.allowDiskCache)
        assertFalse("allowDownload must stay permanently false for DRM", resolved.allowDownload)
        assertFalse(resolved.effectiveAllowDownload)
        assertFalse(resolved.effectiveAllowPreload)
        assertTrue("DRM defaults allowPreload=true", resolved.allowPreload)
        assertTrue(resolved.effectiveAllowAdaptivePrewarm)
        assertTrue(resolved.allowEncryptedSegmentCache)
        assertNull(resolved.cacheIdentityKey)
    }

    @Test
    fun drmHlsHonorsExplicitAllowPreloadFalseAndAudioByteCacheNoStoreAndManifestDefault() = runBlocking {
        val preloadDisabled = delegateReturning(
            """
            {
              "url": "https://cdn.example.com/hls/master.m3u8",
              "streamFormat": "hls",
              "allowPreload": false,
              "drm": { "scheme": "widevine", "licenseUrl": "https://license.example.com/wv" }
            }
            """.trimIndent(),
        ).getMediaSource(
            pluginId = "drm_policy_test",
            scriptCode = "",
            userVariables = emptyMap(),
            song = song,
            qualityTier = AudioQualityTier.LOSSLESS,
            networkPolicy = policy,
        )!!
        assertFalse(preloadDisabled.allowPreload)
        assertFalse(preloadDisabled.effectiveAllowAdaptivePrewarm)
        assertTrue(preloadDisabled.allowEncryptedSegmentCache)
        assertFalse(preloadDisabled.allowAudioByteCache)
        assertFalse(preloadDisabled.effectiveAllowDownload)

        val segmentCacheDisabled = delegateReturning(
            """
            {
              "url": "https://cdn.example.com/hls/master.m3u8",
              "streamFormat": "hls",
              "audioByteCachePolicy": "no-store",
              "drm": { "scheme": "widevine", "licenseUrl": "https://license.example.com/wv" }
            }
            """.trimIndent(),
        ).getMediaSource(
            pluginId = "drm_policy_test",
            scriptCode = "",
            userVariables = emptyMap(),
            song = song,
            qualityTier = AudioQualityTier.LOSSLESS,
            networkPolicy = policy,
        )!!
        assertEquals(StreamCachePolicy.NO_STORE, segmentCacheDisabled.audioByteCachePolicy)
        assertFalse(segmentCacheDisabled.allowEncryptedSegmentCache)
        assertTrue(segmentCacheDisabled.allowPreload)
        assertTrue(segmentCacheDisabled.effectiveAllowAdaptivePrewarm)

        val manifestDefaultNoStore = delegateReturning(
            """
            {
              "url": "https://cdn.example.com/hls/master.m3u8",
              "streamFormat": "hls",
              "drm": { "scheme": "widevine", "licenseUrl": "https://license.example.com/wv" }
            }
            """.trimIndent(),
        ).getMediaSource(
            pluginId = "drm_policy_test",
            scriptCode = "",
            userVariables = emptyMap(),
            song = song,
            qualityTier = AudioQualityTier.LOSSLESS,
            audioByteCachePolicyDefault = StreamCachePolicy.NO_STORE,
            networkPolicy = policy,
        )!!
        assertEquals(StreamCachePolicy.NO_STORE, manifestDefaultNoStore.audioByteCachePolicy)
        assertFalse(manifestDefaultNoStore.allowEncryptedSegmentCache)
    }

    @Test
    fun previewAndSabrForcePreloadAndByteCacheDisabledAndCacheIdentityKeyIsSanitized() = runBlocking {
        val drmPreview = delegateReturning(
            """
            {
              "url": "https://cdn.example.com/hls/preview.m3u8",
              "streamFormat": "hls",
              "isPreview": true,
              "allowPreload": true,
              "audioByteCachePolicy": "allow",
              "cacheIdentityKey": "  alac-24bit:master/..\\v1\r\n  ",
              "drm": { "scheme": "widevine", "licenseUrl": "https://license.example.com/wv" }
            }
            """.trimIndent(),
        ).getMediaSource(
            pluginId = "drm_policy_test",
            scriptCode = "",
            userVariables = emptyMap(),
            song = song,
            qualityTier = AudioQualityTier.HIGH,
            networkPolicy = policy,
        )!!
        assertEquals(StreamCachePolicy.NO_STORE, drmPreview.cachePolicy)
        assertEquals(StreamCachePolicy.NO_STORE, drmPreview.audioByteCachePolicy)
        assertFalse(drmPreview.allowPreload)
        assertFalse(drmPreview.effectiveAllowAdaptivePrewarm)
        assertFalse(drmPreview.allowEncryptedSegmentCache)
        assertFalse(drmPreview.allowDownload)
        assertFalse(drmPreview.effectiveAllowDownload)
        assertEquals("alac-24bit:master.v1", drmPreview.cacheIdentityKey)

        val longKey = "x".repeat(200)
        val withLongKey = delegateReturning(
            """
            {
              "url": "https://cdn.example.com/hls/master.m3u8",
              "streamFormat": "hls",
              "cacheIdentityKey": "$longKey",
              "drm": { "scheme": "widevine", "licenseUrl": "https://license.example.com/wv" }
            }
            """.trimIndent(),
        ).getMediaSource(
            pluginId = "drm_policy_test",
            scriptCode = "",
            userVariables = emptyMap(),
            song = song,
            qualityTier = AudioQualityTier.HI_RES,
            networkPolicy = policy,
        )!!
        assertEquals(
            ResolvedStreamMedia.MAX_CACHE_IDENTITY_KEY_LENGTH,
            withLongKey.cacheIdentityKey?.length,
        )

        val withBlankKey = delegateReturning(
            """
            {
              "url": "https://cdn.example.com/hls/master.m3u8",
              "streamFormat": "hls",
              "cacheIdentityKey": "   \n\t  ",
              "drm": { "scheme": "widevine", "licenseUrl": "https://license.example.com/wv" }
            }
            """.trimIndent(),
        ).getMediaSource(
            pluginId = "drm_policy_test",
            scriptCode = "",
            userVariables = emptyMap(),
            song = song,
            qualityTier = AudioQualityTier.HI_RES,
            networkPolicy = policy,
        )!!
        assertNull(withBlankKey.cacheIdentityKey)

        val drmDash = delegateReturning(
            """
            {
              "url": "https://cdn.example.com/dash/manifest.mpd",
              "streamFormat": "dash",
              "audioByteCachePolicy": "allow",
              "drm": { "scheme": "widevine", "licenseUrl": "https://license.example.com/wv" }
            }
            """.trimIndent(),
        ).getMediaSource(
            pluginId = "drm_policy_test",
            scriptCode = "",
            userVariables = emptyMap(),
            song = song,
            qualityTier = AudioQualityTier.LOSSLESS,
            networkPolicy = policy,
        )!!
        assertEquals(StreamMediaFormat.DASH, drmDash.effectiveStreamFormat)
        assertTrue(drmDash.effectiveAllowAdaptivePrewarm)
        assertFalse("Encrypted segment cache is HLS-only", drmDash.allowEncryptedSegmentCache)
        assertFalse(drmDash.allowAudioByteCache)
    }
}
