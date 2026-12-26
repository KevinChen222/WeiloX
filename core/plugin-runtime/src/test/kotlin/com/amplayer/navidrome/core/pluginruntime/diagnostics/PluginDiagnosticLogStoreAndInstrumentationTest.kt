package com.amplayer.navidrome.core.pluginruntime.diagnostics

import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginEvalMode
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginDiagnosticFailureSummary
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginDiagnosticLogStoreAndInstrumentationTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("weilox-plugin-diag-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `store enforces ring buffer cap filters by pluginId clears selectively and reloads persisted jsonl`() {
        val file = File(tempDir, "plugin_diagnostics/plugin_runtime.jsonl")
        val clock = AtomicLong(1_700_000_000_000L)
        val store = PluginDiagnosticLogStore(
            storageFile = file,
            maxEntries = 5,
            maxFileBytes = 64 * 1024L,
            clockMs = { clock.getAndAdd(1_000L) },
            asyncPersistence = false,
        )

        store.log(PluginLogLevel.INFO, PluginLogCategory.HTTP, "p1", "e1", "m1 Authorization: Bearer secretToken123")
        store.log(PluginLogLevel.WARN, PluginLogCategory.AUTH, "p2", "e2", "m2")
        store.log(PluginLogLevel.INFO, PluginLogCategory.STREAM, "p1", "e3", "m3")
        store.log(PluginLogLevel.ERROR, PluginLogCategory.DRM, "p2", "e4", "m4")
        store.log(PluginLogLevel.INFO, PluginLogCategory.PLAYBACK, "p1", "e5", "m5")
        store.log(PluginLogLevel.DEBUG, PluginLogCategory.JS_CONSOLE, "p1", "e6", "m6")

        assertEquals(5, store.entryCount())
        assertEquals(3, store.entryCount("p1"))
        assertEquals(2, store.entryCount("p2"))
        // Oldest entry e1 was evicted by ring cap 5
        assertEquals(listOf("e2", "e3", "e4", "e5", "e6"), store.snapshot().map { it.event })

        // Verify persisted file never contains raw secret
        val rawFileText = file.readText(Charsets.UTF_8)
        assertFalse(rawFileText.contains("secretToken123"))

        // Reload in a brand new store instance
        val reloaded = PluginDiagnosticLogStore(
            storageFile = file,
            maxEntries = 5,
            maxFileBytes = 64 * 1024L,
            asyncPersistence = false,
        )
        assertEquals(5, reloaded.entryCount())
        assertEquals(listOf("e3", "e5", "e6"), reloaded.snapshot("p1").map { it.event })

        // Clear only p1
        reloaded.clear("p1")
        assertEquals(0, reloaded.entryCount("p1"))
        assertEquals(2, reloaded.entryCount("p2"))

        val reloadedAfterSelectiveClear = PluginDiagnosticLogStore(
            storageFile = file,
            maxEntries = 5,
            maxFileBytes = 64 * 1024L,
            asyncPersistence = false,
        )
        assertEquals(listOf("e2", "e4"), reloadedAfterSelectiveClear.snapshot().map { it.event })

        // Clear all
        reloadedAfterSelectiveClear.clear(null)
        assertEquals(0, reloadedAfterSelectiveClear.entryCount())
        assertFalse(file.exists())
    }

    @Test
    fun `in process quickjs engine forwards console log warn error debug and redacts secrets`() = runBlocking {
        val logStore = PluginDiagnosticLogStore(storageFile = null, asyncPersistence = false)
        val fileStore = PluginEncryptedFileStore(File(tempDir, "enc"), AesGcmJvmPluginSecretCipher())
        val httpProxy = OkHttpPluginHttpProxy(PluginCookieJarRegistry(fileStore), diagnosticLogger = logStore)
        val engine = InProcessQuickJsEngine(httpProxy = httpProxy, diagnosticLogger = logStore)

        try {
            val script = """
                module.exports = {
                  platform: "ConsoleDemo",
                  async getMediaSource(item) {
                    console.debug("debug check", item.id);
                    console.log("resolving with Authorization: Bearer superSecretJsBearer999");
                    console.warn("fallback warning media-user-token=appleMutSecretInJs");
                    console.error("fatal detail https://cdn.example.com/a.m3u8?token=urlSecret777&lang=en");
                    return { url: "https://cdn.example.com/audio.mp3" };
                  }
                };
            """.trimIndent()

            val result = engine.evaluate(
                PluginJsEvalRequest(
                    pluginId = "mf_console_demo",
                    mode = PluginEvalMode.CALL_MUSICFREE_METHOD,
                    scriptCode = script,
                    methodPath = "getMediaSource",
                    argsJson = """[{"id":"song-1"}]""",
                ),
            )
            assertTrue(result.ok)

            val consoleEntries = logStore.snapshot("mf_console_demo")
                .filter { it.category == PluginLogCategory.JS_CONSOLE }
            assertEquals(4, consoleEntries.size)
            assertEquals(PluginLogLevel.DEBUG, consoleEntries[0].level)
            assertEquals(PluginLogLevel.INFO, consoleEntries[1].level)
            assertEquals(PluginLogLevel.WARN, consoleEntries[2].level)
            assertEquals(PluginLogLevel.ERROR, consoleEntries[3].level)

            val joined = consoleEntries.joinToString("\n") { it.message }
            assertFalse(joined.contains("superSecretJsBearer999"))
            assertFalse(joined.contains("appleMutSecretInJs"))
            assertFalse(joined.contains("urlSecret777"))
            assertTrue(joined.contains("lang=en"))
            assertTrue(joined.contains("[REDACTED len="))
        } finally {
            engine.close()
        }
    }

    @Test
    fun `http proxy logs responses allowlist blocks and 429 cooldowns without leaking secrets`() = runBlocking {
        val logStore = PluginDiagnosticLogStore(storageFile = null, asyncPersistence = false)
        val fileStore = PluginEncryptedFileStore(File(tempDir, "enc_http"), AesGcmJvmPluginSecretCipher())
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val code = if (req.url.encodedPath.contains("rate")) 429 else 200
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 429) "Too Many Requests" else "OK")
                    .apply {
                        if (code == 429) header("Retry-After", "2")
                    }
                    .body("""{"ok":true}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val proxy = OkHttpPluginHttpProxy(
            cookieJarRegistry = PluginCookieJarRegistry(fileStore),
            baseClient = fakeClient,
            delayFn = {},
            diagnosticLogger = logStore,
        )
        proxy.updatePluginNetworkPolicy(
            pluginId = "mf_apple",
            policy = PluginNetworkPolicy(
                allowedHosts = persistentListOf("api.example.com"),
                allowPrivateNetwork = false,
            ),
        )

        // 1) Allowed request with sensitive header + query param
        val okResp = proxy.execute(
            PluginHttpRequest(
                pluginId = "mf_apple",
                url = "https://api.example.com/v1/song?id=10&token=secretQueryTok",
                method = "GET",
                headers = mapOf(
                    "Authorization" to "Bearer secretHeaderBearer",
                    "Media-User-Token" to "secretAppleMutHeader",
                ),
            ),
        )
        assertEquals(200, okResp.status)

        // 2) Blocked host by allowlist
        val blockedResp = proxy.execute(
            PluginHttpRequest(
                pluginId = "mf_apple",
                url = "https://evil.other.com/steal?key=secretKey",
                method = "GET",
            ),
        )
        assertEquals(0, blockedResp.status)

        // 3) 429 rate-limited response
        val rateResp = proxy.execute(
            PluginHttpRequest(
                pluginId = "mf_apple",
                url = "https://api.example.com/v1/rate",
                method = "GET",
            ),
        )
        assertEquals(429, rateResp.status)

        val entries = logStore.snapshot("mf_apple")
        val allText = entries.joinToString("\n") { "${it.event}: ${it.message} | ${it.detail.orEmpty()}" }
        assertTrue(entries.any { it.event == "http_response" && it.message.contains("-> 200") })
        assertTrue(entries.any { it.event == "http_blocked" && it.level == PluginLogLevel.WARN })
        assertTrue(entries.any { it.event == "http_rate_limited" && it.level == PluginLogLevel.WARN })
        assertTrue(allText.contains("id=10"))
        assertFalse(allText.contains("secretQueryTok"))
        assertFalse(allText.contains("secretHeaderBearer"))
        assertFalse(allText.contains("secretAppleMutHeader"))
        assertFalse(allText.contains("secretKey"))
    }

    @Test
    fun `auth coordinator logs user variable key names and counts without leaking values`() = runBlocking {
        val logStore = PluginDiagnosticLogStore(storageFile = null, asyncPersistence = false)
        val fileStore = PluginEncryptedFileStore(File(tempDir, "enc_auth"), AesGcmJvmPluginSecretCipher())
        val cookieRegistry = PluginCookieJarRegistry(fileStore)
        val varsStore = PluginUserVariablesStore(fileStore)
        val httpProxy = OkHttpPluginHttpProxy(cookieRegistry, diagnosticLogger = logStore)
        val engine = InProcessQuickJsEngine(httpProxy = httpProxy, diagnosticLogger = logStore)
        val adapter = MusicFreePluginAdapter(jsEngine = engine, diagnosticLogger = logStore)
        val authCoordinator = PluginAuthCoordinator(
            adapter = adapter,
            fileStore = fileStore,
            cookieJarRegistry = cookieRegistry,
            userVariablesStore = varsStore,
            diagnosticLogger = logStore,
        )

        try {
            val authSpec = PluginAuthSpec(
                userVariables = persistentListOf(
                    PluginUserVariableSpec(key = "media_user_token", name = "Media User Token", secret = true),
                    PluginUserVariableSpec(key = "storefront", name = "Storefront", secret = false),
                ),
            )
            authCoordinator.saveUserVariables(
                pluginId = "mf_auth_test",
                scriptCode = "module.exports = { platform: 'AuthTest' };",
                authSpec = authSpec,
                values = mapOf(
                    "media_user_token" to "SUPER_PRIVATE_APPLE_MUT_VALUE",
                    "storefront" to "us",
                ),
            )

            val entries = logStore.snapshot("mf_auth_test").filter { it.category == PluginLogCategory.AUTH }
            val allText = entries.joinToString("\n") { "${it.event}: ${it.message} | ${it.detail.orEmpty()}" }
            assertTrue(entries.any { it.event == "save_user_variables" })
            assertTrue(allText.contains("media_user_token"))
            assertTrue(allText.contains("storefront"))
            assertFalse(allText.contains("SUPER_PRIVATE_APPLE_MUT_VALUE"))
        } finally {
            engine.close()
        }
    }

    @Test
    fun `store persists redacted failure summaries independently of ring eviction clears them and marks long field truncation`() {
        val logFile = File(tempDir, "plugin_diagnostics/plugin_runtime.jsonl")
        val failureFile = File(tempDir, "plugin_diagnostics/${PluginDiagnosticLogStore.FAILURE_SUMMARY_FILE_NAME}")
        val clock = AtomicLong(1_700_000_000_000L)
        val store = PluginDiagnosticLogStore(
            storageFile = logFile,
            maxEntries = 4,
            maxFileBytes = 64 * 1024L,
            clockMs = { clock.getAndAdd(1_000L) },
            asyncPersistence = false,
        )

        val failureP1 = PluginDiagnosticFailureSummary(
            timestampEpochMs = 1_700_000_001_000L,
            pluginId = "p1",
            correlationId = "drm-11223344",
            phase = "DRM",
            failureKind = "DRM_PROVISION_REQUEST_FAILED",
            media3ErrorCode = 6002,
            drmScheme = "widevine",
            sessionSecurityLevel = PluginDiagnosticFailureSummary.SECURITY_LEVEL_SESSION_NOT_OPENED,
            failureStage = "getProvisionRequest",
            stageSequence = listOf("openSession(NotProvisionedException)", "getProvisionRequest(FAILED)"),
            mediaDrmDiagnosticInfo = "ERROR_DRM_GENERIC_PLUGIN deviceUniqueId=RAW_DEV_ID_SECRET",
            mediaDrmErrorCode = 0,
            mediaDrmVendorError = null,
            mediaDrmOemError = 0,
            mediaDrmErrorContext = 0,
            summaryMessage = "Provision failed licenseBase64=RAW_LICENSE_SECRET",
        )
        val failureP2 = PluginDiagnosticFailureSummary(
            timestampEpochMs = 1_700_000_002_000L,
            pluginId = "p2",
            phase = "PLAYBACK",
            failureKind = "OTHER",
            summaryMessage = "Secondary plugin failure",
        )
        store.recordFailureSummary(failureP1)
        store.recordFailureSummary(failureP2)

        // Flood ring buffer well beyond maxEntries=4 + test explicit field truncation marker.
        for (i in 0 until 12) {
            store.log(
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.HTTP,
                pluginId = "p1",
                event = "flood_$i",
                message = "A".repeat(1_200),
                detail = "B".repeat(1_200),
            )
        }

        val lastEntry = store.snapshot("p1").last()
        assertTrue("Long message must carry explicit truncation suffix", lastEntry.message.endsWith("...[truncated]"))
        assertTrue("Long detail must carry explicit truncation suffix", lastEntry.detail?.endsWith("...[truncated]") == true)

        // Failure summary survives complete ring eviction and reloads cleanly from disk with secrets redacted.
        assertTrue(failureFile.isFile)
        val rawDiskFailure = failureFile.readText(Charsets.UTF_8)
        assertFalse(rawDiskFailure.contains("RAW_DEV_ID_SECRET"))
        assertFalse(rawDiskFailure.contains("RAW_LICENSE_SECRET"))

        val reloaded = PluginDiagnosticLogStore(
            storageFile = logFile,
            maxEntries = 4,
            maxFileBytes = 64 * 1024L,
            asyncPersistence = false,
        )
        val loadedP1 = reloaded.latestFailureSummary("p1")
        assertNotNull(loadedP1)
        assertEquals("getProvisionRequest", loadedP1?.failureStage)
        assertEquals(0, loadedP1?.mediaDrmErrorCode)
        assertNull(loadedP1?.mediaDrmVendorError)
        assertEquals("p2", reloaded.latestFailureSummary(null)?.pluginId)

        // Cold-start write before lazy hydration must preserve existing persisted scopes on disk!
        val coldStartStore = PluginDiagnosticLogStore(
            storageFile = logFile,
            maxEntries = 4,
            maxFileBytes = 64 * 1024L,
            asyncPersistence = false,
        )
        coldStartStore.recordFailureSummary(
            PluginDiagnosticFailureSummary(
                timestampEpochMs = 1_700_000_003_000L,
                pluginId = "p3",
                phase = "PLAYBACK",
                failureKind = "OTHER",
                summaryMessage = "Cold start plugin failure",
            ),
        )
        assertNotNull("Cold-start write must preserve p1 on disk", coldStartStore.latestFailureSummary("p1"))
        assertNotNull("Cold-start write must preserve p2 on disk", coldStartStore.latestFailureSummary("p2"))
        assertEquals("p3", coldStartStore.latestFailureSummary(null)?.pluginId)

        // Selective clear removes p1 failure summary while keeping p2 and p3 intact.
        coldStartStore.clear("p1")
        assertNull(coldStartStore.latestFailureSummary("p1"))
        assertNotNull(coldStartStore.latestFailureSummary("p2"))
        assertNotNull(coldStartStore.latestFailureSummary("p3"))

        // Global clear removes all failure summaries and deletes latest_failures.json.
        coldStartStore.clear(null)
        assertNull(coldStartStore.latestFailureSummary(null))
        assertFalse(failureFile.exists())
    }

    @Test
    fun `heavy flood strictly bounds memory and disk oldest-first while preserving failure summary across rotation`() {
        val logFile = File(tempDir, "plugin_diagnostics/plugin_runtime.jsonl")
        val clock = AtomicLong(1_700_000_000_000L)
        val store = PluginDiagnosticLogStore(
            storageFile = logFile,
            maxEntries = PluginDiagnosticLogStore.DEFAULT_MAX_ENTRIES,
            maxFileBytes = PluginDiagnosticLogStore.DEFAULT_MAX_FILE_BYTES,
            clockMs = { clock.getAndAdd(100L) },
            asyncPersistence = false,
        )

        val failure = PluginDiagnosticFailureSummary(
            timestampEpochMs = 1_700_000_005_000L,
            pluginId = "mf_flood",
            correlationId = "drm-flood-99",
            phase = "DRM",
            failureKind = "DRM_SESSION_FAILED",
            failureStage = "getKeyRequest",
            stageSequence = listOf("openSession(ok)", "getKeyRequest(FAILED)"),
            summaryMessage = "Widevine license failure before heavy flood",
        )
        store.recordFailureSummary(failure)

        // Flood 3,000 verbose entries (~600B JSONL each => ~1.8 MiB total), exceeding both
        // DEFAULT_MAX_ENTRIES (1,500) and DEFAULT_MAX_FILE_BYTES (1 MiB) multiple times.
        val padding = "payload_segment_".repeat(24) // 384 chars
        for (i in 0 until 3_000) {
            store.log(
                level = if (i % 25 == 0) PluginLogLevel.WARN else PluginLogLevel.INFO,
                category = PluginLogCategory.HTTP,
                pluginId = "mf_flood",
                event = "flood_evt_$i",
                message = "GET https://api.example.com/v1/catalog/tracks/$i -> 200 (110ms)",
                detail = "seq=$i $padding",
            )
        }

        // 1) Memory strictly bounded at 1,500 with oldest-first eviction
        assertEquals(PluginDiagnosticLogStore.DEFAULT_MAX_ENTRIES, store.entryCount())
        val memEntries = store.snapshot(limit = PluginDiagnosticLogStore.DEFAULT_MAX_ENTRIES)
        assertEquals(PluginDiagnosticLogStore.DEFAULT_MAX_ENTRIES, memEntries.size)
        assertEquals("flood_evt_1500", memEntries.first().event)
        assertEquals("flood_evt_2999", memEntries.last().event)
        for (i in 1 until memEntries.size) {
            assertTrue(
                "In-memory entries must remain strictly chronological",
                memEntries[i].timestampEpochMs > memEntries[i - 1].timestampEpochMs,
            )
        }

        // 2) Disk JSONL strictly bounded <= 1 MiB and oldest-first compacted
        assertTrue(logFile.isFile)
        assertTrue(
            "Disk JSONL (${logFile.length()}B) must stay <= DEFAULT_MAX_FILE_BYTES",
            logFile.length() <= PluginDiagnosticLogStore.DEFAULT_MAX_FILE_BYTES,
        )

        // 3) Reload into a fresh store: disk entries are chronological, newest tail intact, and
        // failure summary survived both memory eviction and disk compaction.
        val reloaded = PluginDiagnosticLogStore(
            storageFile = logFile,
            maxEntries = PluginDiagnosticLogStore.DEFAULT_MAX_ENTRIES,
            maxFileBytes = PluginDiagnosticLogStore.DEFAULT_MAX_FILE_BYTES,
            asyncPersistence = false,
        )
        val diskEntries = reloaded.snapshot(limit = PluginDiagnosticLogStore.DEFAULT_MAX_ENTRIES)
        assertTrue("Reloaded disk entries should retain substantial tail", diskEntries.size >= 1_200)
        assertEquals("flood_evt_2999", diskEntries.last().event)
        for (i in 1 until diskEntries.size) {
            assertTrue(
                "Reloaded entries must be strictly chronological with zero duplicates",
                diskEntries[i].timestampEpochMs > diskEntries[i - 1].timestampEpochMs,
            )
        }
        val persistedFailure = reloaded.latestFailureSummary("mf_flood")
        assertNotNull("Failure summary must survive heavy ring & disk rotation", persistedFailure)
        assertEquals("drm-flood-99", persistedFailure?.correlationId)
        assertEquals("getKeyRequest", persistedFailure?.failureStage)
    }

    @Test
    fun `cold start compaction preserves pre-restart history and lazy hydration after byte compaction never duplicates`() {
        val logFile = File(tempDir, "plugin_diagnostics/plugin_runtime.jsonl")
        val clock = AtomicLong(1_700_000_000_000L)

        // Session 1: write 20 entries (~6 KiB) including an important pre-restart failure marker
        val session1 = PluginDiagnosticLogStore(
            storageFile = logFile,
            maxEntries = 100,
            maxFileBytes = 8 * 1024L,
            clockMs = { clock.getAndAdd(1_000L) },
            asyncPersistence = false,
        )
        for (i in 0 until 20) {
            session1.log(
                level = if (i == 15) PluginLogLevel.ERROR else PluginLogLevel.INFO,
                category = PluginLogCategory.STREAM,
                pluginId = "p1",
                event = if (i == 15) "pre_restart_error" else "s1_evt_$i",
                message = "Session1 entry #$i " + "x".repeat(120),
            )
        }

        // Session 2 (cold start, loadedFromDisk == false): append 15 entries crossing 8 KiB BEFORE snapshot()
        val session2 = PluginDiagnosticLogStore(
            storageFile = logFile,
            maxEntries = 100,
            maxFileBytes = 8 * 1024L,
            clockMs = { clock.getAndAdd(1_000L) },
            asyncPersistence = false,
        )
        for (i in 0 until 15) {
            session2.log(
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.HTTP,
                pluginId = "p1",
                event = "s2_evt_$i",
                message = "Session2 entry #$i " + "y".repeat(120),
            )
        }
        assertTrue(logFile.length() <= 8 * 1024L)
        val afterColdCompaction = session2.snapshot(limit = 100)
        assertTrue(
            "Cold-start compaction must preserve pre-restart error event on disk",
            afterColdCompaction.any { it.event == "pre_restart_error" },
        )
        assertEquals("s2_evt_14", afterColdCompaction.last().event)
        for (i in 1 until afterColdCompaction.size) {
            assertTrue(
                "Entries after cold-start compaction + hydration must be strictly ordered without duplicates",
                afterColdCompaction[i].timestampEpochMs > afterColdCompaction[i - 1].timestampEpochMs,
            )
        }

        // Fresh store where disk compacts by maxFileBytes while inMemory still holds fewer than maxEntries
        val compactFile = File(tempDir, "plugin_diagnostics/compact_before_read.jsonl")
        val freshStore = PluginDiagnosticLogStore(
            storageFile = compactFile,
            maxEntries = 100,
            maxFileBytes = 4 * 1024L,
            clockMs = { clock.getAndAdd(1_000L) },
            asyncPersistence = false,
        )
        for (i in 0 until 30) {
            freshStore.log(
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.JS_CONSOLE,
                pluginId = "p1",
                event = "fresh_$i",
                message = "Verbose payload #$i " + "z".repeat(200),
            )
        }
        assertTrue(compactFile.length() <= 4 * 1024L)
        val hydrated = freshStore.snapshot(limit = 100)
        assertEquals(30, hydrated.size)
        assertEquals((0 until 30).map { "fresh_$it" }, hydrated.map { it.event })
    }

    @Test
    fun `concurrent async writes preserve disk order and transposed disk lines never duplicate on hydration`() {
        val logFile = File(tempDir, "plugin_diagnostics/concurrent_async.jsonl")
        val clock = AtomicLong(1_700_000_000_000L)
        val store = PluginDiagnosticLogStore(
            storageFile = logFile,
            maxEntries = 1_500,
            maxFileBytes = 1024 * 1024L,
            clockMs = { clock.getAndAdd(1L) },
            asyncPersistence = true,
        )

        val threadCount = 8
        val perThread = 25
        val totalExpected = threadCount * perThread
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(threadCount)
        val pool = Executors.newFixedThreadPool(threadCount)
        try {
            for (t in 0 until threadCount) {
                pool.execute {
                    try {
                        startGate.await(5, TimeUnit.SECONDS)
                        for (i in 0 until perThread) {
                            store.log(
                                level = PluginLogLevel.INFO,
                                category = PluginLogCategory.HTTP,
                                pluginId = "p_concurrent",
                                event = "evt_${t}_$i",
                                message = "Concurrent entry t=$t i=$i",
                            )
                        }
                    } finally {
                        doneGate.countDown()
                    }
                }
            }
            startGate.countDown()
            assertTrue("Concurrent loggers should finish", doneGate.await(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        // First read triggers lazy ensureLoadedFromDisk(); must produce zero duplicates and match seq order.
        val snap = store.snapshot(limit = 1_500)
        assertEquals(totalExpected, snap.size)
        assertEquals(totalExpected, snap.map { it.event }.toSet().size)
        for (i in 1 until snap.size) {
            assertTrue(
                "In-memory seq order must be strictly increasing",
                (snap[i].seq ?: 0L) > (snap[i - 1].seq ?: 0L),
            )
        }

        store.flushPendingIo()
        val reloaded = PluginDiagnosticLogStore(
            storageFile = logFile,
            maxEntries = 1_500,
            maxFileBytes = 1024 * 1024L,
            asyncPersistence = false,
        )
        val diskSnap = reloaded.snapshot(limit = 1_500)
        assertEquals(snap.map { it.seq }, diskSnap.map { it.seq })
        assertEquals(snap.map { it.event }, diskSnap.map { it.event })

        // Defense-in-depth: even if two lines on disk are transposed before first hydration,
        // ensureLoadedFromDisk() must deduplicate without duplicating the entire timeline.
        val transposedFile = File(tempDir, "plugin_diagnostics/transposed.jsonl")
        val tClock = AtomicLong(1_700_000_100_000L)
        val preStore = PluginDiagnosticLogStore(
            storageFile = transposedFile,
            maxEntries = 500,
            maxFileBytes = 1024 * 1024L,
            clockMs = { tClock.getAndAdd(10L) },
            asyncPersistence = false,
        )
        for (i in 0 until 10) {
            preStore.log(
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.HTTP,
                pluginId = "p_trans",
                event = "pre_$i",
                message = "Pre-restart #$i",
            )
        }

        // Cold-start store logs 20 entries before first snapshot(), then we swap lines 15 & 16 on disk.
        val coldStore = PluginDiagnosticLogStore(
            storageFile = transposedFile,
            maxEntries = 500,
            maxFileBytes = 1024 * 1024L,
            clockMs = { tClock.getAndAdd(10L) },
            asyncPersistence = false,
        )
        for (i in 0 until 20) {
            coldStore.log(
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.HTTP,
                pluginId = "p_trans",
                event = "post_$i",
                message = "Post-restart #$i",
            )
        }
        val lines = transposedFile.readLines(Charsets.UTF_8).toMutableList()
        assertEquals(30, lines.size)
        val tmp = lines[15]
        lines[15] = lines[16]
        lines[16] = tmp
        transposedFile.writeText(lines.joinToString("\n") + "\n", Charsets.UTF_8)

        val hydratedTransposed = coldStore.snapshot(limit = 500)
        assertEquals("Transposed disk entries must never duplicate timeline", 30, hydratedTransposed.size)
        assertEquals(30, hydratedTransposed.map { it.event }.toSet().size)
    }
}
