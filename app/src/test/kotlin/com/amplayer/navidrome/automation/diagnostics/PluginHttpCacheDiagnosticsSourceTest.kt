package com.amplayer.navidrome.automation.diagnostics

import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpCacheOutcome
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpCacheScopeMetrics
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpCacheTelemetrySnapshot
import com.amplayer.navidrome.core.pluginruntime.http.PluginReadOnlyHttpCacheManager
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginHttpCacheDiagnosticsSourceTest {

    @Before
    fun setUp() {
        DiagnosticsGate.reset()
    }

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
    }

    @Test
    fun `enforces BIT_PLUGIN_SANDBOX zero idle overhead and emits strictly redacted per-scope aggregates`() = runTest {
        val providerCalls = AtomicInteger(0)
        val scopeHashA = "a1b2c3d4e5f60001a1b2c3d4e5f60001a1b2c3d4e5f60001a1b2c3d4e5f60001"
        val scopeHashB = "f0e1d2c3b4a50002f0e1d2c3b4a50002f0e1d2c3b4a50002f0e1d2c3b4a50002"
        val source = PluginHttpCacheDiagnosticsSource(
            snapshotProvider = {
                providerCalls.incrementAndGet()
                PluginHttpCacheTelemetrySnapshot(
                    totalHitCount = 12L,
                    totalRevalidatedCount = 3L,
                    totalMissCount = 5L,
                    totalBypassCount = 7L,
                    totalBytesUsed = 48_000L,
                    maxBytesPerScope = 24L * 1024L * 1024L,
                    maxTotalBytes = 128L * 1024L * 1024L,
                    openScopeCount = 2,
                    scopes = listOf(
                        PluginHttpCacheScopeMetrics("navidrome", scopeHashA, hitCount = 10L, revalidatedCount = 2L, missCount = 3L, bypassCount = 4L, bytesUsed = 32_000L),
                        PluginHttpCacheScopeMetrics("demo_plugin", scopeHashB, hitCount = 2L, revalidatedCount = 1L, missCount = 2L, bypassCount = 3L, bytesUsed = 16_000L),
                    ),
                )
            },
        )

        assertEquals(PluginHttpCacheDiagnosticsSource.SOURCE_ID, source.descriptor.id)
        assertEquals(DiagnosticsGate.BIT_PLUGIN_SANDBOX, source.descriptor.gateBit)
        assertFalse(source.isActive())

        // Gate OFF -> active=false, zero provider invocations, zero scopes.
        val offRaw = source.collectSnapshotJson("corr-off")
        assertEquals(0, providerCalls.get())
        val offJson = Json.parseToJsonElement(offRaw).jsonObject
        assertFalse(offJson["active"]!!.jsonPrimitive.boolean)
        assertEquals(0L, offJson["totalHitCount"]!!.jsonPrimitive.long)
        assertEquals(0L, offJson["totalBytesUsed"]!!.jsonPrimitive.long)
        assertTrue(offJson["scopes"]!!.jsonArray.isEmpty())

        // Gate ON -> reports aggregate and per-(pluginId, accountScopeHash) metrics.
        DiagnosticsGate.enable(DiagnosticsGate.BIT_PLUGIN_SANDBOX)
        assertTrue(source.isActive())
        val onRaw = source.collectSnapshotJson("corr-on")
        assertEquals(1, providerCalls.get())
        val onJson = Json.parseToJsonElement(onRaw).jsonObject
        assertTrue(onJson["active"]!!.jsonPrimitive.boolean)
        assertEquals("corr-on", onJson["correlationId"]!!.jsonPrimitive.content)
        assertEquals(12L, onJson["totalHitCount"]!!.jsonPrimitive.long)
        assertEquals(3L, onJson["totalRevalidatedCount"]!!.jsonPrimitive.long)
        assertEquals(5L, onJson["totalMissCount"]!!.jsonPrimitive.long)
        assertEquals(7L, onJson["totalBypassCount"]!!.jsonPrimitive.long)
        assertEquals(0.75, onJson["hitRatio"]!!.jsonPrimitive.double, 0.0001)
        assertEquals(48_000L, onJson["totalBytesUsed"]!!.jsonPrimitive.long)
        assertEquals(2, onJson["openScopeCount"]!!.jsonPrimitive.int)

        val scopes = onJson["scopes"]!!.jsonArray
        assertEquals(2, scopes.size)
        val first = scopes[0].jsonObject
        assertEquals("navidrome", first["pluginId"]!!.jsonPrimitive.content)
        assertEquals(scopeHashA, first["accountScopeHash"]!!.jsonPrimitive.content)
        assertEquals(10L, first["hitCount"]!!.jsonPrimitive.long)
        assertEquals(2L, first["revalidatedCount"]!!.jsonPrimitive.long)
        assertEquals(3L, first["missCount"]!!.jsonPrimitive.long)
        assertEquals(4L, first["bypassCount"]!!.jsonPrimitive.long)
        assertEquals(32_000L, first["bytesUsed"]!!.jsonPrimitive.long)

        // Redaction check: zero URLs, tokens, cookies, or filesystem paths.
        val lower = onRaw.lowercase()
        for (forbidden in listOf("http://", "https://", "bearer", "cookie", "token", "/data/", "/tmp/", "password")) {
            assertFalse("Diagnostics JSON must never contain '$forbidden': $onRaw", lower.contains(forbidden))
        }
    }

    @Test
    fun `integrates with real PluginReadOnlyHttpCacheManager recording outcomes bytes and clear operations`() = runTest {
        val tempDir = Files.createTempDirectory("plugin_http_cache_diag_test").toFile()
        try {
            val manager = PluginReadOnlyHttpCacheManager(cacheRootDir = tempDir)
            val source = PluginHttpCacheDiagnosticsSource(httpCacheManager = manager)

            manager.recordOutcome("alpha", "raw_secret_account_id_42", PluginHttpCacheOutcome.MISS)
            manager.recordOutcome("alpha", "raw_secret_account_id_42", PluginHttpCacheOutcome.HIT)
            manager.recordOutcome("alpha", "raw_secret_account_id_42", PluginHttpCacheOutcome.REVALIDATED)
            manager.recordOutcome("alpha", "raw_secret_account_id_42", PluginHttpCacheOutcome.BYPASS)
            manager.recordOutcome("beta", null, PluginHttpCacheOutcome.BYPASS)

            // Seed a synthetic file inside alpha's hashed scope directory to verify per-scope byte accounting.
            val alphaScopeDir = File(
                File(File(tempDir, PluginReadOnlyHttpCacheManager.CACHE_ROOT_DIR_NAME), sha256("alpha")),
                sha256("raw_secret_account_id_42"),
            ).apply { mkdirs() }
            File(alphaScopeDir, "entry.0").writeBytes(ByteArray(2048))

            DiagnosticsGate.enable(DiagnosticsGate.BIT_PLUGIN_SANDBOX)
            val jsonRaw = source.collectSnapshotJson("corr-real-1")
            // Raw account ID and tempDir path must NEVER appear in the redacted snapshot!
            assertFalse(jsonRaw.contains("raw_secret_account_id_42"))
            assertFalse(jsonRaw.contains(tempDir.absolutePath))

            val root = Json.parseToJsonElement(jsonRaw).jsonObject
            assertEquals(1L, root["totalHitCount"]!!.jsonPrimitive.long)
            assertEquals(1L, root["totalRevalidatedCount"]!!.jsonPrimitive.long)
            assertEquals(1L, root["totalMissCount"]!!.jsonPrimitive.long)
            assertEquals(2L, root["totalBypassCount"]!!.jsonPrimitive.long)
            assertEquals(2048L, root["totalBytesUsed"]!!.jsonPrimitive.long)

            val scopes = root["scopes"]!!.jsonArray
            assertEquals(2, scopes.size)
            val alphaRow = scopes.first { it.jsonObject["pluginId"]!!.jsonPrimitive.content == "alpha" }.jsonObject
            assertEquals(sha256("raw_secret_account_id_42"), alphaRow["accountScopeHash"]!!.jsonPrimitive.content)
            assertEquals(2048L, alphaRow["bytesUsed"]!!.jsonPrimitive.long)

            // clearPlugin removes alpha telemetry and bytes while preserving beta.
            manager.clearPlugin("alpha")
            val afterClear = Json.parseToJsonElement(source.collectSnapshotJson("corr-real-2")).jsonObject
            assertEquals(0L, afterClear["totalHitCount"]!!.jsonPrimitive.long)
            assertEquals(1L, afterClear["totalBypassCount"]!!.jsonPrimitive.long)
            assertEquals(0L, afterClear["totalBytesUsed"]!!.jsonPrimitive.long)
            assertEquals(1, afterClear["scopes"]!!.jsonArray.size)

            manager.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun sha256(value: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
