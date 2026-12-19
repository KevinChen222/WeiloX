package com.amplayer.navidrome.core.playback.stream

import android.net.TestStringUri
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.amplayer.navidrome.core.playback.AudioOutputFallbackCoordinator
import com.amplayer.navidrome.core.playback.R
import com.amplayer.navidrome.core.playback.network.NasResilientLoadErrorPolicy
import com.amplayer.navidrome.core.playback.stream.sabr.SabrErrorKind
import com.amplayer.navidrome.core.playback.stream.sabr.SabrSessionException
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.StreamMediaFormat
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun distinguishesSabr403AccessDeniedFrom401Unauthorized410Expired429RateLimitedProtectionAndExplicitPluginAuth() {
        val resolver: PlaybackStringResolver = { resId, _ ->
            when (resId) {
                R.string.playback_error_sabr_access_denied -> "res:sabr_access_denied"
                R.string.playback_error_http_unauthorized -> "res:http_unauthorized"
                R.string.playback_error_sabr_session_expired -> "res:sabr_session_expired"
                R.string.playback_error_http_rate_limited -> "res:http_rate_limited"
                R.string.playback_error_sabr_stream_protection -> "res:sabr_protection"
                R.string.playback_error_plugin_auth_expired -> "res:plugin_auth_expired"
                R.string.playback_error_plugin_auth_required -> "res:plugin_auth_required"
                R.string.playback_error_plugin_verification_required -> "res:plugin_verification_required"
                else -> "res:other"
            }
        }

        // 1. Bare SABR HTTP 403 -> SABR_ACCESS_DENIED, no plugin auth error code, non-retryable, zero secret leak
        val sabr403Cause = SabrSessionException(
            kind = SabrErrorKind.ACCESS_DENIED,
            correlationId = "sabr-4030abcd",
            stage = "http_status",
            httpStatus = 403,
            mappedPluginErrorCode = null,
            detail = "SABR media endpoint rejected request with HTTP 403",
        )
        val sabr403 = codeException(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, sabr403Cause)
        assertEquals(PlaybackFailurePhase.SABR, classifyPlaybackPhase(sabr403))
        assertEquals(PlaybackFailureKind.SABR_ACCESS_DENIED, classifyPlaybackFailure(sabr403))
        assertNull(classifyPlaybackPluginErrorCode(sabr403))
        assertFalse(NasResilientLoadErrorPolicy.isRetryableException(sabr403))
        assertFalse(AudioOutputFallbackCoordinator.isCompatibleAudioDecoderFailureEligible(sabr403))
        assertFalse(AudioOutputFallbackCoordinator.isAdaptiveUrlExpiryEligible(sabr403))
        assertEquals("res:sabr_access_denied", sabr403.safePlaybackMessage(resolveString = resolver))
        assertEquals(
            "The media server rejected this playback request. Please try again later.",
            sabr403.safePlaybackMessage(),
        )
        val details403 = playbackFailureDetails("playback", sabr403)
        assertTrue(details403.contains("phase=SABR"))
        assertTrue(details403.contains("kind=SABR_ACCESS_DENIED"))
        assertTrue(details403.contains("sabrCid=sabr-4030abcd"))
        assertTrue(details403.contains("sabrKind=ACCESS_DENIED"))
        assertTrue(details403.contains("sabrStage=http_status"))
        assertTrue(details403.contains("httpStatus=403"))
        val summary403 = buildPlaybackFailureDiagnosticSummary(
            error = sabr403,
            pluginId = "test_plugin",
            summaryMessage = details403,
        )
        assertEquals("sabr-4030abcd", summary403.correlationId)
        assertEquals("SABR", summary403.phase)
        assertEquals("SABR_ACCESS_DENIED", summary403.failureKind)
        assertEquals("http_status", summary403.failureStage)

        // Verify EN and zh-rCN string resources exist and do not claim plugin login expired
        val enAccessDenied = readStringResource("src/main/res/values/strings.xml", "playback_error_sabr_access_denied")
        val zhAccessDenied = readStringResource("src/main/res/values-zh-rCN/strings.xml", "playback_error_sabr_access_denied")
        assertEquals("The media server rejected this playback request. Please try again later.", enAccessDenied)
        assertEquals(
            "\u5a92\u4f53\u670d\u52a1\u5668\u62d2\u7edd\u4e86\u64ad\u653e\u8bf7\u6c42\uff0c\u8bf7\u7a0d\u540e\u91cd\u8bd5\u3002",
            zhAccessDenied,
        )
        assertFalse(enAccessDenied.contains("sign in", ignoreCase = true))
        assertFalse(enAccessDenied.contains("expired", ignoreCase = true))
        assertFalse(zhAccessDenied.contains("\u767b\u5f55"))
        assertFalse(zhAccessDenied.contains("\u8fc7\u671f"))

        // 2. Bare SABR HTTP 401 -> HTTP_UNAUTHORIZED (distinct from BOTH SABR_ACCESS_DENIED and PLUGIN_AUTH_EXPIRED)
        val sabr401 = codeException(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            SabrSessionException(
                kind = SabrErrorKind.AUTH_DENIED,
                correlationId = "sabr-4010abcd",
                stage = "http_status",
                httpStatus = 401,
                mappedPluginErrorCode = null,
            ),
        )
        assertEquals(PlaybackFailureKind.HTTP_UNAUTHORIZED, classifyPlaybackFailure(sabr401))
        assertNull(classifyPlaybackPluginErrorCode(sabr401))
        assertEquals("res:http_unauthorized", sabr401.safePlaybackMessage(resolveString = resolver))

        // 3. Explicit nested PluginSourceException takes precedence and retains PluginErrorCode for re-login remediation
        val nestedAuthExpired = codeException(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            SabrSessionException(
                kind = SabrErrorKind.AUTH_DENIED,
                correlationId = "sabr-auth0001",
                stage = "reload",
                mappedPluginErrorCode = PluginErrorCode.AUTH_EXPIRED,
                cause = PluginSourceException(PluginErrorCode.AUTH_EXPIRED, "expired"),
            ),
        )
        assertEquals(PlaybackFailureKind.PLUGIN_AUTH_EXPIRED, classifyPlaybackFailure(nestedAuthExpired))
        assertEquals(PluginErrorCode.AUTH_EXPIRED, classifyPlaybackPluginErrorCode(nestedAuthExpired))
        assertEquals("res:plugin_auth_expired", nestedAuthExpired.safePlaybackMessage(resolveString = resolver))

        val nestedAuthRequired = codeException(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            SabrSessionException(
                kind = SabrErrorKind.AUTH_DENIED,
                correlationId = "sabr-auth0002",
                stage = "reload",
                mappedPluginErrorCode = PluginErrorCode.AUTH_REQUIRED,
                cause = PluginSourceException(PluginErrorCode.AUTH_REQUIRED, "sign in"),
            ),
        )
        assertEquals(PlaybackFailureKind.PLUGIN_AUTH_REQUIRED, classifyPlaybackFailure(nestedAuthRequired))
        assertEquals(PluginErrorCode.AUTH_REQUIRED, classifyPlaybackPluginErrorCode(nestedAuthRequired))
        assertEquals("res:plugin_auth_required", nestedAuthRequired.safePlaybackMessage(resolveString = resolver))

        val nestedVerification = codeException(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            SabrSessionException(
                kind = SabrErrorKind.AUTH_DENIED,
                correlationId = "sabr-auth0003",
                stage = "reload",
                mappedPluginErrorCode = PluginErrorCode.VERIFICATION_REQUIRED,
                cause = PluginSourceException(PluginErrorCode.VERIFICATION_REQUIRED, "verify"),
            ),
        )
        assertEquals(PlaybackFailureKind.PLUGIN_VERIFICATION_REQUIRED, classifyPlaybackFailure(nestedVerification))
        assertEquals(PluginErrorCode.VERIFICATION_REQUIRED, classifyPlaybackPluginErrorCode(nestedVerification))
        assertEquals("res:plugin_verification_required", nestedVerification.safePlaybackMessage(resolveString = resolver))

        // 4. 410 (SABR_SESSION_EXPIRED), 429 (HTTP_RATE_LIMITED), and STREAM_PROTECTION_STATUS=3 remain distinct
        val sabr410 = codeException(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            SabrSessionException(
                kind = SabrErrorKind.SESSION_EXPIRED,
                correlationId = "sabr-4100abcd",
                stage = "http_status",
                httpStatus = 410,
                mappedPluginErrorCode = null,
            ),
        )
        assertEquals(PlaybackFailureKind.SABR_SESSION_EXPIRED, classifyPlaybackFailure(sabr410))
        assertNull(classifyPlaybackPluginErrorCode(sabr410))
        assertEquals("res:sabr_session_expired", sabr410.safePlaybackMessage(resolveString = resolver))

        val sabr429 = codeException(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            SabrSessionException(
                kind = SabrErrorKind.RATE_LIMITED,
                correlationId = "sabr-4290abcd",
                stage = "http_status",
                httpStatus = 429,
            ),
        )
        assertEquals(PlaybackFailureKind.HTTP_RATE_LIMITED, classifyPlaybackFailure(sabr429))
        assertEquals(PluginErrorCode.RATE_LIMITED, classifyPlaybackPluginErrorCode(sabr429))
        assertEquals("res:http_rate_limited", sabr429.safePlaybackMessage(resolveString = resolver))

        val sabrProtection = codeException(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            SabrSessionException(
                kind = SabrErrorKind.STREAM_PROTECTION_DENIED,
                correlationId = "sabr-prot0001",
                stage = "stream_protection",
                protectionStatus = 3,
            ),
        )
        assertEquals(PlaybackFailureKind.SABR_STREAM_PROTECTION_DENIED, classifyPlaybackFailure(sabrProtection))
        assertEquals(PluginErrorCode.STREAM_PROTECTION_REQUIRED, classifyPlaybackPluginErrorCode(sabrProtection))
        assertEquals("res:sabr_protection", sabrProtection.safePlaybackMessage(resolveString = resolver))
    }

    private fun readStringResource(relativePath: String, key: String): String {
        val file = listOf(File(relativePath), File("core/playback/$relativePath")).first { it.isFile }
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val nameAttr = node.attributes?.getNamedItem("name")?.nodeValue
            if (nameAttr == key) {
                return node.textContent
            }
        }
        error("String resource '$key' not found in ${file.path}")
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
