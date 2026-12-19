package com.amplayer.navidrome.core.playback.stream.sabr

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.source.SampleQueue
import androidx.media3.exoplayer.upstream.DefaultAllocator
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.cache.AdaptiveNextTrackPrewarmer
import com.amplayer.navidrome.core.playback.cache.InMemoryAdaptivePrefetchCache
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import com.amplayer.navidrome.core.playback.cache.PluginStreamResolutionCache
import com.amplayer.navidrome.core.playback.stream.PlaybackFailureKind
import com.amplayer.navidrome.core.playback.stream.PlaybackFailurePhase
import com.amplayer.navidrome.core.playback.stream.PluginAdaptiveMediaSource
import com.amplayer.navidrome.core.playback.stream.classifyPlaybackFailure
import com.amplayer.navidrome.core.playback.stream.classifyPlaybackPhase
import com.amplayer.navidrome.core.playback.stream.classifyPlaybackPluginErrorCode
import com.amplayer.navidrome.core.playback.stream.playbackFailureDetails
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.HostAccessDecision
import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginSabrAudioFormat
import com.amplayer.navidrome.core.source.PluginSabrClientInfo
import com.amplayer.navidrome.core.source.PluginSabrConfig
import com.amplayer.navidrome.core.source.PluginSabrContextEntry
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamMediaFormat
import com.amplayer.navidrome.core.subsonic.PluginOkHttpClientFactory
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

@UnstableApi
class SabrSessionAndMediaPeriodTest {

    @Before
    fun setUp() {
        ParsableByteArray.setShouldEnforceLimitOnLegacyMethods(true)
    }

    @After
    fun tearDown() {
        ParsableByteArray.setShouldEnforceLimitOnLegacyMethods(null)
    }

    private val pluginServerId = ServerId("plugin:test-sabr")
    private val loopbackAllowGuard = object : PluginOutboundUrlGuard {
        override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
            PluginNetworkPolicy(allowedHosts = emptyList(), allowPrivateNetwork = true)
    }

