package com.amplayer.navidrome.core.playback.cache

import android.net.TestStringUri
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.download.UnifiedAudioDataSourceFactory
import com.amplayer.navidrome.core.playback.stream.PluginAdaptiveMediaSource
import com.amplayer.navidrome.core.playback.stream.SubsonicMediaSourceFactory
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamUrlResolver
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.ServerRepository
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@UnstableApi
class ChunkedRangeAndCompleteCacheBypassTest {

    private lateinit var server: MockWebServer
    private lateinit var okHttpClient: OkHttpClient
    private val pluginServerId = ServerId.forPlugin("chunk_bypass_plugin")

    @Before
    fun setUp() {
        server = MockWebServer()
        okHttpClient = OkHttpClient()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    // --- P0.2: ChunkedRangeDataSource ---

    @Test
    fun chunkedRangeDataSourceSplitsProgressiveStreamIntoBoundedRangesSupportsSeekAndSingleTransferLifecycle() {
        val totalBytes = 2_621_440 // 2.5 MiB
        val payload = ByteArray(totalBytes) { i -> ((i * 31 + 7) and 0xFF).toByte() }
        val recordedRanges = Collections.synchronizedList(mutableListOf<String?>())

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val rangeHeader = request.getHeader("Range")
                recordedRanges.add(rangeHeader)
                return serveRangeResponse(payload, rangeHeader)
            }
        }
        server.start()

