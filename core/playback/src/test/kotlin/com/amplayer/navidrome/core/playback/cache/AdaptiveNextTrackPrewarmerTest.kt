package com.amplayer.navidrome.core.playback.cache

import android.net.TestStringUri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.stream.PluginDirectSegmentDataSource
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.INTERNAL_PLUGIN_SERVER_ID_HEADER
import com.amplayer.navidrome.core.source.PluginDrmConfig
import com.amplayer.navidrome.core.source.PluginDrmScheme
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamMediaFormat
import com.amplayer.navidrome.core.source.StreamUrlResolver
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.PluginOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.ServerRepository
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
class AdaptiveNextTrackPrewarmerTest {

    private val pluginServerId = ServerId.forPlugin("generic-adaptive-plugin")
    private val otherPluginServerId = ServerId.forPlugin("other-plugin")

    @Test
    fun hlsPrefetchPlanner_resolvesMasterAudioRenditionAndMediaInitMapWithByteRanges() {
        val masterWithAudioGroup = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-hi",NAME="Stereo",DEFAULT=NO,URI="audio/alt.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-hi",NAME="Lossless",DEFAULT=YES,AUTOSELECT=YES,URI="audio/lossless.m3u8?sig=abc"
            #EXT-X-STREAM-INF:BANDWIDTH=256000,CODECS="mp4a.40.2",AUDIO="audio-hi"
            variants/low.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1411000,CODECS="alac",AUDIO="audio-hi"
            variants/high.m3u8
        """.trimIndent()
        assertTrue(HlsPrefetchPlanner.isMasterPlaylist(masterWithAudioGroup))
        assertEquals(
            "https://cdn.example.test/hls/audio/lossless.m3u8?sig=abc",
            HlsPrefetchPlanner.selectBestAudioVariantUri(
                masterUrl = "https://cdn.example.test/hls/master.m3u8",
                playlistText = masterWithAudioGroup,
            ),
        )

        val masterStreamInfOnly = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=128000
            low/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=320000
            high/index.m3u8
        """.trimIndent()
        assertEquals(
            "https://cdn.example.test/tracks/high/index.m3u8",
            HlsPrefetchPlanner.selectBestAudioVariantUri(
                masterUrl = "https://cdn.example.test/tracks/master.m3u8",
                playlistText = masterStreamInfOnly,
            ),
        )

        val byteRangeMedia = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-TARGETDURATION:6
            #EXT-X-MAP:URI="single.m4s",BYTERANGE="512@0"
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:2048@512
            single.m4s
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:2048
            single.m4s
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:2048
            single.m4s
        """.trimIndent()
        assertFalse(HlsPrefetchPlanner.isMasterPlaylist(byteRangeMedia))
        val plan = HlsPrefetchPlanner.planMediaPlaylist(
            mediaPlaylistUrl = "https://cdn.example.test/hls/audio/media.m3u8",
            playlistText = byteRangeMedia,
            targetDurationSeconds = 12.0,
            maxSegments = 3,
        )
        assertNotNull(plan.initMap)
        assertEquals("https://cdn.example.test/hls/audio/single.m4s", plan.initMap!!.uri)
        assertEquals(HlsPrefetchPlanner.ByteRangeSpec(length = 512L, offset = 0L), plan.initMap.byteRange)
        assertEquals("Cumulative 6s+6s=12s should stop at 2 segments", 2, plan.segments.size)
        assertEquals(HlsPrefetchPlanner.ByteRangeSpec(length = 2048L, offset = 512L), plan.segments[0].byteRange)
        assertEquals(HlsPrefetchPlanner.ByteRangeSpec(length = 2048L, offset = 2560L), plan.segments[1].byteRange)
    }

    @Test
    fun hlsPrewarmAndDirectSegmentDataSource_serveMasterMediaInitAndFirstSegmentsFromRamAndFallbackOnMiss() = runBlocking {
        val initBytes = ByteArray(1024) { (it % 251).toByte() }
        val seg1Bytes = ByteArray(4096) { ((it + 11) % 251).toByte() }
        val seg2Bytes = ByteArray(4096) { ((it + 29) % 251).toByte() }
        val seg3Bytes = ByteArray(4096) { ((it + 53) % 251).toByte() }

        val masterPlaylist = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g1",DEFAULT=YES,URI="audio/media.m3u8?tok=secret-media-tok"
            #EXT-X-STREAM-INF:BANDWIDTH=320000,AUDIO="g1"
            audio/fallback.m3u8
        """.trimIndent()
        val mediaPlaylist = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-TARGETDURATION:6
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:6.0,
            seg_1.m4s
            #EXTINF:6.0,
            seg_2.m4s
            #EXTINF:6.0,
            seg_3.m4s
        """.trimIndent()

        val httpRequestPaths = Collections.synchronizedList(mutableListOf<String>())
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                httpRequestPaths += path
                return when {
                    path.startsWith("/hls/master.m3u8") ->
                        MockResponse().setResponseCode(200).setHeader("Content-Type", "application/vnd.apple.mpegurl")
                            .setBody(masterPlaylist)
                    path.startsWith("/hls/audio/media.m3u8") ->
                        MockResponse().setResponseCode(200).setHeader("Content-Type", "application/vnd.apple.mpegurl")
                            .setBody(mediaPlaylist)
                    path == "/hls/audio/init.mp4" ->
                        MockResponse().setResponseCode(200).setBody(Buffer().write(initBytes))
                    path == "/hls/audio/seg_1.m4s" ->
                        MockResponse().setResponseCode(200).setBody(Buffer().write(seg1Bytes))
                    path == "/hls/audio/seg_2.m4s" ->
                        MockResponse().setResponseCode(200).setBody(Buffer().write(seg2Bytes))
                    path == "/hls/audio/seg_3.m4s" ->
                        MockResponse().setResponseCode(200).setBody(Buffer().write(seg3Bytes))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()

        try {
            val now = AtomicLong(1_000_000L)
            val prefetchCache = InMemoryAdaptivePrefetchCache(nowMs = now::get)
            val prewarmLogs = Collections.synchronizedList(mutableListOf<String>())
            val segmentLogs = Collections.synchronizedList(mutableListOf<String>())
            val client = createGuardedPluginClient()

            val prewarmer = AdaptiveNextTrackPrewarmer(
                pluginOkHttpClient = client,
                prefetchCache = prefetchCache,
                ioDispatcher = Dispatchers.IO,
                nowMs = now::get,
                diagnosticsLogger = { prewarmLogs += it },
            )

            val masterUrl = "http://127.0.0.1:${server.port}/hls/master.m3u8?token=top-secret-url-token"
            val request = PlaybackStreamRequest(
                serverId = pluginServerId,
                songId = "hls-track-1",
                qualityTier = AudioQualityTier.LOSSLESS,
            )
            val resolved = ResolvedStreamMedia(
                uri = masterUrl,
                headers = mapOf(
                    "Authorization" to "Bearer super-secret-jwt",
                    "Cookie" to "session=secret-cookie-value",
                    "User-Agent" to "WeiloX-Test",
                ),
                streamFormat = StreamMediaFormat.HLS,
                cachePolicy = StreamCachePolicy.NO_STORE,
                audioByteCachePolicy = StreamCachePolicy.NO_STORE,
                drm = PluginDrmConfig(scheme = PluginDrmScheme.WIDEVINE, licenseUrl = "http://127.0.0.1:${server.port}/lic"),
            )

            val result = prewarmer.prewarm(request, resolved)
            assertEquals(StreamMediaFormat.HLS, result.format)
            assertEquals("Expected master + media + init + seg1 + seg2 = 5 cached items", 5, result.cachedItemCount)
            assertTrue(result.cachedBytes > (initBytes.size + seg1Bytes.size + seg2Bytes.size).toLong())
            assertEquals(5, httpRequestPaths.size)
            assertTrue(prefetchCache.hasEntriesFor(pluginServerId, "hls-track-1", AudioQualityTier.LOSSLESS))

            // Now read master, media, init, seg1 (full + sub-range!), seg2 via PluginDirectSegmentDataSource:
            // ZERO extra HTTP requests!
            val baseOkHttpFactory = OkHttpDataSource.Factory(Call.Factory { client.newCall(it) })
            fun openDataSource() = PluginDirectSegmentDataSource(
                delegate = baseOkHttpFactory.createDataSource(),
                serverId = pluginServerId,
                manifestOrigin = "http://127.0.0.1:${server.port}",
                resolvedHeaders = resolved.headers,
                streamFormat = StreamMediaFormat.HLS,
                songId = "hls-track-1",
                qualityTier = AudioQualityTier.LOSSLESS,
                prefetchCache = prefetchCache,
                diagnosticsLogger = { segmentLogs += it },
            )

            val requestsBeforeReads = httpRequestPaths.size
            assertEquals(masterPlaylist, String(readAll(openDataSource(), DataSpec(TestStringUri(masterUrl))), Charsets.UTF_8))
            val mediaUrl = "http://127.0.0.1:${server.port}/hls/audio/media.m3u8?tok=secret-media-tok"
            assertEquals(mediaPlaylist, String(readAll(openDataSource(), DataSpec(TestStringUri(mediaUrl))), Charsets.UTF_8))
            val initUrl = "http://127.0.0.1:${server.port}/hls/audio/init.mp4"
            assertArrayEquals(initBytes, readAll(openDataSource(), DataSpec(TestStringUri(initUrl))))

            val seg1Url = "http://127.0.0.1:${server.port}/hls/audio/seg_1.m4s"
            val dsHit = openDataSource()
            val subRangeSpec = DataSpec.Builder()
                .setUri(TestStringUri(seg1Url))
                .setPosition(128L)
                .setLength(512L)
                .build()
            val openedLen = dsHit.open(subRangeSpec)
            assertEquals(512L, openedLen)
            assertTrue("RAM prefetch hit must return empty responseHeaders", dsHit.responseHeaders.isEmpty())
            assertEquals(seg1Url, dsHit.uri?.toString())
            val sliceOut = ByteArray(512)
            var offset = 0
            while (offset < sliceOut.size) {
                val n = dsHit.read(sliceOut, offset, sliceOut.size - offset)
                assertTrue(n > 0)
                offset += n
            }
            assertEquals(C.RESULT_END_OF_INPUT, dsHit.read(ByteArray(16), 0, 16))
            dsHit.close()
            assertArrayEquals(seg1Bytes.copyOfRange(128, 640), sliceOut)

            val seg2Url = "http://127.0.0.1:${server.port}/hls/audio/seg_2.m4s"
            assertArrayEquals(seg2Bytes, readAll(openDataSource(), DataSpec(TestStringUri(seg2Url))))
            assertEquals("RAM hits must make ZERO extra HTTP requests", requestsBeforeReads, httpRequestPaths.size)

            // Segment 3 is NOT pre-warmed -> must fall back to MockWebServer HTTP cleanly!
            val seg3Url = "http://127.0.0.1:${server.port}/hls/audio/seg_3.m4s"
            assertArrayEquals(seg3Bytes, readAll(openDataSource(), DataSpec(TestStringUri(seg3Url))))
            assertEquals("Cache miss on seg_3 must issue exactly 1 HTTP request", requestsBeforeReads + 1, httpRequestPaths.size)

            // Verify diagnostics logs are strictly redacted (ZERO URLs, queries, headers, tokens, or hosts!)
            val allLogs = (prewarmLogs + segmentLogs).joinToString("\n")
            assertTrue(prewarmLogs.single().startsWith("prewarm_done format=hls items=5 bytes="))
            assertTrue(segmentLogs.any { it == "prefetch_hit bytes=512" })
            for (secret in listOf(
                "127.0.0.1",
                "master.m3u8",
                "media.m3u8",
                "top-secret-url-token",
                "secret-media-tok",
                "super-secret-jwt",
                "secret-cookie-value",
                "http://",
            )) {
                assertFalse("Log leaked sensitive value '$secret': $allLogs", allLogs.contains(secret))
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun hlsByteRangeSingleFile_prewarmsInitAndMultipleSlicesUnderSameUrlAndServesFromRam() = runBlocking {
        val singleFile = ByteArray(6_000) { (it % 199).toByte() }
        val mediaPlaylist = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-TARGETDURATION:6
            #EXT-X-MAP:URI="track.m4s",BYTERANGE="512@0"
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:1024@512
            track.m4s
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:1024
            track.m4s
        """.trimIndent()

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path == "/media.m3u8") {
                    return MockResponse().setResponseCode(200).setBody(mediaPlaylist)
                }
                if (path == "/track.m4s") {
                    val rangeHeader = request.getHeader("Range") ?: return MockResponse().setResponseCode(200)
                        .setBody(Buffer().write(singleFile))
                    val match = Regex("bytes=(\\d+)-(\\d+)").matchEntire(rangeHeader)
                        ?: return MockResponse().setResponseCode(416)
                    val start = match.groupValues[1].toInt()
                    val endInclusive = match.groupValues[2].toInt()
                    val slice = singleFile.copyOfRange(start, endInclusive + 1)
                    return MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Range", "bytes $start-$endInclusive/${singleFile.size}")
                        .setBody(Buffer().write(slice))
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val prefetchCache = InMemoryAdaptivePrefetchCache()
            val client = createGuardedPluginClient()
            val prewarmer = AdaptiveNextTrackPrewarmer(
                pluginOkHttpClient = client,
                prefetchCache = prefetchCache,
                ioDispatcher = Dispatchers.IO,
            )
            val request = PlaybackStreamRequest(pluginServerId, "byterange-song", qualityTier = AudioQualityTier.HIGH)
            val resolved = ResolvedStreamMedia(
                uri = "http://127.0.0.1:${server.port}/media.m3u8",
                streamFormat = StreamMediaFormat.HLS,
            )
            val result = prewarmer.prewarm(request, resolved)
            assertEquals("Expected media + init + seg1 + seg2 = 4 entries", 4, result.cachedItemCount)

            val trackUrl = "http://127.0.0.1:${server.port}/track.m4s"
            val requestsAfterPrewarm = server.requestCount

            val ds = PluginDirectSegmentDataSource(
                delegate = OkHttpDataSource.Factory(Call.Factory { client.newCall(it) }).createDataSource(),
                serverId = pluginServerId,
                manifestOrigin = "http://127.0.0.1:${server.port}",
                resolvedHeaders = emptyMap(),
                streamFormat = StreamMediaFormat.HLS,
                songId = "byterange-song",
                qualityTier = AudioQualityTier.HIGH,
                prefetchCache = prefetchCache,
            )

            assertArrayEquals(
                singleFile.copyOfRange(0, 512),
                readAll(ds, DataSpec.Builder().setUri(TestStringUri(trackUrl)).setPosition(0L).setLength(512L).build()),
            )
            assertArrayEquals(
                singleFile.copyOfRange(512, 1536),
                readAll(ds, DataSpec.Builder().setUri(TestStringUri(trackUrl)).setPosition(512L).setLength(1024L).build()),
            )
            assertArrayEquals(
                singleFile.copyOfRange(1536, 2560),
                readAll(ds, DataSpec.Builder().setUri(TestStringUri(trackUrl)).setPosition(1536L).setLength(1024L).build()),
            )
            assertEquals("All 3 byte-range slices must be served from RAM", requestsAfterPrewarm, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun dashPrewarm_cachesMpdManifestInMemoryAndServesFromRamWithZeroExtraHttp() = runBlocking {
        val mpdBody = """<?xml version="1.0"?><MPD type="static"><Period><AdaptationSet mimeType="audio/mp4"/></Period></MPD>"""
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/dash+xml").setBody(mpdBody))
        server.start()
        try {
            val prefetchCache = InMemoryAdaptivePrefetchCache()
            val client = createGuardedPluginClient()
            val prewarmer = AdaptiveNextTrackPrewarmer(
                pluginOkHttpClient = client,
                prefetchCache = prefetchCache,
                ioDispatcher = Dispatchers.IO,
            )
            val mpdUrl = "http://127.0.0.1:${server.port}/stream.mpd"
            val req = PlaybackStreamRequest(pluginServerId, "dash-song", qualityTier = AudioQualityTier.LOSSLESS)
            val resolved = ResolvedStreamMedia(
                uri = mpdUrl,
                streamFormat = StreamMediaFormat.DASH,
                drm = PluginDrmConfig(scheme = PluginDrmScheme.CLEARKEY),
            )
            val result = prewarmer.prewarm(req, resolved)
            assertEquals(StreamMediaFormat.DASH, result.format)
            assertEquals(1, result.cachedItemCount)
            assertEquals(1, server.requestCount)

            val ds = PluginDirectSegmentDataSource(
                delegate = OkHttpDataSource.Factory(Call.Factory { client.newCall(it) }).createDataSource(),
                serverId = pluginServerId,
                manifestOrigin = "http://127.0.0.1:${server.port}",
                resolvedHeaders = emptyMap(),
                streamFormat = StreamMediaFormat.DASH,
                songId = "dash-song",
                qualityTier = AudioQualityTier.LOSSLESS,
                prefetchCache = prefetchCache,
            )
            assertEquals(mpdBody, String(readAll(ds, DataSpec(TestStringUri(mpdUrl))), Charsets.UTF_8))
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun prefetchCache_enforcesSingleTrackEvictionFourMiBBudgetExpiryAndInvalidation() {
        val now = AtomicLong(10_000L)
        val cache = InMemoryAdaptivePrefetchCache(
            nowMs = now::get,
            maxTotalBytes = InMemoryAdaptivePrefetchCache.DEFAULT_MAX_TOTAL_BYTES,
            maxTtlMs = 180_000L,
        )
        val trackA = InMemoryAdaptivePrefetchCache.TrackKey(pluginServerId, "song-A", AudioQualityTier.HIGH)
        val trackB = InMemoryAdaptivePrefetchCache.TrackKey(pluginServerId, "song-B", AudioQualityTier.HIGH)

        // 1. Hard 4 MiB cap
        val twoMiB = ByteArray(2 * 1024 * 1024) { 1 }
        val oneByteOverTwoMiB = ByteArray(2 * 1024 * 1024 + 1) { 2 }
        assertTrue(
            cache.put(
                trackA,
                "https://cdn.example.test/seg1.m4s",
                InMemoryAdaptivePrefetchCache.CachedSegmentEntry(bytes = twoMiB, expiresAtMs = now.get() + 600_000L),
            ),
        )
        assertFalse(
            "Entry exceeding remaining 4 MiB budget must be rejected",
            cache.put(
                trackA,
                "https://cdn.example.test/seg2.m4s",
                InMemoryAdaptivePrefetchCache.CachedSegmentEntry(bytes = oneByteOverTwoMiB, expiresAtMs = now.get() + 600_000L),
            ),
        )
        assertEquals(2L * 1024L * 1024L, cache.currentTotalBytes())

        // 2. Single-track eviction when next track changes
        val smallB = ByteArray(1024) { 7 }
        assertTrue(
            cache.put(
                trackB,
                "https://cdn.example.test/b_seg1.m4s",
                InMemoryAdaptivePrefetchCache.CachedSegmentEntry(bytes = smallB, expiresAtMs = now.get() + 600_000L),
            ),
        )
        assertFalse(cache.hasEntriesFor(pluginServerId, "song-A", AudioQualityTier.HIGH))
        assertNull(cache.read(pluginServerId, "song-A", "https://cdn.example.test/seg1.m4s"))
        assertTrue(cache.hasEntriesFor(pluginServerId, "song-B", AudioQualityTier.HIGH))
        assertEquals(1024L, cache.currentTotalBytes())

        // 3. Entry expiry capped at 180s even if caller supplied +600s
        now.addAndGet(179_000L)
        assertNotNull(cache.read(pluginServerId, "song-B", "https://cdn.example.test/b_seg1.m4s"))
        now.addAndGet(1_000L)
        assertNull("Entry must expire at 180s ceiling", cache.read(pluginServerId, "song-B", "https://cdn.example.test/b_seg1.m4s"))
        assertEquals(0L, cache.currentTotalBytes())

        // 4. invalidateServer / clear
        assertTrue(
            cache.put(
                trackB,
                "https://cdn.example.test/b_seg2.m4s",
                InMemoryAdaptivePrefetchCache.CachedSegmentEntry(bytes = smallB, expiresAtMs = now.get() + 60_000L),
            ),
        )
        cache.invalidateServer(otherPluginServerId)
        assertTrue(cache.hasEntriesFor(pluginServerId, "song-B", AudioQualityTier.HIGH))
        cache.invalidateServer(pluginServerId)
        assertFalse(cache.hasEntriesFor(pluginServerId, "song-B", AudioQualityTier.HIGH))
        assertEquals(0L, cache.currentTotalBytes())

        assertTrue(
            cache.put(
                trackA,
                "https://cdn.example.test/a_seg.m4s",
                InMemoryAdaptivePrefetchCache.CachedSegmentEntry(bytes = smallB, expiresAtMs = now.get() + 60_000L),
            ),
        )
        cache.clear()
        assertEquals(0L, cache.currentTotalBytes())
        assertEquals(0, cache.entryCount())
    }

    @Test
    fun prewarmer_stripsSensitiveHeadersOnCrossOriginSegmentAndStripsInternalHeaderOnWire() = runBlocking {
        val originA = MockWebServer()
        val originB = MockWebServer()
        originA.start()
        originB.start()
        try {
            val crossOriginSegUrl = "http://127.0.0.1:${originB.port}/cdn/seg1.m4s"
            val mediaPlaylist = """
                #EXTM3U
                #EXT-X-VERSION:7
                #EXT-X-TARGETDURATION:6
                #EXTINF:6.0,
                $crossOriginSegUrl
            """.trimIndent()
            originA.enqueue(MockResponse().setResponseCode(200).setBody(mediaPlaylist))
            originB.enqueue(MockResponse().setResponseCode(200).setBody("segment-bytes"))

            val prefetchCache = InMemoryAdaptivePrefetchCache()
            val client = createGuardedPluginClient()
            val prewarmer = AdaptiveNextTrackPrewarmer(
                pluginOkHttpClient = client,
                prefetchCache = prefetchCache,
                ioDispatcher = Dispatchers.IO,
            )
            val request = PlaybackStreamRequest(pluginServerId, "cross-origin-song", qualityTier = AudioQualityTier.HIGH)
            val resolved = ResolvedStreamMedia(
                uri = "http://127.0.0.1:${originA.port}/media.m3u8",
                headers = mapOf(
                    "Cookie" to "sid=secret-cookie",
                    "Authorization" to "Bearer secret-auth",
                    "Proxy-Authorization" to "Basic secret-proxy",
                    "Referer" to "https://player.example.test/",
                    "User-Agent" to "WeiloX-CleanRoom",
                ),
                streamFormat = StreamMediaFormat.HLS,
            )

            val result = prewarmer.prewarm(request, resolved)
            assertEquals(2, result.cachedItemCount)

            val sameOriginReq = originA.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("sid=secret-cookie", sameOriginReq.getHeader("Cookie"))
            assertEquals("Bearer secret-auth", sameOriginReq.getHeader("Authorization"))
            assertEquals("Basic secret-proxy", sameOriginReq.getHeader("Proxy-Authorization"))
            assertEquals("https://player.example.test/", sameOriginReq.getHeader("Referer"))
            assertNull(
                "Internal server ID header must be stripped before wire transmission",
                sameOriginReq.getHeader(INTERNAL_PLUGIN_SERVER_ID_HEADER),
            )

            val crossOriginReq = originB.takeRequest(2, TimeUnit.SECONDS)!!
            assertNull("Cookie must be stripped on cross-origin segment fetch", crossOriginReq.getHeader("Cookie"))
            assertNull("Authorization must be stripped on cross-origin segment fetch", crossOriginReq.getHeader("Authorization"))
            assertNull("Proxy-Authorization must be stripped on cross-origin segment fetch", crossOriginReq.getHeader("Proxy-Authorization"))
            assertEquals("https://player.example.test/", crossOriginReq.getHeader("Referer"))
            assertEquals("WeiloX-CleanRoom", crossOriginReq.getHeader("User-Agent"))
            assertNull(crossOriginReq.getHeader(INTERNAL_PLUGIN_SERVER_ID_HEADER))
        } finally {
            originA.shutdown()
            originB.shutdown()
        }
    }

    @Test
    fun prewarmer_abortsImmediatelyOnCancelHandleAndClearsPartialEntries() = runBlocking {
        val seg1Arrived = CountDownLatch(1)
        val server = MockWebServer()
        val mediaPlaylist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            hanging_seg.m4s
        """.trimIndent()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (request.path == "/media.m3u8") {
                    MockResponse().setResponseCode(200).setBody(mediaPlaylist)
                } else {
                    seg1Arrived.countDown()
                    MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                }
            }
        }
        server.start()
        try {
            val prefetchCache = InMemoryAdaptivePrefetchCache()
            val client = createGuardedPluginClient()
            val prewarmer = AdaptiveNextTrackPrewarmer(
                pluginOkHttpClient = client,
                prefetchCache = prefetchCache,
                ioDispatcher = Dispatchers.IO,
            )
            val cancelHandleRef = AtomicReference<(() -> Unit)?>(null)
            val request = PlaybackStreamRequest(pluginServerId, "cancel-song", qualityTier = AudioQualityTier.HIGH)
            val resolved = ResolvedStreamMedia(
                uri = "http://127.0.0.1:${server.port}/media.m3u8",
                streamFormat = StreamMediaFormat.HLS,
            )

            val startedMs = System.nanoTime() / 1_000_000L
            val job = async(Dispatchers.IO) {
                prewarmer.prewarm(
                    request = request,
                    resolved = resolved,
                    onCancelHandle = { cancelHandleRef.set(it) },
                )
            }
            assertTrue("Expected segment request to reach server", seg1Arrived.await(3, TimeUnit.SECONDS))
            val cancelAction = cancelHandleRef.get()
            assertNotNull(cancelAction)
            cancelAction!!.invoke()

            try {
                job.await()
                fail("Expected CancellationException when cancel handle invoked")
            } catch (_: CancellationException) {
                // expected
            }
            val elapsedMs = (System.nanoTime() / 1_000_000L) - startedMs
            assertTrue("Cancel must abort promptly (elapsed=${elapsedMs}ms)", elapsedMs < 3_000L)
            assertFalse(
                "Partial entries from canceled prewarm must be cleared immediately",
                prefetchCache.hasEntriesFor(pluginServerId, "cancel-song", AudioQualityTier.HIGH),
            )
            assertEquals(0L, prefetchCache.currentTotalBytes())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun streamResolvingFactory_retainsPrewarmedAdaptiveStreamUpTo180sAndClearsBothCachesOnInvalidation() = runBlocking {
        val now = AtomicLong(100_000L)
        val resolveCalls = AtomicInteger(0)
        val resolver = object : StreamUrlResolver {
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia {
                val n = resolveCalls.incrementAndGet()
                return ResolvedStreamMedia(
                    uri = "https://cdn.example.test/master_$n.m3u8",
                    streamFormat = StreamMediaFormat.HLS,
                    cachePolicy = StreamCachePolicy.NO_STORE,
                    audioByteCachePolicy = StreamCachePolicy.NO_STORE,
                    drm = PluginDrmConfig(scheme = PluginDrmScheme.WIDEVINE),
                )
            }
        }

        val prefetchCache = InMemoryAdaptivePrefetchCache(nowMs = now::get)
        val factory = createStreamResolvingFactory(
            resolver = resolver,
            capabilities = SourceCapabilities.DELEGATED_DRM_DEFAULT,
            nowMs = now::get,
            adaptivePrefetchCache = prefetchCache,
        )
        val req = PlaybackStreamRequest(pluginServerId, "prewarmed-drm", qualityTier = AudioQualityTier.LOSSLESS)

        val resolved = factory.resolvePluginStream(req)!!
        factory.retainPrewarmedAdaptiveStream(req, resolved)
        assertTrue(
            prefetchCache.put(
                InMemoryAdaptivePrefetchCache.TrackKey(pluginServerId, "prewarmed-drm", AudioQualityTier.LOSSLESS),
                resolved.uri,
                InMemoryAdaptivePrefetchCache.CachedSegmentEntry(
                    bytes = "#EXTM3U\n".toByteArray(),
                    expiresAtMs = now.get() + 180_000L,
                ),
            ),
        )

        // Advance 120s (well past normal 30s NO_STORE handoff, still within 180s prewarm window) -> 0ms cache hit!
        now.addAndGet(120_000L)
        val reused = factory.resolvePluginStream(req)
        assertEquals(resolved.uri, reused?.uri)
        assertEquals("Pre-warmed adaptive/DRM resolution must skip getMediaSource", 1, resolveCalls.get())

        // Auth/server invalidation clears BOTH resolution cache and in-memory prefetch cache!
        factory.invalidateCachedStreams(pluginServerId)
        assertFalse(prefetchCache.hasEntriesFor(pluginServerId, "prewarmed-drm", AudioQualityTier.LOSSLESS))
        val afterInvalidation = factory.resolvePluginStream(req)
        assertEquals("https://cdn.example.test/master_2.m3u8", afterInvalidation?.uri)
        assertEquals(2, resolveCalls.get())

        factory.close()
    }

    @Test
    fun nextTrackPreloader_prewarmsDrmHlsInMemoryWithZeroSimpleCacheWritesAndPreservesProgressiveSimpleCache() = runTest {
        val server = MockWebServer()
        val mediaPlaylist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:6.0,
            seg1.m4s
            #EXTINF:6.0,
            seg2.m4s
        """.trimIndent()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/drm/media.m3u8" -> MockResponse().setResponseCode(200).setBody(mediaPlaylist)
                "/drm/init.mp4" -> MockResponse().setResponseCode(200).setBody("init-bytes")
                "/drm/seg1.m4s" -> MockResponse().setResponseCode(200).setBody("seg1-bytes")
                "/drm/seg2.m4s" -> MockResponse().setResponseCode(200).setBody("seg2-bytes")
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()

        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val simpleCache = RecordingSimpleCache()
        val diskExecutorCalls = mutableListOf<PlaybackStreamRequest>()
        val prefetchCache = InMemoryAdaptivePrefetchCache()
        val client = createGuardedPluginClient()
        val prewarmer = AdaptiveNextTrackPrewarmer(
            pluginOkHttpClient = client,
            prefetchCache = prefetchCache,
            ioDispatcher = Dispatchers.IO,
        )

        var currentCapabilities = SourceCapabilities.DELEGATED_DRM_DEFAULT
        var diskCacheEnabled = false
        val retainedStreams = mutableListOf<Pair<PlaybackStreamRequest, ResolvedStreamMedia>>()
        val resolvedBySongId = mutableMapOf<String, ResolvedStreamMedia>(
            "drm-hls-next" to ResolvedStreamMedia(
                uri = "http://127.0.0.1:${server.port}/drm/media.m3u8",
                streamFormat = StreamMediaFormat.HLS,
                cachePolicy = StreamCachePolicy.NO_STORE,
                audioByteCachePolicy = StreamCachePolicy.NO_STORE,
                drm = PluginDrmConfig(scheme = PluginDrmScheme.WIDEVINE),
                allowPreload = false,
            ),
            "preview-hls" to ResolvedStreamMedia(
                uri = "http://127.0.0.1:${server.port}/drm/media.m3u8",
                streamFormat = StreamMediaFormat.HLS,
                isPreview = true,
            ),
            "prog-plugin-next" to ResolvedStreamMedia(
                uri = "https://cdn.example.test/prog.flac",
                streamFormat = StreamMediaFormat.PROGRESSIVE,
                cachePolicy = StreamCachePolicy.NO_STORE,
                audioByteCachePolicy = StreamCachePolicy.ALLOW,
                allowPreload = true,
            ),
        )

        val preloader = NextTrackStreamPreloader(
            cache = simpleCache,
            executor = { req, _, _ -> diskExecutorCalls += req },
            offlineFileLookup = { _, _ -> null },
            isStreamCacheEnabled = { diskCacheEnabled },
            ioDispatcher = dispatcher,
            scope = scope,
            settleDelayMs = 1_500L,
            sourceCapabilitiesLookup = { currentCapabilities },
            pluginStreamResolver = { req -> resolvedBySongId[req.songId] },
            onAdaptiveStreamPrewarmed = { req, media -> retainedStreams += req to media },
            adaptivePrewarmer = prewarmer,
        )

        try {
            val current = pluginSong("current-track")

            // 1. Delegated DRM HLS plugin track with disk cache DISABLED -> memory-only prewarm succeeds, 0 SimpleCache writes!
            preloader.updatePlaybackContext(
                NextTrackPreloadContext(
                    isReadyAndPlaying = true,
                    currentQueueItemId = "q0",
                    currentSong = current,
                    nextQueueItemId = "q1",
                    nextSong = pluginSong("drm-hls-next"),
                    transcodeProfile = TranscodeProfile.WiFiDefault,
                    isStreamCacheEnabled = false,
                    qualityTier = AudioQualityTier.LOSSLESS,
                ),
            )
            advanceTimeBy(1_500L)
            runCurrent()
            // Pump test scheduler while Dispatchers.IO MockWebServer calls complete inside prewarmer
            val waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (prefetchCache.entryCount() < 4 && System.nanoTime() < waitDeadline) {
                runCurrent()
                Thread.sleep(10)
            }
            runCurrent()
            assertTrue(
                "Expected DRM/HLS track to be pre-warmed in RAM",
                prefetchCache.hasEntriesFor(pluginServerId, "drm-hls-next", AudioQualityTier.LOSSLESS),
            )
            assertEquals("Expected media + init + seg1 + seg2 = 4 RAM entries", 4, prefetchCache.entryCount())
            assertEquals("DRM/HLS prewarm must NEVER touch SimpleCache executor", 0, diskExecutorCalls.size)
            assertEquals("SimpleCache must have 0 write calls", 0, simpleCache.writeAttempts.get())
            assertEquals(1, retainedStreams.size)

            // 2. Preview HLS stream -> skipped completely!
            preloader.clearPrefetchCache()
            assertFalse(prefetchCache.hasEntriesFor(pluginServerId, "drm-hls-next", AudioQualityTier.LOSSLESS))
            preloader.updatePlaybackContext(
                NextTrackPreloadContext(
                    isReadyAndPlaying = true,
                    currentQueueItemId = "q0",
                    currentSong = current,
                    nextQueueItemId = "q2",
                    nextSong = pluginSong("preview-hls"),
                    transcodeProfile = TranscodeProfile.WiFiDefault,
                    isStreamCacheEnabled = false,
                    qualityTier = AudioQualityTier.HIGH,
                ),
            )
            advanceTimeBy(1_500L)
            runCurrent()
            assertEquals(0L, prefetchCache.currentTotalBytes())
            assertEquals(0, diskExecutorCalls.size)

            // 3. Progressive non-DRM plugin track with supportsStreamCache=true -> preserves SimpleCache preload!
            currentCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsPreload = true,
                supportsStreamCache = true,
            )
            diskCacheEnabled = true
            preloader.updatePlaybackContext(
                NextTrackPreloadContext(
                    isReadyAndPlaying = true,
                    currentQueueItemId = "q0",
                    currentSong = current,
                    nextQueueItemId = "q3",
                    nextSong = pluginSong("prog-plugin-next"),
                    transcodeProfile = TranscodeProfile.WiFiDefault,
                    isStreamCacheEnabled = true,
                    qualityTier = AudioQualityTier.LOSSLESS,
                ),
            )
            advanceTimeBy(1_500L)
            runCurrent()
            assertEquals("Progressive non-DRM plugin track must still use SimpleCache executor", 1, diskExecutorCalls.size)
            assertEquals("prog-plugin-next", diskExecutorCalls.single().songId)
            assertEquals(0L, prefetchCache.currentTotalBytes())
        } finally {
            preloader.close()
            scope.cancel()
            server.shutdown()
        }
    }

    // --- Helpers ---

    private fun pluginSong(id: String): Song = Song(
        id = id,
        serverId = pluginServerId,
        title = "Title $id",
        displayArtist = "Artist",
        bitRateKbps = 320,
        suffix = "m4a",
        sizeBytes = 6_000_000L,
        durationMs = 210_000L,
    )

    private fun createGuardedPluginClient(): OkHttpClient {
        val guard = object : PluginOutboundUrlGuard {
            override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
                PluginNetworkPolicy(allowedHosts = listOf("127.0.0.1"), allowPrivateNetwork = true)
        }
        return PluginOkHttpClientFactory.create(
            appVersionName = "2.0.40",
            outboundUrlGuard = guard,
        )
    }

    private fun readAll(dataSource: PluginDirectSegmentDataSource, spec: DataSpec): ByteArray {
        dataSource.open(spec)
        return try {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (true) {
                val n = dataSource.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                if (n > 0) out.write(buf, 0, n)
            }
            out.toByteArray()
        } finally {
            dataSource.close()
        }
    }

    private fun createStreamResolvingFactory(
        resolver: StreamUrlResolver,
        capabilities: SourceCapabilities,
        nowMs: () -> Long,
        adaptivePrefetchCache: InMemoryAdaptivePrefetchCache,
    ): StreamResolvingDataSourceFactory {
        val emptyRepo = object : ServerRepository {
            override val servers: StateFlow<ImmutableList<com.amplayer.navidrome.core.model.ServerConfig>> =
                MutableStateFlow(persistentListOf())
            override val activeServer: StateFlow<com.amplayer.navidrome.core.model.ServerConfig?> =
                MutableStateFlow(null)
            override suspend fun saveLocalFolderServer(
                name: String,
                folderUri: String,
                existingId: ServerId?,
            ) = error("unused")
            override suspend fun setActiveServer(serverId: ServerId) = Unit
            override suspend fun deleteServer(serverId: ServerId) = Unit
            override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
            override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
        }
        val emptyUrlProvider = object : CoverArtUrlProvider {
            override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
            override suspend fun buildStreamUrl(
                serverId: ServerId,
                songId: String,
                transcodeProfile: TranscodeProfile,
                timeOffsetSec: Int?,
                estimateContentLength: Boolean,
            ): String? = null
        }
        val subsonic = SubsonicResolvingDataSourceFactory(
            okHttpClient = OkHttpClient(),
            coverArtUrlProvider = emptyUrlProvider,
            serverRepository = emptyRepo,
        )
        return StreamResolvingDataSourceFactory(
            subsonicFactory = subsonic,
            pluginUpstreamFactory = androidx.media3.datasource.DataSource.Factory { error("unused") },
            streamUrlResolver = resolver,
            sourceCapabilitiesLookup = { capabilities },
            nowMs = nowMs,
            uriParser = ::TestStringUri,
            adaptivePrefetchCache = adaptivePrefetchCache,
        )
    }

    private class RecordingSimpleCache : Cache {
        val writeAttempts = AtomicInteger(0)

        override fun getUid(): Long = 1L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = TreeSet()
        override fun getKeys(): MutableSet<String> = mutableSetOf()
        override fun getCacheSpace(): Long = 0L
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan {
            writeAttempts.incrementAndGet()
            throw AssertionError("SimpleCache.startReadWrite must not be called for adaptive/DRM prewarm")
        }
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? {
            writeAttempts.incrementAndGet()
            return null
        }
        override fun startFile(key: String, position: Long, length: Long): File {
            writeAttempts.incrementAndGet()
            throw AssertionError("SimpleCache.startFile must not be called for adaptive/DRM prewarm")
        }
        override fun commitFile(file: File, length: Long) {
            writeAttempts.incrementAndGet()
        }
        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
        override fun removeResource(key: String) = Unit
        override fun removeSpan(span: CacheSpan) = Unit
        override fun isCached(key: String, position: Long, length: Long): Boolean = false
        override fun getCachedLength(key: String, position: Long, length: Long): Long = -length
        override fun getCachedBytes(key: String, position: Long, length: Long): Long = 0L
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) {
            writeAttempts.incrementAndGet()
        }
        override fun getContentMetadata(key: String): ContentMetadata = DefaultContentMetadata.EMPTY
    }
}
