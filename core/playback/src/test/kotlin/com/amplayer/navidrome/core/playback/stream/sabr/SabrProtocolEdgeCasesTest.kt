package com.amplayer.navidrome.core.playback.stream.sabr

import android.net.TestStringUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.source.SampleQueue
import androidx.media3.exoplayer.upstream.DefaultAllocator
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.AudioOutputFallbackCoordinator
import com.amplayer.navidrome.core.playback.R
import com.amplayer.navidrome.core.playback.network.NasResilientLoadErrorPolicy
import com.amplayer.navidrome.core.playback.stream.PlaybackFailureKind
import com.amplayer.navidrome.core.playback.stream.PlaybackFailurePhase
import com.amplayer.navidrome.core.playback.stream.buildPlaybackFailureDiagnosticSummary
import com.amplayer.navidrome.core.playback.stream.classifyPlaybackFailure
import com.amplayer.navidrome.core.playback.stream.classifyPlaybackPhase
import com.amplayer.navidrome.core.playback.stream.classifyPlaybackPluginErrorCode
import com.amplayer.navidrome.core.playback.stream.playbackFailureDetails
import com.amplayer.navidrome.core.playback.stream.safePlaybackMessage
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginSabrAudioFormat
import com.amplayer.navidrome.core.source.PluginSabrClientInfo
import com.amplayer.navidrome.core.source.PluginSabrConfig
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamMediaFormat
import com.amplayer.navidrome.core.subsonic.PluginOkHttpClientFactory
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

@UnstableApi
class SabrProtocolEdgeCasesTest {

    @Before
    fun setUp() {
        ParsableByteArray.setShouldEnforceLimitOnLegacyMethods(true)
    }

    @After
    fun tearDown() {
        ParsableByteArray.setShouldEnforceLimitOnLegacyMethods(null)
    }

    private val pluginServerId = ServerId("plugin:test-sabr-edge")
    private val loopbackAllowGuard = object : PluginOutboundUrlGuard {
        override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
            PluginNetworkPolicy(allowedHosts = emptyList(), allowPrivateNetwork = true)
    }

    @Test
    fun http307RedirectPreservesPostStripsSensitiveHeadersAcrossOriginAndRegeneratesDeclarativeHeaders() {
        val originServer = MockWebServer()
        val targetServer = MockWebServer()
        originServer.start()
        targetServer.start()
        try {
            val initSeg = SabrTestMediaFixtures.buildFmp4AacInitSegment()
            val seg1 = SabrTestMediaFixtures.buildFmp4AacMediaSegment(1, 0L, sampleCount = 2)
            originServer.enqueue(
                MockResponse()
                    .setResponseCode(307)
                    .addHeader("Location", targetServer.url("/redirected-sabr").toString()),
            )
            targetServer.enqueue(
                umpHttpResponse(
                    SabrTestMediaFixtures.concat(
                        SabrTestMediaFixtures.umpPart(
                            UmpPartId.MEDIA_HEADER,
                            SabrTestMediaFixtures.encodeMediaHeader(0, "v-307", 140, isInitSegment = true, segmentLengthBytes = initSeg.size.toLong()),
                        ),
                        SabrTestMediaFixtures.umpMediaPart(0, initSeg),
                        SabrTestMediaFixtures.umpMediaEndPart(0),
                        SabrTestMediaFixtures.umpPart(
                            UmpPartId.MEDIA_HEADER,
                            SabrTestMediaFixtures.encodeMediaHeader(1, "v-307", 140, isInitSegment = false, segmentNum = 1, startMs = 0L, durationMs = 2_000L, segmentLengthBytes = seg1.size.toLong()),
                        ),
                        SabrTestMediaFixtures.umpMediaPart(1, seg1),
                        SabrTestMediaFixtures.umpMediaEndPart(1),
                        SabrTestMediaFixtures.umpPart(UmpPartId.END_OF_TRACK, ByteArray(0)),
                    ),
                ),
            )

            val declarativeGuard = object : PluginOutboundUrlGuard {
                override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
                    PluginNetworkPolicy(allowedHosts = emptyList(), allowPrivateNetwork = true)

                override fun resolveDeclarativeHeaders(
                    serverId: ServerId?,
                    targetUrl: String,
                    kind: PluginRequestHeaderKind,
                ): Map<String, String> = mapOf("X-Declarative-Host" to "applied")
            }

            val format = defaultAacFormat()
            val resolved = buildResolved(
                uri = originServer.url("/videoplayback").toString(),
                videoId = "v-307",
                format = format,
                headers = mapOf(
                    "Cookie" to "secret-cookie",
                    "Authorization" to "Bearer secret-token",
                    "X-Custom-Safe" to "keep-me",
                ),
            )
            val controller = createController(
                resolved = resolved,
                outboundUrlGuard = declarativeGuard,
            )
            val outcome = controller.fetchNextBatch(controller.currentGeneration, 0L, 1.0f, NoOpSink()) { false }
            assertEquals(SabrFetchStepOutcome.END_OF_STREAM, outcome)

            val reqOrigin = originServer.takeRequest()
            assertEquals("POST", reqOrigin.method)
            assertEquals("secret-cookie", reqOrigin.getHeader("Cookie"))

            val reqTarget = targetServer.takeRequest()
            assertEquals("POST", reqTarget.method)
            assertTrue("POST body must be preserved on HTTP 307", reqTarget.bodySize > 0L)
            assertNull(reqTarget.getHeader("Cookie"))
            assertNull(reqTarget.getHeader("Authorization"))
            assertEquals("keep-me", reqTarget.getHeader("X-Custom-Safe"))
            assertEquals("applied", reqTarget.getHeader("X-Declarative-Host"))
            controller.release()
        } finally {
            originServer.shutdown()
            targetServer.shutdown()
        }
    }

