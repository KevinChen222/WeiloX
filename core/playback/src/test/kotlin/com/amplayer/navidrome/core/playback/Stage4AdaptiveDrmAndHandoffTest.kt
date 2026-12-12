package com.amplayer.navidrome.core.playback

import android.net.TestStringUri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import com.amplayer.navidrome.core.playback.cache.ResolvedPluginStreamTelemetry
import com.amplayer.navidrome.core.playback.cache.StreamResolvingDataSourceFactory
import com.amplayer.navidrome.core.playback.cache.SubsonicResolvingDataSourceFactory
import com.amplayer.navidrome.core.playback.network.NasResilientLoadErrorPolicy
import com.amplayer.navidrome.core.playback.stream.AudioExtractorsFactory
import com.amplayer.navidrome.core.playback.stream.PlaybackFailureKind
import com.amplayer.navidrome.core.playback.stream.PluginAdaptiveMediaSource
import com.amplayer.navidrome.core.playback.stream.PluginDrmSessionManagerFactory
import com.amplayer.navidrome.core.playback.stream.PluginMediaDrmCallback
import com.amplayer.navidrome.core.playback.stream.classifyPlaybackFailure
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
import com.amplayer.navidrome.core.source.StreamUrlResolver
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.PluginOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.PluginOutboundBlockedException
import com.amplayer.navidrome.core.subsonic.ResolvedMediaUrl
import com.amplayer.navidrome.core.subsonic.ServerRepository
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
        )
    }
}
