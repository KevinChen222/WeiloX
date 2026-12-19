package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.ServerId
import java.time.ZoneOffset
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginDiagnosticsContractsTest {

    @Test
    fun `redactor redacts sensitive headers including Apple Music user tokens`() {
        val headers = mapOf(
            "Authorization" to "Bearer eyJhbGciOiJFUzI1NiJ9.eyJpc3MiOiJ0ZXN0In0.sig1234567890",
            "Media-User-Token" to "Atza|IwEBIA_super_secret_apple_mut_token_value",
            "Music-User-Token" to "mut_secret_value_998877",
            "X-Apple-Music-User-Token" to "another_apple_secret",
            "Cookie" to "MUSIC_U=deadbeef123456; __csrf=xyz987",
            "Set-Cookie" to "session_id=topsecret; Path=/; HttpOnly",
            "X-Api-Key" to "sk-live-123456789",
            "Proxy-Authorization" to "Basic dXNlcjpwYXNz",
            "User-Agent" to "WeiloX/2.0.42",
            "Content-Type" to "application/json",
        )

        val redacted = PluginDiagnosticRedactor.redactHeaders(headers)

        assertTrue(redacted["Authorization"]!!.startsWith("[REDACTED len="))
        assertTrue(redacted["Media-User-Token"]!!.startsWith("[REDACTED len="))
        assertTrue(redacted["Music-User-Token"]!!.startsWith("[REDACTED len="))
        assertTrue(redacted["X-Apple-Music-User-Token"]!!.startsWith("[REDACTED len="))
        assertTrue(redacted["Cookie"]!!.startsWith("[REDACTED len="))
        assertTrue(redacted["Set-Cookie"]!!.startsWith("[REDACTED len="))
        assertTrue(redacted["X-Api-Key"]!!.startsWith("[REDACTED len="))
        assertTrue(redacted["Proxy-Authorization"]!!.startsWith("[REDACTED len="))
        assertEquals("WeiloX/2.0.42", redacted["User-Agent"])
        assertEquals("application/json", redacted["Content-Type"])
    }

    @Test
    fun `redactor redacts sensitive URL query params and userinfo while preserving host path and safe params`() {
        val rawUrl = "https://alice:hunter2@api.music.example.com/v1/catalog/us/songs/12345" +
            "?l=en-US&limit=25&token=tok_secret_abc&sig=deadbeef&mut=appleMutSecret" +
            "&media-user-token=mut1234&access_token=acc_999&apikey=key_555&storefront=us"

        val redacted = PluginDiagnosticRedactor.redactUrl(rawUrl)

        assertTrue(redacted.startsWith("https://[REDACTED]@api.music.example.com/v1/catalog/us/songs/12345?"))
        assertTrue(redacted.contains("l=en-US"))
        assertTrue(redacted.contains("limit=25"))
        assertTrue(redacted.contains("storefront=us"))
        assertTrue(redacted.contains("token=[REDACTED len=14]"))
        assertTrue(redacted.contains("sig=[REDACTED len=8]"))
        assertTrue(redacted.contains("mut=[REDACTED len=14]"))
        assertTrue(redacted.contains("media-user-token=[REDACTED len=7]"))
        assertTrue(redacted.contains("access_token=[REDACTED len=7]"))
        assertTrue(redacted.contains("apikey=[REDACTED len=7]"))
        assertFalse(redacted.contains("hunter2"))
        assertFalse(redacted.contains("tok_secret_abc"))
        assertFalse(redacted.contains("appleMutSecret"))
        assertFalse(redacted.contains("mut1234"))
        assertFalse(redacted.contains("acc_999"))
        assertFalse(redacted.contains("key_555"))
    }

    @Test
    fun `redactor redacts path-encoded sensitive manifest segments while preserving benign paths`() {
        val hlsUrl = "https://manifest.media.example.com/api/manifest/hls_variant" +
            "/expire/1766100000/ei/EI_SECRET_VAL/ip/203.0.113.42/id/o-track123" +
            "/n/N_CHALLENGE_XYZ/sig/SIG_SECRET_9988/lsig/LSIG_SECRET_7766" +
            "/s/S_CIPHER_VAL/pot/POT_SECRET_5544/token/TOK_PATH_1122" +
            "/signature/SIGNATURE_VAL/key/KEY_VAL/secret/SEC_VAL" +
            "/auth/AUTH_VAL/cookie/COOKIE_VAL/session/SESS_VAL" +
            "/file/index.m3u8?itag=140&pot=QUERY_POT_SECRET"

        val redactedUrl = PluginDiagnosticRedactor.redactUrl(hlsUrl)
        val redactedHostAndPath = PluginDiagnosticRedactor.redactUrlHostAndPath(hlsUrl)
        val redactedAgain = PluginDiagnosticRedactor.redactUrl(redactedUrl)

        assertEquals(redactedUrl, redactedAgain)
        assertTrue(redactedHostAndPath.startsWith("https://manifest.media.example.com/api/manifest/hls_variant/expire/1766100000/"))
        assertTrue(redactedHostAndPath.endsWith("/file/index.m3u8"))
        assertTrue(redactedHostAndPath.contains("/id/o-track123/"))
        assertTrue(redactedHostAndPath.contains("/ip/[REDACTED len=12]/"))
        assertTrue(redactedHostAndPath.contains("/sig/[REDACTED len=15]/"))
        assertTrue(redactedHostAndPath.contains("/lsig/[REDACTED len=16]/"))
        assertTrue(redactedHostAndPath.contains("/n/[REDACTED len=15]/"))
        assertTrue(redactedHostAndPath.contains("/pot/[REDACTED len=15]/"))
        assertTrue(redactedHostAndPath.contains("/ei/[REDACTED len=13]/"))
        assertTrue(redactedUrl.contains("?itag=140&pot=[REDACTED len=16]"))
        assertFalse(redactedHostAndPath.contains("?"))

        for (secret in listOf(
            "EI_SECRET_VAL",
            "203.0.113.42",
            "N_CHALLENGE_XYZ",
            "SIG_SECRET_9988",
            "LSIG_SECRET_7766",
            "S_CIPHER_VAL",
            "POT_SECRET_5544",
            "TOK_PATH_1122",
            "SIGNATURE_VAL",
            "KEY_VAL",
            "SEC_VAL",
            "AUTH_VAL",
            "COOKIE_VAL",
            "SESS_VAL",
            "QUERY_POT_SECRET",
        )) {
            assertFalse("Expected '$secret' redacted from redactUrl: $redactedUrl", redactedUrl.contains(secret))
            assertFalse("Expected '$secret' redacted from redactUrlHostAndPath: $redactedHostAndPath", redactedHostAndPath.contains(secret))
        }

        // Benign REST/media paths and non-RFC fallback URLs with spaces remain intact outside sensitive pairs.
        val benignUrl = "https://api.music.example.com/v1/catalog/us/songs/12345/playlist/index.m3u8"
        assertEquals(benignUrl, PluginDiagnosticRedactor.redactUrl(benignUrl))
        assertEquals(benignUrl, PluginDiagnosticRedactor.redactUrlHostAndPath(benignUrl))

        val fallbackUrl = "https://manifest.media.example.com/api/manifest/ip/198.51.100.7/sig/FALLBACK_SIG/file/my track.m3u8"
        val redactedFallback = PluginDiagnosticRedactor.redactUrlHostAndPath(fallbackUrl)
        assertTrue(redactedFallback.contains("/api/manifest/ip/[REDACTED len=12]/sig/[REDACTED len=12]/file/my track.m3u8"))
        assertFalse(redactedFallback.contains("198.51.100.7"))
        assertFalse(redactedFallback.contains("FALLBACK_SIG"))
    }

    @Test
    fun `redactor redacts Bearer tokens JWTs cookies and inline secret JSON fields in free text`() {
        val jwt = "eyJhbGciOiJFUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c"
        val text = buildString {
            append("Failed request with Authorization: Bearer superSecretBearer999 ")
            append("jwt=$jwt ")
            append("""payload={"media-user-token":"appleMutSecretValue","music-user-token":"musicMutSecret","songId":"42"} """)
            append("Cookie: MUSIC_U=secretCookieVal; __csrf=csrfToken123; Path=/; HttpOnly")
        }

        val redacted = PluginDiagnosticRedactor.redactText(text)

        assertFalse(redacted.contains("superSecretBearer999"))
        assertFalse(redacted.contains("SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c"))
        assertFalse(redacted.contains("appleMutSecretValue"))
        assertFalse(redacted.contains("musicMutSecret"))
        assertFalse(redacted.contains("secretCookieVal"))
        assertFalse(redacted.contains("csrfToken123"))
        assertTrue(redacted.contains(""""songId":"42""""))
        assertTrue(redacted.contains("[REDACTED_JWT len="))
        assertTrue(redacted.contains("Path=/"))
        assertTrue(redacted.contains("HttpOnly"))
    }

    @Test
    fun `report formatter includes capabilities plugin key presence only and filters entries`() {
        val plugin = InstalledPlugin(
            pluginId = "mf_apple_music",
            serverId = ServerId.forPlugin("mf_apple_music"),
            name = "Apple Music Demo",
            version = "1.2.3",
            kind = PluginKind.PRIMARY,
            enabled = true,
            minHostVersion = "2.0.42",
            declaredDomains = persistentListOf("amp-api.music.example.com"),
            networkPolicy = PluginNetworkPolicy(
                allowedHosts = persistentListOf("amp-api.music.example.com", "*.cdn.example.com"),
                allowPrivateNetwork = false,
            ),
            authSpec = PluginAuthSpec(
                userVariables = persistentListOf(
                    PluginUserVariableSpec(key = "media_user_token", name = "Media User Token", secret = true),
                    PluginUserVariableSpec(key = "storefront", name = "Storefront", secret = false),
                ),
            ),
            authState = PluginAuthState(
                loggedIn = true,
                account = PluginAccountInfo(nickname = "Tester"),
            ),
            attachedEnhancerId = "lx_hires",
        )
        val summary = PluginDiagnosticPluginSummary.fromInstalledPlugin(
            plugin = plugin,
            userVariables = mapOf(
                "media_user_token" to "TOP_SECRET_MUT_VALUE",
                "storefront" to "",
            ),
        )

        val deviceInfo = PluginDiagnosticDeviceInfo(
            appVersion = "2.0.43",
            androidVersion = "15",
            androidSdkInt = 35,
            deviceManufacturer = "Google",
            deviceModel = "Pixel 9",
            supportedAbis = listOf("arm64-v8a"),
            localeTag = "zh-CN",
            audioCapabilities = DeviceAudioCapabilities(
                supportedMimeTypes = listOf("audio/alac", "audio/eac3-joc", "audio/flac", "audio/mp4a-latm"),
                supportsDolbyAtmos = true,
                supportsAc3 = true,
                supportsEac3 = true,
                supportsAlac = true,
                drmSchemes = listOf("clearkey", "widevine"),
            ),
        )

        val entries = listOf(
            PluginDiagnosticLogEntry(
                timestampEpochMs = 1_700_000_000_000L,
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.HTTP,
                pluginId = "mf_apple_music",
                event = "http_response",
                message = "GET https://amp-api.music.example.com/v1/play?token=leakMe123 -> 200",
                detail = "Bearer shouldBeRedactedToo",
            ),
            PluginDiagnosticLogEntry(
                timestampEpochMs = 1_700_000_001_000L,
                level = PluginLogLevel.ERROR,
                category = PluginLogCategory.SANDBOX,
                pluginId = "mf_other",
                event = "method_failed",
                message = "Other plugin error",
            ),
        )

        val report = PluginDiagnosticReportFormatter.formatReport(
            deviceInfo = deviceInfo,
            plugins = listOf(summary),
            entries = entries,
            targetPluginId = "mf_apple_music",
            exportedAtEpochMs = 1_700_000_005_000L,
            zoneId = ZoneOffset.UTC,
        )

        assertTrue(report.contains("Scope: plugin:mf_apple_music"))
        assertTrue(report.contains("WeiloXVersion: 2.0.43"))
        assertTrue(report.contains("DrmSchemes: clearkey, widevine"))
        assertTrue(report.contains("dolbyAtmos=true"))
        assertTrue(report.contains("alac=true"))
        assertTrue(report.contains("flac=true"))
        assertTrue(report.contains("media_user_token=SET, storefront=EMPTY"))
        assertFalse(report.contains("TOP_SECRET_MUT_VALUE"))
        assertFalse(report.contains("leakMe123"))
        assertFalse(report.contains("shouldBeRedactedToo"))
        assertTrue(report.contains("[Diagnostic Log Timeline (1 entries)]"))
        assertFalse(report.contains("Other plugin error"))
    }
}