    @Test
    fun http403ReloadsOnceThenFailsFastWithAccessDeniedAndNeverClaimsLoginExpired() {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(403))
            server.enqueue(MockResponse().setResponseCode(403))

            val reloadCalls = AtomicInteger(0)
            val format = defaultAacFormat()
            val secretUrl = server.url("/v1?sig=superSecretSig403&cookie=secretAccountCookie").toString()
            val controller = createController(
                resolved = buildResolved(
                    uri = secretUrl,
                    videoId = "v-403",
                    format = format,
                    headers = mapOf(
                        "Cookie" to "SID=topSecretAccountSession",
                        "Authorization" to "SAPISIDHASH secretToken403",
                    ),
                ),
                reloader = SabrSessionReloader { _, _, _, _ ->
                    reloadCalls.incrementAndGet()
                    buildResolved(
                        uri = server.url("/v2?sig=reloadedSecret403").toString(),
                        videoId = "v-403",
                        format = format.copy(lastModified = "222222"),
                    )
                },
            )

            try {
                controller.fetchNextBatch(controller.currentGeneration, 0L, 1.0f, NoOpSink()) { false }
                fail("Expected ACCESS_DENIED after post-reload 403")
            } catch (e: SabrSessionException) {
                assertEquals(SabrErrorKind.ACCESS_DENIED, e.kind)
                assertEquals("http_status", e.stage)
                assertEquals(403, e.httpStatus)
                assertEquals(controller.correlationId, e.correlationId)
                assertNull("Bare media-endpoint 403 must not map to plugin auth error", e.mappedPluginErrorCode)
                assertFalse(e.isRetryable)
                assertFalse(NasResilientLoadErrorPolicy.isRetryableException(e))
                assertEquals("HTTP 403 must reload at most once before failing fast", 1, reloadCalls.get())
                assertEquals(2, server.requestCount)

                val playbackEx = object : PlaybackException(
                    "sabr-403",
                    e,
                    ERROR_CODE_IO_UNSPECIFIED,
                    android.os.Bundle.EMPTY,
                    0L,
                ) {}
                assertEquals(PlaybackFailurePhase.SABR, classifyPlaybackPhase(playbackEx))
                assertEquals(PlaybackFailureKind.SABR_ACCESS_DENIED, classifyPlaybackFailure(playbackEx))
                assertNull(classifyPlaybackPluginErrorCode(playbackEx))
                assertFalse(AudioOutputFallbackCoordinator.isCompatibleAudioDecoderFailureEligible(playbackEx))
                assertFalse(AudioOutputFallbackCoordinator.isAdaptiveUrlExpiryEligible(playbackEx))
                val resolvedMsg = playbackEx.safePlaybackMessage { resId, _ ->
                    if (resId == R.string.playback_error_sabr_access_denied) "res:sabr_access_denied" else "res:other"
                }
                assertEquals("res:sabr_access_denied", resolvedMsg)
                val fallbackMsg = playbackEx.safePlaybackMessage()
                assertEquals("The media server rejected this playback request. Please try again later.", fallbackMsg)
                assertFalse(fallbackMsg.contains("sign in", ignoreCase = true))
                assertFalse(fallbackMsg.contains("login", ignoreCase = true))

                val details = playbackFailureDetails("playback", playbackEx)
                assertTrue(details.contains("phase=SABR"))
                assertTrue(details.contains("kind=SABR_ACCESS_DENIED"))
                assertTrue(details.contains("sabrCid=${controller.correlationId}"))
                assertTrue(details.contains("sabrKind=ACCESS_DENIED"))
                assertTrue(details.contains("sabrStage=http_status"))
                assertTrue(details.contains("httpStatus=403"))
                assertFalse(details.contains("superSecretSig403"))
                assertFalse(details.contains("reloadedSecret403"))
                assertFalse(details.contains("topSecretAccountSession"))
                assertFalse(details.contains("secretToken403"))

                val summary = buildPlaybackFailureDiagnosticSummary(
                    error = playbackEx,
                    pluginId = "test_plugin",
                    summaryMessage = details,
                )
                assertEquals(controller.correlationId, summary.correlationId)
                assertEquals("SABR", summary.phase)
                assertEquals("SABR_ACCESS_DENIED", summary.failureKind)
                assertEquals("http_status", summary.failureStage)
                assertFalse(summary.summaryMessage.contains("superSecretSig403"))
                assertFalse(summary.summaryMessage.contains("topSecretAccountSession"))
            }
            controller.release()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun http410ReloadsOnceToSessionExpiredWhileReloadPluginAuthExpiredStillSurfacesPluginAuth() {
        val server = MockWebServer()
        server.start()
        try {
            // 1. Bare HTTP 410 reloads once -> SABR_SESSION_EXPIRED with null mappedPluginErrorCode
            server.enqueue(MockResponse().setResponseCode(410))
            server.enqueue(MockResponse().setResponseCode(410))
            val reload410Calls = AtomicInteger(0)
            val format = defaultAacFormat()
            val c410 = createController(
                resolved = buildResolved(server.url("/v1-410").toString(), "v-410", format),
                reloader = SabrSessionReloader { _, _, _, _ ->
                    reload410Calls.incrementAndGet()
                    buildResolved(server.url("/v2-410").toString(), "v-410", format.copy(lastModified = "333333"))
                },
            )
            try {
                c410.fetchNextBatch(c410.currentGeneration, 0L, 1.0f, NoOpSink()) { false }
                fail("Expected SESSION_EXPIRED after post-reload 410")
            } catch (e: SabrSessionException) {
                assertEquals(SabrErrorKind.SESSION_EXPIRED, e.kind)
                assertEquals(410, e.httpStatus)
                assertNull(e.mappedPluginErrorCode)
                assertEquals(1, reload410Calls.get())
                val playbackEx = object : PlaybackException("sabr-410", e, ERROR_CODE_IO_UNSPECIFIED, android.os.Bundle.EMPTY, 0L) {}
                assertEquals(PlaybackFailureKind.SABR_SESSION_EXPIRED, classifyPlaybackFailure(playbackEx))
                assertNull(classifyPlaybackPluginErrorCode(playbackEx))
            }
            c410.release()

            // 2. HTTP 403 triggers reload that explicitly throws PluginSourceException(AUTH_EXPIRED) -> PLUGIN_AUTH_EXPIRED
            server.enqueue(MockResponse().setResponseCode(403))
            val cPluginAuth = createController(
                resolved = buildResolved(server.url("/v1-auth").toString(), "v-auth", format),
                reloader = SabrSessionReloader { _, _, _, _ ->
                    throw PluginSourceException(PluginErrorCode.AUTH_EXPIRED, "account cookie expired", httpStatus = 401)
                },
            )
            try {
                cPluginAuth.fetchNextBatch(cPluginAuth.currentGeneration, 0L, 1.0f, NoOpSink()) { false }
                fail("Expected SabrSessionException wrapping explicit PluginSourceException(AUTH_EXPIRED)")
            } catch (e: SabrSessionException) {
                assertEquals(PluginErrorCode.AUTH_EXPIRED, e.mappedPluginErrorCode)
                val playbackEx = object : PlaybackException("sabr-reload-auth", e, ERROR_CODE_IO_UNSPECIFIED, android.os.Bundle.EMPTY, 0L) {}
                assertEquals(PlaybackFailureKind.PLUGIN_AUTH_EXPIRED, classifyPlaybackFailure(playbackEx))
                assertEquals(PluginErrorCode.AUTH_EXPIRED, classifyPlaybackPluginErrorCode(playbackEx))
            }
            cPluginAuth.release()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun http429ExcessiveRetryAfterFailsFastWhileTransient503Recovers() {
        val server = MockWebServer()
        server.start()
        try {
            val initSeg = SabrTestMediaFixtures.buildFmp4AacInitSegment()
            val seg1 = SabrTestMediaFixtures.buildFmp4AacMediaSegment(1, 0L, sampleCount = 2)

            // 1. HTTP 429 with Retry-After > maxBackoffMs fails fast without retrying.
            server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "120"))
            val format = defaultAacFormat()
            val c429 = createController(
                resolved = buildResolved(server.url("/sabr").toString(), "v-429", format),
                maxBackoffMs = 60_000L,
            )
            try {
                c429.fetchNextBatch(c429.currentGeneration, 0L, 1.0f, NoOpSink()) { false }
                fail("Expected RATE_LIMITED on excessive Retry-After")
            } catch (e: SabrSessionException) {
                assertEquals(SabrErrorKind.RATE_LIMITED, e.kind)
                assertEquals(429, e.httpStatus)
                assertEquals(1, server.requestCount)
            }
            c429.release()

            // 2. Transient HTTP 503 retries and recovers on attempt 2.
            var fakeClockMs = 1_000L
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(
                umpHttpResponse(
                    SabrTestMediaFixtures.concat(
                        SabrTestMediaFixtures.umpPart(
                            UmpPartId.MEDIA_HEADER,
                            SabrTestMediaFixtures.encodeMediaHeader(0, "v-503", 140, isInitSegment = true, segmentLengthBytes = initSeg.size.toLong()),
                        ),
                        SabrTestMediaFixtures.umpMediaPart(0, initSeg),
                        SabrTestMediaFixtures.umpMediaEndPart(0),
                        SabrTestMediaFixtures.umpPart(
                            UmpPartId.MEDIA_HEADER,
                            SabrTestMediaFixtures.encodeMediaHeader(1, "v-503", 140, isInitSegment = false, segmentNum = 1, startMs = 0L, durationMs = 2_000L, segmentLengthBytes = seg1.size.toLong()),
                        ),
                        SabrTestMediaFixtures.umpMediaPart(1, seg1),
                        SabrTestMediaFixtures.umpMediaEndPart(1),
                        SabrTestMediaFixtures.umpPart(UmpPartId.END_OF_TRACK, ByteArray(0)),
                    ),
                ),
            )
            val c503 = createController(
                resolved = buildResolved(server.url("/sabr-503").toString(), "v-503", format),
                elapsedMsProvider = { fakeClockMs += 1_000L; fakeClockMs },
            )
            val outcome = c503.fetchNextBatch(c503.currentGeneration, 0L, 1.0f, NoOpSink()) { false }
            assertEquals(SabrFetchStepOutcome.END_OF_STREAM, outcome)
            assertEquals(3, server.requestCount)
            c503.release()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun noProgressCapStopsInfiniteEmptyOrDuplicateInitLoop() {
        val server = MockWebServer()
        server.start()
        try {
            val initSeg = SabrTestMediaFixtures.buildFmp4AacInitSegment()
            val duplicateInitResp = SabrTestMediaFixtures.concat(
                SabrTestMediaFixtures.umpPart(
                    UmpPartId.MEDIA_HEADER,
                    SabrTestMediaFixtures.encodeMediaHeader(0, "v-loop", 140, isInitSegment = true, segmentLengthBytes = initSeg.size.toLong()),
                ),
                SabrTestMediaFixtures.umpMediaPart(0, initSeg),
                SabrTestMediaFixtures.umpMediaEndPart(0),
            )
            // First call delivers initial init segment (counts as progress), subsequent 3 calls resend identical init with 0 media.
            repeat(4) { server.enqueue(umpHttpResponse(duplicateInitResp)) }

            var fakeClockMs = 0L
            val controller = createController(
                resolved = buildResolved(server.url("/sabr").toString(), "v-loop", defaultAacFormat()),
                maxNoProgressResponses = 3,
                elapsedMsProvider = { fakeClockMs += 500L; fakeClockMs },
            )

            // First call delivers first-time init -> DELIVERED_MEDIA
            assertEquals(
                SabrFetchStepOutcome.DELIVERED_MEDIA,
                controller.fetchNextBatch(controller.currentGeneration, 0L, 1.0f, NoOpSink()) { false },
            )
            // Second call sees 3 consecutive duplicate-init-only responses -> NO_PROGRESS cap!
            try {
                controller.fetchNextBatch(controller.currentGeneration, 0L, 1.0f, NoOpSink()) { false }
                fail("Expected NO_PROGRESS after repeated duplicate init segments without media")
            } catch (e: SabrSessionException) {
                assertEquals(SabrErrorKind.NO_PROGRESS, e.kind)
                assertEquals(4, server.requestCount)
            }
            controller.release()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sabrMediaSourceValidatesLaunchConfigInPrepareAndReportsErrorThroughMaybeThrow() {
        val format = defaultAacFormat()
        val selected = SabrTrackSelector.selectTrack(listOf(format))!!
        val client = PluginOkHttpClientFactory.create("2.0.51", outboundUrlGuard = loopbackAllowGuard)
        val badResolved = buildResolved(
            uri = "http://insecure.example.invalid/videoplayback",
            videoId = "v-bad",
            format = format,
        )
        val source = SabrMediaSource(
            mediaItem = MediaItem.Builder().setUri(TestStringUri("amplayer://stream/test")).build(),
            serverId = pluginServerId,
            songId = "song-bad",
            initialResolved = badResolved,
            selectedTrack = selected,
            pluginOkHttpClient = client,
            outboundUrlGuard = loopbackAllowGuard,
            allowLoopbackHttpForTests = false,
        )

        source.prepareSourceInternalForTest()
        try {
            source.maybeThrowSourceInfoRefreshError()
            fail("Expected SabrSessionException from maybeThrowSourceInfoRefreshError()")
        } catch (e: SabrSessionException) {
            assertEquals(SabrErrorKind.INVALID_CONFIG, e.kind)
        }
    }

    @Test
    fun sabrLoadableFencesStaleGenerationCancelsFastAndPreservesSeekPrerollWindow() {
        assertEquals(0L, SabrMediaPeriod.seekPrerollStartUs(0L))
        assertEquals(0L, SabrMediaPeriod.seekPrerollStartUs(50_000L))
        assertEquals(400_000L, SabrMediaPeriod.seekPrerollStartUs(500_000L))

        val server = MockWebServer()
        server.start()
        try {
            val initSeg = SabrTestMediaFixtures.buildFmp4AacInitSegment(48_000, 2)
            val seg1 = SabrTestMediaFixtures.buildFmp4AacMediaSegment(1, 0L, sampleCount = 8)
            server.enqueue(
                umpHttpResponse(
                    SabrTestMediaFixtures.concat(
                        SabrTestMediaFixtures.umpPart(
                            UmpPartId.MEDIA_HEADER,
                            SabrTestMediaFixtures.encodeMediaHeader(0, "v-load", 140, isInitSegment = true, segmentLengthBytes = initSeg.size.toLong()),
                        ),
                        SabrTestMediaFixtures.umpMediaPart(0, initSeg),
                        SabrTestMediaFixtures.umpMediaEndPart(0),
                        SabrTestMediaFixtures.umpPart(
                            UmpPartId.MEDIA_HEADER,
                            SabrTestMediaFixtures.encodeMediaHeader(1, "v-load", 140, isInitSegment = false, segmentNum = 1, startMs = 0L, durationMs = 200L, segmentLengthBytes = seg1.size.toLong()),
                        ),
                        SabrTestMediaFixtures.umpMediaPart(1, seg1),
                        SabrTestMediaFixtures.umpMediaEndPart(1),
                    ),
                ),
            )
            // Slow response for cancellation test
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/vnd.yt-ump")
                    .setHeadersDelay(10, TimeUnit.SECONDS),
            )

            val format = defaultAacFormat()
            val selected = SabrTrackSelector.selectTrack(listOf(format))!!
            val controller = createController(
                resolved = buildResolved(server.url("/sabr").toString(), "v-load", format),
            )
            val allocator = DefaultAllocator(true, 16 * 1024)
            val queue = SampleQueue.createWithoutDrm(allocator)
            val demuxer = SabrSegmentDemuxer(selected.container, selected.buildManifestFormat(), queue)

            // 1. Load batch on generation 0 -> populates SampleQueue and supports in-buffer seek.
            val loadable0 = SabrMediaPeriod.SabrLoadable(
                loadGeneration = controller.currentGeneration,
                playbackPositionMs = 0L,
                playbackSpeed = 1.0f,
                session = controller,
                demuxer = demuxer,
                onDurationDiscoveredMs = {},
            )
            loadable0.load()
            assertEquals(SabrFetchStepOutcome.DELIVERED_MEDIA, loadable0.outcome)
            assertNotNull(loadable0.resolvedFormat)
            val firstTs = queue.firstTimestampUs
            val largestTs = queue.largestQueuedTimestampUs
            assertTrue("Expected queued samples", firstTs >= 0L && largestTs > firstTs)
            assertTrue("In-buffer seek must succeed", queue.seekTo(firstTs, false))
            assertFalse("Out-of-range seek must return false", queue.seekTo(largestTs + 5_000_000L, false))

            // 2. Generation bump fences stale loadable immediately without network I/O.
            val staleGen = controller.currentGeneration
            val newGen = controller.onOutOfRangeSeek(5_000L)
            val staleLoadable = SabrMediaPeriod.SabrLoadable(
                loadGeneration = staleGen,
                playbackPositionMs = 0L,
                playbackSpeed = 1.0f,
                session = controller,
                demuxer = demuxer,
                onDurationDiscoveredMs = {},
            )
            staleLoadable.load()
            assertEquals(SabrFetchStepOutcome.CANCELED, staleLoadable.outcome)
            assertEquals("Stale loadable must not issue HTTP request", 1, server.requestCount)

            // 3. Active slow HTTP call cancels fast (< 2s) when cancelLoad() is invoked.
            val slowLoadable = SabrMediaPeriod.SabrLoadable(
                loadGeneration = newGen,
                playbackPositionMs = 5_000L,
                playbackSpeed = 1.0f,
                session = controller,
                demuxer = demuxer,
                onDurationDiscoveredMs = {},
            )
            val finished = CountDownLatch(1)
            val threadError = AtomicReference<Throwable?>()
            val worker = Thread {
                try {
                    slowLoadable.load()
                } catch (t: Throwable) {
                    threadError.set(t)
                } finally {
                    finished.countDown()
                }
            }
            worker.start()
            Thread.sleep(120L)
            val cancelStartMs = System.nanoTime() / 1_000_000L
            slowLoadable.cancelLoad()
            assertTrue("Canceled SABR load must terminate rapidly", finished.await(2, TimeUnit.SECONDS))
            val cancelElapsedMs = (System.nanoTime() / 1_000_000L) - cancelStartMs
            assertTrue("Cancel latency should be < 2000ms (was ${cancelElapsedMs}ms)", cancelElapsedMs < 2_000L)
            assertNull("Canceled loadable must return CANCELED cleanly without throwing", threadError.get())
            assertEquals(SabrFetchStepOutcome.CANCELED, slowLoadable.outcome)

            controller.release()
            demuxer.release()
            queue.release()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun xtagsIsolationFlexibleBase64AndMultiHopRedirectOriginRegeneration() {
        val guardCalls = mutableListOf<String>()
        val declarativeGuard = object : PluginOutboundUrlGuard {
            override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
                PluginNetworkPolicy(allowedHosts = emptyList(), allowPrivateNetwork = true)

            override fun resolveDeclarativeHeaders(
                serverId: ServerId?,
                targetUrl: String,
                kind: PluginRequestHeaderKind,
            ): Map<String, String> {
                guardCalls += targetUrl
                return mapOf("X-Host-Tag" to targetUrl.toHttpUrl().host)
            }
        }

        val security = SabrOutboundSecurity(
            serverId = pluginServerId,
            correlationId = "sabr-test1234",
            outboundUrlGuard = declarativeGuard,
            allowLoopbackHttpForTests = false,
        )

        // 1. Flexible Base64 handles whitespace, URL-safe -/_ and missing padding
        val rawPayload = byteArrayOf(0xFB.toByte(), 0xEF.toByte(), 0xBE.toByte(), 0x01, 0x02)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(rawPayload)
        val urlSafeUnpaddedWithWhitespace = encoded.substring(0, 3) + "\n " + encoded.substring(3)
        assertArrayEquals(
            rawPayload,
            security.decodeBoundedBase64(urlSafeUnpaddedWithWhitespace, 64, "testField"),
        )

        // 2. xtags matching rejects same-itag DRC variant when original (empty xtags) is selected
        val origFormat = defaultAacFormat().copy(xtags = "")
        val selectedOrig = SabrTrackSelector.selectTrack(listOf(origFormat))!!
        val initialResolved = buildResolved(
            uri = "https://origin-a.example.test/sabr",
            videoId = "v-xtags",
            format = origFormat,
            headers = mapOf("Cookie" to "secret-a", "User-Agent" to "UA"),
        )
        val state = SabrSessionState(
            serverId = pluginServerId,
            correlationId = "sabr-test1234",
            selectedTrack = selectedOrig,
            initialConfig = security.validateLaunchConfig(initialResolved, "init"),
            elapsedMsProvider = { 1_000L },
            maxRedirects = 5,
            maxReloadsPerSession = 3,
            maxBackoffMs = 60_000L,
        )
        assertTrue(state.matchesSelectedTrackForVideo("v-xtags", SabrFormatId(itag = 140, xtags = "")))
        assertFalse(
            "DRC xtags variant must not match original empty-xtags track",
            state.matchesSelectedTrackForVideo("v-xtags", SabrFormatId(itag = 140, xtags = "drc=1")),
        )

        // 3. Multi-hop redirect A -> B -> A compares against current streamingUrl, not initial origin
        val hopB = state.applyValidatedRedirect(
            validatedUrl = "https://cdn-b.example.test/sabr".toHttpUrl(),
            security = security,
            stage = "sabr_redirect",
        )
        assertFalse(hopB.sameOrigin)
        val hopBackA = state.applyValidatedRedirect(
            validatedUrl = "https://origin-a.example.test/sabr-v2".toHttpUrl(),
            security = security,
            stage = "sabr_redirect",
        )
        assertFalse("B -> A must be treated as cross-origin relative to current host B", hopBackA.sameOrigin)
        assertEquals(2, guardCalls.size)
        val snap = state.buildOutboundRequestSnapshot(0L, 1.0f)
        assertEquals("origin-a.example.test", snap.headers["X-Host-Tag"])
        assertNull("Original Cookie must stay stripped after cross-origin hop", snap.headers["Cookie"])
    }

    private fun defaultAacFormat() = PluginSabrAudioFormat(
        itag = 140,
        lastModified = "111111",
        mimeType = "audio/mp4",
        codecs = "mp4a.40.2",
        bitrateBps = 128_000,
        sampleRateHz = 48_000,
        channels = 2,
    )

    private fun buildResolved(
        uri: String,
        videoId: String,
        format: PluginSabrAudioFormat,
        headers: Map<String, String> = emptyMap(),
    ): ResolvedStreamMedia = ResolvedStreamMedia(
        uri = uri,
        headers = headers,
        expiresAtMs = System.currentTimeMillis() + 300_000L,
        actualQuality = AudioQualityTier.HIGH,
        cachePolicy = StreamCachePolicy.NO_STORE,
        audioByteCachePolicy = StreamCachePolicy.NO_STORE,
        streamFormat = StreamMediaFormat.SABR,
        allowDownload = false,
        allowPreload = false,
        preferChunkedRange = false,
        sabr = PluginSabrConfig(
            version = 1,
            videoId = videoId,
            durationMs = 60_000L,
            videoPlaybackUstreamerConfigBase64 = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4)),
            clientInfo = PluginSabrClientInfo(clientName = 3, clientVersion = "20.10.35", hl = "en"),
            audioFormats = listOf(format),
        ),
    )

    private fun createController(
        resolved: ResolvedStreamMedia,
        outboundUrlGuard: PluginOutboundUrlGuard = loopbackAllowGuard,
        reloader: SabrSessionReloader? = null,
        maxNoProgressResponses: Int = SabrSessionController.DEFAULT_MAX_NO_PROGRESS_RESPONSES,
        maxBackoffMs: Long = SabrSessionController.DEFAULT_MAX_BACKOFF_MS,
        elapsedMsProvider: () -> Long = { System.nanoTime() / 1_000_000L },
    ): SabrSessionController {
        val client = PluginOkHttpClientFactory.create("2.0.51", outboundUrlGuard = outboundUrlGuard)
        val selected = SabrTrackSelector.selectTrack(resolved.sabr!!.audioFormats)!!
        return SabrSessionController(
            serverId = pluginServerId,
            songId = "song-edge",
            initialResolved = resolved,
            selectedTrack = selected,
            basePluginOkHttpClient = client,
            outboundUrlGuard = outboundUrlGuard,
            reloader = reloader,
            elapsedMsProvider = elapsedMsProvider,
            maxNoProgressResponses = maxNoProgressResponses,
            maxBackoffMs = maxBackoffMs,
            allowLoopbackHttpForTests = true,
        )
    }

    private fun umpHttpResponse(bytes: ByteArray): MockResponse = MockResponse()
        .setResponseCode(200)
        .addHeader("Content-Type", "application/vnd.yt-ump")
        .setBody(Buffer().write(bytes))

    private class NoOpSink : SabrSegmentSink {
        override fun onFormatMetadata(durationMs: Long, endSegmentNum: Long, mimeType: String?) = Unit
        override fun onInitSegment(rawBytes: ByteArray, compressionType: Int) = Unit
        override fun onMediaSegment(header: SabrMediaHeader, rawBytes: ByteArray, compressionType: Int) = Unit
    }
}
