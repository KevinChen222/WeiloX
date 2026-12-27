package com.amplayer.navidrome.core.pluginruntime.di

import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AsyncDefaultUserAgentProviderTest {

    @Test
    fun `concurrent callers never block on slow WebView UA init awaiting main thread and upgrade once resolved`() {
        val fakeMainExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "fake-main-looper").apply { isDaemon = true }
        }
        val ioExecutor = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "test-ua-io").apply { isDaemon = true }
        }
        val workerExecutor = Executors.newFixedThreadPool(8) { r ->
            Thread(r, "test-ua-caller").apply { isDaemon = true }
        }
        try {
            val resolveCount = AtomicInteger(0)
            val resolverThreadName = AtomicReference<String?>(null)
            val resolverEntered = CountDownLatch(1)
            val rawWebViewUa =
                "Mozilla/5.0 (Linux; Android 15; Pixel 9; wv) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Version/4.0 Chrome/136.0.0.0 Mobile Safari/537.36"
            val expectedSanitizedUa =
                "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36"

            val provider = AsyncDefaultUserAgentProvider(
                resolveRawUserAgent = {
                    resolveCount.incrementAndGet()
                    resolverThreadName.set(Thread.currentThread().name)
                    // Simulate Chromium WebViewFactoryProvider posting init to main Looper and
                    // synchronously awaiting completion via CountDownLatch on the background thread.
                    val mainInitDone = CountDownLatch(1)
                    fakeMainExecutor.execute { mainInitDone.countDown() }
                    resolverEntered.countDown()
                    assertTrue(
                        "Simulated Chromium main-thread init deadlocked or timed out",
                        mainInitDone.await(5, TimeUnit.SECONDS),
                    )
                    rawWebViewUa
                },
                ioDispatcher = ioExecutor.asCoroutineDispatcher(),
            )

            // Hold fake-main occupied while background resolution is parked awaiting fake-main,
            // then invoke provider() directly from fake-main + 16 concurrent threads.
            // With lazy(SYNCHRONIZED) this was a 100% deterministic AB-BA deadlock.
            val mainTurnDone = CountDownLatch(1)
            val mainThreadError = AtomicReference<Throwable?>(null)
            fakeMainExecutor.execute {
                try {
                    // Kick off background resolution from a worker thread so it reaches CountDownLatch.await().
                    val firstCallResult = workerExecutor.submit<String> { provider() }.get(2, TimeUnit.SECONDS)
                    assertEquals(OkHttpPluginHttpProxy.DEFAULT_USER_AGENT, firstCallResult)
                    assertTrue(
                        "Background resolver should have started and parked waiting for fake-main",
                        resolverEntered.await(5, TimeUnit.SECONDS),
                    )

                    // Concurrent reads from fake-main AND background threads must return fallback immediately.
                    val startMs = System.nanoTime()
                    repeat(10) {
                        assertEquals(OkHttpPluginHttpProxy.DEFAULT_USER_AGENT, provider())
                    }
                    val concurrentFutures = (1..16).map {
                        workerExecutor.submit<String> { provider() }
                    }
                    for (future in concurrentFutures) {
                        assertEquals(OkHttpPluginHttpProxy.DEFAULT_USER_AGENT, future.get(2, TimeUnit.SECONDS))
                    }
                    val elapsedMs = (System.nanoTime() - startMs) / 1_000_000L
                    assertTrue("Lock-free reads should complete immediately, took ${elapsedMs}ms", elapsedMs < 1_000L)
                } catch (t: Throwable) {
                    mainThreadError.set(t)
                } finally {
                    mainTurnDone.countDown()
                }
            }

            assertTrue("Main thread turn should finish without blocking", mainTurnDone.await(5, TimeUnit.SECONDS))
            mainThreadError.get()?.let { throw AssertionError("Main thread read failed", it) }

            // Once fake-main drains the queued Chromium init runnable, provider upgrades to resolved UA.
            val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            var currentUa = provider()
            while (currentUa == OkHttpPluginHttpProxy.DEFAULT_USER_AGENT && System.nanoTime() < deadlineNanos) {
                Thread.sleep(10L)
                currentUa = provider()
            }

            assertEquals(expectedSanitizedUa, currentUa)
            assertEquals("Single-flight resolver must run exactly once", 1, resolveCount.get())
            assertNotEquals("fake-main-looper", resolverThreadName.get())
        } finally {
            workerExecutor.shutdownNow()
            ioExecutor.shutdownNow()
            fakeMainExecutor.shutdownNow()
        }
    }

    @Test
    fun `resolver exception or blank output keeps fallback safely without retrying`() {
        val throwingCalls = AtomicInteger(0)
        val throwingDone = CountDownLatch(1)
        val throwingProvider = AsyncDefaultUserAgentProvider(
            resolveRawUserAgent = {
                throwingCalls.incrementAndGet()
                try {
                    throw IllegalStateException("WebView provider updating")
                } finally {
                    throwingDone.countDown()
                }
            },
            ioDispatcher = Dispatchers.IO,
        )

        assertEquals(OkHttpPluginHttpProxy.DEFAULT_USER_AGENT, throwingProvider())
        assertTrue(throwingDone.await(5, TimeUnit.SECONDS))
        Thread.sleep(20L)
        assertEquals(OkHttpPluginHttpProxy.DEFAULT_USER_AGENT, throwingProvider())
        assertEquals(1, throwingCalls.get())

        val blankCalls = AtomicInteger(0)
        val blankDone = CountDownLatch(1)
        val blankProvider = AsyncDefaultUserAgentProvider(
            resolveRawUserAgent = {
                blankCalls.incrementAndGet()
                try {
                    "   \r\n  "
                } finally {
                    blankDone.countDown()
                }
            },
            ioDispatcher = Dispatchers.IO,
        )

        assertEquals(OkHttpPluginHttpProxy.DEFAULT_USER_AGENT, blankProvider())
        assertTrue(blankDone.await(5, TimeUnit.SECONDS))
        Thread.sleep(20L)
        assertEquals(OkHttpPluginHttpProxy.DEFAULT_USER_AGENT, blankProvider())
        assertEquals(1, blankCalls.get())
        assertFalse(blankProvider().isBlank())
    }
}