    @Test
    fun multiRequestFmp4SessionTracksCookiesContextsBufferedRangesAndEofWithoutEarlyStop() {
        val server = MockWebServer()
        server.start()
        try {
            val initSeg = SabrTestMediaFixtures.buildFmp4AacInitSegment(48_000, 2)
            val seg1 = SabrTestMediaFixtures.buildFmp4AacMediaSegment(1, 0L, sampleCount = 4)
            val seg2 = SabrTestMediaFixtures.buildFmp4AacMediaSegment(2, 4096L, sampleCount = 4)
            val videoNoise = byteArrayOf(0x01, 0x02, 0x03, 0x04)

            val cookie1 = byteArrayOf(0x11, 0x22, 0x33)
            val ctxAVal = byteArrayOf(0xAA.toByte(), 0xBB.toByte())
            val ctxBVal = byteArrayOf(0xCC.toByte(), 0xDD.toByte())

            // Response 0 (rn=0): FormatInitMetadata(endSegmentNum=2) + init + interleaved video(ignored) + seg1 + cookie + ctxA(active) + ctxB(inactive)
            val body0 = SabrTestMediaFixtures.concat(
                SabrTestMediaFixtures.umpPart(
                    UmpPartId.FORMAT_INITIALIZATION_METADATA,
                    SabrTestMediaFixtures.encodeFormatInitMetadata(
                        videoId = "v-fmp4",
                        itag = 140,
                        lastModified = 987654L,
                        endTimeMs = 10_000L,
                        endSegmentNum = 2L,
                    ),
                ),
                SabrTestMediaFixtures.umpPart(
                    UmpPartId.MEDIA_HEADER,
                    SabrTestMediaFixtures.encodeMediaHeader(0, "v-fmp4", 140, isInitSegment = true, segmentLengthBytes = initSeg.size.toLong()),
                ),
                SabrTestMediaFixtures.umpPart(
                    UmpPartId.MEDIA_HEADER,
                    SabrTestMediaFixtures.encodeMediaHeader(99, "v-fmp4", 137, isInitSegment = false, segmentNum = 1, segmentLengthBytes = videoNoise.size.toLong()),
                ),
                SabrTestMediaFixtures.umpMediaPart(99, videoNoise),
                SabrTestMediaFixtures.umpMediaPart(0, initSeg),
                SabrTestMediaFixtures.umpMediaEndPart(99),
                SabrTestMediaFixtures.umpMediaEndPart(0),
                SabrTestMediaFixtures.umpPart(
                    UmpPartId.MEDIA_HEADER,
                    SabrTestMediaFixtures.encodeMediaHeader(1, "v-fmp4", 140, isInitSegment = false, segmentNum = 1, startMs = 0L, durationMs = 5_000L, segmentLengthBytes = seg1.size.toLong()),
                ),
                SabrTestMediaFixtures.umpMediaPart(1, seg1),
                SabrTestMediaFixtures.umpMediaEndPart(1),
                SabrTestMediaFixtures.umpPart(
                    UmpPartId.NEXT_REQUEST_POLICY,
                    SabrTestMediaFixtures.encodeNextRequestPolicy(playbackCookie = cookie1, targetAudioReadaheadMs = 15_000),
                ),
                SabrTestMediaFixtures.umpPart(
                    UmpPartId.SABR_CONTEXT_UPDATE,
                    SabrTestMediaFixtures.encodeSabrContextUpdate(type = 5, value = ctxAVal, sendByDefault = true),
                ),
                SabrTestMediaFixtures.umpPart(
                    UmpPartId.SABR_CONTEXT_UPDATE,
                    SabrTestMediaFixtures.encodeSabrContextUpdate(type = 6, value = ctxBVal, sendByDefault = false),
                ),
            )
            server.enqueue(umpHttpResponse(body0))

            // Response 1 (rn=1): seg2 (reaches endSegmentNum=2!) + sending policy discarding ctx 6
            val body1 = SabrTestMediaFixtures.concat(
                SabrTestMediaFixtures.umpPart(
                    UmpPartId.MEDIA_HEADER,
                    SabrTestMediaFixtures.encodeMediaHeader(2, "v-fmp4", 140, isInitSegment = false, segmentNum = 2, startMs = 5_000L, durationMs = 5_000L, segmentLengthBytes = seg2.size.toLong()),
                ),
                SabrTestMediaFixtures.umpMediaPart(2, seg2),
                SabrTestMediaFixtures.umpMediaEndPart(2),
                SabrTestMediaFixtures.umpPart(
                    UmpPartId.SABR_CONTEXT_SENDING_POLICY,
                    SabrTestMediaFixtures.encodeSabrContextSendingPolicy(discardPolicy = listOf(6)),
                ),
            )
            server.enqueue(umpHttpResponse(body1))

            val client = PluginOkHttpClientFactory.create("2.0.51", outboundUrlGuard = loopbackAllowGuard)
            val resolved = buildSabrResolved(
                uri = server.url("/videoplayback?expire=9999999999").toString(),
                videoId = "v-fmp4",
                format = PluginSabrAudioFormat(
                    itag = 140,
                    lastModified = "987654",
                    mimeType = "audio/mp4",
                    codecs = "mp4a.40.2",
                    bitrateBps = 128_000,
                    sampleRateHz = 48_000,
                    channels = 2,
                ),
            )
            val selected = SabrTrackSelector.selectTrack(resolved.sabr!!.audioFormats)!!
            val logStore = CapturingLogger()
            val controller = SabrSessionController(
                serverId = pluginServerId,
                songId = "song-1",
                initialResolved = resolved,
                selectedTrack = selected,
                basePluginOkHttpClient = client,
                outboundUrlGuard = loopbackAllowGuard,
                diagnosticLogger = logStore,
                allowLoopbackHttpForTests = true,
            )

            val allocator = DefaultAllocator(true, 16 * 1024)
            val sampleQueue = SampleQueue.createWithoutDrm(allocator)
            val demuxer = SabrSegmentDemuxer(selected.container, selected.buildManifestFormat(), sampleQueue)
            val sink = object : SabrSegmentSink {
                override fun onFormatMetadata(durationMs: Long, endSegmentNum: Long, mimeType: String?) = Unit
                override fun onInitSegment(rawBytes: ByteArray, compressionType: Int) {
                    demuxer.consumeInitSegment(rawBytes, compressionType)
                }

                override fun onMediaSegment(header: SabrMediaHeader, rawBytes: ByteArray, compressionType: Int) {
                    demuxer.consumeMediaSegment(rawBytes, compressionType)
                }
            }

            // First HTTP 200 response completes -> DELIVERED_MEDIA (NOT END_OF_STREAM!)
            val out0 = controller.fetchNextBatch(controller.currentGeneration, 0L, 1.0f, sink) { false }
            assertEquals(SabrFetchStepOutcome.DELIVERED_MEDIA, out0)
            assertFalse("Single HTTP 200 must NOT mark EOF prematurely", controller.isProtocolEofReached)

            // Second HTTP 200 delivers segment 2 == endSegmentNum -> END_OF_STREAM
            val out1 = controller.fetchNextBatch(controller.currentGeneration, 0L, 1.0f, sink) { false }
            assertEquals(SabrFetchStepOutcome.END_OF_STREAM, out1)
            assertTrue(controller.isProtocolEofReached)

            // Verify HTTP wire requests
            val req0 = server.takeRequest()
            assertEquals("POST", req0.method)
            assertEquals("0", req0.requestUrl?.queryParameter("rn"))
            assertEquals("application/x-protobuf", req0.getHeader("Content-Type")?.substringBefore(';'))
            assertEquals("application/vnd.yt-ump", req0.getHeader("Accept"))
            assertEquals("identity", req0.getHeader("Accept-Encoding"))
            assertNull("Internal header must never leak on wire", req0.getHeader("X-WeiloX-Internal-Server-Id"))
            val parsedReq0 = inspectAbrRequestFields(req0.body.readByteArray())
            assertEquals(0, parsedReq0.initFormatCount)
            assertEquals(0, parsedReq0.bufferedRangeCount)
            assertEquals(1, parsedReq0.selectedAudioCount)

            val req1 = server.takeRequest()
            assertEquals("1", req1.requestUrl?.queryParameter("rn"))
            val parsedReq1 = inspectAbrRequestFields(req1.body.readByteArray())
            assertEquals(1, parsedReq1.initFormatCount)
            assertEquals(1, parsedReq1.bufferedRangeCount)
            assertTrue("playbackCookie from NEXT_REQUEST_POLICY must be echoed", parsedReq1.hasPlaybackCookie)
            assertEquals(1, parsedReq1.activeSabrContextCount)
            assertEquals(listOf(6), parsedReq1.unsentSabrContexts)

            // Drain SampleQueue: all 8 audio samples arrive BEFORE END_OF_STREAM!
            val formatHolder = FormatHolder()
            val inputBuffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
            var samplesRead = 0
            var sawEofBuffer = false
            while (true) {
                inputBuffer.clear()
                when (sampleQueue.read(formatHolder, inputBuffer, /* readFlags = */ 0, /* loadingFinished = */ true)) {
                    C.RESULT_FORMAT_READ -> assertEquals("audio/mp4a-latm", formatHolder.format?.sampleMimeType)
                    C.RESULT_BUFFER_READ -> {
                        if (inputBuffer.isEndOfStream) {
                            sawEofBuffer = true
                            break
                        }
                        samplesRead++
                    }
                    else -> fail("Unexpected read result")
                }
            }
            assertEquals(8, samplesRead)
            assertTrue(sawEofBuffer)

            // Out-of-range seek resets bufferedRanges, keeps initializationFormatIds + playbackCookie
            val newGen = controller.onOutOfRangeSeek(7_000L)
            assertFalse(controller.isProtocolEofReached)
            assertTrue(newGen > 0L)

            val segSeek = SabrTestMediaFixtures.buildFmp4AacMediaSegment(3, 336_000L, sampleCount = 2)
            server.enqueue(
                umpHttpResponse(
                    SabrTestMediaFixtures.concat(
                        SabrTestMediaFixtures.umpPart(
                            UmpPartId.MEDIA_HEADER,
                            SabrTestMediaFixtures.encodeMediaHeader(3, "v-fmp4", 140, isInitSegment = false, segmentNum = 3, startMs = 7_000L, durationMs = 3_000L, segmentLengthBytes = segSeek.size.toLong()),
                        ),
                        SabrTestMediaFixtures.umpMediaPart(3, segSeek),
                        SabrTestMediaFixtures.umpMediaEndPart(3),
                        SabrTestMediaFixtures.umpPart(UmpPartId.END_OF_TRACK, ByteArray(0)),
                    ),
                ),
            )
            val seekOut = controller.fetchNextBatch(newGen, 7_000L, 1.0f, sink) { false }
            assertEquals(SabrFetchStepOutcome.END_OF_STREAM, seekOut)
            val req2 = server.takeRequest()
            assertEquals("2", req2.requestUrl?.queryParameter("rn"))
            val parsedReq2 = inspectAbrRequestFields(req2.body.readByteArray())
            assertEquals(1, parsedReq2.initFormatCount) // kept!
            assertEquals(0, parsedReq2.bufferedRangeCount) // cleared!
            assertTrue(parsedReq2.hasPlaybackCookie) // kept!

            // Verify redaction in diagnostic logs (no URLs, no secrets, correlationId present)
            controller.release()
            demuxer.release()
            sampleQueue.release()
            assertTrue(logStore.entries.any { it.message.contains(controller.correlationId) })
            for (entry in logStore.entries) {
                val combined = "${entry.message} ${entry.detail.orEmpty()}"
                assertFalse("URL leaked in diagnostic log: $combined", "http://" in combined || "videoplayback" in combined)
                assertFalse("Secret header leaked: $combined", "SUPER_SECRET" in combined)
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sabrRedirectValidatesGuardStripsSensitiveHeadersAndRegeneratesDeclarativeHeaders() {
        val originServer = MockWebServer()
        val redirectServer = MockWebServer()
        originServer.start()
        redirectServer.start()
        try {
            val initWebm = SabrTestMediaFixtures.buildWebmOpusInitSegment(2)
            val cluster1 = SabrTestMediaFixtures.buildWebmOpusMediaCluster(0L, packetCount = 2)

            // Origin server sends SABR_REDIRECT (Part 43) pointing to redirectServer (different port => cross-origin!)
            val redirectTargetUrl = redirectServer.url("/sabr-cdn").toString()
            originServer.enqueue(
                umpHttpResponse(
                    SabrTestMediaFixtures.umpPart(
                        UmpPartId.SABR_REDIRECT,
                        SabrTestMediaFixtures.encodeSabrRedirect(redirectTargetUrl),
                    ),
                ),
            )

            // Redirect server delivers WebM/Opus init + cluster + END_OF_TRACK
            redirectServer.enqueue(
                umpHttpResponse(
                    SabrTestMediaFixtures.concat(
                        SabrTestMediaFixtures.umpPart(
                            UmpPartId.MEDIA_HEADER,
                            SabrTestMediaFixtures.encodeMediaHeader(1, "v-webm", 251, isInitSegment = true, segmentLengthBytes = initWebm.size.toLong()),
                        ),
                        SabrTestMediaFixtures.umpMediaPart(1, initWebm),
                        SabrTestMediaFixtures.umpMediaEndPart(1),
                        SabrTestMediaFixtures.umpPart(
                            UmpPartId.MEDIA_HEADER,
                            SabrTestMediaFixtures.encodeMediaHeader(2, "v-webm", 251, isInitSegment = false, segmentNum = 1, startMs = 0L, durationMs = 40L, segmentLengthBytes = cluster1.size.toLong()),
                        ),
                        SabrTestMediaFixtures.umpMediaPart(2, cluster1),
                        SabrTestMediaFixtures.umpMediaEndPart(2),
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
                ): Map<String, String> = mapOf("X-CDN-Region" to "regen-ok")
            }

            val client = PluginOkHttpClientFactory.create("2.0.51", outboundUrlGuard = declarativeGuard)
            val resolved = buildSabrResolved(
                uri = originServer.url("/videoplayback").toString(),
                videoId = "v-webm",
                headers = mapOf(
                    "Cookie" to "SID=SUPER_SECRET_COOKIE",
                    "Authorization" to "Bearer SUPER_SECRET_TOKEN",
                    "X-Api-Key" to "SUPER_SECRET_API_KEY",
                    "User-Agent" to "CustomApp/1.0",
                ),
                format = PluginSabrAudioFormat(
                    itag = 251,
                    mimeType = "audio/webm",
                    codecs = "opus",
                    bitrateBps = 160_000,
                    sampleRateHz = 48_000,
                    channels = 2,
                ),
            )
            val selected = SabrTrackSelector.selectTrack(resolved.sabr!!.audioFormats)!!
            val controller = SabrSessionController(
                serverId = pluginServerId,
                songId = "song-webm",
                initialResolved = resolved,
                selectedTrack = selected,
                basePluginOkHttpClient = client,
                outboundUrlGuard = declarativeGuard,
                allowLoopbackHttpForTests = true,
            )

            val sink = NoOpSegmentSink()
            val outcome = controller.fetchNextBatch(controller.currentGeneration, 0L, 1.0f, sink) { false }
            assertEquals(SabrFetchStepOutcome.END_OF_STREAM, outcome)

            val originReq = originServer.takeRequest()
            assertEquals("SID=SUPER_SECRET_COOKIE", originReq.getHeader("Cookie"))
            assertEquals("Bearer SUPER_SECRET_TOKEN", originReq.getHeader("Authorization"))

            val cdnReq = redirectServer.takeRequest()
            assertNull("Cookie must be stripped across origin", cdnReq.getHeader("Cookie"))
            assertNull("Authorization must be stripped across origin", cdnReq.getHeader("Authorization"))
            assertNull("X-Api-Key must be stripped across origin", cdnReq.getHeader("X-Api-Key"))
            assertEquals("CustomApp/1.0", cdnReq.getHeader("User-Agent"))
            assertEquals("regen-ok", cdnReq.getHeader("X-CDN-Region"))
            controller.release()
        } finally {
            originServer.shutdown()
            redirectServer.shutdown()
        }
    }

    @Test
    fun reloadPlayerResponseInvokesSingleCoalescedReloadAndClearsOldContextAndCookie() {
        val server = MockWebServer()
        server.start()
        try {
            val initSeg = SabrTestMediaFixtures.buildFmp4AacInitSegment()
            val seg1 = SabrTestMediaFixtures.buildFmp4AacMediaSegment(1, 0L, sampleCount = 2)

            // Response 0 sends old cookie + RELOAD_PLAYER_RESPONSE(token="reload-tok-42")
            server.enqueue(
                umpHttpResponse(
                    SabrTestMediaFixtures.concat(
                        SabrTestMediaFixtures.umpPart(
                            UmpPartId.NEXT_REQUEST_POLICY,
                            SabrTestMediaFixtures.encodeNextRequestPolicy(playbackCookie = byteArrayOf(0x77)),
                        ),
                        SabrTestMediaFixtures.umpPart(
                            UmpPartId.SABR_CONTEXT_UPDATE,
                            SabrTestMediaFixtures.encodeSabrContextUpdate(type = 9, value = byteArrayOf(0x55), sendByDefault = true),
                        ),
                        SabrTestMediaFixtures.umpPart(
                            UmpPartId.RELOAD_PLAYER_RESPONSE,
                            SabrTestMediaFixtures.encodeReloadPlaybackContext("reload-tok-42"),
                        ),
                    ),
                ),
            )

            // Response 1 (after reload) delivers init + seg1 + END_OF_TRACK
            server.enqueue(
                umpHttpResponse(
                    SabrTestMediaFixtures.concat(
                        SabrTestMediaFixtures.umpPart(
                            UmpPartId.MEDIA_HEADER,
                            SabrTestMediaFixtures.encodeMediaHeader(0, "v-reload", 140, isInitSegment = true, segmentLengthBytes = initSeg.size.toLong()),
                        ),
                        SabrTestMediaFixtures.umpMediaPart(0, initSeg),
                        SabrTestMediaFixtures.umpMediaEndPart(0),
                        SabrTestMediaFixtures.umpPart(
                            UmpPartId.MEDIA_HEADER,
                            SabrTestMediaFixtures.encodeMediaHeader(1, "v-reload", 140, isInitSegment = false, segmentNum = 1, startMs = 12_000L, durationMs = 2_000L, segmentLengthBytes = seg1.size.toLong()),
                        ),
                        SabrTestMediaFixtures.umpMediaPart(1, seg1),
                        SabrTestMediaFixtures.umpMediaEndPart(1),
                        SabrTestMediaFixtures.umpPart(UmpPartId.END_OF_TRACK, ByteArray(0)),
                    ),
                ),
            )

            val reloadCalls = AtomicInteger(0)
            val capturedToken = AtomicReference<String?>()
            val capturedContextB64 = AtomicReference<String?>()
            val capturedPositionMs = AtomicReference<Long>()

            val format = PluginSabrAudioFormat(
                itag = 140,
                mimeType = "audio/mp4",
                codecs = "mp4a.40.2",
                bitrateBps = 128_000,
            )
            val initialResolved = buildSabrResolved(
                uri = server.url("/sabr-v1").toString(),
                videoId = "v-reload",
                format = format,
            )
            val reloader = SabrSessionReloader { positionMs, reloadContextBase64, reloadToken, _ ->
                reloadCalls.incrementAndGet()
                capturedPositionMs.set(positionMs)
                capturedContextB64.set(reloadContextBase64)
                capturedToken.set(reloadToken)
                buildSabrResolved(
                    uri = server.url("/sabr-v2").toString(),
                    videoId = "v-reload",
                    format = format,
                )
            }

            val client = PluginOkHttpClientFactory.create("2.0.51", outboundUrlGuard = loopbackAllowGuard)
            val selected = SabrTrackSelector.selectTrack(initialResolved.sabr!!.audioFormats)!!
            val controller = SabrSessionController(
                serverId = pluginServerId,
                songId = "song-reload",
                initialResolved = initialResolved,
                selectedTrack = selected,
                basePluginOkHttpClient = client,
                outboundUrlGuard = loopbackAllowGuard,
                reloader = reloader,
                allowLoopbackHttpForTests = true,
            )

            val outcome = controller.fetchNextBatch(controller.currentGeneration, 12_345L, 1.0f, NoOpSegmentSink()) { false }
            assertEquals(SabrFetchStepOutcome.END_OF_STREAM, outcome)
            assertEquals(1, reloadCalls.get())
            assertEquals("reload-tok-42", capturedToken.get())
            assertNotNull(capturedContextB64.get())
            assertEquals(12_345L, capturedPositionMs.get())

            val req0 = server.takeRequest()
            assertEquals("/sabr-v1", req0.requestUrl?.encodedPath)
            val req1 = server.takeRequest()
            assertEquals("/sabr-v2", req1.requestUrl?.encodedPath)
            val parsed1 = inspectAbrRequestFields(req1.body.readByteArray())
            assertFalse("Reload must clear old playbackCookie", parsed1.hasPlaybackCookie)
            assertEquals("Reload must clear old sabrContexts", 0, parsed1.activeSabrContextCount)
            controller.release()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun failFastOnProductionHttpSabrErrorStreamProtectionDeniedHttp401AndBlockedRedirect() {
        val server = MockWebServer()
        server.start()
        try {
            val client = PluginOkHttpClientFactory.create("2.0.51", outboundUrlGuard = loopbackAllowGuard)
            val format = PluginSabrAudioFormat(itag = 140, mimeType = "audio/mp4", codecs = "mp4a.40.2", bitrateBps = 128_000)
            val selected = SabrTrackSelector.selectTrack(listOf(format))!!

            // 1. Production mode rejects cleartext http:// immediately
            try {
                SabrSessionController(
                    serverId = pluginServerId,
                    songId = "s-http",
                    initialResolved = buildSabrResolved("http://127.0.0.1:${server.port}/sabr", "v1", format),
                    selectedTrack = selected,
                    basePluginOkHttpClient = client,
                    outboundUrlGuard = loopbackAllowGuard,
                    allowLoopbackHttpForTests = false,
                )
                fail("Production mode must reject http:// SABR URL")
            } catch (e: SabrSessionException) {
                assertEquals(SabrErrorKind.INVALID_CONFIG, e.kind)
            }

            // 2. STREAM_PROTECTION_STATUS=3 fails fast without retries
            server.enqueue(
                umpHttpResponse(
                    SabrTestMediaFixtures.umpPart(
                        UmpPartId.STREAM_PROTECTION_STATUS,
                        SabrTestMediaFixtures.encodeStreamProtectionStatus(status = 3, maxRetries = 5),
                    ),
                ),
            )
            val cProtection = SabrSessionController(
                serverId = pluginServerId,
                songId = "s-prot",
                initialResolved = buildSabrResolved(server.url("/sabr").toString(), "v1", format),
                selectedTrack = selected,
                basePluginOkHttpClient = client,
                outboundUrlGuard = loopbackAllowGuard,
                allowLoopbackHttpForTests = true,
            )
            try {
                cProtection.fetchNextBatch(cProtection.currentGeneration, 0L, 1.0f, NoOpSegmentSink()) { false }
                fail("Expected STREAM_PROTECTION_DENIED")
            } catch (e: SabrSessionException) {
                assertEquals(SabrErrorKind.STREAM_PROTECTION_DENIED, e.kind)
                assertEquals(PluginErrorCode.STREAM_PROTECTION_REQUIRED, e.mappedPluginErrorCode)
                assertEquals(1, server.requestCount)
                val playbackEx = wrapAsPlaybackException(e)
                assertEquals(PlaybackFailurePhase.SABR, classifyPlaybackPhase(playbackEx))
                assertEquals(PlaybackFailureKind.SABR_STREAM_PROTECTION_DENIED, classifyPlaybackFailure(playbackEx))
                assertEquals(PluginErrorCode.STREAM_PROTECTION_REQUIRED, classifyPlaybackPluginErrorCode(playbackEx))
                assertTrue(playbackFailureDetails("playback", playbackEx).contains("sabrKind=STREAM_PROTECTION_DENIED"))
            }

            // 3. SABR_ERROR fails fast without retries
            server.enqueue(
                umpHttpResponse(
                    SabrTestMediaFixtures.umpPart(
                        UmpPartId.SABR_ERROR,
                        SabrTestMediaFixtures.encodeSabrError("FATAL_PLAYBACK", 500),
                    ),
                ),
            )
            val cError = SabrSessionController(
                serverId = pluginServerId,
                songId = "s-err",
                initialResolved = buildSabrResolved(server.url("/sabr").toString(), "v1", format),
                selectedTrack = selected,
                basePluginOkHttpClient = client,
                outboundUrlGuard = loopbackAllowGuard,
                allowLoopbackHttpForTests = true,
            )
            try {
                cError.fetchNextBatch(cError.currentGeneration, 0L, 1.0f, NoOpSegmentSink()) { false }
                fail("Expected SabrSessionException on SABR_ERROR")
            } catch (e: SabrSessionException) {
                assertEquals(SabrErrorKind.PROTOCOL_ERROR, e.kind)
                assertEquals(500, e.sabrErrorCode)
                assertEquals(2, server.requestCount) // zero retries
            }

            // 4. HTTP 401 fails fast (0 reloads) -> AUTH_DENIED / HTTP_UNAUTHORIZED (never false PLUGIN_AUTH_EXPIRED)
            server.enqueue(MockResponse().setResponseCode(401))
            val c401 = SabrSessionController(
                serverId = pluginServerId,
                songId = "s-401",
                initialResolved = buildSabrResolved(server.url("/sabr").toString(), "v1", format),
                selectedTrack = selected,
                basePluginOkHttpClient = client,
                outboundUrlGuard = loopbackAllowGuard,
                allowLoopbackHttpForTests = true,
            )
            try {
                c401.fetchNextBatch(c401.currentGeneration, 0L, 1.0f, NoOpSegmentSink()) { false }
                fail("Expected AUTH_DENIED on HTTP 401")
            } catch (e: SabrSessionException) {
                assertEquals(SabrErrorKind.AUTH_DENIED, e.kind)
                assertEquals(401, e.httpStatus)
                assertNull(e.mappedPluginErrorCode)
                assertEquals(3, server.requestCount)
                val playbackEx = wrapAsPlaybackException(e)
                assertEquals(PlaybackFailurePhase.SABR, classifyPlaybackPhase(playbackEx))
                assertEquals(PlaybackFailureKind.HTTP_UNAUTHORIZED, classifyPlaybackFailure(playbackEx))
                assertNull(classifyPlaybackPluginErrorCode(playbackEx))
            }

            // 5. Blocked SABR_REDIRECT fails before mutating URL
            server.enqueue(
                umpHttpResponse(
                    SabrTestMediaFixtures.umpPart(
                        UmpPartId.SABR_REDIRECT,
                        SabrTestMediaFixtures.encodeSabrRedirect("https://blocked.evil.invalid/sabr"),
                    ),
                ),
            )
            val blockingGuard = object : PluginOutboundUrlGuard {
                override fun checkUrlAccess(serverId: ServerId?, scheme: String, host: String, port: Int): HostAccessDecision =
                    if (host == "blocked.evil.invalid") HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST else HostAccessDecision.ALLOWED
            }
            val cBlocked = SabrSessionController(
                serverId = pluginServerId,
                songId = "s-blk",
                initialResolved = buildSabrResolved(server.url("/sabr").toString(), "v1", format),
                selectedTrack = selected,
                basePluginOkHttpClient = client,
                outboundUrlGuard = blockingGuard,
                allowLoopbackHttpForTests = true,
            )
            try {
                cBlocked.fetchNextBatch(cBlocked.currentGeneration, 0L, 1.0f, NoOpSegmentSink()) { false }
                fail("Expected REDIRECT_BLOCKED")
            } catch (e: SabrSessionException) {
                assertEquals(SabrErrorKind.REDIRECT_BLOCKED, e.kind)
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sabrBypassesDiskCacheResolutionCachePrewarmAndChunkedRange() = runTest {
        val format = PluginSabrAudioFormat(itag = 251, mimeType = "audio/webm", codecs = "opus", bitrateBps = 160_000)
        val sabrMedia = buildSabrResolved("https://cdn.example.test/sabr", "v-cache", format)

        // 1. ResolvedStreamMedia + PluginAdaptiveMediaSource child plan invariants
        assertTrue(sabrMedia.isSabr)
        assertFalse(sabrMedia.allowUrlCache)
        assertFalse(sabrMedia.allowAudioByteCache)
        assertFalse(sabrMedia.effectiveAllowDownload)
        assertFalse(sabrMedia.effectiveAllowPreload)
        assertFalse(sabrMedia.effectivePreferChunkedRange)
        val plan = PluginAdaptiveMediaSource.selectChildMode(sabrMedia)
        assertEquals(StreamMediaFormat.SABR, plan.format)
        assertTrue(plan.bypassSimpleCache)
        assertFalse(plan.requiresDrmSessionManager)

        // 2. PluginStreamResolutionCache retains 0 cached SABR streams (0s no-store)
        val cache = PluginStreamResolutionCache(
            songLookup = { _, _ -> null },
            nowMs = { 10_000L },
            defaultShortTtlMs = 120_000L,
            maxShortTtlMs = 300_000L,
            noStoreUrlHandoffTtlMs = 30_000L,
        )
        val req = PlaybackStreamRequest(serverId = pluginServerId, songId = "s-nocache", qualityTier = AudioQualityTier.HIGH)
        cache.recordResolution(req, sabrMedia)
        cache.recordPrewarmedAdaptiveResolution(req, sabrMedia)
        assertNull("SABR must never be retained in PluginStreamResolutionCache", cache.peekFreshStream(req))

        // 3. AdaptiveNextTrackPrewarmer does zero network calls and stores zero RAM entries for SABR
        val server = MockWebServer()
        server.start()
        try {
            val prefetchCache = InMemoryAdaptivePrefetchCache()
            val prewarmer = AdaptiveNextTrackPrewarmer(
                pluginOkHttpClient = PluginOkHttpClientFactory.create("2.0.51", outboundUrlGuard = loopbackAllowGuard),
                prefetchCache = prefetchCache,
            )
            val result = prewarmer.prewarm(req, sabrMedia)
            assertEquals(StreamMediaFormat.SABR, result.format)
            assertEquals(0, result.cachedItemCount)
            assertEquals(0L, result.cachedBytes)
            assertEquals(0, server.requestCount)
            assertFalse(prewarmer.isAlreadyPrewarmed(req))
        } finally {
            server.shutdown()
        }

        // 4. Expanded PluginSourceException error taxonomy preserved in PlaybackFailureDiagnostics
        val verifyErr = wrapAsPlaybackException(PluginSourceException(PluginErrorCode.VERIFICATION_REQUIRED, "verify"))
        assertEquals(PlaybackFailureKind.PLUGIN_VERIFICATION_REQUIRED, classifyPlaybackFailure(verifyErr))
        assertEquals(PluginErrorCode.VERIFICATION_REQUIRED, classifyPlaybackPluginErrorCode(verifyErr))
    }

    private fun buildSabrResolved(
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
            durationMs = 10_000L,
            videoPlaybackUstreamerConfigBase64 = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4)),
            clientInfo = PluginSabrClientInfo(clientName = 3, clientVersion = "20.10.35", hl = "en"),
            audioFormats = listOf(format),
            initialSabrContexts = emptyList<PluginSabrContextEntry>(),
        ),
    )

    private fun umpHttpResponse(bytes: ByteArray): MockResponse = MockResponse()
        .setResponseCode(200)
        .addHeader("Content-Type", "application/vnd.yt-ump")
        .setBody(Buffer().write(bytes))

    private data class InspectedAbrRequest(
        val initFormatCount: Int,
        val bufferedRangeCount: Int,
        val selectedAudioCount: Int,
        val hasPlaybackCookie: Boolean,
        val activeSabrContextCount: Int,
        val unsentSabrContexts: List<Int>,
    )

    private fun inspectAbrRequestFields(body: ByteArray): InspectedAbrRequest {
        val reader = SabrProtoReader(body)
        var initCount = 0
        var rangeCount = 0
        var selectedAudio = 0
        var hasCookie = false
        var activeCtx = 0
        val unsent = mutableListOf<Int>()

        while (reader.hasNext()) {
            val tag = reader.readTag()
            val wire = SabrProtoWire.tagWireType(tag)
            when (SabrProtoWire.tagFieldNumber(tag)) {
                2 -> {
                    reader.skipField(wire)
                    initCount++
                }
                3 -> {
                    reader.skipField(wire)
                    rangeCount++
                }
                16 -> {
                    reader.skipField(wire)
                    selectedAudio++
                }
                19 -> {
                    reader.readSubMessage { sub ->
                        while (sub.hasNext()) {
                            val subTag = sub.readTag()
                            val subWire = SabrProtoWire.tagWireType(subTag)
                            when (SabrProtoWire.tagFieldNumber(subTag)) {
                                3 -> {
                                    hasCookie = sub.readBytes().isNotEmpty()
                                }
                                5 -> {
                                    sub.skipField(subWire)
                                    activeCtx++
                                }
                                6 -> {
                                    if (subWire == SabrProtoWire.WIRE_TYPE_VARINT) {
                                        unsent.add(sub.readInt32())
                                    } else {
                                        sub.readPackedInt32Into(unsent)
                                    }
                                }
                                else -> sub.skipField(subWire)
                            }
                        }
                    }
                }
                else -> reader.skipField(wire)
            }
        }
        return InspectedAbrRequest(
            initFormatCount = initCount,
            bufferedRangeCount = rangeCount,
            selectedAudioCount = selectedAudio,
            hasPlaybackCookie = hasCookie,
            activeSabrContextCount = activeCtx,
            unsentSabrContexts = unsent,
        )
    }

    private fun wrapAsPlaybackException(cause: Throwable): PlaybackException =
        object : PlaybackException("redacted", cause, ERROR_CODE_IO_UNSPECIFIED, android.os.Bundle.EMPTY, 0L) {}

    private class NoOpSegmentSink : SabrSegmentSink {
        override fun onFormatMetadata(durationMs: Long, endSegmentNum: Long, mimeType: String?) = Unit
        override fun onInitSegment(rawBytes: ByteArray, compressionType: Int) = Unit
        override fun onMediaSegment(header: SabrMediaHeader, rawBytes: ByteArray, compressionType: Int) = Unit
    }

    private class CapturingLogger : PluginDiagnosticLogger {
        val entries = CopyOnWriteArrayList<PluginDiagnosticLogEntry>()
        override fun log(
            level: PluginLogLevel,
            category: PluginLogCategory,
            pluginId: String?,
            event: String,
            message: String,
            detail: String?,
        ) {
            entries.add(PluginDiagnosticLogEntry(0L, level, category, pluginId, event, message, detail))
        }

        override fun snapshot(pluginId: String?, limit: Int): List<PluginDiagnosticLogEntry> = entries.toList()
        override fun entryCount(pluginId: String?): Int = entries.size
        override fun clear(pluginId: String?) = entries.clear()
    }
}
