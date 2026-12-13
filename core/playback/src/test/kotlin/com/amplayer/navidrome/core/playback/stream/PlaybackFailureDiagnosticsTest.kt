package com.amplayer.navidrome.core.playback.stream

import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.playback.R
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
