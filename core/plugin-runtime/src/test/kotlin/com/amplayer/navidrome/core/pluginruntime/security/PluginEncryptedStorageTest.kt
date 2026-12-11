package com.amplayer.navidrome.core.pluginruntime.security

import java.io.File
import java.nio.file.Files
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginEncryptedStorageTest {

    @Test
    fun `aes gcm cipher encrypts with fresh iv and detects tampering`() {
        val cipher = AesGcmJvmPluginSecretCipher()
        val c1 = cipher.encrypt("super-secret-token")
        val c2 = cipher.encrypt("super-secret-token")

        assertNotEquals(c1, c2)
        assertFalse(c1.contains("super-secret-token"))
        assertEquals("super-secret-token", cipher.decrypt(c1))
        assertEquals("super-secret-token", cipher.decrypt(c2))

        val tampered = c1.dropLast(2) + "AA"
        assertTrue(runCatching { cipher.decrypt(tampered) }.isFailure)
    }

    @Test
    fun `cookie jar encrypts on disk, isolates per plugin, and handles domain path expiry`() {
        val rootDir = Files.createTempDirectory("plugin_cookie_test").toFile()
        try {
            var nowMs = 1_700_000_000_000L
            val cipher = AesGcmJvmPluginSecretCipher()
            val store = PluginEncryptedFileStore(rootDir, cipher)
            val registry = PluginCookieJarRegistry(store, clockMs = { nowMs })

            val jarA = registry.cookieJarFor("plugin_a")
            val jarB = registry.cookieJarFor("plugin_b")
            val apiUrl = "https://api.example.test/v1/search".toHttpUrl()
            val rootUrl = "https://example.test/home".toHttpUrl()

            jarA.saveFromResponse(
                apiUrl,
                listOf(
                    Cookie.Builder()
                        .name("SESSION_TOKEN")
                        .value("tok_secret_value_123")
                        .domain("example.test")
                        .path("/")
                        .expiresAt(nowMs + 60_000L)
                        .build(),
                    Cookie.Builder()
                        .name("SECURE_ONLY")
                        .value("https_val")
                        .domain("api.example.test")
                        .path("/v1")
                        .secure()
                        .expiresAt(nowMs + 60_000L)
                        .build(),
                ),
            )

            // Verify raw disk file is encrypted (plaintext never leaked).
            val rawCookieFile = File(rootDir, "secrets/plugin_a/cookies.enc")
            assertTrue(rawCookieFile.isFile)
            val rawText = rawCookieFile.readText()
            assertFalse(rawText.contains("tok_secret_value_123"))
            assertFalse(rawText.contains("SESSION_TOKEN"))

            // Verify plugin A loads cookies for subdomain & root, while plugin B sees none.
            val loadedApi = jarA.loadForRequest(apiUrl).associate { it.name to it.value }
            assertEquals("tok_secret_value_123", loadedApi["SESSION_TOKEN"])
            assertEquals("https_val", loadedApi["SECURE_ONLY"])
            assertTrue(jarB.loadForRequest(apiUrl).isEmpty())

            // Secure cookie must not be sent over plain HTTP.
            val insecureApi = "http://api.example.test/v1/search".toHttpUrl()
            val insecureLoaded = jarA.loadForRequest(insecureApi).associate { it.name to it.value }
            assertEquals("tok_secret_value_123", insecureLoaded["SESSION_TOKEN"])
            assertFalse(insecureLoaded.containsKey("SECURE_ONLY"))

            // Reload fresh jar from disk and verify persistence.
            val reloadedJarA = PluginEncryptedCookieJar("plugin_a", store, clockMs = { nowMs })
            assertEquals(
                "tok_secret_value_123",
                reloadedJarA.loadForRequest(rootUrl).firstOrNull { it.name == "SESSION_TOKEN" }?.value,
            )

            // Advance clock past expiry -> cookies pruned cleanly.
            nowMs += 120_000L
            assertTrue(reloadedJarA.loadForRequest(apiUrl).isEmpty())
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun `user variables store encrypts values and isolates plugins`() {
        val rootDir = Files.createTempDirectory("plugin_vars_test").toFile()
        try {
            val store = PluginEncryptedFileStore(rootDir, AesGcmJvmPluginSecretCipher())
            val varsStore = PluginUserVariablesStore(store)

            varsStore.saveVariables("p1", mapOf("TOKEN" to "secret_abc", "REGION" to "cn"))
            assertEquals(mapOf("TOKEN" to "secret_abc", "REGION" to "cn"), varsStore.getVariables("p1"))
            assertTrue(varsStore.getVariables("p2").isEmpty())

            val rawFile = File(rootDir, "secrets/p1/user_variables.enc")
            assertFalse(rawFile.readText().contains("secret_abc"))

            val reloaded = PluginUserVariablesStore(store)
            assertEquals("secret_abc", reloaded.getVariables("p1")["TOKEN"])

            reloaded.mergeVariables("p1", mapOf("TOKEN" to "updated_xyz", "EXTRA" to "1"))
            assertEquals("updated_xyz", reloaded.getVariables("p1")["TOKEN"])
            assertEquals("1", reloaded.getVariables("p1")["EXTRA"])

            reloaded.clearVariables("p1")
            assertTrue(reloaded.getVariables("p1").isEmpty())
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun `cookie jar deduplicates by name preferring most specific and newest`() {
        val rootDir = Files.createTempDirectory("plugin_cookie_dedup_test").toFile()
        try {
            var nowMs = 1_700_000_000_000L
            val store = PluginEncryptedFileStore(rootDir, AesGcmJvmPluginSecretCipher())
            val jar = PluginEncryptedCookieJar("plugin_dedup", store, clockMs = { nowMs })
            val subUrl = "https://api.example.test/v1/user".toHttpUrl()

            // Save parent-domain and subdomain cookies with the same name.
            jar.saveFromResponse(
                subUrl,
                listOf(
                    Cookie.Builder()
                        .name("SESSION")
                        .value("parent_val")
                        .domain("example.test")
                        .path("/")
                        .expiresAt(nowMs + 60_000L)
                        .build(),
                    Cookie.Builder()
                        .name("SESSION")
                        .value("sub_val")
                        .domain("api.example.test")
                        .path("/")
                        .expiresAt(nowMs + 60_000L)
                        .build(),
                ),
            )
            val firstLoad = jar.loadForRequest(subUrl)
            assertEquals(1, firstLoad.count { it.name == "SESSION" })
            assertEquals("sub_val", firstLoad.first { it.name == "SESSION" }.value)

            // Host-only cookie on api.example.test beats domain cookie on api.example.test.
            nowMs += 1_000L
            jar.saveFromResponse(
                subUrl,
                listOf(
                    Cookie.Builder()
                        .name("SESSION")
                        .value("host_only_val")
                        .hostOnlyDomain("api.example.test")
                        .path("/")
                        .expiresAt(nowMs + 60_000L)
                        .build(),
                ),
            )
            val hostOnlyLoad = jar.loadForRequest(subUrl)
            assertEquals(1, hostOnlyLoad.count { it.name == "SESSION" })
            assertEquals("host_only_val", hostOnlyLoad.first { it.name == "SESSION" }.value)

            // Longer path cookie wins for matching path.
            nowMs += 1_000L
            jar.saveFromResponse(
                subUrl,
                listOf(
                    Cookie.Builder()
                        .name("SESSION")
                        .value("path_v1_val")
                        .hostOnlyDomain("api.example.test")
                        .path("/v1")
                        .expiresAt(nowMs + 60_000L)
                        .build(),
                ),
            )
            val pathLoad = jar.loadForRequest(subUrl)
            assertEquals(1, pathLoad.count { it.name == "SESSION" })
            assertEquals("path_v1_val", pathLoad.first { it.name == "SESSION" }.value)
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun `importCookies collapses redundant subdomains under parent domain and supports atomic clearBeforeImport`() {
        val rootDir = Files.createTempDirectory("plugin_cookie_collapse_test").toFile()
        try {
            var nowMs = 1_700_000_000_000L
            val store = PluginEncryptedFileStore(rootDir, AesGcmJvmPluginSecretCipher())
            val jar = PluginEncryptedCookieJar("plugin_collapse", store, clockMs = { nowMs })
            val api3Url = "https://api3.example.test/v1/me".toHttpUrl()

            // Seed a legacy stale subdomain cookie plus unrelated stale cookie.
            jar.importCookies(
                cookiesByDomain = mapOf(
                    "https://api3.example.test" to mapOf("AUTH_TOKEN" to "stale_sub_token", "STALE_FLAG" to "1"),
                ),
            )

            // Import multi-domain batch with parent + subdomains -> redundant subdomains collapse under parent,
            // and stale subdomain copy of AUTH_TOKEN is pruned.
            nowMs += 1_000L
            jar.importCookies(
                cookiesByDomain = mapOf(
                    "https://example.test" to mapOf("AUTH_TOKEN" to "fresh_parent_token"),
                    "https://api.example.test" to mapOf("AUTH_TOKEN" to "fresh_parent_token", "API_ONLY" to "yes"),
                    "https://api3.example.test" to mapOf("AUTH_TOKEN" to "fresh_parent_token"),
                ),
                rawCookieHeader = "CSRF=abc123",
                defaultDomains = listOf(
                    "https://example.test",
                    "https://api.example.test",
                    "https://api3.example.test",
                ),
            )

            val loadedApi3 = jar.loadForRequest(api3Url)
            assertEquals(1, loadedApi3.count { it.name == "AUTH_TOKEN" })
            assertEquals("fresh_parent_token", loadedApi3.first { it.name == "AUTH_TOKEN" }.value)
            assertEquals("example.test", loadedApi3.first { it.name == "AUTH_TOKEN" }.domain)
            assertEquals(1, loadedApi3.count { it.name == "CSRF" })
            assertEquals("abc123", loadedApi3.first { it.name == "CSRF" }.value)
            assertEquals("yes", jar.loadForRequest("https://api.example.test/x".toHttpUrl()).first { it.name == "API_ONLY" }.value)

            // clearBeforeImport atomically removes all old cookies (including STALE_FLAG / API_ONLY) before importing fresh ones.
            nowMs += 1_000L
            jar.importCookies(
                cookiesByDomain = mapOf("https://example.test" to mapOf("AUTH_TOKEN" to "qr_fresh_999")),
                clearBeforeImport = true,
            )
            val afterReplace = jar.loadForRequest(api3Url)
            assertEquals(1, afterReplace.size)
            assertEquals("AUTH_TOKEN", afterReplace.single().name)
            assertEquals("qr_fresh_999", afterReplace.single().value)
            assertFalse(jar.snapshotCookieMap().containsKey("STALE_FLAG"))
            assertFalse(jar.snapshotCookieMap().containsKey("API_ONLY"))
        } finally {
            rootDir.deleteRecursively()
        }
    }
}
