package com.amplayer.navidrome.ui.plugin

import com.amplayer.navidrome.core.source.PluginWebAuthSpec
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginWebViewAuthPaneTest {

    @Test
    fun extractCookiesFiltersByCaptureAndRequiredKeysAcrossDomains() {
        val spec = PluginWebAuthSpec(
            loginUrl = "https://auth.example.com/login",
            cookieDomains = persistentListOf(".example.com", "api.example.com"),
            captureCookies = persistentListOf("SESSION_ID", "CSRF_TOKEN"),
            requiredCookies = persistentListOf("SESSION_ID"),
        )
        val extracted = extractWebAuthCookiesFromSnapshot(
            spec = spec,
            rawCookiesByUrl = mapOf(
                "https://auth.example.com/login" to "SESSION_ID=abc123; TRACKING=ignored; CSRF_TOKEN=xyz789",
                "https://api.example.com/" to "OTHER=dropme",
            ),
        )

        assertTrue(extracted.hasRequiredCookies)
        assertEquals(
            mapOf("auth.example.com" to mapOf("SESSION_ID" to "abc123", "CSRF_TOKEN" to "xyz789")),
            extracted.cookiesByDomain,
        )
        assertTrue(extracted.rawCookieHeader.contains("SESSION_ID=abc123"))
        assertTrue(extracted.rawCookieHeader.contains("CSRF_TOKEN=xyz789"))
        assertFalse(extracted.rawCookieHeader.contains("TRACKING"))
        assertFalse(extracted.rawCookieHeader.contains("OTHER"))
    }

    @Test
    fun extractCookiesReportsIncompleteWhenRequiredKeyMissing() {
        val spec = PluginWebAuthSpec(
            loginUrl = "https://auth.example.com/login",
            captureCookies = persistentListOf("SESSION_ID", "CSRF_TOKEN"),
            requiredCookies = persistentListOf("SESSION_ID", "CSRF_TOKEN"),
        )
        val extracted = extractWebAuthCookiesFromSnapshot(
            spec = spec,
            rawCookiesByUrl = mapOf(
                "https://auth.example.com/login" to "CSRF_TOKEN=only-csrf",
            ),
        )

        assertFalse(extracted.hasRequiredCookies)
        assertEquals(mapOf("auth.example.com" to mapOf("CSRF_TOKEN" to "only-csrf")), extracted.cookiesByDomain)
    }

    @Test
    fun buildCookieProbeUrlsNormalizesAndDeduplicatesDomains() {
        val spec = PluginWebAuthSpec(
            loginUrl = "https://auth.example.com/login",
            cookieDomains = persistentListOf(".example.com", "https://api.example.com/path", "auth.example.com"),
        )
        val urls = buildWebAuthCookieProbeUrls(
            spec = spec,
            currentUrl = "https://auth.example.com/login",
        )

        assertEquals(
            listOf(
                "https://auth.example.com/login",
                "https://example.com/",
                "https://api.example.com/",
                "https://auth.example.com/",
            ),
            urls,
        )
    }

    @Test
    fun sanitizeWebViewUserAgentStripsEmbeddedWebViewMarkers() {
        val raw = "Mozilla/5.0 (Linux; Android 15; Pixel 9 Build/AP3A.241005.015; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.135 Mobile Safari/537.36"
        val sanitized = sanitizeWebViewUserAgent(raw)
        assertEquals(
            "Mozilla/5.0 (Linux; Android 15; Pixel 9 Build/AP3A.241005.015) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36",
            sanitized,
        )
        assertEquals(null, sanitizeWebViewUserAgent("   "))
    }

    @Test
    fun buildWebAuthAcceptLanguageFormatsBcp47FallbackChain() {
        assertEquals("zh-CN,zh;q=0.9,en-US;q=0.8,en;q=0.7", buildWebAuthAcceptLanguage(java.util.Locale.SIMPLIFIED_CHINESE))
        assertEquals("en-US,en;q=0.9", buildWebAuthAcceptLanguage(java.util.Locale.US))
    }

    @Test
    fun shouldAutoCaptureHonorsAutoCaptureFlagAndSuccessUrlPatterns() {
        val manualOnly = PluginWebAuthSpec(
            loginUrl = "https://auth.example.com/login",
            autoCapture = false,
        )
        assertFalse(shouldAutoCaptureWebAuth(manualOnly, "https://music.example.com/"))

        val patternGated = PluginWebAuthSpec(
            loginUrl = "https://auth.example.com/login",
            successUrlPatterns = persistentListOf("https://music.example.com/*", "app.example.com/home*"),
            autoCapture = true,
        )
        assertFalse(shouldAutoCaptureWebAuth(patternGated, "https://auth.example.com/login?step=2fa"))
        assertTrue(shouldAutoCaptureWebAuth(patternGated, "https://music.example.com/library"))
        assertTrue(shouldAutoCaptureWebAuth(patternGated, "https://app.example.com/home?tab=liked"))
    }
}
