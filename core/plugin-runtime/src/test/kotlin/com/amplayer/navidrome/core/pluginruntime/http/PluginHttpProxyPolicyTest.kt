package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginSourceException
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
        val proxy = OkHttpPluginHttpProxy(PluginCookieJarRegistry(store), allowLoopbackForTests = true)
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
            allowLoopbackForTests = true,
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
            allowLoopbackForTests = true,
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

        // Huge Retry-After (999s) preserves the full cooldown window without truncation and fails fast
        // when the cooldown exceeds the per-request wait cap.
        recordedDelays.clear()
        assertEquals(429, proxy.execute(PluginHttpRequest(pluginId = "p_a", url = server.url("/rate-huge").toString())).status)
        val failFast = runCatching {
            proxy.execute(PluginHttpRequest(pluginId = "p_a", url = server.url("/ok").toString()))
        }.exceptionOrNull() as? PluginSourceException
        assertEquals(PluginErrorCode.RATE_LIMITED, failFast?.code)
        assertEquals(999_000L, failFast?.retryAfterMs)
        assertTrue(recordedDelays.isEmpty())
        assertTrue(proxy.isCoolingDown("p_a"))

        // Once the full 999s cooldown elapses, follow-up requests succeed again.
        virtualNow.addAndGet(999_000L)
        assertEquals(200, proxy.execute(PluginHttpRequest(pluginId = "p_a", url = server.url("/ok").toString())).status)

        // Plugin with respectRetryAfter = false does not sleep after HTTP 429.
        recordedDelays.clear()
        assertEquals(429, proxy.execute(PluginHttpRequest(pluginId = "p_ignore", url = server.url("/rate-huge").toString())).status)
        assertEquals(200, proxy.execute(PluginHttpRequest(pluginId = "p_ignore", url = server.url("/ok").toString())).status)
        assertTrue(recordedDelays.isEmpty())
    }

    @Test
    fun `honors sendCookies false, empty Cookie header, and replace-cookie without jar contamination`() = runBlocking {
        val observedCookies = Collections.synchronizedList(mutableListOf<String?>())
        val observedReplaceHeader = Collections.synchronizedList(mutableListOf<String?>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                observedCookies.add(request.getHeader("Cookie"))
                observedReplaceHeader.add(request.getHeader("X-WeiloX-Replace-Cookie"))
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Set-Cookie", "AUTH_TOKEN=overwritten_anon; Path=/")
                    .setBody("ok")
            }
        }
        server.start()

        val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
        val cookieRegistry = PluginCookieJarRegistry(store)
        cookieRegistry.cookieJarFor("p_anon").importCookies(
            cookiesByDomain = mapOf(server.hostName to mapOf("AUTH_TOKEN" to "existing_user_session")),
        )
        val proxy = OkHttpPluginHttpProxy(cookieRegistry, allowLoopbackForTests = true)
        val url = server.url("/qr/poll").toString()

        // 1. Default request sends persisted CookieJar cookie.
        proxy.execute(PluginHttpRequest(pluginId = "p_anon", requestId = "c1", url = url))
        assertEquals("AUTH_TOKEN=existing_user_session", observedCookies[0])

        // Re-seed clean session after normal response overwrote jar.
        cookieRegistry.cookieJarFor("p_anon").importCookies(
            cookiesByDomain = mapOf(server.hostName to mapOf("AUTH_TOKEN" to "existing_user_session")),
            clearBeforeImport = true,
        )

        // 2. sendCookies = false sends ZERO Cookie header AND preserves existing jar cookies.
        val anonResp = proxy.execute(
            PluginHttpRequest(pluginId = "p_anon", requestId = "c2", url = url, sendCookies = false),
        )
        assertEquals(200, anonResp.status)
        assertEquals(null, observedCookies[1])
        assertTrue(anonResp.multiHeaders["set-cookie"]?.any { it.contains("overwritten_anon") } == true)
        assertEquals("existing_user_session", cookieRegistry.cookieJarFor("p_anon").snapshotCookieMap()["AUTH_TOKEN"])

        // 3. Explicit empty Cookie: "" suppresses jar cookies even when sendCookies defaults to true.
        proxy.execute(
            PluginHttpRequest(
                pluginId = "p_anon",
                requestId = "c3",
                url = url,
                headers = mapOf("Cookie" to ""),
            ),
        )
        assertEquals(null, observedCookies[2])
        assertEquals("existing_user_session", cookieRegistry.cookieJarFor("p_anon").snapshotCookieMap()["AUTH_TOKEN"])

        // 4. sendCookies = false with explicit Cookie sends ONLY explicit cookie (never merges jar).
        proxy.execute(
            PluginHttpRequest(
                pluginId = "p_anon",
                requestId = "c4",
                url = url,
                headers = mapOf("Cookie" to "os=pc"),
                sendCookies = false,
            ),
        )
        assertEquals("os=pc", observedCookies[3])

        // 5. X-WeiloX-Replace-Cookie: true sends ONLY explicit cookie and strips directive header from wire.
        proxy.execute(
            PluginHttpRequest(
                pluginId = "p_anon",
                requestId = "c5",
                url = url,
                headers = mapOf("Cookie" to "TEMP=1", "X-WeiloX-Replace-Cookie" to "true"),
                sendCookies = true,
            ),
        )
        assertEquals("TEMP=1", observedCookies[4])
        assertEquals(null, observedReplaceHeader[4])
    }
}
