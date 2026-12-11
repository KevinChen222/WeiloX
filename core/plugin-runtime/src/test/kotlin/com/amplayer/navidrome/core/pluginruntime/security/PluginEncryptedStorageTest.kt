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
}
