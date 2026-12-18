package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SabrAndAuthContractsTest {

    @Test
    fun streamMediaFormatHandlesSabrExplicitAndNeverDowngrades() {
        assertEquals(StreamMediaFormat.SABR, StreamMediaFormat.fromWireKey("sabr"))
        assertEquals(StreamMediaFormat.SABR, StreamMediaFormat.fromWireKey("SABR"))
        assertEquals("sabr", StreamMediaFormat.SABR.wireKey)

        // Explicit SABR always wins even if MIME/URI look like mp4/m3u8/mpd.
        assertEquals(
            StreamMediaFormat.SABR,
            StreamMediaFormat.infer(StreamMediaFormat.SABR, "audio/mp4", "https://media.example.com/session.m3u8"),
        )
        assertEquals(
            StreamMediaFormat.SABR,
            StreamMediaFormat.infer(StreamMediaFormat.SABR, "application/dash+xml", "https://media.example.com/s.mpd"),
        )
        // SABR is never auto-inferred from MIME or URI alone.
        assertEquals(
            StreamMediaFormat.PROGRESSIVE,
            StreamMediaFormat.infer(null, "application/vnd.yt-ump", "https://media.example.com/sabr"),
        )
    }

    @Test
    fun sabrAudioFormatLastModifiedDistinguishesAbsentVsZeroAndMaxUint64() {
        val absent = PluginSabrAudioFormat(
            itag = 140,
            lastModified = null,
            mimeType = "audio/mp4",
            codecs = "mp4a.40.2",
            bitrateBps = 128_000,
        )
        assertNull(absent.lastModified)
        assertNull(absent.lastModifiedUint64OrNull())

        val zero = PluginSabrAudioFormat(
            itag = 140,
            lastModified = "0",
            mimeType = "audio/mp4",
            codecs = "mp4a.40.2",
            bitrateBps = 128_000,
        )
        assertEquals("0", zero.lastModified)
        assertEquals(0L, zero.lastModifiedUint64OrNull())

        val maxUint64 = PluginSabrAudioFormat(
            itag = 251,
            lastModified = "18446744073709551615",
            mimeType = "audio/webm",
            codecs = "opus",
            bitrateBps = 160_000,
            isDrc = true,
            isVb = true,
        )
        assertEquals(-1L, maxUint64.lastModifiedUint64OrNull()) // 0xFFFFFFFFFFFFFFFF unsigned bit pattern
        assertTrue(maxUint64.isDrc)
        assertTrue(maxUint64.isVb)

        // Overflow or negative strings must be rejected.
        for (bad in listOf("", "-1", "18446744073709551616", "12.34", "0x10", "abc")) {
            assertFalse("Expected invalid uint64 decimal: '$bad'", PluginSabrAudioFormat.isValidUint64Decimal(bad))
            try {
                PluginSabrAudioFormat(
                    itag = 140,
                    lastModified = bad,
                    mimeType = "audio/mp4",
                    codecs = "mp4a.40.2",
                    bitrateBps = 128_000,
                )
                fail("Should reject invalid lastModified '$bad'")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun resolvedStreamMediaEnforcesSabrNoStoreAndRejectsMissingConfigOrDrm() {
        val sabrConfig = PluginSabrConfig(
            version = 1,
            videoId = "track-video-id-123",
            durationMs = 210_000L,
            videoPlaybackUstreamerConfigBase64 = "CgR0ZXN0",
            clientInfo = PluginSabrClientInfo(clientName = 67, clientVersion = "1.20250101.01.00"),
            audioFormats = listOf(
                PluginSabrAudioFormat(
                    itag = 140,
                    lastModified = "1700000000000000",
                    mimeType = "audio/mp4",
                    codecs = "mp4a.40.2",
                    bitrateBps = 128_000,
                ),
            ),
            poTokenBase64 = "cG8tdG9rZW4tc2VjcmV0",
            initialSabrContexts = listOf(PluginSabrContextEntry(type = 1, valueBase64 = "Y3R4LXNlY3JldA==")),
            initialPlaybackCookieBase64 = "Y29va2llLXNlY3JldA==",
        )

        // toString() must redact all opaque secret payloads.
        val rendered = sabrConfig.toString()
        assertFalse(rendered.contains("track-video-id-123"))
        assertFalse(rendered.contains("CgR0ZXN0"))
        assertFalse(rendered.contains("cG8tdG9rZW4tc2VjcmV0"))
        assertFalse(rendered.contains("Y3R4LXNlY3JldA=="))
        assertFalse(rendered.contains("Y29va2llLXNlY3JldA=="))
        assertFalse(sabrConfig.initialSabrContexts.first().toString().contains("Y3R4LXNlY3JldA=="))

        val sabrStream = ResolvedStreamMedia(
            uri = "https://media.example.com/session",
            cachePolicy = StreamCachePolicy.ALLOW,
            audioByteCachePolicy = StreamCachePolicy.ALLOW,
            streamFormat = StreamMediaFormat.SABR,
            allowDownload = true,
            allowPreload = true,
            preferChunkedRange = true,
            sabr = sabrConfig,
        )
        assertTrue(sabrStream.isSabr)
        assertEquals(StreamMediaFormat.SABR, sabrStream.effectiveStreamFormat)
        assertFalse(sabrStream.allowUrlCache)
        assertFalse(sabrStream.allowAudioByteCache)
        assertFalse(sabrStream.allowDiskCache)
        assertFalse(sabrStream.effectiveAllowDownload)
        assertFalse(sabrStream.effectiveAllowPreload)
        assertFalse(sabrStream.effectivePreferChunkedRange)

        // Missing sabr config on explicit SABR must fail.
        try {
            ResolvedStreamMedia(
                uri = "https://media.example.com/session",
                streamFormat = StreamMediaFormat.SABR,
                sabr = null,
            )
            fail("Expected failure when streamFormat=SABR has null sabr config")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        // SABR + DRM must fail in v1.
        try {
            ResolvedStreamMedia(
                uri = "https://media.example.com/session",
                streamFormat = StreamMediaFormat.SABR,
                drm = PluginDrmConfig(scheme = PluginDrmScheme.WIDEVINE),
                sabr = sabrConfig,
            )
            fail("Expected failure when SABR is combined with DRM")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun sabrResolutionHintsNormalizesContainersAndRedactsToString() {
        val hints = SabrResolutionHints(
            version = 1,
            audioContainers = listOf("mp4", "AUDIO/WEBM; codecs=opus", "webm", "m4a", "audio/mp4"),
            positionMs = 45_000L,
            reloadContextBase64 = "c2VjcmV0LXJlbG9hZC1jdHg=",
            reloadToken = "secret-reload-token",
            sessionCorrelationId = "corr-1",
        )
        assertEquals(listOf("audio/mp4", "audio/webm"), hints.normalizedAudioContainers())
        assertTrue(hints.isReloadRequest)
        val rendered = hints.toString()
        assertFalse(rendered.contains("c2VjcmV0LXJlbG9hZC1jdHg="))
        assertFalse(rendered.contains("secret-reload-token"))
        assertTrue(rendered.contains("corr-1"))
    }

    @Test
    fun pluginErrorCodeMapsRichAuthAndPlayabilityWireKeys() {
        assertEquals(PluginErrorCode.AUTH_REQUIRED, PluginErrorCode.fromWireKey("LOGIN_REQUIRED"))
        assertEquals(PluginErrorCode.AUTH_EXPIRED, PluginErrorCode.fromWireKey("session-expired"))
        assertEquals(PluginErrorCode.VERIFICATION_REQUIRED, PluginErrorCode.fromWireKey("VERIFICATION_REQUIRED"))
        assertEquals(PluginErrorCode.VERIFICATION_REQUIRED, PluginErrorCode.fromWireKey("challenge_required"))
        assertEquals(PluginErrorCode.SUBSCRIPTION_REQUIRED, PluginErrorCode.fromWireKey("SUBSCRIPTION_REQUIRED"))
        assertEquals(PluginErrorCode.SUBSCRIPTION_REQUIRED, PluginErrorCode.fromWireKey("premium_required"))
        assertEquals(PluginErrorCode.GEO_RESTRICTED, PluginErrorCode.fromWireKey("GEO_RESTRICTED"))
        assertEquals(PluginErrorCode.GEO_RESTRICTED, PluginErrorCode.fromWireKey("region-blocked"))
        assertEquals(PluginErrorCode.STREAM_PROTECTION_REQUIRED, PluginErrorCode.fromWireKey("STREAM_PROTECTION_REQUIRED"))
        assertEquals(PluginErrorCode.STREAM_PROTECTION_REQUIRED, PluginErrorCode.fromWireKey("po_token_required"))
        assertEquals(PluginErrorCode.RATE_LIMITED, PluginErrorCode.fromWireKey("TOO_MANY_REQUESTS"))
        assertEquals(PluginErrorCode.UNAVAILABLE, PluginErrorCode.fromWireKey("UNPLAYABLE"))

        val ex = PluginSourceException(
            code = PluginErrorCode.RATE_LIMITED,
            message = "Slow down",
            httpStatus = 429,
            retryAfterMs = 5_000L,
        )
        assertEquals(429, ex.httpStatus)
        assertEquals(5_000L, ex.retryAfterMs)
    }

    @Test
    fun diagnosticRedactorScrubsSabrSecretsHeadersAndQueryParams() {
        assertTrue(PluginDiagnosticRedactor.isSensitiveHeader("X-Custom-Visitor-Id"))
        assertTrue(PluginDiagnosticRedactor.isSensitiveHeader("X-Custom-AuthUser"))
        assertTrue(PluginDiagnosticRedactor.isSensitiveHeader("X-Custom-PageId"))
        assertTrue(PluginDiagnosticRedactor.isSensitiveHeader("X-Po-Token"))
        assertFalse(PluginDiagnosticRedactor.isSensitiveHeader("User-Agent"))
        assertFalse(PluginDiagnosticRedactor.isSensitiveHeader("Accept-Language"))
        assertFalse(PluginDiagnosticRedactor.isSensitiveHeader("Content-Type"))

        val redactedUrl = PluginDiagnosticRedactor.redactUrl(
            "https://media.example.com/videoplayback?itag=140&pot=SECRET_POT&lsig=SECRET_LSIG&reload_token=SECRET_RL&rn=0",
        )
        assertTrue(redactedUrl.contains("itag=140"))
        assertTrue(redactedUrl.contains("rn=0"))
        assertFalse(redactedUrl.contains("SECRET_POT"))
        assertFalse(redactedUrl.contains("SECRET_LSIG"))
        assertFalse(redactedUrl.contains("SECRET_RL"))

        val rawLog = """
            {"videoPlaybackUstreamerConfigBase64":"USTREAMER_SECRET","poTokenBase64":"PO_SECRET","playbackCookie":"COOKIE_SECRET","reloadContextBase64":"RELOAD_SECRET"}
            sabrContextUpdate=CTX_SECRET reloadToken=RL_TOK_SECRET visitorData=VISITOR_SECRET
        """.trimIndent()
        val scrubbed = PluginDiagnosticRedactor.redactText(rawLog)
        for (secret in listOf(
            "USTREAMER_SECRET",
            "PO_SECRET",
            "COOKIE_SECRET",
            "RELOAD_SECRET",
            "CTX_SECRET",
            "RL_TOK_SECRET",
            "VISITOR_SECRET",
        )) {
            assertFalse("Expected secret '$secret' to be redacted from: $scrubbed", scrubbed.contains(secret))
        }

        val report = PluginDiagnosticReportFormatter.formatReport(
            deviceInfo = PluginDiagnosticDeviceInfo(
                appVersion = "2.0.51",
                androidVersion = "16",
                androidSdkInt = 36,
                deviceManufacturer = "Test",
                deviceModel = "Device",
                audioCapabilities = DeviceAudioCapabilities(
                    supportedMimeTypes = listOf("audio/mp4a-latm", "audio/opus"),
                    supportedSabrVersion = 1,
                    sabrAudioContainers = listOf("audio/mp4", "audio/webm"),
                ),
            ),
            plugins = emptyList(),
            entries = emptyList(),
        )
        assertTrue(report.contains("SabrSupport: v1 (containers=audio/mp4, audio/webm)"))
    }

    @Test
    fun pluginManagerWebAuthMetadataOverloadAndOutboundGuardDefaultsRemainBackwardCompatible() = runBlocking {
        var delegatedCalls = 0
        val legacyManager = object : PluginManager {
            override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> =
                MutableStateFlow(persistentListOf())

            override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?) =
                Result.failure<PluginPreviewInfo>(NotImplementedError())

            override suspend fun previewPluginFromUrl(url: String) =
                Result.failure<PluginPreviewInfo>(NotImplementedError())

            override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo) =
                Result.failure<PluginImportResult>(NotImplementedError())

            override suspend fun updatePluginFromUrl(pluginId: String) =
                Result.failure<PluginImportResult>(NotImplementedError())

            override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean) = Result.success(Unit)
            override suspend fun uninstallPlugin(pluginId: String) = Result.success(Unit)
            override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?) = Result.success(Unit)
            override suspend fun getUserVariables(pluginId: String) = emptyMap<String, String>()
            override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>) =
                Result.success(PluginAuthState())

            override suspend fun startQrLogin(pluginId: String) = Result.failure<PluginQrSession>(NotImplementedError())
            override suspend fun pollQrLogin(pluginId: String, key: String) =
                Result.failure<PluginQrPollResult>(NotImplementedError())

            override suspend fun submitWebAuthCookies(
                pluginId: String,
                cookiesByDomain: Map<String, Map<String, String>>,
                rawCookieHeader: String?,
            ): Result<PluginAuthState> {
                delegatedCalls += 1
                return Result.success(PluginAuthState(loggedIn = true))
            }

            override suspend fun refreshAuthStatus(pluginId: String) = Result.success(PluginAuthState())
            override suspend fun logoutPlugin(pluginId: String) = Result.success(PluginAuthState())
            override suspend fun exportBackupManifest(includeLocalScripts: Boolean) = emptyList<PluginBackupEntry>()
            override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>) = Result.success(0)
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
            override suspend fun getSnapshotCacheUsageByServer() = emptyMap<ServerId, Long>()
            override suspend fun clearSnapshotCache(serverId: ServerId?) = 0L
        }

        val res = legacyManager.submitWebAuthCookies(
            pluginId = "mf_demo",
            cookiesByDomain = mapOf("example.com" to mapOf("SID" to "abc")),
            rawCookieHeader = "SID=abc",
            sessionMetadata = PluginWebAuthSessionMetadata(userAgent = "Mozilla/5.0", acceptLanguage = "en-US"),
        )
        assertTrue(res.isSuccess)
        assertEquals(1, delegatedCalls)

        val headers = PluginOutboundUrlGuard.DEFAULT.resolveDeclarativeHeaders(
            serverId = ServerId.forPlugin("mf_demo"),
            targetUrl = "https://cdn.example.com/a",
            kind = PluginRequestHeaderKind.AUDIO,
        )
        assertNotNull(headers)
        assertTrue(headers.isEmpty())
    }
}
