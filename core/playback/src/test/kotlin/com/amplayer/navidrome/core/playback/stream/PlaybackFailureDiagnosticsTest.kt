package com.amplayer.navidrome.core.playback.stream

import android.net.TestStringUri
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.amplayer.navidrome.core.playback.R
import com.amplayer.navidrome.core.source.StreamMediaFormat
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class PlaybackFailureDiagnosticsTest {
    @Test
    fun recordsCodeCauseTypesAndAudioFormatWithoutMessagesOrIdentifyingMetadata() {
        val error = DiagnosticPlaybackException(
            "https://private.test/file?token=secret",
            IOException("/sdcard/private/file.flac"),
        )
        val format = Format.Builder().setId("private-id").setLabel("private-label")
            .setSampleMimeType("audio/flac").setSampleRate(96_000).setChannelCount(2).build()
        val diagnostic = playbackFailureDetails("preload", error, format)
        assertTrue("2000(ERROR_CODE_IO_UNSPECIFIED)" in diagnostic)
        assertTrue("DiagnosticPlaybackException -> IOException" in diagnostic)
        assertTrue("format=audio/flac sampleRate=96000 channels=2" in diagnostic)
        assertFalse("private" in diagnostic || "secret" in diagnostic)
        assertEquals("ERROR_CODE_IO_UNSPECIFIED", error.safePlaybackMessage())
    }

    @Test
    fun classifiesDrm6002TimeoutNetworkTlsAndDistinctLicenseAndUnsupportedErrors() {
        val capturedResIds = mutableListOf<Pair<Int, List<Any>>>()
        val testResolver: PlaybackStringResolver = { resId, args ->
            capturedResIds += resId to args.toList()
            when (resId) {
                R.string.playback_error_drm_provisioning_timeout -> "res:6002_timeout"
                R.string.playback_error_drm_provisioning_network -> "res:6002_network"
                R.string.playback_error_drm_provisioning_tls -> "res:6002_tls"
                R.string.playback_error_drm_scheme_unsupported -> "res:unsupported:${args.firstOrNull()}"
                R.string.playback_error_drm_license_denied -> "res:license_denied:${args.firstOrNull()}"
                R.string.playback_error_drm_license_failed -> "res:license_failed:${args.firstOrNull()}"
                R.string.playback_error_network_offline -> "res:net_offline:${args.firstOrNull()}"
                R.string.playback_error_network_tls -> "res:net_tls:${args.firstOrNull()}"
                else -> "res:other"
            }
        }

        // 1. 6002 TLS handshake timeout
        val provTimeout = codeException(
            code = PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
            cause = DrmCallbackStageException(
                phase = DrmRequestPhase.PROVISIONING,
                networkStage = DrmNetworkStage.TLS,
                attempt = 2,
                elapsedMs = 8_012L,
                rootCauseName = "SocketTimeoutException",
                cause = SocketTimeoutException("Read timed out"),
            ),
        )
        assertEquals(PlaybackFailureKind.DRM_PROVISIONING_TIMEOUT, classifyPlaybackFailure(provTimeout))
        assertEquals(PlaybackFailurePhase.PROVISIONING, classifyPlaybackPhase(provTimeout))
        assertEquals("res:6002_timeout", provTimeout.safePlaybackMessage(resolveString = testResolver))
        assertTrue(provTimeout.safePlaybackMessage().contains("(6002)"))
        val provLog = playbackFailureDetails("playback", provTimeout)
        assertTrue(provLog.contains("phase=PROVISIONING"))
        assertTrue(provLog.contains("kind=DRM_PROVISIONING_TIMEOUT"))
        assertTrue(provLog.contains("netStage=TLS attempt=2 elapsedMs=8012"))

        // 2. 6002 DNS/offline failure
        val provNetwork = codeException(
            code = PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
            cause = UnknownHostException("unreachable"),
        )
        assertEquals(PlaybackFailureKind.DRM_PROVISIONING_NETWORK, classifyPlaybackFailure(provNetwork))
        assertEquals("res:6002_network", provNetwork.safePlaybackMessage(resolveString = testResolver))

        // 3. 6002 TLS certificate error
        val provTls = codeException(
            code = PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
            cause = SSLHandshakeException("cert fail").apply { initCause(CertificateException("untrusted")) },
        )
        assertEquals(PlaybackFailureKind.DRM_PROVISIONING_TLS, classifyPlaybackFailure(provTls))
        assertEquals("res:6002_tls", provTls.safePlaybackMessage(resolveString = testResolver))

        // 4. 6001 Unsupported scheme
        val unsupported = codeException(
            code = PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED,
            cause = IllegalStateException("no widevine"),
        )
        assertEquals(PlaybackFailureKind.DRM_SCHEME_UNSUPPORTED, classifyPlaybackFailure(unsupported))
        assertEquals("res:unsupported:6001", unsupported.safePlaybackMessage(resolveString = testResolver))

        // 5. 6004 License denied (HTTP 403) vs transient license failure (HTTP 503) — neither reports 6002
        val licenseDenied = codeException(
            code = PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
            cause = DrmCallbackStageException(
                phase = DrmRequestPhase.LICENSE,
                networkStage = DrmNetworkStage.HTTP,
                attempt = 1,
                elapsedMs = 180L,
                httpStatusCode = 403,
                rootCauseName = "HttpStatusException",
            ),
        )
        assertEquals(PlaybackFailureKind.DRM_LICENSE_DENIED, classifyPlaybackFailure(licenseDenied))
        assertEquals(PlaybackFailurePhase.LICENSE, classifyPlaybackPhase(licenseDenied))
        assertEquals("res:license_denied:6004", licenseDenied.safePlaybackMessage(resolveString = testResolver))
        assertFalse(licenseDenied.safePlaybackMessage().contains("6002"))

        val licenseFailed = codeException(
            code = PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
            cause = DrmCallbackStageException(
                phase = DrmRequestPhase.LICENSE,
                networkStage = DrmNetworkStage.HTTP,
                attempt = 2,
                elapsedMs = 450L,
                httpStatusCode = 503,
                rootCauseName = "HttpStatusException",
            ),
        )
        assertEquals(PlaybackFailureKind.DRM_LICENSE_FAILED, classifyPlaybackFailure(licenseFailed))
        assertEquals("res:license_failed:6004", licenseFailed.safePlaybackMessage(resolveString = testResolver))
        assertFalse(licenseFailed.safePlaybackMessage().contains("6002"))

        // 6. Non-DRM network offline & TLS error
        val netOffline = codeException(
            code = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            cause = UnknownHostException("no internet"),
        )
        assertEquals(PlaybackFailureKind.NETWORK_OFFLINE, classifyPlaybackFailure(netOffline))
        assertEquals("res:net_offline:2001", netOffline.safePlaybackMessage(resolveString = testResolver))

        val netTls = codeException(
            code = PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            cause = SSLHandshakeException("bad cert").apply { initCause(CertificateException("expired")) },
        )
        assertEquals(PlaybackFailureKind.NETWORK_TLS, classifyPlaybackFailure(netTls))
        assertEquals("res:net_tls:2000", netTls.safePlaybackMessage(resolveString = testResolver))
    }

    @Test
    fun classifiesAdaptiveUrlExpired403And410WithLocalizedMessagesAndRedactedDiagnostics() {
        val resolver: PlaybackStringResolver = { resId, args ->
            when (resId) {
                R.string.playback_error_http_forbidden -> "res:http_403"
                R.string.playback_error_stream_url_expired -> "res:url_expired:${args.firstOrNull()}"
                else -> "res:other"
            }
        }

        val hls403 = codeException(
            code = PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            cause = AdaptiveMediaUrlExpiredException(
                streamFormat = StreamMediaFormat.HLS,
                responseCode = 403,
                cause = HttpDataSource.InvalidResponseCodeException(
                    403,
                    "Forbidden",
                    IOException("https://cdn.private.test/hls/seg1.m4s?sig=secret403"),
                    emptyMap(),
                    DataSpec(TestStringUri("https://cdn.private.test/hls/seg1.m4s?sig=secret403")),
                    ByteArray(0),
                ),
            ),
        )
        assertEquals(PlaybackFailurePhase.HLS, classifyPlaybackPhase(hls403))
        assertEquals(PlaybackFailureKind.HTTP_FORBIDDEN, classifyPlaybackFailure(hls403))
        assertEquals(null, classifyPlaybackPluginErrorCode(hls403))
        assertEquals("res:http_403", hls403.safePlaybackMessage(resolveString = resolver))
        assertTrue(hls403.safePlaybackMessage().contains("HTTP 403"))
        assertFalse(hls403.safePlaybackMessage().contains("ERROR_CODE_IO_UNSPECIFIED"))
        assertFalse(hls403.safePlaybackMessage().contains("secret403"))
        val hlsDetails = playbackFailureDetails("playback", hls403)
        assertTrue(hlsDetails.contains("phase=HLS"))
        assertTrue(hlsDetails.contains("kind=HTTP_FORBIDDEN"))
        assertTrue(hlsDetails.contains("adaptiveFormat=hls httpStatus=403"))
        assertFalse(hlsDetails.contains("secret403") || hlsDetails.contains("private.test"))
        val hlsSummary = buildPlaybackFailureDiagnosticSummary(
            error = hls403,
            pluginId = "test_plugin",
            summaryMessage = hlsDetails,
        )
        assertEquals("HLS", hlsSummary.phase)
        assertEquals("HTTP_FORBIDDEN", hlsSummary.failureKind)
        assertEquals("adaptive_hls_http_403", hlsSummary.failureStage)

        val dash410 = codeException(
            code = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            cause = AdaptiveMediaUrlExpiredException(
                streamFormat = StreamMediaFormat.DASH,
                responseCode = 410,
                cause = HttpDataSource.InvalidResponseCodeException(
                    410,
                    "Gone",
                    IOException("https://cdn.private.test/dash/seg2.m4s?token=secret410"),
                    emptyMap(),
                    DataSpec(TestStringUri("https://cdn.private.test/dash/seg2.m4s?token=secret410")),
                    ByteArray(0),
                ),
            ),
        )
        assertEquals(PlaybackFailurePhase.SOURCE, classifyPlaybackPhase(dash410))
        assertEquals(PlaybackFailureKind.PLAYBACK_URL_EXPIRED, classifyPlaybackFailure(dash410))
        assertEquals(null, classifyPlaybackPluginErrorCode(dash410))
        assertEquals("res:url_expired:410", dash410.safePlaybackMessage(resolveString = resolver))
        assertTrue(dash410.safePlaybackMessage().contains("HTTP 410"))
        assertFalse(dash410.safePlaybackMessage().contains("ERROR_CODE_IO_BAD_HTTP_STATUS"))
        assertFalse(dash410.safePlaybackMessage().contains("secret410"))
        val dashDetails = playbackFailureDetails("playback", dash410)
        assertTrue(dashDetails.contains("phase=SOURCE"))
        assertTrue(dashDetails.contains("kind=PLAYBACK_URL_EXPIRED"))
        assertTrue(dashDetails.contains("adaptiveFormat=dash httpStatus=410"))
        assertFalse(dashDetails.contains("secret410") || dashDetails.contains("private.test"))
        val dashSummary = buildPlaybackFailureDiagnosticSummary(
            error = dash410,
            pluginId = "test_plugin",
            summaryMessage = dashDetails,
        )
        assertEquals("SOURCE", dashSummary.phase)
        assertEquals("PLAYBACK_URL_EXPIRED", dashSummary.failureKind)
        assertEquals("adaptive_dash_http_410", dashSummary.failureStage)
    }

    private fun codeException(code: Int, cause: Throwable): PlaybackException =
        object : PlaybackException("redacted", cause, code, android.os.Bundle.EMPTY, 0L) {}

    private class DiagnosticPlaybackException(message: String, cause: Throwable) : PlaybackException(
        message,
        cause,
        ERROR_CODE_IO_UNSPECIFIED,
        android.os.Bundle.EMPTY,
        0L,
    )
}