        val baseFactory = OkHttpDataSource.Factory(Call.Factory { okHttpClient.newCall(it) })
        val chunkSize = 1_048_576L // 1 MiB
        val transferStarts = AtomicInteger(0)
        val transferEnds = AtomicInteger(0)
        val transferredTotal = AtomicLong(0L)
        val listener = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                transferStarts.incrementAndGet()
            }

            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                transferredTotal.addAndGet(bytesTransferred.toLong())
            }

            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                transferEnds.incrementAndGet()
            }
        }

        val dataSource = ChunkedRangeDataSource(
            delegateFactory = baseFactory,
            chunkSizeBytes = chunkSize,
        ).apply { addTransferListener(listener) }

        val url = server.url("/audio.flac").toString()
        val openLen = dataSource.open(DataSpec(TestStringUri(url)))
        assertEquals(totalBytes.toLong(), openLen)
        val received = readAllBytes(dataSource)
        dataSource.close()

        assertArrayEquals(payload, received)
        assertEquals(
            listOf(
                "bytes=0-1048575",
                "bytes=1048576-2097151",
                "bytes=2097152-2621439",
            ),
            recordedRanges,
        )
        assertEquals(1, transferStarts.get())
        assertEquals(1, transferEnds.get())
        assertEquals(totalBytes.toLong(), transferredTotal.get())

        // Seek to arbitrary offset 1_200_000 -> reads exact tail in bounded chunks.
        recordedRanges.clear()
        val seekOffset = 1_200_000L
        val seekLen = dataSource.open(
            DataSpec.Builder()
                .setUri(TestStringUri(url))
                .setPosition(seekOffset)
                .setLength(C.LENGTH_UNSET.toLong())
                .build(),
        )
        assertEquals(totalBytes.toLong() - seekOffset, seekLen)
        val seekReceived = readAllBytes(dataSource)
        dataSource.close()
        assertArrayEquals(payload.copyOfRange(seekOffset.toInt(), totalBytes), seekReceived)
        assertEquals(
            listOf(
                "bytes=1200000-2248575",
                "bytes=2248576-2621439",
            ),
            recordedRanges,
        )
    }

    @Test
    fun chunkedRangeDataSourceFallsBackSeamlesslyOn200OkUnknownTotalAnd416() {
        val totalBytes = 600_000 // > 256 KiB chunk
        val payload = ByteArray(totalBytes) { i -> (i and 0xFF).toByte() }
        val unsupportedCalled = AtomicBoolean(false)

        // 1. Server ignores Range and returns 200 OK with full body.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(payload))
        }
        server.start()

        val baseFactory = OkHttpDataSource.Factory(Call.Factory { okHttpClient.newCall(it) })
        val chunkSize = 262_144L
        val ds200 = ChunkedRangeDataSource(
            delegateFactory = baseFactory,
            chunkSizeBytes = chunkSize,
            onChunkingUnsupported = { unsupportedCalled.set(true) },
        )
        val url = server.url("/no-range.mp3").toString()
        val len200 = ds200.open(DataSpec(TestStringUri(url)))
        assertEquals(totalBytes.toLong(), len200)
        assertArrayEquals(payload, readAllBytes(ds200))
        ds200.close()
        assertTrue(unsupportedCalled.get())

        // 2. Server returns 416 on initial synthetic Range, then 200 OK on unbounded GET.
        val reqCount416 = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (reqCount416.incrementAndGet() == 1 && request.getHeader("Range") != null) {
                    MockResponse().setResponseCode(416)
                } else {
                    MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
                }
            }
        }
        val ds416 = ChunkedRangeDataSource(delegateFactory = baseFactory, chunkSizeBytes = chunkSize)
        val len416 = ds416.open(DataSpec(TestStringUri(server.url("/reject-range.mp3").toString())))
        assertEquals(totalBytes.toLong(), len416)
        assertArrayEquals(payload, readAllBytes(ds416))
        ds416.close()

        // 3. Server returns 206 with unknown total (/*) -> falls back to unbounded GET.
        val reqCountStar = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (reqCountStar.incrementAndGet() == 1 && request.getHeader("Range") != null) {
                    MockResponse()
                        .setResponseCode(206)
                        .addHeader("Content-Range", "bytes 0-262143/*")
                        .setBody(Buffer().write(payload, 0, 262_144))
                } else {
                    MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
                }
            }
        }
        val dsStar = ChunkedRangeDataSource(delegateFactory = baseFactory, chunkSizeBytes = chunkSize)
        val lenStar = dsStar.open(DataSpec(TestStringUri(server.url("/star-range.mp3").toString())))
        assertEquals(totalBytes.toLong(), lenStar)
        assertArrayEquals(payload, readAllBytes(dsStar))
        dsStar.close()
    }

    @Test
    fun streamResolvingFactoryRespectsPreferChunkedRangeFalseCustomChunkSizeAndReResolves403ThroughChunkedWrapper() {
        val totalBytes = 700_000
        val payload = ByteArray(totalBytes) { i -> ((i * 13) and 0xFF).toByte() }
        val recordedRanges = Collections.synchronizedList(mutableListOf<String?>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/expired") {
                    return MockResponse().setResponseCode(403)
                }
                val range = request.getHeader("Range")
                recordedRanges.add(range)
                return serveRangeResponse(payload, range)
            }
        }
        server.start()

        val resolveCalls = AtomicInteger(0)
        val preferChunked = AtomicBoolean(true)
        val customChunk = AtomicLong(300_000L)
        val resolver = object : StreamUrlResolver {
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia {
                val n = resolveCalls.incrementAndGet()
                val path = if (song.id == "s_403" && n == 1) "/expired" else "/fresh"
                return ResolvedStreamMedia(
                    uri = server.url(path).toString(),
                    preferChunkedRange = preferChunked.get(),
                    chunkSizeBytes = customChunk.get(),
                    cachePolicy = StreamCachePolicy.NO_STORE,
                )
            }
        }

        val subsonicFactory = SubsonicResolvingDataSourceFactory(
            okHttpClient = okHttpClient,
            coverArtUrlProvider = object : CoverArtUrlProvider {
                override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
                override suspend fun buildStreamUrl(
                    serverId: ServerId,
                    songId: String,
                    transcodeProfile: TranscodeProfile,
                    timeOffsetSec: Int?,
                    estimateContentLength: Boolean,
                ): String? = null

                override suspend fun buildDownloadUrl(serverId: ServerId, songId: String): String? = null
            },
            serverRepository = null,
        )
        val factory = StreamResolvingDataSourceFactory(
            subsonicFactory = subsonicFactory,
            pluginUpstreamFactory = OkHttpDataSource.Factory(Call.Factory { okHttpClient.newCall(it) }),
            streamUrlResolver = resolver,
            sourceCapabilitiesLookup = { SourceCapabilities.PLUGIN_DEFAULT },
            uriParser = ::TestStringUri,
        )

        // 1. HTTP 403 triggers single re-resolve and then uses custom 300 KiB chunks.
        val req403 = PlaybackStreamRequest(
            serverId = pluginServerId,
            songId = "s_403",
            qualityTier = AudioQualityTier.LOSSLESS,
        )
        val ds = factory.createDataSource()
        val openLen = ds.open(DataSpec(TestStringUri(PlaybackStreamUri.encode(req403))))
        assertEquals(totalBytes.toLong(), openLen)
        assertArrayEquals(payload, readAllBytes(ds))
        ds.close()
        assertEquals(2, resolveCalls.get())
        assertEquals(
            listOf("bytes=0-299999", "bytes=300000-599999", "bytes=600000-699999"),
            recordedRanges,
        )

        // 2. preferChunkedRange = false sends single unbounded GET without Range header.
        recordedRanges.clear()
        preferChunked.set(false)
        val reqNoChunk = PlaybackStreamRequest(
            serverId = pluginServerId,
            songId = "s_no_chunk",
            qualityTier = AudioQualityTier.HIGH,
        )
        val ds2 = factory.createDataSource()
        ds2.open(DataSpec(TestStringUri(PlaybackStreamUri.encode(reqNoChunk))))
        assertArrayEquals(payload, readAllBytes(ds2))
        ds2.close()
        assertEquals(listOf<String?>(null), recordedRanges)
        factory.close()
    }

    // --- P1.4: Complete SimpleCache Hit Bypass in SubsonicMediaSourceFactory ---

    @Test
    fun subsonicMediaSourceFactoryBypassesPluginAdaptiveOnlyOnCompleteCacheOrOfflineNeverOnPartial15sPreload() {
        val fakeCache = FakeMetadataCache()
        val isOffline = AtomicBoolean(false)
        val resolveInvocations = AtomicInteger(0)

        val resolver = object : StreamUrlResolver {
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia {
                resolveInvocations.incrementAndGet()
                return ResolvedStreamMedia(uri = "https://cdn.example.test/resolved.flac")
            }
        }
        val subsonicFactory = SubsonicResolvingDataSourceFactory(
            okHttpClient = okHttpClient,
            coverArtUrlProvider = object : CoverArtUrlProvider {
                override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
                override suspend fun buildStreamUrl(
                    serverId: ServerId,
                    songId: String,
                    transcodeProfile: TranscodeProfile,
                    timeOffsetSec: Int?,
                    estimateContentLength: Boolean,
                ): String? = null

                override suspend fun buildDownloadUrl(serverId: ServerId, songId: String): String? = null
            },
            serverRepository = null,
        )
        val streamResolvingFactory = StreamResolvingDataSourceFactory(
            subsonicFactory = subsonicFactory,
            pluginUpstreamFactory = OkHttpDataSource.Factory(Call.Factory { okHttpClient.newCall(it) }),
            streamUrlResolver = resolver,
            sourceCapabilitiesLookup = { SourceCapabilities.PLUGIN_DEFAULT.copy(supportsStreamCache = true) },
            uriParser = ::TestStringUri,
        )
        val unifiedFactory = UnifiedAudioDataSourceFactory(
            simpleCache = fakeCache,
            remoteUpstreamFactory = streamResolvingFactory,
            offlineFileLookup = { _, _ -> null },
            isOfflineMode = isOffline::get,
            isStreamCacheEnabled = { true },
            shouldBypassStreamCache = streamResolvingFactory::shouldBypassStreamCache,
        )
        val mediaSourceFactory = SubsonicMediaSourceFactory(
            unifiedDataSourceFactory = unifiedFactory,
            streamResolvingFactory = streamResolvingFactory,
            pluginOkHttpClient = okHttpClient,
        )

        val request = PlaybackStreamRequest(
            serverId = pluginServerId,
            songId = "song_cache_1",
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = AudioQualityTier.LOSSLESS,
        )
        val streamUri = PlaybackStreamUri.encode(request)
        val cacheKey = request.cacheKey
        val mediaItem = MediaItem.Builder()
            .setMediaId("q1")
            .setUri(TestStringUri(streamUri))
            .build()

        // 1. Uncached -> MUST route to PluginAdaptiveMediaSource.
        assertFalse(UnifiedAudioDataSourceFactory.isCompletelyCachedByKey(fakeCache, cacheKey))
        assertTrue(mediaSourceFactory.createMediaSource(mediaItem) is PluginAdaptiveMediaSource)

        // 2. Partial 15s preload (e.g. 2 MiB cached out of 10 MiB) -> MUST STILL route to PluginAdaptiveMediaSource!
        fakeCache.putEntry(cacheKey, contentLength = 10_000_000L, cachedPrefixBytes = 2_000_000L)
        assertFalse(UnifiedAudioDataSourceFactory.isCompletelyCachedByKey(fakeCache, cacheKey))
        assertTrue(
            "Partial 15s preload must NOT bypass PluginAdaptiveMediaSource",
            mediaSourceFactory.createMediaSource(mediaItem) is PluginAdaptiveMediaSource,
        )

        // 3. Unknown contentLength (C.LENGTH_UNSET) with cached bytes -> MUST STILL route to PluginAdaptiveMediaSource!
        fakeCache.putEntry(cacheKey, contentLength = C.LENGTH_UNSET.toLong(), cachedPrefixBytes = 5_000_000L)
        assertFalse(UnifiedAudioDataSourceFactory.isCompletelyCachedByKey(fakeCache, cacheKey))
        assertTrue(mediaSourceFactory.createMediaSource(mediaItem) is PluginAdaptiveMediaSource)

        // 4. Complete SimpleCache hit (cachedPrefixBytes == contentLength > 0) -> BYPASSES PluginAdaptiveMediaSource!
        fakeCache.putEntry(cacheKey, contentLength = 10_000_000L, cachedPrefixBytes = 10_000_000L)
        assertTrue(UnifiedAudioDataSourceFactory.isCompletelyCachedByKey(fakeCache, cacheKey))
        val completeSource = mediaSourceFactory.createMediaSource(mediaItem)
        assertFalse(
            "Complete SimpleCache hit must bypass PluginAdaptiveMediaSource",
            completeSource is PluginAdaptiveMediaSource,
        )
        assertEquals(cacheKey, completeSource.mediaItem.localConfiguration?.customCacheKey)

        // 5. Offline mode (even with partial or 0 cache) -> BYPASSES PluginAdaptiveMediaSource (0 QuickJS/network calls)!
        fakeCache.putEntry(cacheKey, contentLength = 10_000_000L, cachedPrefixBytes = 512_000L)
        isOffline.set(true)
        val offlineSource = mediaSourceFactory.createMediaSource(mediaItem)
        assertFalse(
            "Offline mode must bypass PluginAdaptiveMediaSource",
            offlineSource is PluginAdaptiveMediaSource,
        )
        assertEquals(0, resolveInvocations.get())
        streamResolvingFactory.close()
    }

    private fun serveRangeResponse(payload: ByteArray, rangeHeader: String?): MockResponse {
        if (rangeHeader == null || !rangeHeader.startsWith("bytes=")) {
            return MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(payload))
        }
        val spec = rangeHeader.removePrefix("bytes=").split("-")
        val start = spec[0].toInt()
        val end = spec.getOrNull(1)?.takeIf { it.isNotEmpty() }?.toInt()?.coerceAtMost(payload.lastIndex)
            ?: payload.lastIndex
        val length = (end - start + 1).coerceAtLeast(0)
        return MockResponse()
            .setResponseCode(206)
            .addHeader("Content-Range", "bytes $start-$end/${payload.size}")
            .setBody(Buffer().write(payload, start, length))
    }

    private fun readAllBytes(ds: DataSource): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16_384)
        while (true) {
            val n = ds.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            if (n > 0) out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private class FakeMetadataCache : Cache {
        private data class Entry(val contentLength: Long, val cachedPrefixBytes: Long)

        private val entries = ConcurrentHashMap<String, Entry>()

        fun putEntry(key: String, contentLength: Long, cachedPrefixBytes: Long) {
            entries[key] = Entry(contentLength = contentLength, cachedPrefixBytes = cachedPrefixBytes)
        }

        override fun getContentMetadata(key: String): ContentMetadata {
            val len = entries[key]?.contentLength ?: C.LENGTH_UNSET.toLong()
            if (len == C.LENGTH_UNSET.toLong()) return DefaultContentMetadata.EMPTY
            return DefaultContentMetadata.EMPTY.copyWithMutationsApplied(
                ContentMetadataMutations().apply {
                    ContentMetadataMutations.setContentLength(this, len)
                },
            )
        }

        override fun getCachedLength(key: String, position: Long, length: Long): Long {
            val entry = entries[key] ?: return 0L
            if (position >= entry.cachedPrefixBytes) return 0L
            return minOf(length, entry.cachedPrefixBytes - position).coerceAtLeast(0L)
        }

        override fun getCachedBytes(key: String, position: Long, length: Long): Long =
            getCachedLength(key, position, length)

        override fun getUid(): Long = 1L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = TreeSet()
        override fun getKeys(): MutableSet<String> = entries.keys.toMutableSet()
        override fun getCacheSpace(): Long = 0L
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan = error("unused")
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = null
        override fun startFile(key: String, position: Long, length: Long): File = error("unused")
        override fun commitFile(file: File, length: Long) = Unit
        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
        override fun removeResource(key: String) { entries.remove(key) }
        override fun removeSpan(span: CacheSpan) = Unit
        override fun isCached(key: String, position: Long, length: Long): Boolean =
            getCachedLength(key, position, length) >= length
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) = Unit
    }
}
