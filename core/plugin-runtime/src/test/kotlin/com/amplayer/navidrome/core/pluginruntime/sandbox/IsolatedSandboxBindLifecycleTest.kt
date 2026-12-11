package com.amplayer.navidrome.core.pluginruntime.sandbox

import android.content.ServiceConnection
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IsolatedSandboxBindLifecycleTest {

    private val noOpHttpProxy = object : PluginHttpProxy {
        override suspend fun execute(request: PluginHttpRequest): PluginHttpResponse =
            PluginHttpResponse(status = 200)

        override fun cancelRequest(requestId: String) = Unit
        override fun cancelPlugin(pluginId: String) = Unit
        override fun cancelAll() = Unit
    }

    private val sampleRequest = PluginJsEvalRequest(
        pluginId = "bind_test",
        mode = PluginEvalMode.EVAL_RAW,
        scriptCode = "return 1;",
    )

    @Test
    fun `bind timeout throws distinct IllegalStateException instead of watchdog timeout`() = runBlocking {
        val unbindCount = AtomicInteger(0)
        val engine = IsolatedSandboxPluginJsEngine(
            httpProxy = noOpHttpProxy,
            bindServiceAction = { true }, // Never calls onServiceConnected
            unbindServiceAction = { unbindCount.incrementAndGet() },
            bindTimeoutMs = 100L,
        )

        val failure = runCatching { engine.evaluate(sampleRequest) }.exceptionOrNull()
        assertTrue("Expected IllegalStateException, got $failure", failure is IllegalStateException)
        assertFalse("Must not mislabel bind timeout as watchdog timeout", failure is PluginWatchdogTimeoutException)
        assertTrue(failure!!.message!!.contains("Timed out binding"))
        assertEquals(1, unbindCount.get())
    }

    @Test
    fun `onBindingDied fails immediately without waiting for bind timeout`() = runBlocking {
        val unbindCount = AtomicInteger(0)
        val engine = IsolatedSandboxPluginJsEngine(
            httpProxy = noOpHttpProxy,
            bindServiceAction = { conn: ServiceConnection ->
                conn.onBindingDied(null)
                true
            },
            unbindServiceAction = { unbindCount.incrementAndGet() },
            bindTimeoutMs = 5_000L,
        )

        val startMs = System.currentTimeMillis()
        val failure = runCatching { engine.evaluate(sampleRequest) }.exceptionOrNull()
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue("Expected IllegalStateException, got $failure", failure is IllegalStateException)
        assertFalse(failure is PluginWatchdogTimeoutException)
        assertTrue(failure!!.message!!.contains("binding died"))
        assertTrue("Should fail immediately, took ${elapsedMs}ms", elapsedMs < 1_000L)
        assertEquals(1, unbindCount.get())
    }

    @Test
    fun `onNullBinding fails immediately with distinct error`() = runBlocking {
        val unbindCount = AtomicInteger(0)
        val engine = IsolatedSandboxPluginJsEngine(
            httpProxy = noOpHttpProxy,
            bindServiceAction = { conn: ServiceConnection ->
                conn.onNullBinding(null)
                true
            },
            unbindServiceAction = { unbindCount.incrementAndGet() },
            bindTimeoutMs = 5_000L,
        )

        val failure = runCatching { engine.evaluate(sampleRequest) }.exceptionOrNull()
        assertTrue("Expected IllegalStateException, got $failure", failure is IllegalStateException)
        assertFalse(failure is PluginWatchdogTimeoutException)
        assertTrue(failure!!.message!!.contains("null binding"))
        assertEquals(1, unbindCount.get())
    }
}
