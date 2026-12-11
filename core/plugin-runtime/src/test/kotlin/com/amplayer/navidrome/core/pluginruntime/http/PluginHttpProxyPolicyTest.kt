package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginHttpProxyPolicyTest {

    private lateinit var tempDir: File
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("plugin_http_policy_test").toFile()
        server = MockWebServer()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
        tempDir.deleteRecursively()
    }

    @Test
    fun `enforces per-plugin concurrency semaphore limit`() = runBlocking {
        val currentInFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val active = currentInFlight.incrementAndGet()
                maxInFlight.accumulateAndGet(active, ::maxOf)
                Thread.sleep(150L)
                currentInFlight.decrementAndGet()
                return MockResponse().setResponseCode(200).setBody("ok")
            }
        }
        server.start()

        val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
        val proxy = OkHttpPluginHttpProxy(PluginCookieJarRegistry(store))
        proxy.updatePluginPolicy("p_conc", PluginRequestPolicy(maxConcurrentRequests = 2))

        val url = server.url("/slow").toString()
        val results = (1..5).map { idx ->
            async {
                proxy.execute(PluginHttpRequest(pluginId = "p_conc", requestId = "r$idx", url = url))
            }
        }.awaitAll()

        assertTrue(results.all { it.status == 200 })
        assertTrue(
            "Max concurrent in-flight requests should be <= 2, observed ${maxInFlight.get()}",
            maxInFlight.get() in 1..2,
        )
    }

    @Test
    fun `enforces minRequestIntervalMs pacing gate per plugin`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody("ok")
        }
        server.start()

        val virtualNow = AtomicLong(10_000L)
        val recordedDelays = Collections.synchronizedList(mutableListOf<Long>())
        val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
        val proxy = OkHttpPluginHttpProxy(
            cookieJarRegistry = PluginCookieJarRegistry(store),
            clockMs = { virtualNow.get() },
            delayFn = { ms ->
                recordedDelays.add(ms)
                virtualNow.addAndGet(ms)
            },
        )
        proxy.updatePluginPolicy(
            "p_pace",
            PluginRequestPolicy(maxConcurrentRequests = 4, minRequestIntervalMs = 150L),
        )

        val url = server.url("/ping").toString()
        repeat(3) { idx ->
            val res = proxy.execute(PluginHttpRequest(pluginId = "p_pace", requestId = "r$idx", url = url))
            assertEquals(200, res.status)
        }

        // First call fires immediately; 2nd and 3rd calls each wait 150ms.
        assertEquals(listOf(150L, 150L), recordedDelays)
    }

    @Test
    fun `enforces capped HTTP 429 Retry-After cooldown and isolates across plugins`() = runBlocking {
        val hits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/rate-3s" -> {
                        if (hits.incrementAndGet() == 1) {
                            MockResponse().setResponseCode(429).addHeader("Retry-After", "3")
                        } else {
                            MockResponse().setResponseCode(200).setBody("recovered")
                        }
                    }
                    "/rate-huge" -> MockResponse().setResponseCode(429).addHeader("Retry-After", "999")
                    else -> MockResponse().setResponseCode(200).setBody("ok")
                }
            }
        }
        server.start()

        val virtualNow = AtomicLong(50_000L)
        val recordedDelays = Collections.synchronizedList(mutableListOf<Long>())
        val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
        val proxy = OkHttpPluginHttpProxy(
            cookieJarRegistry = PluginCookieJarRegistry(store),
            clockMs = { virtualNow.get() },
            delayFn = { ms ->
                recordedDelays.add(ms)
                virtualNow.addAndGet(ms)
            },
        )
        proxy.updatePluginPolicy("p_a", PluginRequestPolicy(respectRetryAfter = true))
        proxy.updatePluginPolicy("p_b", PluginRequestPolicy(respectRetryAfter = true))
        proxy.updatePluginPolicy("p_ignore", PluginRequestPolicy(respectRetryAfter = false))

        // Plugin A hits 429 Retry-After: 3 -> next call for Plugin A waits 3000ms.
        assertEquals(429, proxy.execute(PluginHttpRequest(pluginId = "p_a", url = server.url("/rate-3s").toString())).status)

        // Plugin B is completely unaffected by Plugin A's cooldown.
        assertEquals(200, proxy.execute(PluginHttpRequest(pluginId = "p_b", url = server.url("/ok").toString())).status)
        assertTrue(recordedDelays.isEmpty())

        // Plugin A's follow-up observes the 3000ms cooldown.
        assertEquals(200, proxy.execute(PluginHttpRequest(pluginId = "p_a", url = server.url("/rate-3s").toString())).status)
        assertEquals(listOf(3_000L), recordedDelays)

        // Huge Retry-After (999s) is safely capped to DEFAULT_MAX_RETRY_AFTER_MS (10_000ms).
        recordedDelays.clear()
        assertEquals(429, proxy.execute(PluginHttpRequest(pluginId = "p_a", url = server.url("/rate-huge").toString())).status)
        assertEquals(200, proxy.execute(PluginHttpRequest(pluginId = "p_a", url = server.url("/ok").toString())).status)
        assertEquals(listOf(PluginRequestPolicy.DEFAULT_MAX_RETRY_AFTER_MS), recordedDelays)

        // Plugin with respectRetryAfter = false does not sleep after HTTP 429.
        recordedDelays.clear()
        assertEquals(429, proxy.execute(PluginHttpRequest(pluginId = "p_ignore", url = server.url("/rate-huge").toString())).status)
        assertEquals(200, proxy.execute(PluginHttpRequest(pluginId = "p_ignore", url = server.url("/ok").toString())).status)
        assertTrue(recordedDelays.isEmpty())
    }
}
