package com.amplayer.navidrome.core.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DrmStreamPolicyContractTest {

    private val widevineDrm = PluginDrmConfig(
        scheme = PluginDrmScheme.WIDEVINE,
        licenseUrl = "https://license.example.com/wv",
    )

    private val minimalSabr = PluginSabrConfig(
        videoId = "vid-1",
        videoPlaybackUstreamerConfigBase64 = "CgR0ZXN0",
        clientInfo = PluginSabrClientInfo(clientName = 1, clientVersion = "1.0"),
        audioFormats = listOf(
            PluginSabrAudioFormat(
                itag = 140,
                mimeType = "audio/mp4",
                codecs = "mp4a.40.2",
                bitrateBps = 128_000,
            ),
        ),
    )

    @Test
    fun drmHlsDefaultsEnableAdaptivePrewarmAndEncryptedSegmentCacheWhileBlockingPlaintextAndDownload() {
        val stream = ResolvedStreamMedia(
            uri = "https://cdn.example.com/track/master.m3u8?sig=short",
            cachePolicy = StreamCachePolicy.ALLOW,
            drm = widevineDrm,
        )

        assertEquals(StreamMediaFormat.HLS, stream.effectiveStreamFormat)
        assertEquals(StreamCachePolicy.ALLOW, stream.audioByteCachePolicy)
        assertFalse("DRM must never allow URL caching", stream.allowUrlCache)
        assertFalse("DRM must never allow plaintext audio byte cache", stream.allowAudioByteCache)
        assertFalse("DRM must never allow plaintext disk cache alias", stream.allowDiskCache)
        assertFalse("DRM must permanently block download", stream.allowDownload)
        assertFalse("DRM must permanently block effectiveAllowDownload", stream.effectiveAllowDownload)
        assertFalse("DRM HLS must never allow progressive CacheWriter preload", stream.effectiveAllowPreload)
        assertTrue("DRM defaults allowPreload=true for next-track prewarm", stream.allowPreload)
        assertTrue("DRM defaults effectiveAllowAdaptivePrewarm=true", stream.effectiveAllowAdaptivePrewarm)
        assertTrue("DRM HLS defaults allowEncryptedSegmentCache=true", stream.allowEncryptedSegmentCache)
    }

    @Test
    fun drmHlsExplicitOptOutsAreHonoredIndependently() {
        val preloadOptOut = ResolvedStreamMedia(
            uri = "https://cdn.example.com/track/master.m3u8",
            streamFormat = StreamMediaFormat.HLS,
            drm = widevineDrm,
            allowPreload = false,
            allowDownload = true,
        )
        assertFalse(preloadOptOut.effectiveAllowAdaptivePrewarm)
        assertFalse(preloadOptOut.effectiveAllowPreload)
        assertFalse("Explicit allowDownload=true must still be blocked for DRM", preloadOptOut.effectiveAllowDownload)
        assertFalse(preloadOptOut.allowAudioByteCache)
        assertTrue(preloadOptOut.allowEncryptedSegmentCache)

        val segmentCacheOptOut = ResolvedStreamMedia(
            uri = "https://cdn.example.com/track/master.m3u8",
            streamFormat = StreamMediaFormat.HLS,
            drm = widevineDrm,
            audioByteCachePolicy = StreamCachePolicy.NO_STORE,
        )
        assertFalse(segmentCacheOptOut.allowEncryptedSegmentCache)
        assertFalse(segmentCacheOptOut.allowAudioByteCache)
        assertTrue(segmentCacheOptOut.effectiveAllowAdaptivePrewarm)
        assertFalse(segmentCacheOptOut.effectiveAllowDownload)
    }

    @Test
    fun encryptedSegmentCacheIsStrictlyLimitedToNonPreviewNonSabrDrmHls() {
        val drmDash = ResolvedStreamMedia(
            uri = "https://cdn.example.com/track/manifest.mpd",
            streamFormat = StreamMediaFormat.DASH,
            drm = widevineDrm,
            audioByteCachePolicy = StreamCachePolicy.ALLOW,
        )
        assertFalse("DRM DASH must not enable HLS encrypted segment cache", drmDash.allowEncryptedSegmentCache)
        assertFalse(drmDash.allowAudioByteCache)
        assertTrue(drmDash.effectiveAllowAdaptivePrewarm)
        assertFalse(drmDash.effectiveAllowDownload)

        val drmProgressive = ResolvedStreamMedia(
            uri = "https://cdn.example.com/track/audio.m4a",
            streamFormat = StreamMediaFormat.PROGRESSIVE,
            drm = widevineDrm,
            audioByteCachePolicy = StreamCachePolicy.ALLOW,
        )
        assertFalse("DRM progressive must not enable HLS encrypted segment cache", drmProgressive.allowEncryptedSegmentCache)
        assertFalse(drmProgressive.allowAudioByteCache)
        assertFalse(drmProgressive.effectiveAllowDownload)
        assertFalse(drmProgressive.effectiveAllowPreload)

        val drmPreview = ResolvedStreamMedia(
            uri = "https://cdn.example.com/track/preview.m3u8",
            streamFormat = StreamMediaFormat.HLS,
            isPreview = true,
            drm = widevineDrm,
            audioByteCachePolicy = StreamCachePolicy.ALLOW,
            allowPreload = true,
            allowDownload = true,
        )
        assertFalse(drmPreview.allowEncryptedSegmentCache)
        assertFalse(drmPreview.effectiveAllowAdaptivePrewarm)
        assertFalse(drmPreview.effectiveAllowDownload)
        assertFalse(drmPreview.allowAudioByteCache)
        assertFalse(drmPreview.allowUrlCache)

        val sabrStream = ResolvedStreamMedia(
            uri = "https://cdn.example.com/sabr",
            streamFormat = StreamMediaFormat.SABR,
            sabr = minimalSabr,
            audioByteCachePolicy = StreamCachePolicy.ALLOW,
            allowPreload = true,
            allowDownload = true,
        )
        assertFalse(sabrStream.allowEncryptedSegmentCache)
        assertFalse(sabrStream.effectiveAllowAdaptivePrewarm)
        assertFalse(sabrStream.effectiveAllowPreload)
        assertFalse(sabrStream.effectiveAllowDownload)
        assertFalse(sabrStream.allowAudioByteCache)
        assertFalse(sabrStream.allowUrlCache)
    }

    @Test
    fun cacheIdentityKeySanitizationTrimsStripsUnsafeCharsAndBoundsLength() {
        assertNull(ResolvedStreamMedia.sanitizeCacheIdentityKey(null))
        assertNull(ResolvedStreamMedia.sanitizeCacheIdentityKey(""))
        assertNull(ResolvedStreamMedia.sanitizeCacheIdentityKey("   \t\r\n "))
        assertNull(ResolvedStreamMedia.sanitizeCacheIdentityKey(".."))
        assertNull(ResolvedStreamMedia.sanitizeCacheIdentityKey("///..\\\\"))

        assertEquals(
            "alac_48k-24bit:stereo.v2",
            ResolvedStreamMedia.sanitizeCacheIdentityKey("  alac_48k-24bit:stereo.v2 \n"),
        )
        assertEquals(
            "tier=hires.v1",
            ResolvedStreamMedia.sanitizeCacheIdentityKey("tier=hires/..\\v1 \u0000"),
        )
        val longRaw = "k".repeat(220)
        val sanitizedLong = ResolvedStreamMedia.sanitizeCacheIdentityKey(longRaw)
        assertEquals(ResolvedStreamMedia.MAX_CACHE_IDENTITY_KEY_LENGTH, sanitizedLong?.length)

        val stream = ResolvedStreamMedia(
            uri = "https://cdn.example.com/track/master.m3u8",
            drm = widevineDrm,
            cacheIdentityKey = "  master-alac-48k  ",
        )
        assertEquals("master-alac-48k", stream.effectiveCacheIdentityKey)
    }
}
