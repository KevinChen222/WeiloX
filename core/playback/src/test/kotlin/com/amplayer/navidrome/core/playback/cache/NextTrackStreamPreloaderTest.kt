package com.amplayer.navidrome.core.playback.cache

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamMediaFormat
import com.amplayer.navidrome.core.network.CoverArtUrlProvider
import com.amplayer.navidrome.core.network.ResolvedMediaUrl
import com.amplayer.navidrome.core.network.ServerEndpointResolver
import com.amplayer.navidrome.core.network.budget.SourceTrafficPriority
import com.amplayer.navidrome.core.source.AudioQualityTier
import java.io.File
import java.io.IOException
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
class NextTrackStreamPreloaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val serverId = ServerId("srv-home")

    // --- 15-second byte estimation tests ---

    @Test
    fun estimatePreloadBytes_knownBitrateMp3FlacHiResLowAndSmallFiles() {
        val mp3320 = song("mp3-320", bitRateKbps = 320, suffix = "mp3", sizeBytes = 10_000_000L)
        assertEquals(
            (320L * 1_000L / 8L) * 15L + NextTrackStreamPreloader.HEADER_MARGIN_BYTES,
            NextTrackStreamPreloader.estimatePreloadBytesForDuration(mp3320),
        )

        val flac900 = song("flac-900", bitRateKbps = 900, suffix = "flac", sizeBytes = 35_000_000L)
        assertEquals(
            (900L * 1_000L / 8L) * 15L + NextTrackStreamPreloader.HEADER_MARGIN_BYTES,
            NextTrackStreamPreloader.estimatePreloadBytesForDuration(flac900),
        )

        val lowOpus64 = song("opus-64", bitRateKbps = 64, suffix = "opus", sizeBytes = 2_000_000L)
        assertEquals(
            NextTrackStreamPreloader.MIN_PRELOAD_BYTES,
            NextTrackStreamPreloader.estimatePreloadBytesForDuration(lowOpus64),
        )

        val hiResDsd = song("dsd-5644", bitRateKbps = 5644, suffix = "dsf", sizeBytes = 180_000_000L)
        assertEquals(
            NextTrackStreamPreloader.MAX_PRELOAD_BYTES,
            NextTrackStreamPreloader.estimatePreloadBytesForDuration(hiResDsd),
        )

        val tinyJingle = song("jingle", bitRateKbps = 320, suffix = "mp3", sizeBytes = 120_000L)
        assertEquals(
            120_000L,
            NextTrackStreamPreloader.estimatePreloadBytesForDuration(tinyJingle),
        )
    }

    @Test
    fun estimatePreloadBytes_unknownBitrateUsesFormatAwareEstimateAndCapsToSize() {
        val losslessExtensions = listOf("flac", "alac", "wav", "aiff", "wv", "ape", "dsf", "dff")
        for (ext in losslessExtensions) {
            val track = song("lossless-$ext", bitRateKbps = null, suffix = ext, sizeBytes = 0L)
            assertEquals(
                "Expected 2 MiB for unknown-bitrate .$ext",
                NextTrackStreamPreloader.UNKNOWN_BITRATE_LOSSLESS_15S_BYTES,
                NextTrackStreamPreloader.estimatePreloadBytesForDuration(track),
            )
        }

        val compressedExtensions = listOf("mp3", "aac", "m4a", "ogg", "opus")
        for (ext in compressedExtensions) {
            val track = song("lossy-$ext", bitRateKbps = 0, suffix = ext, sizeBytes = 0L)
            assertEquals(
                "Expected 640 KiB for unknown-bitrate .$ext",
                NextTrackStreamPreloader.UNKNOWN_BITRATE_COMPRESSED_15S_BYTES,
                NextTrackStreamPreloader.estimatePreloadBytesForDuration(track),
            )
        }

        val smallUnknownFlac = song("small-flac", bitRateKbps = null, suffix = "flac", sizeBytes = 500_000L)
        assertEquals(
            500_000L,
            NextTrackStreamPreloader.estimatePreloadBytesForDuration(smallUnknownFlac),
        )
    }

    @Test
    fun estimatePreloadBytes_transcodedProfileUsesTargetBitrateInsteadOfLosslessSourceBitrate() {
        val flacTrack = song("flac-src", bitRateKbps = 1411, suffix = "flac", sizeBytes = 40_000_000L)
        val cellularOpus128 = TranscodeProfile(format = AudioFormat.OPUS, maxBitRateKbps = 128)
        assertEquals(
            (128L * 1_000L / 8L) * 15L + NextTrackStreamPreloader.HEADER_MARGIN_BYTES,
            NextTrackStreamPreloader.estimatePreloadBytesForDuration(
                song = flacTrack,
                durationSeconds = 15,
                transcodeProfile = cellularOpus128,
            ),
        )
    }

    // --- Queue resolution tests ---

    @Test
    fun resolveNextPlayableItem_respectsRepeatModesAndSkipsSameTrack() {
        val s1 = song("s1")
        val s2 = song("s2")
        val s3 = song("s3")

        val midOff = snapshotOf(listOf(s1, s2, s3), currentIndex = 0, repeatMode = RepeatMode.OFF)
        assertEquals("s2", NextTrackStreamPreloader.resolveNextQueueSong(midOff)?.id)

        val endOff = snapshotOf(listOf(s1, s2, s3), currentIndex = 2, repeatMode = RepeatMode.OFF)
        assertNull(NextTrackStreamPreloader.resolveNextQueueSong(endOff))

        val endRepeatAll = snapshotOf(listOf(s1, s2, s3), currentIndex = 2, repeatMode = RepeatMode.ALL)
        assertEquals("s1", NextTrackStreamPreloader.resolveNextQueueSong(endRepeatAll)?.id)

        val repeatOne = snapshotOf(listOf(s1, s2, s3), currentIndex = 0, repeatMode = RepeatMode.ONE)
        assertNull(NextTrackStreamPreloader.resolveNextQueueSong(repeatOne))

        val singleRepeatAll = snapshotOf(listOf(s1), currentIndex = 0, repeatMode = RepeatMode.ALL)
        assertNull(NextTrackStreamPreloader.resolveNextQueueSong(singleRepeatAll))

        val consecutiveDuplicate = snapshotOf(listOf(s1, s1), currentIndex = 0, repeatMode = RepeatMode.OFF)
        assertNull(NextTrackStreamPreloader.resolveNextQueueSong(consecutiveDuplicate))
    }

    // --- Smart skip guards ---

    @Test
    fun preloader_skipsLocalOfflineAlreadyCachedDisabledAndOfflineModeTracks() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val cache = FakePrefixCache()
        val offlineFile = tempFolder.newFile("offline-song.flac").apply { writeBytes(ByteArray(1024)) }
        val executed = mutableListOf<Pair<PlaybackStreamRequest, Long>>()
        var cacheEnabled = true

        val preloader = NextTrackStreamPreloader(
            cache = cache,
            executor = { req, bytes, _ -> executed += req to bytes },
            offlineFileLookup = { _, id -> if (id == "offline-track") offlineFile else null },
            isStreamCacheEnabled = { cacheEnabled },
            ioDispatcher = dispatcher,
            scope = scope,
            settleDelayMs = 1_500L,
        )

        try {
            val current = song("current")

            // 1. Local folder server song -> skipped
            val localFolderSong = Song(
                id = "local-1",
                serverId = ServerId("${ServerId.LOCAL_PREFIX}music"),
                title = "Local",
                displayArtist = "Artist",
            )
            preloader.updatePlaybackContext(readyContext(current, localFolderSong))
            advanceTimeBy(2_000L)
            runCurrent()
            assertTrue(executed.isEmpty())

            // 2. Local file:// and content:// paths -> skipped
            preloader.updatePlaybackContext(readyContext(current, song("file-song", path = "file:///storage/emulated/0/a.flac")))
            advanceTimeBy(2_000L)
            runCurrent()
            preloader.updatePlaybackContext(readyContext(current, song("content-song", path = "content://media/external/audio/1")))
            advanceTimeBy(2_000L)
            runCurrent()
            assertTrue(executed.isEmpty())

            // 3. Offline downloaded song -> skipped
            preloader.updatePlaybackContext(readyContext(current, song("offline-track")))
            advanceTimeBy(2_000L)
            runCurrent()
            assertTrue(executed.isEmpty())

            // 4. Already cached >= targetBytes -> skipped
            val cachedSong = song("already-cached", bitRateKbps = 320, suffix = "mp3", sizeBytes = 10_000_000L)
            val cachedKey = AudioCacheKeyFactory.createKey(serverId, cachedSong.id, TranscodeProfile.WiFiDefault)
            val expectedBytes = NextTrackStreamPreloader.estimatePreloadBytesForDuration(cachedSong)
            cache.cachedPrefixes[cachedKey] = expectedBytes
            preloader.updatePlaybackContext(readyContext(current, cachedSong))
            advanceTimeBy(2_000L)
            runCurrent()
            assertTrue(executed.isEmpty())

            // 5. Short song fully cached (< targetBytes, == contentLength) -> skipped
            val shortCachedSong = song("short-cached", bitRateKbps = 320, suffix = "mp3", sizeBytes = 0L)
            val shortKey = AudioCacheKeyFactory.createKey(serverId, shortCachedSong.id, TranscodeProfile.WiFiDefault)
            cache.cachedPrefixes[shortKey] = 150_000L
            cache.contentLengths[shortKey] = 150_000L
            preloader.updatePlaybackContext(readyContext(current, shortCachedSong))
            advanceTimeBy(2_000L)
            runCurrent()
            assertTrue(executed.isEmpty())

            // 6. Stream cache disabled -> skipped
            cacheEnabled = false
            preloader.updatePlaybackContext(readyContext(current, song("remote-1"), isStreamCacheEnabled = false))
            advanceTimeBy(2_000L)
            runCurrent()
            assertTrue(executed.isEmpty())
            cacheEnabled = true

            // 7. Offline mode or no network -> skipped
            preloader.updatePlaybackContext(readyContext(current, song("remote-2"), isOfflineMode = true))
            advanceTimeBy(2_000L)
            runCurrent()
            preloader.updatePlaybackContext(readyContext(current, song("remote-3"), hasNetwork = false))
            advanceTimeBy(2_000L)
            runCurrent()
            assertTrue(executed.isEmpty())

            // 8. Eligible remote song -> preloads exact 15s budget after settle delay!
            val eligible = song("remote-ok", bitRateKbps = 320, suffix = "mp3", sizeBytes = 8_000_000L)
            preloader.updatePlaybackContext(readyContext(current, eligible))
            advanceTimeBy(1_499L)
            runCurrent()
            assertTrue("Must wait full 1.5s settle delay before preloading", executed.isEmpty())

            advanceTimeBy(1L)
            runCurrent()
            assertEquals(1, executed.size)
            assertEquals("remote-ok", executed.single().first.songId)
            assertEquals(
                AudioCacheKeyFactory.createKey(serverId, "remote-ok", TranscodeProfile.WiFiDefault),
                executed.single().first.cacheKey,
            )
            assertEquals(
                NextTrackStreamPreloader.estimatePreloadBytesForDuration(eligible),
                executed.single().second,
            )
        } finally {
            preloader.close()
            scope.cancel()
        }
    }

    // --- Cancellation & error isolation tests ---

    @Test
    fun preloader_cancelsInFlightWriterImmediatelyOnTrackChangeQueueChangeAndStop() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val startedSongs = mutableListOf<String>()
        val writerCancelCalls = AtomicInteger(0)
        val firstStarted = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()

        val preloader = NextTrackStreamPreloader(
            cache = FakePrefixCache(),
            executor = { req, _, onCancelHandle ->
                startedSongs += req.songId
                onCancelHandle { writerCancelCalls.incrementAndGet() }
                if (req.songId == "next-1") firstStarted.complete(Unit)
                if (req.songId == "next-2") secondStarted.complete(Unit)
                awaitCancellation()
            },
            offlineFileLookup = { _, _ -> null },
            isStreamCacheEnabled = { true },
            ioDispatcher = dispatcher,
            scope = scope,
            settleDelayMs = 1_500L,
        )

        try {
            val current = song("cur-1")
            val next1 = song("next-1")
            val next2 = song("next-2")

            // Start preloading next-1
            preloader.updatePlaybackContext(readyContext(current, next1, currentItemId = "q0", nextItemId = "q1"))
            advanceTimeBy(1_500L)
            runCurrent()
            assertTrue(firstStarted.isCompleted)
            assertEquals(listOf("next-1"), startedSongs)

            // Repeated identical context (e.g. 2s telemetry tick) must NOT cancel or restart
            preloader.updatePlaybackContext(readyContext(current, next1, currentItemId = "q0", nextItemId = "q1"))
            runCurrent()
            assertEquals(0, writerCancelCalls.get())
            assertEquals(1, startedSongs.size)

            // Queue change ("Play Next" inserts next-2 ahead of next-1) -> immediately cancels next-1's CacheWriter
            preloader.updatePlaybackContext(readyContext(current, next2, currentItemId = "q0", nextItemId = "q-priority"))
            assertEquals(1, writerCancelCalls.get())
            advanceTimeBy(1_500L)
            runCurrent()
            assertTrue(secondStarted.isCompleted)
            assertEquals(listOf("next-1", "next-2"), startedSongs)

            // Playback pauses / stops -> immediately cancels next-2's CacheWriter
            preloader.updatePlaybackContext(
                readyContext(current, next2, currentItemId = "q0", nextItemId = "q-priority", isReadyAndPlaying = false),
            )
            assertEquals(2, writerCancelCalls.get())
        } finally {
            preloader.close()
            scope.cancel()
        }
    }

    @Test
    fun preloader_swallowsNonCancellationErrorsWithoutCrashingOrRetryingLoop() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val attempts = AtomicInteger(0)
        val loggedErrors = mutableListOf<Throwable>()

        val preloader = NextTrackStreamPreloader(
            cache = FakePrefixCache(),
            executor = { _, _, _ ->
                attempts.incrementAndGet()
                throw IOException("NAS temporarily unreachable")
            },
            offlineFileLookup = { _, _ -> null },
            isStreamCacheEnabled = { true },
            ioDispatcher = dispatcher,
            scope = scope,
            settleDelayMs = 1_500L,
            logError = { _, err -> loggedErrors += err },
        )

        try {
            val ctx = readyContext(song("cur"), song("failing-next"))
            preloader.updatePlaybackContext(ctx)
            advanceTimeBy(1_500L)
            runCurrent()

            assertEquals(1, attempts.get())
            assertEquals(1, loggedErrors.size)
            assertTrue(loggedErrors.single() is IOException)

            // Repeated telemetry refresh with unchanged context must not hammer failing server
            preloader.updatePlaybackContext(ctx)
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals(1, attempts.get())
        } finally {
            preloader.close()
            scope.cancel()
        }
    }

    @Test
    fun backgroundPreloadFactory_suppressesEndpointFailureReportingAndTagsBackgroundTraffic() {
        val reportedFailures = AtomicInteger(0)
        val reportedPlaybackEndpoints = AtomicInteger(0)
        val reportedSuccesses = AtomicInteger(0)
        val provider = object : CoverArtUrlProvider {
            override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
            override suspend fun buildStreamUrl(
                serverId: ServerId,
                songId: String,
                transcodeProfile: TranscodeProfile,
                timeOffsetSec: Int?,
                estimateContentLength: Boolean,
            ): String? = null

            override fun reportPlaybackEndpoint(serverId: ServerId, endpointId: String) {
                reportedPlaybackEndpoints.incrementAndGet()
            }

            override fun reportEndpointSuccess(serverId: ServerId, endpointId: String, latencyMs: Long?) {
                reportedSuccesses.incrementAndGet()
            }

            override fun reportEndpointFailure(serverId: ServerId, endpointId: String, throwable: Throwable) {
                reportedFailures.incrementAndGet()
            }
        }

        val pluginServerId = ServerId.forPlugin("weilox.navidrome@bg")
        val endpointResolver = ServerEndpointResolver()
        val factory = StreamResolvingDataSourceFactory(
            pluginUpstreamFactory = androidx.media3.datasource.DataSource.Factory { error("unused") },
            streamUrlResolver = object : com.amplayer.navidrome.core.source.StreamUrlResolver {
                override suspend fun resolveStream(
                    song: Song,
                    qualityTier: AudioQualityTier,
                    forceRefresh: Boolean,
                ): ResolvedStreamMedia = ResolvedStreamMedia(
                    uri = "https://nas.example.com/rest/stream?id=${song.id}",
                    endpointId = "ep-1",
                )
            },
            endpointResolver = endpointResolver,
        )
        val request = PlaybackStreamRequest(pluginServerId, "song-bg", TranscodeProfile.WiFiDefault)

        // With reportEndpointMetrics = false, neither failure nor success touches endpoint health
        val failure = runCatching {
            factory.executePluginOpenWithReResolve(
                request = request,
                reportEndpointMetrics = false,
            ) { _, _ ->
                throw IOException("simulated timeout")
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(null, endpointResolver.routeRuntimeStates.value[pluginServerId])

        val okResult = factory.executePluginOpenWithReResolve(
            request = request,
            reportEndpointMetrics = false,
        ) { _, _ -> 42L }
        assertEquals(42L, okResult)
        assertEquals(null, endpointResolver.routeRuntimeStates.value[pluginServerId])

        // Verify background preload OkHttp factory tags requests with SourceTrafficPriority.BACKGROUND
        val observedTag = AtomicReference<SourceTrafficPriority?>(null)
        val inspectingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                observedTag.set(chain.request().tag(SourceTrafficPriority::class.java))
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(ByteArray(0).toResponseBody(null))
                    .build()
            }
            .build()
        val bgFactory = factory.createBackgroundPreloadFactory(inspectingClient)
        val ds = bgFactory.createDataSource()
        assertFalse(ds === factory.createDataSource())

        val directCall = inspectingClient.newCall(
            okhttp3.Request.Builder()
                .url("https://nas.example.com/rest/stream?id=song-bg")
                .tag(SourceTrafficPriority::class.java, SourceTrafficPriority.BACKGROUND)
                .build(),
        )
        directCall.execute().close()
        assertEquals(SourceTrafficPriority.BACKGROUND, observedTag.get())
    }

    @Test
    fun resolveEffectivePreloadDurationSeconds_scalesWithLongFixedSecondsCrossfade() = runTest {
        assertEquals(15, NextTrackStreamPreloader.resolveEffectivePreloadDurationSeconds(15, crossfadeDurationSec = 0))
        assertEquals(15, NextTrackStreamPreloader.resolveEffectivePreloadDurationSeconds(15, crossfadeDurationSec = 3))
        assertEquals(15, NextTrackStreamPreloader.resolveEffectivePreloadDurationSeconds(15, crossfadeDurationSec = 7))
        assertEquals(16, NextTrackStreamPreloader.resolveEffectivePreloadDurationSeconds(15, crossfadeDurationSec = 8))
        assertEquals(20, NextTrackStreamPreloader.resolveEffectivePreloadDurationSeconds(15, crossfadeDurationSec = 12))

        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val fakeCache = FakePrefixCache()
        val requestedBytes = mutableListOf<Long>()
        val preloader = NextTrackStreamPreloader(
            cache = fakeCache,
            executor = { _, targetBytes, _ -> requestedBytes += targetBytes },
            offlineFileLookup = { _, _ -> null },
            isStreamCacheEnabled = { true },
            ioDispatcher = dispatcher,
            scope = scope,
            settleDelayMs = 1_500L,
            preloadDurationSeconds = 15,
        )
        try {
            val current = song("cur")
            val next = song("nxt", bitRateKbps = 320, suffix = "mp3", sizeBytes = 10_000_000L)

            // 3s crossfade keeps 15s budget; toggling to 6s stays at 15s (zero re-fetch)
            preloader.updatePlaybackContext(readyContext(current, next, crossfadeDurationSec = 3))
            advanceTimeBy(1_500L)
            runCurrent()
            val expected15sBytes = (320L * 1_000L / 8L) * 15L + NextTrackStreamPreloader.HEADER_MARGIN_BYTES
            assertEquals(listOf(expected15sBytes), requestedBytes)

            preloader.updatePlaybackContext(readyContext(current, next, crossfadeDurationSec = 6))
            advanceTimeBy(1_500L)
            runCurrent()
            assertEquals(listOf(expected15sBytes), requestedBytes)

            // Raising crossfade to 12s extends preload budget to 20s (12s + 8s headroom)
            preloader.updatePlaybackContext(readyContext(current, next, crossfadeDurationSec = 12))
            advanceTimeBy(1_500L)
            runCurrent()
            val expected20sBytes = (320L * 1_000L / 8L) * 20L + NextTrackStreamPreloader.HEADER_MARGIN_BYTES
            assertEquals(listOf(expected15sBytes, expected20sBytes), requestedBytes)
        } finally {
            preloader.close()
            scope.cancel()
        }
    }

    @Test
    fun preHandoffAdaptiveRefresh_refreshesOnceAfterTtlExpiryWithoutDuplicateFetchesWhenFresh() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val pluginId = ServerId("plugin:demo")
        var fakeNowMs = 1_000L
        val httpCalls = AtomicInteger(0)
        val resolveCalls = AtomicInteger(0)
        val m3u8Body = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            https://cdn.example.test/seg0.aac
            #EXT-X-ENDLIST
        """.trimIndent()
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                httpCalls.incrementAndGet()
                val path = chain.request().url.encodedPath
                val payload = if (path.endsWith(".m3u8")) {
                    m3u8Body.toByteArray(Charsets.UTF_8)
                } else {
                    ByteArray(2048) { 0x2A }
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody(null))
                    .build()
            }
            .build()
        val prefetchCache = InMemoryAdaptivePrefetchCache(nowMs = { fakeNowMs })
        val prewarmer = AdaptiveNextTrackPrewarmer(
            pluginOkHttpClient = fakeClient,
            prefetchCache = prefetchCache,
            ioDispatcher = dispatcher,
            nowMs = { fakeNowMs },
            diagnosticsLogger = {},
        )
        val preloader = NextTrackStreamPreloader(
            cache = FakePrefixCache(),
            executor = { _, _, _ -> error("Adaptive stream must never write to disk SimpleCache") },
            offlineFileLookup = { _, _ -> null },
            isStreamCacheEnabled = { false },
            ioDispatcher = dispatcher,
            scope = scope,
            settleDelayMs = 1_500L,
            sourceCapabilitiesLookup = { sid ->
                if (sid == pluginId) SourceCapabilities(supportsPreload = true, supportsStreamCache = false) else null
            },
            pluginStreamResolver = {
                resolveCalls.incrementAndGet()
                ResolvedStreamMedia(
                    uri = "https://cdn.example.test/media.m3u8",
                    streamFormat = StreamMediaFormat.HLS,
                )
            },
            adaptivePrewarmer = prewarmer,
        )
        try {
            val currentShort = song("p-cur-1").copy(serverId = pluginId, durationMs = 150_000L)
            val nextShort = song("p-nxt-1").copy(serverId = pluginId, durationMs = 180_000L)

            // Initial prewarm after 1.5s settle
            preloader.updatePlaybackContext(readyContext(currentShort, nextShort, crossfadeDurationSec = 3))
            advanceTimeBy(1_500L)
            runCurrent()
            assertEquals(1, resolveCalls.get())
            assertEquals(2, httpCalls.get())
            assertTrue(prefetchCache.entryCount() > 0)

            // At 120s (< 180s TTL), approachingTransition must NOT re-resolve or re-fetch
            fakeNowMs += 120_000L
            preloader.updatePlaybackContext(
                readyContext(currentShort, nextShort, crossfadeDurationSec = 3, approachingTransition = true),
            )
            runCurrent()
            assertEquals(1, resolveCalls.get())
            assertEquals(2, httpCalls.get())

            // On a > 3 minute track where the 180s RAM TTL expires in background, approachingTransition
            // refreshes immediately (0ms settle delay) exactly once before handoff
            val currentLong = song("p-cur-long").copy(serverId = pluginId, durationMs = 300_000L)
            val nextLong = song("p-nxt-long").copy(serverId = pluginId, durationMs = 200_000L)
            preloader.updatePlaybackContext(readyContext(currentLong, nextLong, crossfadeDurationSec = 3))
            advanceTimeBy(1_500L)
            runCurrent()
            assertEquals(2, resolveCalls.get())
            assertEquals(4, httpCalls.get())

            // Expire the 180s RAM entry
            fakeNowMs += 190_000L
            assertEquals(0, prefetchCache.entryCount())

            preloader.updatePlaybackContext(
                readyContext(currentLong, nextLong, crossfadeDurationSec = 3, approachingTransition = true),
            )
            // No advanceTimeBy(1_500L): pre-handoff refresh skips settle delay!
            runCurrent()
            assertEquals(3, resolveCalls.get())
            assertEquals(6, httpCalls.get())
            assertTrue(prefetchCache.entryCount() > 0)

            // Subsequent background ticks before transition are deduplicated
            preloader.updatePlaybackContext(
                readyContext(currentLong, nextLong, crossfadeDurationSec = 3, approachingTransition = true),
            )
            runCurrent()
            assertEquals(3, resolveCalls.get())
            assertEquals(6, httpCalls.get())
        } finally {
            preloader.close()
            scope.cancel()
        }
    }

    // --- Helpers ---

    private fun song(
        id: String,
        bitRateKbps: Int? = 320,
        suffix: String? = "mp3",
        sizeBytes: Long = 5_000_000L,
        path: String? = null,
    ): Song = Song(
        id = id,
        serverId = serverId,
        title = "Title $id",
        displayArtist = "Artist",
        bitRateKbps = bitRateKbps,
        suffix = suffix,
        sizeBytes = sizeBytes,
        path = path,
        durationMs = 200_000L,
    )

    private fun snapshotOf(
        songs: List<Song>,
        currentIndex: Int,
        repeatMode: RepeatMode = RepeatMode.OFF,
    ): PlaybackQueueSnapshot = PlaybackQueueSnapshot(
        items = songs.mapIndexed { idx, s ->
            PlaybackQueueItem(
                queueItemId = "q-$idx-${s.id}",
                song = s,
                section = when {
                    idx < currentIndex -> QueueSection.HISTORY
                    idx == currentIndex -> QueueSection.CURRENT
                    else -> QueueSection.CONTINUATION
                },
                originalIndex = idx,
            )
        }.toImmutableList(),
        currentIndex = currentIndex,
        repeatMode = repeatMode,
    )

    private fun readyContext(
        current: Song,
        next: Song?,
        currentItemId: String = "q-${current.id}",
        nextItemId: String? = next?.let { "q-${it.id}" },
        isReadyAndPlaying: Boolean = true,
        isOfflineMode: Boolean = false,
        hasNetwork: Boolean = true,
        isStreamCacheEnabled: Boolean = true,
        profile: TranscodeProfile = TranscodeProfile.WiFiDefault,
        crossfadeDurationSec: Int = 0,
        approachingTransition: Boolean = false,
    ): NextTrackPreloadContext = NextTrackPreloadContext(
        isReadyAndPlaying = isReadyAndPlaying,
        currentQueueItemId = currentItemId,
        currentSong = current,
        nextQueueItemId = nextItemId,
        nextSong = next,
        transcodeProfile = profile,
        isOfflineMode = isOfflineMode,
        hasNetwork = hasNetwork,
        isStreamCacheEnabled = isStreamCacheEnabled,
        crossfadeDurationSec = crossfadeDurationSec,
        approachingTransition = approachingTransition,
    )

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
                mapOf(ContentMetadata.KEY_CONTENT_LENGTH to java.nio.ByteBuffer.allocate(8).putLong(len).array()),
            )
        }
    }
}
