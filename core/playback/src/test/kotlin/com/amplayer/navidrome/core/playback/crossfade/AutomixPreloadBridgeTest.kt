package com.amplayer.navidrome.core.playback.crossfade

import androidx.media3.common.C
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.cache.InMemoryAdaptivePrefetchCache
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import com.amplayer.navidrome.core.playback.cache.ResolvedPluginStreamTelemetry
import com.amplayer.navidrome.core.playback.dsp.AutomixOutroStatsTap
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginDrmConfig
import com.amplayer.navidrome.core.source.PluginDrmScheme
import com.amplayer.navidrome.core.source.PluginSabrAudioFormat
import com.amplayer.navidrome.core.source.PluginSabrClientInfo
import com.amplayer.navidrome.core.source.PluginSabrConfig
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.StreamMediaFormat
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.NavigableSet
import java.util.TreeSet
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class AutomixPreloadBridgeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val subsonicServer = ServerId("srv-navidrome")
    private val localServer = ServerId("local:folder1")
    private val pluginServer = ServerId.forPlugin("cloud_plugin")

    private fun song(
        id: String,
        serverId: ServerId = subsonicServer,
        path: String? = null,
        durationMs: Long = 200_000L,
    ) = Song(
        id = id,
        serverId = serverId,
        title = "Song $id",
        displayArtist = "Artist",
        durationMs = durationMs,
        path = path,
    )

    @Test
    fun resolvesLocalFileCueOffsetAndOfflineDownloadWithoutNetwork() {
        val audioFile = tempFolder.newFile("track.flac").apply { writeBytes(ByteArray(1024) { 1 }) }
        val localTrack = song("l1", serverId = localServer, path = audioFile.absolutePath)
        val localResult = AutomixPreloadSourceBridge.resolveNextTrackIntroSource(
            song = localTrack,
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = null,
            offlineFileLookup = { _, _ -> null },
            simpleCache = null,
            adaptivePrefetchCache = null,
            peekPluginStream = { null },
            peekPluginTelemetry = { null },
        )
        assertTrue(localResult is AutomixNextTrackSourceResult.Available)
        assertEquals(audioFile, ((localResult as AutomixNextTrackSourceResult.Available).source as AutomixByteSource.LocalFile).file)

        // CUE track carries its start offset cleanly
        val cuePath = LocalCuePlaybackPath(sourceUri = "content://media/disc.flac", startMs = 120_000L, endMs = 300_000L).encode()
        val cueTrack = song("cue1", serverId = localServer, path = cuePath)
        val cueResult = AutomixPreloadSourceBridge.resolveNextTrackIntroSource(
            song = cueTrack,
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = null,
            offlineFileLookup = { _, _ -> null },
            simpleCache = null,
            adaptivePrefetchCache = null,
            peekPluginStream = { null },
            peekPluginTelemetry = { null },
        )
        assertTrue(cueResult is AutomixNextTrackSourceResult.Available)
        val availableCue = cueResult as AutomixNextTrackSourceResult.Available
        assertEquals(120_000L, availableCue.startPositionMs)
        assertEquals("content://media/disc.flac", (availableCue.source as AutomixByteSource.ContentUri).uriString)

        // Permanent offline download resolves for online server tracks
        val offlineFile = tempFolder.newFile("offline.flac").apply { writeBytes(ByteArray(2048) { 2 }) }
        val remoteTrack = song("s1", serverId = subsonicServer)
        val offlineResult = AutomixPreloadSourceBridge.resolveNextTrackIntroSource(
            song = remoteTrack,
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = null,
            offlineFileLookup = { sid, id -> if (sid == subsonicServer && id == "s1") offlineFile else null },
            simpleCache = null,
            adaptivePrefetchCache = null,
            peekPluginStream = { null },
            peekPluginTelemetry = { null },
        )
        assertTrue(offlineResult is AutomixNextTrackSourceResult.Available)
        assertEquals(offlineFile, ((offlineResult as AutomixNextTrackSourceResult.Available).source as AutomixByteSource.LocalFile).file)
    }

    @Test
    fun resolvesSimpleCachePrefixReadOnlyAndReturnsNotBufferedWhenUncached() {
        val cache = FakePrefixCache()
        val track = song("s-cached", serverId = subsonicServer)
        val request = PlaybackStreamRequest(
            serverId = subsonicServer,
            songId = "s-cached",
            transcodeProfile = TranscodeProfile.WiFiDefault,
            durationMs = track.durationMs,
        )

        // Before preload -> NotBuffered (0 HTTP!)
        val uncached = AutomixPreloadSourceBridge.resolveNextTrackIntroSource(
            song = track,
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = null,
            offlineFileLookup = { _, _ -> null },
            simpleCache = cache,
            adaptivePrefetchCache = null,
            peekPluginStream = { null },
            peekPluginTelemetry = { null },
        )
        assertEquals(AutomixNextTrackSourceResult.NotBuffered, uncached)

        // Simulate 128 KiB prefix written by NextTrackStreamPreloader into SimpleCache
        val prefixSize = 128L * 1024L
        cache.cachedPrefixes[request.cacheKey] = prefixSize
        cache.contentLengths[request.cacheKey] = 4_000_000L

        val cached = AutomixPreloadSourceBridge.resolveNextTrackIntroSource(
            song = track,
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = null,
            offlineFileLookup = { _, _ -> null },
            simpleCache = cache,
            adaptivePrefetchCache = null,
            peekPluginStream = { null },
            peekPluginTelemetry = { null },
        )
        assertTrue(cached is AutomixNextTrackSourceResult.Available)
        val readOnly = (cached as AutomixNextTrackSourceResult.Available).source as AutomixByteSource.ReadOnlySimpleCache
        assertEquals(request.cacheKey, readOnly.cacheKey)
        assertEquals(prefixSize, readOnly.maxReadableBytes)

        // Outro for a partially-cached streaming track returns null so live outroStatsTap is used
        assertNull(
            AutomixPreloadSourceBridge.resolveCurrentTrackOutroSource(
                song = track,
                transcodeProfile = TranscodeProfile.WiFiDefault,
                qualityTier = null,
                currentDurationMs = 200_000L,
                offlineFileLookup = { _, _ -> null },
                simpleCache = cache,
            ),
        )

        // Once the full track is cached in SimpleCache, outro source is available read-only
        cache.cachedPrefixes[request.cacheKey] = 4_000_000L
        val fullOutro = AutomixPreloadSourceBridge.resolveCurrentTrackOutroSource(
            song = track,
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = null,
            currentDurationMs = 200_000L,
            offlineFileLookup = { _, _ -> null },
            simpleCache = cache,
        )
        assertNotNull(fullOutro)
        val fullOutroSrc = fullOutro!!.source as AutomixByteSource.ReadOnlySimpleCache
        assertEquals(4_000_000L, fullOutroSrc.totalContentLength)
    }

    @Test
    fun resolvesPlaintextHlsFromRamPrefetchCacheAndBypassesEncryptedDrmSabrPreview() {
        val now = 10_000L
        val ramCache = InMemoryAdaptivePrefetchCache(nowMs = { now })
        val track = song("hls-1", serverId = pluginServer)
        val trackKey = InMemoryAdaptivePrefetchCache.TrackKey(pluginServer, "hls-1", AudioQualityTier.HIGH)

        val masterUrl = "https://cdn.example.com/hls/master.m3u8"
        val mediaUrl = "https://cdn.example.com/hls/audio.m3u8"
        val initUrl = "https://cdn.example.com/hls/init.mp4"
        val seg0Url = "https://cdn.example.com/hls/seg0.m4s"

        val masterBody = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=256000
            audio.m3u8
        """.trimIndent().toByteArray()
        val mediaBody = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:6.0,
            seg0.m4s
        """.trimIndent().toByteArray()
        val initBytes = byteArrayOf(1, 2, 3, 4)
        val seg0Bytes = byteArrayOf(5, 6, 7, 8, 9)

        val expiry = now + 60_000L
        ramCache.put(trackKey, masterUrl, InMemoryAdaptivePrefetchCache.CachedSegmentEntry(masterBody, expiresAtMs = expiry))
        ramCache.put(trackKey, mediaUrl, InMemoryAdaptivePrefetchCache.CachedSegmentEntry(mediaBody, expiresAtMs = expiry))
        ramCache.put(trackKey, initUrl, InMemoryAdaptivePrefetchCache.CachedSegmentEntry(initBytes, expiresAtMs = expiry))
        ramCache.put(trackKey, seg0Url, InMemoryAdaptivePrefetchCache.CachedSegmentEntry(seg0Bytes, expiresAtMs = expiry))

        val plaintextHls = ResolvedStreamMedia(
            uri = masterUrl,
            streamFormat = StreamMediaFormat.HLS,
        )
        val hlsResult = AutomixPreloadSourceBridge.resolveNextTrackIntroSource(
            song = track,
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = AudioQualityTier.HIGH,
            offlineFileLookup = { _, _ -> null },
            simpleCache = null,
            adaptivePrefetchCache = ramCache,
            peekPluginStream = { plaintextHls },
            peekPluginTelemetry = { null },
        )
        assertTrue(hlsResult is AutomixNextTrackSourceResult.Available)
        val memBytes = ((hlsResult as AutomixNextTrackSourceResult.Available).source as AutomixByteSource.MemoryBytes).bytes
        assertArrayEquals(initBytes + seg0Bytes, memBytes)

        // Encrypted HLS playlist (#EXT-X-KEY:METHOD=AES-128) -> bypassed cleanly as DRM
        val encMediaBody = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="https://cdn.example.com/key"
            #EXTINF:6.0,
            seg0.m4s
        """.trimIndent().toByteArray()
        ramCache.put(trackKey, mediaUrl, InMemoryAdaptivePrefetchCache.CachedSegmentEntry(encMediaBody, expiresAtMs = expiry))
        val encResult = AutomixPreloadSourceBridge.resolveNextTrackIntroSource(
            song = track,
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = AudioQualityTier.HIGH,
            offlineFileLookup = { _, _ -> null },
            simpleCache = null,
            adaptivePrefetchCache = ramCache,
            peekPluginStream = { plaintextHls },
            peekPluginTelemetry = { null },
        )
        assertTrue(encResult is AutomixNextTrackSourceResult.Bypassed)
        assertTrue((encResult as AutomixNextTrackSourceResult.Bypassed).flags.isDrm)

        // Widevine DRM -> bypassed
        val drmMedia = ResolvedStreamMedia(
            uri = masterUrl,
            streamFormat = StreamMediaFormat.HLS,
            drm = PluginDrmConfig(scheme = PluginDrmScheme.WIDEVINE, licenseUrl = "https://lic.example.com"),
        )
        val drmResult = AutomixPreloadSourceBridge.resolveNextTrackIntroSource(
            song = track,
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = AudioQualityTier.HIGH,
            offlineFileLookup = { _, _ -> null },
            simpleCache = null,
            adaptivePrefetchCache = ramCache,
            peekPluginStream = { drmMedia },
            peekPluginTelemetry = { null },
        )
        assertTrue(drmResult is AutomixNextTrackSourceResult.Bypassed && drmResult.flags.isDrm)

        // SABR v1 -> bypassed
        val sabrMedia = ResolvedStreamMedia(
            uri = "https://sabr.example.com/playback",
            streamFormat = StreamMediaFormat.SABR,
            sabr = PluginSabrConfig(
                videoId = "sabr-vid-1",
                videoPlaybackUstreamerConfigBase64 = "Cg==",
                clientInfo = PluginSabrClientInfo(clientName = 1, clientVersion = "1.0"),
                audioFormats = listOf(
                    PluginSabrAudioFormat(
                        itag = 251,
                        mimeType = "audio/webm",
                        codecs = "opus",
                        bitrateBps = 160_000,
                    ),
                ),
            ),
        )
        val sabrResult = AutomixPreloadSourceBridge.resolveNextTrackIntroSource(
            song = track,
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = AudioQualityTier.HIGH,
            offlineFileLookup = { _, _ -> null },
            simpleCache = null,
            adaptivePrefetchCache = ramCache,
            peekPluginStream = { sabrMedia },
            peekPluginTelemetry = { null },
        )
        assertTrue(sabrResult is AutomixNextTrackSourceResult.Bypassed && sabrResult.flags.isSabr)

        // Preview clip -> bypassed
        val previewResult = AutomixPreloadSourceBridge.resolveNextTrackIntroSource(
            song = track,
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = AudioQualityTier.HIGH,
            offlineFileLookup = { _, _ -> null },
            simpleCache = null,
            adaptivePrefetchCache = ramCache,
            peekPluginStream = { null },
            peekPluginTelemetry = {
                ResolvedPluginStreamTelemetry(actualQuality = AudioQualityTier.HIGH, isPreview = true)
            },
        )
        assertTrue(previewResult is AutomixNextTrackSourceResult.Bypassed && previewResult.flags.isPreview)
    }

    @Test
    fun analysisCoordinator_deduplicatesProbesCachesCueAndUsesLiveOutroTapForStreamingTrack() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val nextFile = tempFolder.newFile("next_offline.flac").apply { writeBytes(ByteArray(2048) { 7 }) }
        var decodeCalls = 0
        val fakeDecoder = object : AutomixCueDecoder {
            override suspend fun analyzeWindow(
                source: AutomixByteSource,
                startPositionMs: Long,
                maxDurationMs: Long,
                analyzeIntro: Boolean,
                analyzeOutro: Boolean,
                trackBaseOffsetMs: Long,
            ): AutomixCueAnalysis {
                decodeCalls++
                return AutomixCueAnalysis(
                    headSilenceEndMs = 1_500L,
                    introProfile = AutomixIntroProfile.AMBIENT_GRADUAL,
                )
            }
        }
        val coordinator = AutomixAnalysisCoordinator(
            decoder = fakeDecoder,
            offlineFileLookup = { _, songId -> if (songId == "s2") nextFile else null },
            simpleCache = null,
            adaptivePrefetchCache = null,
            ioDispatcher = dispatcher,
            scope = kotlinx.coroutines.CoroutineScope(dispatcher),
        )

        // Feed 3s of live streaming audio into the zero-alloc circular outro stats tap
        val liveTap = AutomixOutroStatsTap()
        liveTap.configure(sampleRateHz = 16_000, channelCount = 1)
        liveTap.enabled = true
        val liveBuf = ByteBuffer.allocateDirect(16_000 * 3 * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until 16_000 * 3) {
            liveBuf.putFloat((0.4 * sin(2.0 * PI * 300.0 * i / 16_000.0)).toFloat())
        }
        liveBuf.flip()
        liveTap.observeFloatBuffer(liveBuf)

        var readyNotifications = 0
        val transition = CrossfadeTransition("q1", "q2", 1)
        val s1 = song("s1")
        val s2 = song("s2")

        val state1 = coordinator.peekOrStartAnalysis(
            transition = transition,
            currentSong = s1,
            nextSong = s2,
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = null,
            currentDurationMs = 200_000L,
            currentPositionMs = 185_000L,
            isCurrentPreview = false,
            liveOutroTap = liveTap,
            onReady = { readyNotifications++ },
        )
        assertEquals(AutomixTransitionAnalysisState.Pending, state1)

        // Second call while pending deduplicates without starting another decode
        val state2 = coordinator.peekOrStartAnalysis(
            transition = transition,
            currentSong = s1,
            nextSong = s2,
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = null,
            currentDurationMs = 200_000L,
            currentPositionMs = 185_500L,
            isCurrentPreview = false,
            liveOutroTap = liveTap,
            onReady = { readyNotifications++ },
        )
        assertEquals(AutomixTransitionAnalysisState.Pending, state2)

        testScheduler.advanceUntilIdle()
        assertEquals(1, decodeCalls)
        assertEquals(1, readyNotifications)

        // Cached ready state uses decoded next intro + live circular outro stats tap!
        val ready = coordinator.peekOrStartAnalysis(
            transition = transition,
            currentSong = s1,
            nextSong = s2,
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = null,
            currentDurationMs = 200_000L,
            currentPositionMs = 186_000L,
            isCurrentPreview = false,
            liveOutroTap = liveTap,
            onReady = { readyNotifications++ },
        )
        assertTrue(ready is AutomixTransitionAnalysisState.Ready)
        val readyData = ready as AutomixTransitionAnalysisState.Ready
        assertEquals(1_500L, readyData.incoming?.headSilenceEndMs)
        assertNotNull("Streaming track must supply outro cue from live circular DSP tap", readyData.outgoing)
        assertEquals(1, decodeCalls)
    }

    private class FakePrefixCache : Cache {
        val cachedPrefixes = mutableMapOf<String, Long>()
        val contentLengths = mutableMapOf<String, Long>()

        override fun getUid(): Long = 1L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = TreeSet()
        override fun getKeys(): MutableSet<String> = cachedPrefixes.keys.toMutableSet()
        override fun getCacheSpace(): Long = cachedPrefixes.values.sum()
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan =
            throw UnsupportedOperationException()
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = null
        override fun startFile(key: String, position: Long, length: Long): File =
            throw UnsupportedOperationException()
        override fun commitFile(file: File, length: Long) = Unit
        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
        override fun removeResource(key: String) {
            cachedPrefixes.remove(key)
            contentLengths.remove(key)
        }
        override fun removeSpan(span: CacheSpan) = Unit
        override fun isCached(key: String, position: Long, length: Long): Boolean =
            position == 0L && (cachedPrefixes[key] ?: 0L) >= length
        override fun getCachedLength(key: String, position: Long, length: Long): Long {
            val prefix = cachedPrefixes[key] ?: 0L
            return if (position == 0L && prefix > 0L) minOf(prefix, length) else -length
        }
        override fun getCachedBytes(key: String, position: Long, length: Long): Long {
            val prefix = cachedPrefixes[key] ?: 0L
            return if (position == 0L) minOf(prefix, length) else 0L
        }
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) = Unit
        override fun getContentMetadata(key: String): ContentMetadata {
            val len = contentLengths[key] ?: C.LENGTH_UNSET.toLong()
            if (len == C.LENGTH_UNSET.toLong()) return DefaultContentMetadata.EMPTY
            return DefaultContentMetadata(
                mapOf(ContentMetadata.KEY_CONTENT_LENGTH to ByteBuffer.allocate(8).putLong(len).array()),
            )
        }
    }
}
