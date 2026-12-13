package com.amplayer.navidrome.core.playback

import android.net.TestStringUri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.cache.InMemoryAdaptivePrefetchCache
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import com.amplayer.navidrome.core.playback.cache.ResolvedPluginStreamTelemetry
import com.amplayer.navidrome.core.playback.cache.StreamResolvingDataSourceFactory
import com.amplayer.navidrome.core.playback.cache.SubsonicResolvingDataSourceFactory
import com.amplayer.navidrome.core.playback.network.NasResilientLoadErrorPolicy
import com.amplayer.navidrome.core.playback.stream.AdaptiveMediaUrlExpiredException
import com.amplayer.navidrome.core.playback.stream.AudioExtractorsFactory
import com.amplayer.navidrome.core.playback.stream.DrmCallbackStageException
import com.amplayer.navidrome.core.playback.stream.DrmHttpTimeouts
import com.amplayer.navidrome.core.playback.stream.DrmKeySessionMetadata
import com.amplayer.navidrome.core.playback.stream.DrmKeySessionMetadataStore
import com.amplayer.navidrome.core.playback.stream.DrmNetworkStage
import com.amplayer.navidrome.core.playback.stream.DrmRequestPhase
import com.amplayer.navidrome.core.playback.stream.PlaybackFailureKind
import com.amplayer.navidrome.core.playback.stream.PlaybackFailurePhase
import com.amplayer.navidrome.core.playback.stream.PluginAdaptiveMediaSource
import com.amplayer.navidrome.core.playback.stream.PluginDirectSegmentDataSource
import com.amplayer.navidrome.core.playback.stream.PluginDrmLoadErrorHandlingPolicy
import com.amplayer.navidrome.core.playback.stream.PluginDrmSessionManagerFactory
import com.amplayer.navidrome.core.playback.stream.PluginMediaDrmCallback
import com.amplayer.navidrome.core.playback.stream.classifyPlaybackFailure
import com.amplayer.navidrome.core.playback.stream.classifyPlaybackPhase
import com.amplayer.navidrome.core.playback.stream.safePlaybackMessage
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.HostAccessDecision
import com.amplayer.navidrome.core.source.PluginDrmConfig
import com.amplayer.navidrome.core.source.PluginDrmLicenseRequest
import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginDrmScheme
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLocalHelperUnavailableException
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamMediaFormat
import com.amplayer.navidrome.core.source.StreamResolutionHints
import com.amplayer.navidrome.core.source.StreamUrlResolver
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.PluginOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.PluginOutboundBlockedException
import com.amplayer.navidrome.core.subsonic.ResolvedMediaUrl
import com.amplayer.navidrome.core.subsonic.ServerRepository
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.cert.CertificateException
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLHandshakeException
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@UnstableApi
class Stage4AdaptiveDrmAndHandoffTest {

    private val pluginServerId = ServerId.forPlugin("stage4_test_plugin")

    @Test
    fun adaptiveChildModePlanBypassesCacheForHlsDashDrmAndSkipsInjectedDurationForPreviews() {
        val hlsDrm = ResolvedStreamMedia(
            uri = "https://cdn.example.com/master.m3u8",
            audioByteCachePolicy = StreamCachePolicy.ALLOW,
            drm = PluginDrmConfig(scheme = PluginDrmScheme.WIDEVINE, licenseUrl = "https://lic.example.com/wv"),
        )
        val hlsDrmPlan = PluginAdaptiveMediaSource.selectChildMode(hlsDrm)
        assertEquals(StreamMediaFormat.HLS, hlsDrmPlan.format)
        assertTrue(hlsDrmPlan.bypassSimpleCache)
        assertTrue(hlsDrmPlan.requiresDrmSessionManager)
        assertTrue(hlsDrmPlan.injectCatalogDurationFallback)

        val dashClear = ResolvedStreamMedia(
            uri = "https://cdn.example.com/stream.mpd",
            audioByteCachePolicy = StreamCachePolicy.ALLOW,
        )
        val dashPlan = PluginAdaptiveMediaSource.selectChildMode(dashClear)
        assertEquals(StreamMediaFormat.DASH, dashPlan.format)
        assertTrue(dashPlan.bypassSimpleCache)
        assertFalse(dashPlan.requiresDrmSessionManager)

        val previewClip = ResolvedStreamMedia(
            uri = "https://cdn.example.com/preview_30s.m4a",
            isPreview = true,
            audioByteCachePolicy = StreamCachePolicy.NO_STORE,
        )
        val previewPlan = PluginAdaptiveMediaSource.selectChildMode(previewClip)
        assertEquals(StreamMediaFormat.PROGRESSIVE, previewPlan.format)
        assertTrue(previewPlan.bypassSimpleCache)
        assertFalse("Preview clip must not inject full song metadata duration", previewPlan.injectCatalogDurationFallback)

        val cacheableProgressive = ResolvedStreamMedia(
            uri = "https://cdn.example.com/song.flac",
            audioByteCachePolicy = StreamCachePolicy.ALLOW,
        )
        val progPlan = PluginAdaptiveMediaSource.selectChildMode(cacheableProgressive)
        assertEquals(StreamMediaFormat.PROGRESSIVE, progPlan.format)
        assertFalse(progPlan.bypassSimpleCache)
        assertFalse(progPlan.requiresDrmSessionManager)
        assertTrue(progPlan.injectCatalogDurationFallback)
    }

