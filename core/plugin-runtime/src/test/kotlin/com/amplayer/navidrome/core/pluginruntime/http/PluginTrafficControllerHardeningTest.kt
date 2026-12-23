package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.PluginTrafficBudgetTracker
import com.amplayer.navidrome.core.source.PluginTrafficContext
import com.amplayer.navidrome.core.source.RetryAfterResolution
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class PluginTrafficControllerHardeningTest {

    private lateinit var tempDir: File
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("plugin_traffic_hardening_test").toFile()
        server = MockWebServer()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
        tempDir.deleteRecursively()
    }

    private fun createProxy(
        virtualNow: AtomicLong,
        recordedDelays: MutableList<Long> = Collections.synchronizedList(mutableListOf()),
        rateLimitStore: PluginRateLimitStateStore = PluginRateLimitStateStore(clockMs = virtualNow::get),
    ): OkHttpPluginHttpProxy {
        val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
        return OkHttpPluginHttpProxy(
            cookieJarRegistry = PluginCookieJarRegistry(store),
            clockMs = virtualNow::get,
            delayFn = { ms ->
                recordedDelays.add(ms)
                virtualNow.addAndGet(ms)
            },
            allowLoopbackForTests = true,
            rateLimitStateStore = rateLimitStore,
        )
    }

    @Test
    fun `Retry-After 3600 enforces full 1-hour global cooldown while Agent tasks fail fast`() = runBlocking {
        val outboundHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val hit = outboundHits.incrementAndGet()
                return if (request.path == "/trigger-429" && hit == 1) {
                    MockResponse().setResponseCode(429).addHeader("Retry-After", "3600")
                } else {
                    MockResponse().setResponseCode(200).setBody("ok")
                }
            }
        }
        server.start()

        val virtualNow = AtomicLong(1_000_000L)
        val recordedDelays = Collections.synchronizedList(mutableListOf<Long>())
        val rateLimitStore = PluginRateLimitStateStore(clockMs = virtualNow::get)
        val proxy = createProxy(virtualNow, recordedDelays, rateLimitStore)
        val inspector: PluginRateLimitInspector = proxy
        proxy.updatePluginPolicy("p_hour", PluginRequestPolicy(maxConcurrentRequests = 4, respectRetryAfter = true))

        val initialResp = proxy.execute(
            PluginHttpRequest(pluginId = "p_hour", url = server.url("/trigger-429").toString()),
        )
        assertEquals(429, initialResp.status)
        assertEquals(1, outboundHits.get())

        val snapshot = inspector.rateLimitSnapshot("p_hour")
        assertTrue(inspector.isCoolingDown("p_hour"))
        assertTrue(snapshot.isCoolingDown)
        assertFalse(snapshot.unknownRecovery)
        assertEquals(3_600_000L, snapshot.remainingCooldownMs)

        // Agent task with 30s wait cap fails fast immediately with full ~3_600_000ms retryAfterMs.
        val agentCtx = PluginTrafficContext(
            priority = PluginTrafficPriority.LOW,
            accountScopeKey = "acct-1",
            endpointTag = "playlist.page",
            isAgentRequest = true,
            budget = PluginTrafficBudgetTracker(maxHttpRequests = 10, maxTotalWaitMs = 30_000L),
        )
        val agentErr = assertThrowsPluginRateLimited {
            withContext(agentCtx) {
                proxy.execute(PluginHttpRequest(pluginId = "p_hour", url = server.url("/page/2").toString()))
            }
        }
        assertEquals(429, agentErr.httpStatus)
        assertEquals(3_600_000L, agentErr.retryAfterMs)
        assertFalse(agentErr.unknownRecovery)
        assertTrue("Agent fail-fast must not sleep", recordedDelays.isEmpty())
        assertEquals("Zero outbound requests while cooling down", 1, outboundHits.get())

        // Queued requests, pagination, and fresh sessions stay blocked past 10s, 15m, 30m, and 59m.
        for (advanceMs in listOf(10_000L, 890_000L, 900_000L, 1_740_000L)) {
            virtualNow.addAndGet(advanceMs)
            assertTrue(inspector.isCoolingDown("p_hour"))
            val expectedRemaining = 3_600_000L - (virtualNow.get() - 1_000_000L)
            assertEquals(expectedRemaining, inspector.rateLimitSnapshot("p_hour").remainingCooldownMs)

            // Pagination (NORMAL)
            val normalErr = assertThrowsPluginRateLimited {
                proxy.execute(
                    PluginHttpRequest(
                        pluginId = "p_hour",
                        url = server.url("/search?page=3").toString(),
                        priority = PluginTrafficPriority.NORMAL,
                    ),
                )
            }
            assertEquals(expectedRemaining, normalErr.retryAfterMs)

            // Fresh Agent session (LOW)
            val freshAgentErr = assertThrowsPluginRateLimited {
                withContext(
                    PluginTrafficContext(
                        priority = PluginTrafficPriority.LOW,
                        accountScopeKey = "acct-2",
                        isAgentRequest = true,
                    ),
                ) {
                    proxy.execute(PluginHttpRequest(pluginId = "p_hour", url = server.url("/fresh-session").toString()))
                }
            }
            assertEquals(expectedRemaining, freshAgentErr.retryAfterMs)
            assertEquals(1, outboundHits.get())
        }

        // Advance final 60s to complete full 3,600s window -> requests resume cleanly.
        virtualNow.addAndGet(60_000L)
        assertFalse(inspector.isCoolingDown("p_hour"))
        assertEquals(0L, inspector.rateLimitSnapshot("p_hour").remainingCooldownMs)
        val recovered = proxy.execute(PluginHttpRequest(pluginId = "p_hour", url = server.url("/recovered").toString()))
        assertEquals(200, recovered.status)
        assertEquals(2, outboundHits.get())
    }

    @Test
    fun `HTTP-date Retry-After parses full recovery duration without truncation`() {
        val nowMs = 1_700_000_000_000L
        val twoHoursLater = Instant.ofEpochMilli(nowMs + 7_200_000L)
        val httpDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(twoHoursLater.atZone(ZoneOffset.UTC))

        val parsed = PluginRateLimitStateStore.parseRetryAfter(httpDate, nowMs)
        assertEquals(RetryAfterResolution.Known(7_200_000L), parsed)
        assertEquals(RetryAfterResolution.Unknown, PluginRateLimitStateStore.parseRetryAfter(null, nowMs))
        assertEquals(RetryAfterResolution.Unknown, PluginRateLimitStateStore.parseRetryAfter("   ", nowMs))
        assertEquals(RetryAfterResolution.Unknown, PluginRateLimitStateStore.parseRetryAfter("-5", nowMs))
        assertEquals(RetryAfterResolution.Unknown, PluginRateLimitStateStore.parseRetryAfter("not-a-date", nowMs))
    }

    @Test
    fun `unknown Retry-After latches unknownRecovery breaker with zero fake 1s retry`() = runBlocking {
        val outboundHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                outboundHits.incrementAndGet()
                return MockResponse().setResponseCode(429) // Intentionally omits Retry-After
            }
        }
        server.start()

        val virtualNow = AtomicLong(500_000L)
        val recordedDelays = Collections.synchronizedList(mutableListOf<Long>())
        val proxy = createProxy(virtualNow, recordedDelays)
        proxy.updatePluginPolicy("p_unknown", PluginRequestPolicy(respectRetryAfter = true))

        val first = proxy.execute(PluginHttpRequest(pluginId = "p_unknown", url = server.url("/no-header").toString()))
        assertEquals(429, first.status)
        assertEquals(1, outboundHits.get())

        val snapshot = proxy.rateLimitSnapshot("p_unknown")
        assertTrue(snapshot.isCoolingDown)
        assertTrue(snapshot.unknownRecovery)
        assertEquals(0L, snapshot.remainingCooldownMs)

        // Even after advancing clock by 10 seconds, unknown-recovery breaker stays latched with 0 retries.
        virtualNow.addAndGet(10_000L)
        val err = assertThrowsPluginRateLimited {
            withContext(PluginTrafficContext(priority = PluginTrafficPriority.LOW, isAgentRequest = true)) {
                proxy.execute(PluginHttpRequest(pluginId = "p_unknown", url = server.url("/next").toString()))
            }
        }
        assertTrue(err.unknownRecovery)
        assertNull(err.retryAfterMs)
        assertTrue("Unknown Retry-After must not fake a 1s sleep", recordedDelays.isEmpty())
        assertEquals(1, outboundHits.get())
    }

    @Test
    fun `HIGH playback is never starved by LOW Agent pacing or concurrency and Agent ignores respectRetryAfter false`() =
        runBlocking {
            val lowEntered = CountDownLatch(1)
            val releaseLow = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    return when (request.path) {
                        "/low-slow" -> {
                            lowEntered.countDown()
                            releaseLow.await(5, TimeUnit.SECONDS)
                            MockResponse().setResponseCode(200).setBody("low")
                        }
                        "/agent-429" -> MockResponse().setResponseCode(429).addHeader("Retry-After", "600")
                        else -> MockResponse().setResponseCode(200).setBody("ok")
                    }
                }
            }
            server.start()

            val virtualNow = AtomicLong(10_000L)
            val recordedDelays = Collections.synchronizedList(mutableListOf<Long>())
            val proxy = createProxy(virtualNow, recordedDelays)
            proxy.updatePluginPolicy(
                "p_prio",
                PluginRequestPolicy(maxConcurrentRequests = 2, minRequestIntervalMs = 0L, respectRetryAfter = false),
            )

            // 1. LOW Agent occupies its single slot -> HIGH playback still completes immediately.
            val lowJob = async(Dispatchers.IO) {
                withContext(PluginTrafficContext(priority = PluginTrafficPriority.LOW, isAgentRequest = true)) {
                    proxy.execute(PluginHttpRequest(pluginId = "p_prio", url = server.url("/low-slow").toString()))
                }
            }
            assertTrue(lowEntered.await(3, TimeUnit.SECONDS))

            val highResp = withTimeout(1_500L) {
                proxy.execute(
                    PluginHttpRequest(
                        pluginId = "p_prio",
                        url = server.url("/high-stream").toString(),
                        priority = PluginTrafficPriority.HIGH,
                    ),
                )
            }
            assertEquals(200, highResp.status)
            assertTrue("HIGH must not inherit Agent 500ms floor delay", recordedDelays.isEmpty())

            releaseLow.countDown()
            assertEquals(200, lowJob.await().status)

            // 2. Second Agent request observes the conservative 500ms floor even when plugin declares 0ms.
            recordedDelays.clear()
            withContext(PluginTrafficContext(priority = PluginTrafficPriority.LOW, isAgentRequest = true)) {
                val res = proxy.execute(PluginHttpRequest(pluginId = "p_prio", url = server.url("/agent-2").toString()))
                assertEquals(200, res.status)
            }
            assertEquals(listOf(PluginRequestPolicy.DEFAULT_AGENT_MIN_REQUEST_INTERVAL_MS), recordedDelays)

            // 3. Agent ALWAYS enforces 429 cooldown even when plugin sets respectRetryAfter = false.
            withContext(PluginTrafficContext(priority = PluginTrafficPriority.LOW, isAgentRequest = true)) {
                assertEquals(429, proxy.execute(PluginHttpRequest(pluginId = "p_prio", url = server.url("/agent-429").toString())).status)
            }
            val agentBlocked = assertThrowsPluginRateLimited {
                withContext(PluginTrafficContext(priority = PluginTrafficPriority.LOW, isAgentRequest = true)) {
                    proxy.execute(PluginHttpRequest(pluginId = "p_prio", url = server.url("/agent-after-429").toString()))
                }
            }
            assertEquals(600_000L, agentBlocked.retryAfterMs)

            // 4. Stricter plugin-declared interval > 5s is preserved via rawMinRequestIntervalMs.
            val strictPolicy = PluginRequestPolicy.createClamped(minRequestIntervalMs = 8_000L)
            assertEquals(5_000L, strictPolicy.minRequestIntervalMs)
            assertEquals(8_000L, strictPolicy.rawMinRequestIntervalMs)
            assertEquals(8_000L, strictPolicy.effectiveStrictMinRequestIntervalMs)
            assertEquals(8_000L, strictPolicy.effectiveAgentMinRequestIntervalMs)
        }

    @Test
    fun `JS RATE_LIMITED error propagates httpStatus and retryAfterMs and engages global cooldown`() = runBlocking {
        val virtualNow = AtomicLong(2_000_000L)
        val proxy = createProxy(virtualNow)
        val engine = InProcessQuickJsEngine(httpProxy = proxy)
        val adapter = MusicFreePluginAdapter(
            jsEngine = engine,
            clockMs = virtualNow::get,
            httpProxy = proxy,
        )
        try {
            val businessLimitScript = """
                module.exports = {
                  platform: 'BizLimit',
                  async search(query, page) {
                    var err = new Error('Business layer rate limited');
                    err.code = 'RATE_LIMITED';
                    err.httpStatus = 200;
                    err.retryAfterMs = 180000;
                    throw err;
                  },
                  async getTopLists() {
                    var err = new Error('Unknown recovery business limit');
                    err.code = 'RATE_LIMITED';
                    throw err;
                  }
                };
            """.trimIndent()

            val ex = assertThrowsPluginRateLimited {
                withContext(
                    PluginTrafficContext(
                        priority = PluginTrafficPriority.LOW,
                        accountScopeKey = "acct-js",
                        endpointTag = "search",
                        isAgentRequest = true,
                    ),
                ) {
                    adapter.callMethod(
                        pluginId = "p_js_biz",
                        scriptCode = businessLimitScript,
                        userVariables = emptyMap(),
                        methodPath = "search",
                        args = JsonArray(emptyList()),
                    )
                }
            }
            assertEquals(200, ex.httpStatus)
            assertEquals(180_000L, ex.retryAfterMs)
            assertFalse(ex.unknownRecovery)

            // Global PluginRateLimitInspector is immediately armed for the full 180s!
            assertTrue(proxy.isCoolingDown("p_js_biz"))
            val snap = proxy.rateLimitSnapshot("p_js_biz")
            assertEquals(180_000L, snap.remainingCooldownMs)
            assertFalse(snap.unknownRecovery)

            // JS RATE_LIMITED without retryAfterMs latches unknownRecovery = true.
            val unknownEx = assertThrowsPluginRateLimited {
                adapter.callMethod(
                    pluginId = "p_js_unknown",
                    scriptCode = businessLimitScript,
                    userVariables = emptyMap(),
                    methodPath = "getTopLists",
                    args = JsonArray(emptyList()),
                )
            }
            assertTrue(unknownEx.unknownRecovery)
            assertNull(unknownEx.retryAfterMs)
            assertTrue(proxy.isCoolingDown("p_js_unknown"))
            assertTrue(proxy.rateLimitSnapshot("p_js_unknown").unknownRecovery)
        } finally {
            engine.close()
        }
    }

    @Test
    fun `PluginTrafficBudgetTracker counts every real outbound HTTP attempt and stops at cap`() = runBlocking {
        val outboundHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                outboundHits.incrementAndGet()
                return MockResponse().setResponseCode(200).setBody("hit-${request.path}")
            }
        }
        server.start()

        val virtualNow = AtomicLong(3_000_000L)
        val proxy = createProxy(virtualNow)
        val budget = PluginTrafficBudgetTracker(maxHttpRequests = 3, maxTotalWaitMs = 30_000L)
        val agentCtx = PluginTrafficContext(
            priority = PluginTrafficPriority.LOW,
            accountScopeKey = "acct-budget",
            isAgentRequest = true,
            budget = budget,
        )

        withContext(agentCtx) {
            for (i in 1..3) {
                val resp = proxy.execute(
                    PluginHttpRequest(pluginId = "p_budget", url = server.url("/item/$i").toString()),
                )
                assertEquals(200, resp.status)
            }
            assertEquals(3, budget.httpRequestsUsed())
            assertEquals(3, outboundHits.get())

            // 4th attempt is blocked BEFORE hitting the wire.
            val overCap = assertThrowsPluginRateLimited {
                proxy.execute(
                    PluginHttpRequest(pluginId = "p_budget", url = server.url("/item/4").toString()),
                )
            }
            assertNotNull(overCap.message)
            assertFalse(overCap.unknownRecovery)
            assertEquals(3, budget.httpRequestsUsed())
            assertEquals(3, outboundHits.get())
        }

        // Local task budget exhaustion must NOT poison the global server rate-limit cooldown.
        assertFalse(proxy.isCoolingDown("p_budget"))
    }

    @Test
    fun `short-TTL read coalescer deduplicates identical Agent GET requests`() = runBlocking {
        val outboundHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                outboundHits.incrementAndGet()
                Thread.sleep(60L)
                return MockResponse().setResponseCode(200).setBody("coalesced-payload")
            }
        }
        server.start()

        val virtualNow = AtomicLong(4_000_000L)
        val proxy = createProxy(virtualNow)
        val url = server.url("/catalog/detail?id=42").toString()
        val agentCtx = PluginTrafficContext(
            priority = PluginTrafficPriority.LOW,
            accountScopeKey = "acct-coalesce",
            isAgentRequest = true,
        )

        val responses = withContext(agentCtx) {
            (1..3).map {
                async(Dispatchers.IO) {
                    proxy.execute(PluginHttpRequest(pluginId = "p_coalesce", url = url))
                }
            }.awaitAll()
        }
        assertTrue(responses.all { it.status == 200 && it.bodyText == "coalesced-payload" })
        assertEquals(1, outboundHits.get())
    }

    private suspend fun assertThrowsPluginRateLimited(block: suspend () -> Unit): PluginSourceException {
        try {
            block()
            fail("Expected PluginSourceException(RATE_LIMITED)")
        } catch (ex: PluginSourceException) {
            assertEquals(PluginErrorCode.RATE_LIMITED, ex.code)
            return ex
        }
        error("Unreachable")
    }
}