    @Test
    fun pluginMediaDrmCallbackHandlesDirectHttpProvisioningAndLicenseWithGuardAndPluginHook() {
        val server = MockWebServer()
        val provisionResponseBytes = "provision-cert-ok".toByteArray()
        val directLicenseBytes = "direct-widevine-license".toByteArray()
        server.enqueue(MockResponse().setResponseCode(200).setBody(String(provisionResponseBytes)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(String(directLicenseBytes)))
        server.start()
        try {
            val guard = object : PluginOutboundUrlGuard {
                override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
                    PluginNetworkPolicy(allowedHosts = listOf("127.0.0.1"), allowPrivateNetwork = true)
            }
            val guardedClient = PluginOkHttpClientFactory.create(
                appVersionName = "2.0.38",
                outboundUrlGuard = guard,
            )

            val directConfig = PluginDrmConfig(
                scheme = PluginDrmScheme.WIDEVINE,
                licenseUrl = "http://127.0.0.1:${server.port}/wv/license",
                licenseHeaders = mapOf("X-License-Auth" to "secret-token"),
                serverCertificateBase64 = Base64.getEncoder().encodeToString("cert-bytes".toByteArray()),
            )
            assertArrayEquals(
                "cert-bytes".toByteArray(),
                PluginDrmSessionManagerFactory.decodeServerCertificate(directConfig.serverCertificateBase64),
            )
            assertEquals(C.WIDEVINE_UUID, PluginDrmSessionManagerFactory.uuidFor(PluginDrmScheme.WIDEVINE))
            assertEquals(C.CLEARKEY_UUID, PluginDrmSessionManagerFactory.uuidFor(PluginDrmScheme.CLEARKEY))

            val directCallback = PluginMediaDrmCallback(
                serverId = pluginServerId,
                drmConfig = directConfig,
                pluginOkHttpClient = guardedClient,
                uriParser = ::TestStringUri,
            )

            // 1. Provisioning POST
            val provOut = directCallback.executeProvisionRequest(
                C.WIDEVINE_UUID,
                ExoMediaDrm.ProvisionRequest("prov-req".toByteArray(), "http://127.0.0.1:${server.port}/provision"),
            )
            assertArrayEquals(provisionResponseBytes, provOut.data)
            val provRecorded = server.takeRequest()
            assertEquals("POST", provRecorded.method)
            assertTrue(provRecorded.path.orEmpty().contains("signedRequest=prov-req"))

            // 2. Direct license POST with custom headers and stripped internal server ID
            val licOut = directCallback.executeKeyRequest(
                C.WIDEVINE_UUID,
                ExoMediaDrm.KeyRequest("challenge".toByteArray(), "", ExoMediaDrm.KeyRequest.REQUEST_TYPE_INITIAL),
            )
            assertArrayEquals(directLicenseBytes, licOut.data)
            val licRecorded = server.takeRequest()
            assertEquals("POST", licRecorded.method)
            assertEquals("secret-token", licRecorded.getHeader("X-License-Auth"))
            assertNull(licRecorded.getHeader(com.amplayer.navidrome.core.source.INTERNAL_PLUGIN_SERVER_ID_HEADER))

            // 3. Blocked license host fails cleanly
            val blockedCallback = PluginMediaDrmCallback(
                serverId = pluginServerId,
                drmConfig = PluginDrmConfig(
                    scheme = PluginDrmScheme.WIDEVINE,
                    licenseUrl = "https://disallowed.example.invalid/wv",
                ),
                pluginOkHttpClient = guardedClient,
                uriParser = ::TestStringUri,
            )
            try {
                blockedCallback.executeKeyRequest(
                    C.WIDEVINE_UUID,
                    ExoMediaDrm.KeyRequest("c".toByteArray(), "", ExoMediaDrm.KeyRequest.REQUEST_TYPE_INITIAL),
                )
                fail("Expected MediaDrmCallbackException for blocked license host")
            } catch (_: MediaDrmCallbackException) {
                // expected
            }

            // 4. Plugin license hook delegation
            val capturedReq = AtomicReference<PluginDrmLicenseRequest>()
            val hookLicense = "hook-clearkey-license".toByteArray()
            val hookResolver = object : PluginDrmLicenseResolver {
                override suspend fun acquireDrmLicense(
                    serverId: ServerId,
                    request: PluginDrmLicenseRequest,
                ): Result<ByteArray> {
                    capturedReq.set(request)
                    return Result.success(hookLicense)
                }
            }
            val hookCallback = PluginMediaDrmCallback(
                serverId = pluginServerId,
                drmConfig = PluginDrmConfig(
                    scheme = PluginDrmScheme.CLEARKEY,
                    usePluginLicenseHook = true,
                    keyRequestContextJson = """{"songId":"123"}""",
                ),
                pluginOkHttpClient = guardedClient,
                drmLicenseResolver = hookResolver,
                uriParser = ::TestStringUri,
            )
            val hookOut = hookCallback.executeKeyRequest(
                C.CLEARKEY_UUID,
                ExoMediaDrm.KeyRequest("ck-challenge".toByteArray(), "https://default.example/ck", ExoMediaDrm.KeyRequest.REQUEST_TYPE_RENEWAL),
            )
            assertArrayEquals(hookLicense, hookOut.data)
            assertEquals(PluginDrmScheme.CLEARKEY, capturedReq.get().scheme)
            assertEquals("renewal", capturedReq.get().requestType)
            assertEquals("""{"songId":"123"}""", capturedReq.get().contextJson)
            assertEquals(
                Base64.getEncoder().encodeToString("ck-challenge".toByteArray()),
                capturedReq.get().keyRequestBase64,
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun streamResolvingAllowsDrmDoesSingle410ReResolveAndInvalidates30sPreviewHandoff() = runBlocking {
        val paired = AtomicBoolean(false)
        val resolveCalls = AtomicInteger(0)
        val resolver = object : StreamUrlResolver {
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia {
                val n = resolveCalls.incrementAndGet()
                return if (!paired.get()) {
                    ResolvedStreamMedia(
                        uri = "https://preview.example.com/clip30s_$n.m4a",
                        isPreview = true,
                        cachePolicy = StreamCachePolicy.NO_STORE,
                        audioByteCachePolicy = StreamCachePolicy.NO_STORE,
                    )
                } else {
                    ResolvedStreamMedia(
                        uri = "http://127.0.0.1:17861/audio/ticket_$n.m4a",
                        isPreview = false,
                        mimeType = "audio/mp4",
                        actualQuality = AudioQualityTier.LOSSLESS,
                        sampleRateHz = 48_000,
                        cachePolicy = StreamCachePolicy.NO_STORE,
                        audioByteCachePolicy = StreamCachePolicy.NO_STORE,
                    )
                }
            }
        }
        val factory = createStreamResolvingFactory(
            resolver = resolver,
            capabilities = SourceCapabilities.DELEGATED_DRM_DEFAULT,
        )
        val req = PlaybackStreamRequest(
            serverId = pluginServerId,
            songId = "song-440",
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = AudioQualityTier.LOSSLESS,
        )

        // 1. Even with DELEGATED_DRM capabilities, resolvePluginStream must NOT return null anymore.
        val preview = factory.resolvePluginStream(req)
        assertNotNull(preview)
        assertTrue(preview!!.isPreview)
        assertEquals(true, factory.peekResolvedStreamTelemetry(req)?.isPreview)

        // Within 30s handoff window, pairing code is saved -> invalidateCachedStreams MUST clear handoff + telemetry!
        paired.set(true)
        factory.invalidateCachedStreams(pluginServerId)
        assertNull(factory.peekResolvedStreamTelemetry(req))

        val pairedStream = factory.resolvePluginStream(req)
        assertNotNull(pairedStream)
        assertFalse(pairedStream!!.isPreview)
        assertTrue(pairedStream.uri.startsWith("http://127.0.0.1:17861/audio/"))
        assertEquals(false, factory.peekResolvedStreamTelemetry(req)?.isPreview)

        // 2. HTTP 410 triggers strictly 1 forced re-resolve and succeeds on 2nd attempt
        val openAttempts = AtomicInteger(0)
        val resolvesBefore410 = resolveCalls.get()
        val openedUri = factory.executePluginOpenWithReResolve(req) { resolved, _ ->
            val attempt = openAttempts.incrementAndGet()
            if (attempt == 1) {
                throw HttpDataSource.InvalidResponseCodeException(
                    410,
                    "Gone",
                    IOException("ticket expired"),
                    emptyMap(),
                    DataSpec(TestStringUri(resolved.uri)),
                    ByteArray(0),
                )
            }
            resolved.uri
        }
        assertEquals(2, openAttempts.get())
        assertEquals("Expected strictly 1 forced re-resolve after HTTP 410", resolvesBefore410 + 1, resolveCalls.get())
        assertTrue(openedUri.startsWith("http://127.0.0.1:17861/audio/ticket_"))
    }

    @Test
    fun nasLoadErrorPolicyAndDiagnosticsFailFastOnLocalHelperAndDistinguishContainerVsDecoder() {
        val helperEx = PluginLocalHelperUnavailableException("127.0.0.1", 17861)
        assertFalse(NasResilientLoadErrorPolicy.isRetryableException(helperEx))
        assertEquals(C.TIME_UNSET, NasResilientLoadErrorPolicy.computeRetryDelayMs(helperEx, errorCount = 1))

        val blockedEx = PluginOutboundBlockedException(pluginServerId, HostAccessDecision.BLOCKED_PRIVATE_NETWORK, "blocked")
        assertFalse(NasResilientLoadErrorPolicy.isRetryableException(blockedEx))

        val pluginEx = PluginSourceException(PluginErrorCode.NETWORK, "连接不到本机播放助手，请打开助手并检查配对码。")
        assertFalse(NasResilientLoadErrorPolicy.isRetryableException(pluginEx))

        val containerErr = object : PlaybackException(
            "container unsupported",
            UnrecognizedInputFormatException("no sniff match", TestStringUri("http://127.0.0.1:17861/a.m4a"), emptyList()),
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            android.os.Bundle.EMPTY,
            0L,
        ) {}
        assertEquals(PlaybackFailureKind.CONTAINER_PROBE_FAILED, classifyPlaybackFailure(containerErr))

        val decoderErr = object : PlaybackException(
            "decoder failed",
            IllegalStateException("codec init error"),
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            android.os.Bundle.EMPTY,
            0L,
        ) {}
        assertEquals(PlaybackFailureKind.DECODER_FAILED, classifyPlaybackFailure(decoderErr))

        val wrappedHelperErr = object : PlaybackException(
            "connect refused",
            helperEx,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            android.os.Bundle.EMPTY,
            0L,
        ) {}
        assertEquals(PlaybackFailureKind.LOCAL_HELPER_UNAVAILABLE, classifyPlaybackFailure(wrappedHelperErr))
        assertEquals(PluginLocalHelperUnavailableException.MESSAGE_ZH, wrappedHelperErr.safePlaybackMessage("zh-CN"))
        assertEquals(PluginLocalHelperUnavailableException.MESSAGE_EN, wrappedHelperErr.safePlaybackMessage("en-US"))
    }

    @Test
    fun mergePluginStreamTelemetryPrefersDecodedFormatForAlacAndNeverFabricatesAacBitrate() {
        val pluginMp4 = ResolvedPluginStreamTelemetry(
            actualQuality = AudioQualityTier.LOSSLESS,
            mimeType = "audio/mp4",
            bitrateBps = null,
            sampleRateHz = 48_000,
            bitDepth = 16,
            isPreview = false,
        )
        val decodedAlac = PlaybackAudioInput(
            mimeType = "audio/alac",
            bitrateBps = null,
            sampleRateHz = 48_000,
            channelCount = 2,
            bitDepth = 16,
        )
        val mergedAlac = mergePluginStreamTelemetry(decodedAlac, pluginMp4)!!
        assertEquals("audio/alac", mergedAlac.mimeType)
        assertEquals("audio/mp4", mergedAlac.containerMimeType)
        assertEquals(48_000, mergedAlac.sampleRateHz)
        assertNull(mergedAlac.bitrateBps)

        val decodedAac = PlaybackAudioInput(
            mimeType = "audio/mp4a-latm",
            bitrateBps = null,
            sampleRateHz = 44_100,
            channelCount = 2,
        )
        val mergedAac = mergePluginStreamTelemetry(
            decodedAac,
            ResolvedPluginStreamTelemetry(
                actualQuality = AudioQualityTier.HIGH,
                mimeType = "audio/mp4",
                bitrateBps = null,
                sampleRateHz = 44_100,
            ),
        )!!
        assertEquals("audio/mp4a-latm", mergedAac.mimeType)
        assertNull("AAC without observed bitrate must remain unknown, never hardcoded 320kbps", mergedAac.bitrateBps)
    }

    @Test
    fun audioExtractorsFactoryPreservesFragmentedMp4WithoutCustomHijackAndDrmSkipsFfmpeg() {
        val fmp4 = FragmentedMp4Extractor(androidx.media3.extractor.text.SubtitleParser.Factory.UNSUPPORTED)
        val extractors = AudioExtractorsFactory(
            defaults = androidx.media3.extractor.ExtractorsFactory { arrayOf(fmp4) },
        ).createExtractors()
        assertTrue(
            "AudioExtractorsFactory must preserve FragmentedMp4Extractor from defaults",
            extractors.any { it === fmp4 },
        )

        // Build minimal fragmented MP4 header: ftyp(iso5) + empty moov containing mvex (no sidx, unknown length)
        val ftyp = box("ftyp", "iso5\u0000\u0000\u0002\u0000iso5iso6mp41".toByteArray(Charsets.ISO_8859_1))
        val mvex = box("mvex", ByteArray(8))
        val moov = box("moov", mvex)
        val bytes = ftyp + moov

        fun openInput() = DefaultExtractorInput(
            object : androidx.media3.common.DataReader {
                private val stream = ByteArrayInputStream(bytes)
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = stream.read(buffer, offset, length)
            },
            0L,
            C.LENGTH_UNSET.toLong(),
        )

        // Custom extractors placed before DefaultExtractorsFactory must NOT falsely sniff fMP4
        for (extractor in extractors) {
            if (extractor !== fmp4) {
                assertFalse(
                    "${extractor.javaClass.simpleName} must not hijack fragmented MP4 stream",
                    extractor.sniff(openInput()),
                )
            }
        }

        // Encrypted / DRM formats must never be diverted to FFmpeg or rejected for truncation
        assertFalse(
            com.amplayer.navidrome.core.playback.dsp.shouldRejectTruncatedPlatformOutput(
                sourceBitDepth = 24,
                outputPcmEncoding = C.ENCODING_PCM_16BIT,
                cryptoType = C.CRYPTO_TYPE_FRAMEWORK,
                drmInitDataPresent = true,
                supportsHighPrecisionSink = { true },
                ffmpegSupport = { androidx.media3.exoplayer.RendererCapabilities.create(C.FORMAT_HANDLED) },
            ),
        )
        val encryptedFormat = Format.Builder()
            .setSampleMimeType("audio/mp4a-latm")
            .setCryptoType(C.CRYPTO_TYPE_FRAMEWORK)
            .build()
        val platformHandled = androidx.media3.exoplayer.RendererCapabilities.create(C.FORMAT_HANDLED)
        assertEquals(
            platformHandled,
            com.amplayer.navidrome.core.playback.dsp.preferFullWidthFfmpeg(
                format = encryptedFormat,
                platformSupport = platformHandled,
                supportsPcm32 = { true },
                ffmpegSupport = { platformHandled },
            ),
        )
    }

    @Test
    fun drmProvisioningTlsStallAndResponseTimeoutEnforceBoundedRetriesRedactionAndZeroLicenseHookCalls() {
        // Default provisioning budget: 2 attempts * 10s callTimeout + 1s backoff = 21s (within 20-25s).
        val defaultWorstCaseMs =
            PluginMediaDrmCallback.DEFAULT_PROVISION_CALL_TIMEOUT_MS *
                (PluginDrmLoadErrorHandlingPolicy.DEFAULT_MAX_RETRY_COUNT + 1) +
                PluginDrmLoadErrorHandlingPolicy.DEFAULT_RETRY_BACKOFF_MS
        assertTrue(
            "Default provisioning budget ($defaultWorstCaseMs ms) must stay inside 20-25s",
            defaultWorstCaseMs in 20_000L..25_000L,
        )

        val licenseHookCalls = AtomicInteger(0)
        val hookResolver = object : PluginDrmLicenseResolver {
            override suspend fun acquireDrmLicense(
                serverId: ServerId,
                request: PluginDrmLicenseRequest,
            ): Result<ByteArray> {
                licenseHookCalls.incrementAndGet()
                return Result.success("unexpected".toByteArray())
            }
        }
        val guard = object : PluginOutboundUrlGuard {
            override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
                PluginNetworkPolicy(allowedHosts = listOf("127.0.0.1"), allowPrivateNetwork = true)
        }
        val guardedClient = PluginOkHttpClientFactory.create(
            appVersionName = "2.0.39",
            outboundUrlGuard = guard,
        )

        // 1. Simulated TLS handshake stall: accepts TCP socket and never sends TLS ServerHello.
        val silentTlsServer = ServerSocket(0)
        val acceptedSockets = Collections.synchronizedList(mutableListOf<Socket>())
        val acceptThread = Thread {
            while (!silentTlsServer.isClosed) {
                runCatching { silentTlsServer.accept() }.getOrNull()?.let { acceptedSockets.add(it) }
            }
        }.apply { isDaemon = true; start() }

        val tlsLogs = Collections.synchronizedList(mutableListOf<String>())
        val secretQuery = "secretQuery=device-token-999"
        val secretSignedPayload = "signed-device-cert-request-xyz-account-42"
        val fastTimeouts = DrmHttpTimeouts(
            connectTimeoutMs = 400L,
            readTimeoutMs = 300L,
            writeTimeoutMs = 300L,
            callTimeoutMs = 450L,
            retryOnConnectionFailure = false,
        )
        val policy = PluginDrmLoadErrorHandlingPolicy(maxRetryCount = 1, retryBackoffMs = 40L)
        assertEquals(1, policy.getMinimumLoadableRetryCount(C.DATA_TYPE_DRM))

        try {
            val callback = PluginMediaDrmCallback(
                serverId = pluginServerId,
                drmConfig = PluginDrmConfig(
                    scheme = PluginDrmScheme.WIDEVINE,
                    usePluginLicenseHook = true,
                    keyRequestContextJson = """{"account":"secret-account-id","device":"rmx-secret"}""",
                ),
                pluginOkHttpClient = guardedClient,
                drmLicenseResolver = hookResolver,
                provisionTimeouts = fastTimeouts,
                uriParser = ::TestStringUri,
                diagnosticsLogger = { tlsLogs += it },
            )
            val provisionReq = ExoMediaDrm.ProvisionRequest(
                secretSignedPayload.toByteArray(Charsets.UTF_8),
                "https://127.0.0.1:${silentTlsServer.localPort}/provision?$secretQuery",
            )

            // Simulate Media3 DefaultDrmSession retry loop using PluginDrmLoadErrorHandlingPolicy.
            var errorCount = 0
            var lastStageError: DrmCallbackStageException? = null
            val startedMs = System.nanoTime() / 1_000_000L
            while (true) {
                try {
                    callback.executeProvisionRequest(C.WIDEVINE_UUID, provisionReq)
                    fail("Expected TLS handshake stall to time out")
                } catch (ex: MediaDrmCallbackException) {
                    assertTrue("Response headers must be redacted", ex.responseHeaders.isEmpty())
                    val stageEx = ex.cause as? DrmCallbackStageException
                    assertNotNull("Expected DrmCallbackStageException", stageEx)
                    lastStageError = stageEx
                    assertEquals(DrmRequestPhase.PROVISIONING, stageEx!!.phase)
                    assertEquals(DrmNetworkStage.TLS, stageEx.networkStage)
                    assertFalse("Timeout must not be marked externally canceled", stageEx.isCanceled)
                    errorCount++
                    val retryDelay = PluginDrmLoadErrorHandlingPolicy.computeRetryDelayMs(
                        exception = stageEx,
                        errorCount = errorCount,
                        maxRetryCount = 1,
                        retryBackoffMs = 40L,
                    )
                    if (retryDelay == C.TIME_UNSET) break
                    assertEquals(40L, retryDelay)
                }
            }
            val totalElapsedMs = (System.nanoTime() / 1_000_000L) - startedMs
            assertEquals("Expected strictly 1 retry (2 total attempts)", 2, errorCount)
            assertTrue("Total bounded retry elapsed ($totalElapsedMs ms) should stay short", totalElapsedMs < 4_000L)
            assertEquals("Provisioning failure must NEVER invoke plugin license hook", 0, licenseHookCalls.get())
            assertNotNull(lastStageError)

            assertEquals(2, tlsLogs.size)
            assertTrue(tlsLogs[0].contains("phase=PROVISIONING"))
            assertTrue(tlsLogs[0].contains("stage=TLS"))
            assertTrue(tlsLogs[0].contains("attempt=1"))
            assertTrue(tlsLogs[1].contains("attempt=2"))
            assertTrue(tlsLogs[1].contains("retries=1"))
            val combinedTlsLogs = tlsLogs.joinToString("\n")
            for (forbidden in listOf(
                "127.0.0.1",
                "provision",
                secretQuery,
                secretSignedPayload,
                "secret-account-id",
                "rmx-secret",
                "https://",
            )) {
                assertFalse("Provisioning log leaked '$forbidden': $combinedTlsLogs", combinedTlsLogs.contains(forbidden))
            }
        } finally {
            runCatching { silentTlsServer.close() }
            acceptedSockets.forEach { runCatching { it.close() } }
            acceptThread.interrupt()
        }

        // 2. Simulated HTTP response timeout (server accepts HTTP POST, never responds).
        val slowHttpServer = MockWebServer()
        slowHttpServer.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        slowHttpServer.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        slowHttpServer.start()
        val httpLogs = Collections.synchronizedList(mutableListOf<String>())
        try {
            val callback = PluginMediaDrmCallback(
                serverId = pluginServerId,
                drmConfig = PluginDrmConfig(
                    scheme = PluginDrmScheme.WIDEVINE,
                    usePluginLicenseHook = true,
                ),
                pluginOkHttpClient = guardedClient,
                drmLicenseResolver = hookResolver,
                provisionTimeouts = fastTimeouts,
                uriParser = ::TestStringUri,
                diagnosticsLogger = { httpLogs += it },
            )
            val provisionReq = ExoMediaDrm.ProvisionRequest(
                secretSignedPayload.toByteArray(Charsets.UTF_8),
                "http://127.0.0.1:${slowHttpServer.port}/provision?$secretQuery",
            )
            var attempts = 0
            while (true) {
                try {
                    callback.executeProvisionRequest(C.WIDEVINE_UUID, provisionReq)
                    fail("Expected HTTP response timeout")
                } catch (ex: MediaDrmCallbackException) {
                    val stageEx = ex.cause as DrmCallbackStageException
                    assertEquals(DrmRequestPhase.PROVISIONING, stageEx.phase)
                    assertEquals(DrmNetworkStage.HTTP, stageEx.networkStage)
                    attempts++
                    val delayMs = PluginDrmLoadErrorHandlingPolicy.computeRetryDelayMs(stageEx, attempts, 1, 40L)
                    if (delayMs == C.TIME_UNSET) break
                }
            }
            assertEquals(2, attempts)
            assertEquals(0, licenseHookCalls.get())
            assertTrue(httpLogs.all { it.contains("phase=PROVISIONING") && it.contains("stage=HTTP") })
            assertFalse(httpLogs.joinToString("\n").contains(secretSignedPayload))
        } finally {
            slowHttpServer.shutdown()
        }
    }

    @Test
    fun provisionedDeviceLicenseFailureNeverMisreportsAs6002AndMalformedUrlsAreWrapped() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("provision-ok"))
        server.enqueue(MockResponse().setResponseCode(403).setBody("denied-secret-body"))
        server.start()
        val logs = Collections.synchronizedList(mutableListOf<String>())
        try {
            val guard = object : PluginOutboundUrlGuard {
                override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
                    PluginNetworkPolicy(allowedHosts = listOf("127.0.0.1"), allowPrivateNetwork = true)
            }
            val guardedClient = PluginOkHttpClientFactory.create(
                appVersionName = "2.0.39",
                outboundUrlGuard = guard,
            )
            val callback = PluginMediaDrmCallback(
                serverId = pluginServerId,
                drmConfig = PluginDrmConfig(
                    scheme = PluginDrmScheme.WIDEVINE,
                    licenseUrl = "http://127.0.0.1:${server.port}/wv/license?token=secret-license-tok",
                    licenseHeaders = mapOf("Authorization" to "Bearer top-secret-jwt"),
                ),
                pluginOkHttpClient = guardedClient,
                uriParser = ::TestStringUri,
                diagnosticsLogger = { logs += it },
            )

            // Provisioning succeeds
            val provResp = callback.executeProvisionRequest(
                C.WIDEVINE_UUID,
                ExoMediaDrm.ProvisionRequest("prov-ok".toByteArray(), "http://127.0.0.1:${server.port}/prov"),
            )
            assertArrayEquals("provision-ok".toByteArray(), provResp.data)

            // License returns HTTP 403 -> must fail fast (no retry) and never map to 6002
            try {
                callback.executeKeyRequest(
                    C.WIDEVINE_UUID,
                    ExoMediaDrm.KeyRequest("challenge-secret".toByteArray(), "", ExoMediaDrm.KeyRequest.REQUEST_TYPE_INITIAL),
                )
                fail("Expected HTTP 403 license rejection")
            } catch (ex: MediaDrmCallbackException) {
                val stageEx = ex.cause as DrmCallbackStageException
                assertEquals(DrmRequestPhase.LICENSE, stageEx.phase)
                assertEquals(403, stageEx.httpStatusCode)
                assertEquals(
                    "HTTP 403 license denial must not retry",
                    C.TIME_UNSET,
                    PluginDrmLoadErrorHandlingPolicy.computeRetryDelayMs(stageEx, errorCount = 1),
                )
                val playbackEx = object : PlaybackException(
                    "license denied",
                    stageEx,
                    PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
                    android.os.Bundle.EMPTY,
                    0L,
                ) {}
                assertEquals(PlaybackFailureKind.DRM_LICENSE_DENIED, classifyPlaybackFailure(playbackEx))
                assertEquals(PlaybackFailurePhase.LICENSE, classifyPlaybackPhase(playbackEx))
                val msg = playbackEx.safePlaybackMessage()
                assertTrue("Expected 6004 in license error message: $msg", msg.contains("6004"))
                assertFalse("License failure must NEVER report 6002: $msg", msg.contains("6002"))
            }

            val allLogs = logs.joinToString("\n")
            assertTrue(allLogs.contains("phase=PROVISIONING") && allLogs.contains("result=ok"))
            assertTrue(allLogs.contains("phase=LICENSE") && allLogs.contains("httpStatus=403"))
            assertFalse(allLogs.contains("top-secret-jwt"))
            assertFalse(allLogs.contains("secret-license-tok"))
            assertFalse(allLogs.contains("denied-secret-body"))

            // Malformed non-HTTP URLs must throw MediaDrmCallbackException (not raw IllegalArgumentException)
            // and MUST NOT leak raw URL, query tokens, or signedRequest payload anywhere in the exception chain.
            val secretProvPayload = "signed-device-payload-secret-777"
            val secretProvUrl = "not-a-valid-url://prov.example/cert?token=secret-prov-token-888"
            try {
                callback.executeProvisionRequest(
                    C.WIDEVINE_UUID,
                    ExoMediaDrm.ProvisionRequest(secretProvPayload.toByteArray(), secretProvUrl),
                )
                fail("Expected MediaDrmCallbackException for malformed provision URL")
            } catch (ex: MediaDrmCallbackException) {
                val allMessages = generateSequence<Throwable>(ex) { it.cause }
                    .mapNotNull { it.message }
                    .joinToString("\n")
                assertFalse("Malformed provision exception leaked signedRequest payload: $allMessages", allMessages.contains(secretProvPayload))
                assertFalse("Malformed provision exception leaked query token: $allMessages", allMessages.contains("secret-prov-token-888"))
                assertFalse("Malformed provision exception leaked raw URL host: $allMessages", allMessages.contains("prov.example"))
            }
            val secretLicUrl = "ftp://invalid.example/lic?apiKey=secret-lic-key-999"
            val badLicCallback = PluginMediaDrmCallback(
                serverId = pluginServerId,
                drmConfig = PluginDrmConfig(scheme = PluginDrmScheme.WIDEVINE, licenseUrl = secretLicUrl),
                pluginOkHttpClient = guardedClient,
                uriParser = ::TestStringUri,
            )
            try {
                badLicCallback.executeKeyRequest(
                    C.WIDEVINE_UUID,
                    ExoMediaDrm.KeyRequest("c".toByteArray(), "", ExoMediaDrm.KeyRequest.REQUEST_TYPE_INITIAL),
                )
                fail("Expected MediaDrmCallbackException for malformed license URL")
            } catch (ex: MediaDrmCallbackException) {
                val allMessages = generateSequence<Throwable>(ex) { it.cause }
                    .mapNotNull { it.message }
                    .joinToString("\n")
                assertFalse("Malformed license exception leaked query token: $allMessages", allMessages.contains("secret-lic-key-999"))
                assertFalse("Malformed license exception leaked raw URL host: $allMessages", allMessages.contains("invalid.example"))
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun drmCallbackCancelAbortsInFlightProvisionAndHookAndPolicyFailsFastOnCertErrorsAnd6002NeverTriggersFfmpeg() {
        val guard = object : PluginOutboundUrlGuard {
            override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
                PluginNetworkPolicy(allowedHosts = listOf("127.0.0.1"), allowPrivateNetwork = true)
        }
        val guardedClient = PluginOkHttpClientFactory.create(
            appVersionName = "2.0.39",
            outboundUrlGuard = guard,
        )

        // 1. Cancel aborts an in-flight blocking provisioning HTTP call rapidly
        val silentServer = ServerSocket(0)
        val connected = CountDownLatch(1)
        val accepted = AtomicReference<Socket?>()
        val acceptThread = Thread {
            runCatching {
                val s = silentServer.accept()
                accepted.set(s)
                connected.countDown()
            }
        }.apply { isDaemon = true; start() }

        try {
            val callback = PluginMediaDrmCallback(
                serverId = pluginServerId,
                drmConfig = PluginDrmConfig(scheme = PluginDrmScheme.WIDEVINE),
                pluginOkHttpClient = guardedClient,
                provisionTimeouts = DrmHttpTimeouts(
                    connectTimeoutMs = 5_000L,
                    readTimeoutMs = 10_000L,
                    writeTimeoutMs = 10_000L,
                    callTimeoutMs = 10_000L,
                ),
                uriParser = ::TestStringUri,
            )
            val cancelThread = Thread {
                connected.await(2, TimeUnit.SECONDS)
                Thread.sleep(60L)
                callback.cancel()
            }.apply { isDaemon = true; start() }

            val startMs = System.nanoTime() / 1_000_000L
            try {
                callback.executeProvisionRequest(
                    C.WIDEVINE_UUID,
                    ExoMediaDrm.ProvisionRequest("prov".toByteArray(), "https://127.0.0.1:${silentServer.localPort}/prov"),
                )
                fail("Expected canceled provisioning exception")
            } catch (ex: MediaDrmCallbackException) {
                val elapsed = (System.nanoTime() / 1_000_000L) - startMs
                val stageEx = ex.cause as DrmCallbackStageException
                assertTrue("Expected stageEx.isCanceled=true", stageEx.isCanceled)
                assertTrue("Cancel should abort rapidly (<3000ms), took $elapsed ms", elapsed < 3_000L)
                assertEquals(
                    "Canceled DRM call must not be retried",
                    C.TIME_UNSET,
                    PluginDrmLoadErrorHandlingPolicy.computeRetryDelayMs(stageEx, errorCount = 1),
                )
            }
            cancelThread.join(1_000L)
        } finally {
            runCatching { silentServer.close() }
            runCatching { accepted.get()?.close() }
            acceptThread.interrupt()
        }

        // 2. Cancel aborts an in-flight plugin license hook coroutine
        val hookStarted = CountDownLatch(1)
        val slowHookResolver = object : PluginDrmLicenseResolver {
            override suspend fun acquireDrmLicense(
                serverId: ServerId,
                request: PluginDrmLicenseRequest,
            ): Result<ByteArray> {
                hookStarted.countDown()
                delay(10_000L)
                return Result.success("late".toByteArray())
            }
        }
        val hookCallback = PluginMediaDrmCallback(
            serverId = pluginServerId,
            drmConfig = PluginDrmConfig(scheme = PluginDrmScheme.WIDEVINE, usePluginLicenseHook = true),
            pluginOkHttpClient = guardedClient,
            drmLicenseResolver = slowHookResolver,
            licenseTimeoutMs = 10_000L,
            uriParser = ::TestStringUri,
        )
        Thread {
            hookStarted.await(2, TimeUnit.SECONDS)
            Thread.sleep(40L)
            hookCallback.cancel()
        }.apply { isDaemon = true; start() }
        try {
            hookCallback.executeKeyRequest(
                C.WIDEVINE_UUID,
                ExoMediaDrm.KeyRequest("chal".toByteArray(), "", ExoMediaDrm.KeyRequest.REQUEST_TYPE_INITIAL),
            )
            fail("Expected canceled plugin hook exception")
        } catch (ex: MediaDrmCallbackException) {
            val stageEx = ex.cause as DrmCallbackStageException
            assertTrue(stageEx.isCanceled)
            assertEquals(C.TIME_UNSET, PluginDrmLoadErrorHandlingPolicy.computeRetryDelayMs(stageEx, 1))
        }

        // 3. TLS certificate error must NOT retry
        val certFailure = DrmCallbackStageException(
            phase = DrmRequestPhase.PROVISIONING,
            networkStage = DrmNetworkStage.TLS,
            attempt = 1,
            elapsedMs = 120L,
            rootCauseName = "SSLHandshakeException",
            cause = SSLHandshakeException("cert invalid").apply { initCause(CertificateException("untrusted")) },
        )
        assertEquals(C.TIME_UNSET, PluginDrmLoadErrorHandlingPolicy.computeRetryDelayMs(certFailure, errorCount = 1))

        // 4. 6002 and 6004 must NEVER trigger FFmpeg software decoder retry
        val aacFormat = Format.Builder().setSampleMimeType("audio/mp4a-latm").build()
        val exoCtor = ExoPlaybackException::class.java.declaredConstructors.single { it.parameterCount == 11 }.apply {
            isAccessible = true
        }
        val drm6002RendererEx = exoCtor.newInstance(
            "drm provisioning failed",
            IOException("drm provisioning failed"),
            PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
            ExoPlaybackException.TYPE_RENDERER,
            MEDIA_CODEC_AUDIO_RENDERER,
            0,
            aacFormat,
            C.FORMAT_HANDLED,
            null,
            0L,
            false,
        ) as ExoPlaybackException
        assertNull("6002 must never trigger FFmpeg software retry", drm6002RendererEx.ffmpegRetryFormat())
        val drm6004RendererEx = exoCtor.newInstance(
            "drm license failed",
            IOException("drm license failed"),
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
            ExoPlaybackException.TYPE_RENDERER,
            MEDIA_CODEC_AUDIO_RENDERER,
            0,
            aacFormat,
            C.FORMAT_HANDLED,
            null,
            0L,
            false,
        ) as ExoPlaybackException
        assertNull("6004 must never trigger FFmpeg software retry", drm6004RendererEx.ffmpegRetryFormat())
    }

    @Test
    fun drmKeySessionMetadataStoreParsesPsshKeyIdsAndCorrelatesByChallenge() {
        val kidBytes = ByteArray(16) { (it + 1).toByte() }
        val expectedKidHex = "0102030405060708090a0b0c0d0e0f10"
        val widevineProto = byteArrayOf(0x12, 0x10) + kidBytes
        val psshBody = ByteBuffer.allocate(4 + 16 + 4 + widevineProto.size)
            .putInt(0) // version 0
            .put(ByteArray(16)) // systemId
            .putInt(widevineProto.size)
            .put(widevineProto)
            .array()
        val psshBox = box("pssh", psshBody)

        assertEquals(listOf(expectedKidHex), DrmKeySessionMetadataStore.extractKeyIdsFromPssh(psshBox))

        val store = DrmKeySessionMetadataStore()
        val challenge1 = "challenge-payload-1".toByteArray()
        val meta1 = DrmKeySessionMetadata(
            initDataBase64 = Base64.getEncoder().encodeToString(psshBox),
            keyIds = listOf(expectedKidHex),
            keyServerUrl = "https://lic.example.com/key1",
        )
        val kid2Bytes = ByteArray(16) { (0xA0 + it).toByte() }
        val expectedKid2Hex = "a0a1a2a3a4a5a6a7a8a9aaabacadaeaf"
        val widevineProto2 = byteArrayOf(0x12, 0x10) + kid2Bytes
        val psshBody2 = ByteBuffer.allocate(4 + 16 + 4 + widevineProto2.size)
            .putInt(0)
            .put(ByteArray(16))
            .putInt(widevineProto2.size)
            .put(widevineProto2)
            .array()
        val psshBox2 = box("pssh", psshBody2)
        val challenge2 = "challenge-payload-2".toByteArray()
        val meta2 = DrmKeySessionMetadata(
            initDataBase64 = Base64.getEncoder().encodeToString(psshBox2),
            keyIds = listOf(expectedKid2Hex),
            keyServerUrl = "https://lic.example.com/key2",
        )
        store.record(challenge1, meta1)
        store.record(challenge2, meta2)

        // End-to-end multi-key correlation through PluginMediaDrmCallback -> PluginDrmLicenseRequest
        val capturedRequests = mutableListOf<PluginDrmLicenseRequest>()
        val hookResolver = object : PluginDrmLicenseResolver {
            override suspend fun acquireDrmLicense(
                serverId: ServerId,
                request: PluginDrmLicenseRequest,
            ): Result<ByteArray> {
                capturedRequests += request
                return Result.success("license-ok".toByteArray())
            }
        }
        val callback = PluginMediaDrmCallback(
            serverId = pluginServerId,
            drmConfig = PluginDrmConfig(
                scheme = PluginDrmScheme.WIDEVINE,
                licenseUrl = "https://lic.example.com/stream-default",
                multiSession = true,
                usePluginLicenseHook = true,
                keyRequestContextJson = """{"track":"t1"}""",
            ),
            pluginOkHttpClient = OkHttpClient(),
            drmLicenseResolver = hookResolver,
            uriParser = ::TestStringUri,
            metadataStore = store,
        )
        callback.executeKeyRequest(
            C.WIDEVINE_UUID,
            ExoMediaDrm.KeyRequest(challenge2, "", ExoMediaDrm.KeyRequest.REQUEST_TYPE_INITIAL),
        )
        callback.executeKeyRequest(
            C.WIDEVINE_UUID,
            ExoMediaDrm.KeyRequest(challenge1, "", ExoMediaDrm.KeyRequest.REQUEST_TYPE_INITIAL),
        )
        assertEquals(2, capturedRequests.size)
        assertEquals("https://lic.example.com/stream-default", capturedRequests[0].licenseUrl)
        assertEquals("https://lic.example.com/key2", capturedRequests[0].keyServerUrl)
        assertEquals("https://lic.example.com/key2", capturedRequests[0].defaultUrl)
        assertEquals(meta2.initDataBase64, capturedRequests[0].initDataBase64)
        assertEquals(listOf(expectedKid2Hex), capturedRequests[0].keyIds)

        assertEquals("https://lic.example.com/stream-default", capturedRequests[1].licenseUrl)
        assertEquals("https://lic.example.com/key1", capturedRequests[1].keyServerUrl)
        assertEquals(meta1.initDataBase64, capturedRequests[1].initDataBase64)
        assertEquals(listOf(expectedKidHex), capturedRequests[1].keyIds)
        assertNull("Successful executeKeyRequest should consume entry once complete", store.peek(challenge1))

        // Transient license failure on attempt 1 MUST retain metadata for Media3 retry attempt 2
        val retryChallenge = "challenge-retry-1".toByteArray()
        store.record(retryChallenge, meta1)
        val retryCaptured = mutableListOf<PluginDrmLicenseRequest>()
        val retryAttempt = AtomicInteger(0)
        val retryCallback = PluginMediaDrmCallback(
            serverId = pluginServerId,
            drmConfig = PluginDrmConfig(
                scheme = PluginDrmScheme.WIDEVINE,
                licenseUrl = "https://lic.example.com/stream-default",
                multiSession = true,
                usePluginLicenseHook = true,
            ),
            pluginOkHttpClient = OkHttpClient(),
            drmLicenseResolver = object : PluginDrmLicenseResolver {
                override suspend fun acquireDrmLicense(
                    serverId: ServerId,
                    request: PluginDrmLicenseRequest,
                ): Result<ByteArray> {
                    retryCaptured += request
                    return if (retryAttempt.incrementAndGet() == 1) {
                        Result.failure(java.net.SocketTimeoutException("transient license timeout"))
                    } else {
                        Result.success("license-retry-ok".toByteArray())
                    }
                }
            },
            uriParser = ::TestStringUri,
            metadataStore = store,
        )
        val retryKeyReq = ExoMediaDrm.KeyRequest(retryChallenge, "", ExoMediaDrm.KeyRequest.REQUEST_TYPE_INITIAL)
        try {
            retryCallback.executeKeyRequest(C.WIDEVINE_UUID, retryKeyReq)
            fail("Expected transient failure on attempt 1")
        } catch (_: MediaDrmCallbackException) {
            // expected
        }
        assertNotNull("Metadata must survive failed attempt 1 for retry attempt 2", store.peek(retryChallenge))
        val retryResp = retryCallback.executeKeyRequest(C.WIDEVINE_UUID, retryKeyReq)
        assertArrayEquals("license-retry-ok".toByteArray(), retryResp.data)
        assertEquals(2, retryCaptured.size)
        assertEquals(meta1.initDataBase64, retryCaptured[1].initDataBase64)
        assertEquals(listOf(expectedKidHex), retryCaptured[1].keyIds)
        assertEquals("https://lic.example.com/key1", retryCaptured[1].keyServerUrl)
        assertNull("Metadata should be consumed after retry succeeds", store.peek(retryChallenge))

        // Unsupported DRM UUID must yield DummyExoMediaDrm without throwing out of ExoMediaDrm.Provider
        val unsupportedUuid = java.util.UUID(0x1111111111111111L, 0x2222222222222222L)
        val provider = PluginDrmSessionManagerFactory.createExoMediaDrmProvider(
            uuid = C.WIDEVINE_UUID,
            serverCertificateBytes = "cert".toByteArray(),
            metadataStore = store,
            baseProvider = androidx.media3.exoplayer.drm.ExoMediaDrm.Provider {
                androidx.media3.exoplayer.drm.DummyExoMediaDrm()
            },
        )
        val acquiredDummy = provider.acquireExoMediaDrm(unsupportedUuid)
        assertTrue(
            "Unsupported DRM scheme must safely yield DummyExoMediaDrm",
            acquiredDummy is androidx.media3.exoplayer.drm.DummyExoMediaDrm,
        )

        val throwingProvider = PluginDrmSessionManagerFactory.createExoMediaDrmProvider(
            uuid = C.WIDEVINE_UUID,
            serverCertificateBytes = "cert".toByteArray(),
            metadataStore = store,
            baseProvider = androidx.media3.exoplayer.drm.ExoMediaDrm.Provider {
                throw androidx.media3.exoplayer.drm.UnsupportedDrmException(
                    androidx.media3.exoplayer.drm.UnsupportedDrmException.REASON_UNSUPPORTED_SCHEME,
                )
            },
        )
        val acquiredAfterUnsupported = throwingProvider.acquireExoMediaDrm(unsupportedUuid)
        assertTrue(
            "Provider throwing UnsupportedDrmException must yield DummyExoMediaDrm instead of crashing",
            acquiredAfterUnsupported is androidx.media3.exoplayer.drm.DummyExoMediaDrm,
        )

        val defaultProvider = PluginDrmSessionManagerFactory.createExoMediaDrmProvider(
            uuid = C.WIDEVINE_UUID,
            serverCertificateBytes = "cert".toByteArray(),
            metadataStore = store,
        )
        val acquiredFromDefault = defaultProvider.acquireExoMediaDrm(unsupportedUuid)
        assertNotNull("Default provider acquisition must never throw out of ExoMediaDrm.Provider", acquiredFromDefault)
    }

    @Test
    fun pluginAdaptiveMediaSourceSurfacesOwnTimeoutViaPreparationErrorWhileExternalCancelStaysSilent() = runBlocking {
        val hangingStarted = CompletableDeferred<Unit>()
        val hangingResolver = object : StreamUrlResolver {
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia {
                hangingStarted.complete(Unit)
                delay(10_000L)
                return ResolvedStreamMedia(uri = "https://cdn.example.com/master.m3u8")
            }
        }
        val streamFactory = createStreamResolvingFactory(
            resolver = hangingResolver,
            capabilities = SourceCapabilities.DELEGATED_DRM_DEFAULT,
        )
        val req = PlaybackStreamRequest(
            serverId = pluginServerId,
            songId = "timeout-song",
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = AudioQualityTier.HIGH,
        )
        val mediaItem = MediaItem.Builder().setMediaId("q-timeout").build()
        val posted = CountDownLatch(1)
        val source = PluginAdaptiveMediaSource(
            mediaItem = mediaItem,
            request = req,
            injectedDurationMs = 0L,
            streamResolvingFactory = streamFactory,
            cacheableProgressiveDataSourceFactory = DataSource.Factory { error("unused") },
            directProgressiveDataSourceFactory = DataSource.Factory { error("unused") },
            pluginOkHttpClient = OkHttpClient(),
            drmLicenseResolver = null,
            loadErrorHandlingPolicy = NasResilientLoadErrorPolicy(),
            extractorsFactory = AudioExtractorsFactory(),
            ioDispatcher = Dispatchers.IO,
            resolveTimeoutMs = 100L,
            playbackThreadPoster = { block ->
                block()
                posted.countDown()
            },
        )
        source.launchStreamResolve { block ->
            block()
            posted.countDown()
        }
        assertTrue("Expected timeout failure to be posted", posted.await(2, TimeUnit.SECONDS))
        try {
            source.maybeThrowSourceInfoRefreshError()
            fail("Expected preparationError to be thrown on withTimeout expiration")
        } catch (ex: IOException) {
            assertTrue("Expected TimeoutCancellationException cause", ex.cause is TimeoutCancellationException)
        }
        source.cancelStreamResolve()

        // Now verify external cancellation (releaseSource before timeout) stays silent and never throws preparationError
        val cancelStarted = CompletableDeferred<Unit>()
        val cancelResolver = object : StreamUrlResolver {
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia {
                cancelStarted.complete(Unit)
                delay(10_000L)
                return ResolvedStreamMedia(uri = "https://cdn.example.com/master.m3u8")
            }
        }
        val cancelFactory = createStreamResolvingFactory(
            resolver = cancelResolver,
            capabilities = SourceCapabilities.DELEGATED_DRM_DEFAULT,
        )
        val cancelPosted = AtomicBoolean(false)
        val cancelSource = PluginAdaptiveMediaSource(
            mediaItem = mediaItem,
            request = req,
            injectedDurationMs = 0L,
            streamResolvingFactory = cancelFactory,
            cacheableProgressiveDataSourceFactory = DataSource.Factory { error("unused") },
            directProgressiveDataSourceFactory = DataSource.Factory { error("unused") },
            pluginOkHttpClient = OkHttpClient(),
            drmLicenseResolver = null,
            loadErrorHandlingPolicy = NasResilientLoadErrorPolicy(),
            extractorsFactory = AudioExtractorsFactory(),
            ioDispatcher = Dispatchers.IO,
            resolveTimeoutMs = 5_000L,
            playbackThreadPoster = { block ->
                cancelPosted.set(true)
                block()
            },
        )
        cancelSource.launchStreamResolve { block ->
            cancelPosted.set(true)
            block()
        }
        cancelStarted.await()
        cancelSource.cancelStreamResolve()
        delay(120L)
        assertFalse("External cancellation must not post preparationError", cancelPosted.get())
        cancelSource.maybeThrowSourceInfoRefreshError() // must not throw
    }

    @Test
    fun hlsDirectSegment403WrapsAsAdaptiveUrlExpiredWithoutConfusingLicense403AndRequestForceRefreshRunsOnce() = runBlocking {
        val expiredDataSpec = DataSpec(TestStringUri("https://cdn.example.com/seg_001.m4s"))
        val delegate = object : DataSource {
            override fun addTransferListener(transferListener: TransferListener) = Unit
            override fun open(dataSpec: DataSpec): Long {
                throw HttpDataSource.InvalidResponseCodeException(
                    403,
                    "Forbidden",
                    IOException("segment expired"),
                    emptyMap(),
                    dataSpec,
                    ByteArray(0),
                )
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
            override fun getUri(): android.net.Uri? = null
            override fun close() = Unit
        }
        val segmentSource = PluginDirectSegmentDataSource(
            delegate = delegate,
            serverId = pluginServerId,
            manifestOrigin = "https://cdn.example.com:443",
            resolvedHeaders = mapOf("User-Agent" to "WeiloX-Test"),
            streamFormat = StreamMediaFormat.HLS,
        )
        try {
            segmentSource.open(expiredDataSpec)
            fail("Expected AdaptiveMediaUrlExpiredException on HTTP 403")
        } catch (expired: AdaptiveMediaUrlExpiredException) {
            assertEquals(StreamMediaFormat.HLS, expired.streamFormat)
            assertEquals(403, expired.responseCode)
            assertFalse(
                "NasResilientLoadErrorPolicy must fail fast on 403 so single rebuild handles it",
                NasResilientLoadErrorPolicy.isRetryableException(expired),
            )
            val hlsPlaybackEx = object : PlaybackException(
                "hls 403",
                expired,
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                android.os.Bundle.EMPTY,
                0L,
            ) {}
            assertTrue(AudioOutputFallbackCoordinator.isAdaptiveUrlExpiryEligible(hlsPlaybackEx))
            assertEquals(PlaybackFailurePhase.HLS, classifyPlaybackPhase(hlsPlaybackEx))
        }

        // DRM license 403 must NEVER be eligible for adaptive URL expiry rebuild
        val drmLicense403 = object : PlaybackException(
            "drm license 403",
            DrmCallbackStageException(
                phase = DrmRequestPhase.LICENSE,
                networkStage = DrmNetworkStage.HTTP,
                attempt = 1,
                elapsedMs = 95L,
                httpStatusCode = 403,
                rootCauseName = "HttpStatusException",
            ),
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
            android.os.Bundle.EMPTY,
            0L,
        ) {}
        assertFalse(AudioOutputFallbackCoordinator.isAdaptiveUrlExpiryEligible(drmLicense403))

        // StreamResolvingDataSourceFactory.requestForceRefreshNext passes forceRefresh=true exactly once
        val seenForceRefresh = mutableListOf<Boolean>()
        val resolver = object : StreamUrlResolver {
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia {
                seenForceRefresh += forceRefresh
                return ResolvedStreamMedia(
                    uri = "https://cdn.example.com/master_${seenForceRefresh.size}.m3u8",
                    streamFormat = StreamMediaFormat.HLS,
                    cachePolicy = com.amplayer.navidrome.core.source.StreamCachePolicy.ALLOW,
                )
            }
        }
        val factory = createStreamResolvingFactory(
            resolver = resolver,
            capabilities = SourceCapabilities.DELEGATED_DRM_DEFAULT,
        )
        val req = PlaybackStreamRequest(
            serverId = pluginServerId,
            songId = "hls-song-1",
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = AudioQualityTier.HIGH,
        )
        factory.resolvePluginStream(req)
        factory.requestForceRefreshNext(pluginServerId, "hls-song-1")
        factory.resolvePluginStream(req)
        factory.resolvePluginStream(req) // served from cache now
        assertEquals(listOf(false, true), seenForceRefresh)
    }

    @Test
    fun requestCompatibleFallbackNext_passesHintsInvalidatesCachesIsOneShotAndClearsOnManualRetry() = runBlocking {
        data class ResolveCall(
            val qualityTier: AudioQualityTier,
            val forceRefresh: Boolean,
            val hints: StreamResolutionHints?,
        )
        val calls = mutableListOf<ResolveCall>()
        val invalidatedSongs = mutableListOf<Pair<ServerId, String>>()
        val resolver = object : StreamUrlResolver {
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia {
                calls += ResolveCall(qualityTier = qualityTier, forceRefresh = forceRefresh, hints = null)
                return ResolvedStreamMedia(
                    uri = "https://cdn.example.com/plain_${calls.size}.m3u8",
                    streamFormat = StreamMediaFormat.HLS,
                    actualQuality = qualityTier,
                    cachePolicy = StreamCachePolicy.ALLOW,
                )
            }

            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                hints: StreamResolutionHints,
            ): ResolvedStreamMedia {
                calls += ResolveCall(qualityTier = qualityTier, forceRefresh = hints.forceRefresh, hints = hints)
                return ResolvedStreamMedia(
                    uri = "https://cdn.example.com/compat_${calls.size}.m3u8",
                    streamFormat = StreamMediaFormat.HLS,
                    actualQuality = qualityTier,
                    cachePolicy = StreamCachePolicy.ALLOW,
                )
            }

            override fun invalidateCachedStream(serverId: ServerId, songId: String) {
                invalidatedSongs += serverId to songId
            }
        }

        val prefetchCache = InMemoryAdaptivePrefetchCache(nowMs = { 10_000L })
        val trackKey = InMemoryAdaptivePrefetchCache.TrackKey(
            serverId = pluginServerId,
            songId = "compat-song-1",
            qualityTier = AudioQualityTier.LOSSLESS,
        )
        assertTrue(
            prefetchCache.put(
                trackKey = trackKey,
                url = "https://cdn.example.com/master.m3u8",
                entry = InMemoryAdaptivePrefetchCache.CachedSegmentEntry(
                    bytes = "#EXTM3U".toByteArray(),
                    expiresAtMs = 60_000L,
                ),
            ),
        )
        assertTrue(prefetchCache.hasEntriesFor(pluginServerId, "compat-song-1", AudioQualityTier.LOSSLESS))

        val factory = createStreamResolvingFactory(
            resolver = resolver,
            capabilities = SourceCapabilities.DELEGATED_DRM_DEFAULT,
            adaptivePrefetchCache = prefetchCache,
        )
        val req = PlaybackStreamRequest(
            serverId = pluginServerId,
            songId = "compat-song-1",
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = AudioQualityTier.LOSSLESS,
        )

        // 1. Initial resolution caches stream.
        factory.resolvePluginStream(req)
        assertNotNull(factory.peekFreshPluginStream(req))
        assertEquals(1, calls.size)
        assertNull(calls[0].hints)
        assertEquals(AudioQualityTier.LOSSLESS, calls[0].qualityTier)

        // 2. Request compatible fallback -> immediately invalidates cached stream + in-memory prefetch cache.
        factory.requestCompatibleFallbackNext(
            serverId = pluginServerId,
            songId = "compat-song-1",
            excludeCodecs = listOf(" AUDIO/EAC3-JOC ", "audio/eac3", "audio/ac3"),
            qualityOverride = AudioQualityTier.HIGH,
        )
        assertNull("Cached stream must be invalidated immediately", factory.peekFreshPluginStream(req))
        assertFalse(
            "InMemoryAdaptivePrefetchCache must be invalidated immediately",
            prefetchCache.hasEntriesFor(pluginServerId, "compat-song-1", AudioQualityTier.LOSSLESS),
        )
        assertTrue(invalidatedSongs.contains(pluginServerId to "compat-song-1"))

        // 3. Next resolve consumes the one-shot override and passes StreamResolutionHints + qualityOverride.
        val fallbackResolved = factory.resolvePluginStream(req)
        assertNotNull(fallbackResolved)
        assertEquals(2, calls.size)
        assertEquals(AudioQualityTier.HIGH, calls[1].qualityTier)
        assertTrue(calls[1].forceRefresh)
        assertNotNull(calls[1].hints)
        assertEquals(true, calls[1].hints!!.forceRefresh)
        assertEquals(true, calls[1].hints!!.preferCompatibleAudio)
        assertEquals(listOf("audio/eac3-joc", "audio/eac3", "audio/ac3"), calls[1].hints!!.excludeCodecs)

        // 4. Strictly one-shot: after invalidation, subsequent resolve does NOT reuse fallback hints or qualityOverride.
        factory.invalidateCachedStream(pluginServerId, "compat-song-1")
        factory.resolvePluginStream(req)
        assertEquals(3, calls.size)
        assertEquals(AudioQualityTier.LOSSLESS, calls[2].qualityTier)
        assertFalse(calls[2].forceRefresh)
        assertNull(calls[2].hints)

        // 5. Manual retry (requestForceRefreshNext) clears any pending compatible fallback override.
        factory.requestCompatibleFallbackNext(
            serverId = pluginServerId,
            songId = "compat-song-1",
            excludeCodecs = listOf("audio/alac"),
            qualityOverride = AudioQualityTier.HIGH,
        )
        factory.requestForceRefreshNext(pluginServerId, "compat-song-1")
        factory.resolvePluginStream(req)
        assertEquals(4, calls.size)
        assertEquals(AudioQualityTier.LOSSLESS, calls[3].qualityTier)
        assertTrue(calls[3].forceRefresh)
        assertNull("requestForceRefreshNext must clear pending compatible fallback", calls[3].hints)

        // 6. Server-wide invalidation clears pending compatible fallback override.
        factory.requestCompatibleFallbackNext(
            serverId = pluginServerId,
            songId = "compat-song-1",
            excludeCodecs = listOf("audio/eac3-joc"),
            qualityOverride = AudioQualityTier.HIGH,
        )
        factory.invalidateCachedStreams(pluginServerId)
        factory.resolvePluginStream(req)
        assertEquals(5, calls.size)
        assertEquals(AudioQualityTier.LOSSLESS, calls[4].qualityTier)
        assertFalse(calls[4].forceRefresh)
        assertNull(calls[4].hints)

        // 7. Helper expands all Dolby family MIME aliases consistently.
        assertEquals(
            listOf("audio/eac3-joc", "audio/eac3", "audio/ac3"),
            AudioOutputFallbackCoordinator.expandExcludedAudioCodecs(listOf(" AUDIO/EAC3-JOC ", "video/avc", "")),
        )
        assertEquals(
            listOf("audio/eac3-joc", "audio/eac3", "audio/ac3", "audio/ec-3", "audio/alac"),
            AudioOutputFallbackCoordinator.expandExcludedAudioCodecs(listOf("audio/ec-3", "audio/alac")),
        )
    }

    @Test
    fun pluginAdaptiveMediaSourceSupportsInPlaceMetadataUpdateAndPreservesOuterStreamUriOnChildTimeline() {
        val streamFactory = createStreamResolvingFactory(
            resolver = object : StreamUrlResolver {
                override suspend fun resolveStream(
                    song: Song,
                    qualityTier: AudioQualityTier,
                    forceRefresh: Boolean,
                ): ResolvedStreamMedia = ResolvedStreamMedia(uri = "https://cdn.example.com/master.m3u8")
            },
            capabilities = SourceCapabilities.DELEGATED_DRM_DEFAULT,
        )
        val req = PlaybackStreamRequest(
            serverId = pluginServerId,
            songId = "song-in-place",
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = AudioQualityTier.HI_RES,
        )
        val initialObservation = PlaybackAudioSourceObservation()
        val outerUri = TestStringUri("amplayer://stream?serverId=${pluginServerId.value}&songId=song-in-place")
        val initialItem = MediaItem.Builder()
            .setMediaId("queue-item-1")
            .setUri(outerUri)
            .setCustomCacheKey("cache-key-1")
            .setTag(initialObservation)
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Track 2").build())
            .build()
        val source = PluginAdaptiveMediaSource(
            mediaItem = initialItem,
            request = req,
            injectedDurationMs = 220_000L,
            streamResolvingFactory = streamFactory,
            cacheableProgressiveDataSourceFactory = DataSource.Factory { error("unused") },
            directProgressiveDataSourceFactory = DataSource.Factory { error("unused") },
            pluginOkHttpClient = OkHttpClient(),
            drmLicenseResolver = null,
            loadErrorHandlingPolicy = NasResilientLoadErrorPolicy(),
            extractorsFactory = AudioExtractorsFactory(),
        )

        // 1. Metadata-only overlay update (as performed by LyricsMetadataPublisher) updates in place
        //    without replacing the MediaSource or tearing down an active HLS/DRM session.
        val metadataUpdatedItem = initialItem.buildUpon()
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("Track 2")
                    .setArtist("Artist Overlay")
                    .build(),
            )
            .build()
        assertTrue(source.canUpdateMediaItem(metadataUpdatedItem))
        source.updateMediaItem(metadataUpdatedItem)
        assertEquals("Artist Overlay", source.mediaItem.mediaMetadata.artist)
        assertEquals(outerUri, source.mediaItem.localConfiguration?.uri)

        // 2. Retry / compatible-audio fallback allocates a new PlaybackAudioSourceObservation tag
        //    and MUST force a full MediaSource rebuild so the stream re-resolves.
        val retryRebuiltItem = initialItem.buildUpon()
            .setTag(PlaybackAudioSourceObservation())
            .build()
        assertFalse(source.canUpdateMediaItem(retryRebuiltItem))

        // Changing stream URI or cache key also forces a full rebuild.
        val uriChangedItem = initialItem.buildUpon()
            .setUri(TestStringUri("amplayer://stream?serverId=${pluginServerId.value}&songId=song-in-place&q=lossless"))
            .build()
        assertFalse(source.canUpdateMediaItem(uriChangedItem))

        // 3. When the child HlsMediaSource refreshes a Timeline whose Window.mediaItem points to
        //    the resolved CDN manifest URL (lacking amplayer://stream and outer DRM wiring),
        //    wrapping with withOuterMediaItem keeps the outer MediaItem & tag intact.
        val resolvedChildItem = initialItem.buildUpon()
            .setUri(TestStringUri("https://cdn.example.com/track2/master.m3u8"))
            .setMimeType(MimeTypes.APPLICATION_M3U8)
            .setCustomCacheKey(null)
            .build()
        val childTimeline = SinglePeriodTimeline(
            /* durationUs = */ 220_000_000L,
            /* isSeekable = */ true,
            /* isDynamic = */ false,
            /* useLiveConfiguration = */ false,
            /* manifest = */ null,
            /* mediaItem = */ resolvedChildItem,
        )
        val wrappedTimeline = with(PluginAdaptiveMediaSource) {
            childTimeline.withOuterMediaItem(source.mediaItem)
        }
        val window = wrappedTimeline.getWindow(0, Timeline.Window())
        assertEquals(outerUri, window.mediaItem.localConfiguration?.uri)
        assertEquals("Artist Overlay", window.mediaItem.mediaMetadata.artist)
        assertTrue(window.mediaItem.localConfiguration?.tag === initialObservation)
        @Suppress("DEPRECATION")
        assertTrue(window.tag === initialObservation)
        assertTrue(source.canUpdateMediaItem(window.mediaItem.buildUpon().setMediaMetadata(MediaMetadata.Builder().setArtist("Lyric Line").build()).build()))
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val total = 8 + payload.size
        val buf = ByteBuffer.allocate(total)
        buf.putInt(total)
        buf.put(type.toByteArray(Charsets.ISO_8859_1))
        buf.put(payload)
        return buf.array()
    }

    private fun createStreamResolvingFactory(
        resolver: StreamUrlResolver,
        capabilities: SourceCapabilities,
        adaptivePrefetchCache: InMemoryAdaptivePrefetchCache? = null,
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
            uriParser = ::TestStringUri,
            adaptivePrefetchCache = adaptivePrefetchCache,
        )
    }
}
