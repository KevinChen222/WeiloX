package com.amplayer.navidrome.core.pluginruntime.sandbox

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IsolatedSandboxPluginJsEngineTest {

    private class FakeSandboxBinder : IQuickJsSandbox {
        val alive = AtomicBoolean(true)
        private val binder: IBinder = Proxy.newProxyInstance(
            IBinder::class.java.classLoader,
            arrayOf(IBinder::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "queryLocalInterface" -> this@FakeSandboxBinder
                "isBinderAlive", "pingBinder" -> alive.get()
                else -> null
            }
        } as IBinder

        override fun asBinder(): IBinder = binder
        override fun execute(req: ParcelFileDescriptor?, resp: ParcelFileDescriptor?, host: IPluginHostBridge?) = Unit
        override fun cancelEval(evalId: String?) = Unit
    }

    private class RecordingHttpProxy : PluginHttpProxy {
        val cancelledEvalIds: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val cancelledPlugins: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override suspend fun execute(request: PluginHttpRequest): PluginHttpResponse =
            PluginHttpResponse(status = 200)

        override fun cancelRequest(requestId: String) = Unit
        override fun cancelEval(evalId: String) {
            cancelledEvalIds.add(evalId)
        }

        override fun cancelPlugin(pluginId: String) {
            cancelledPlugins.add(pluginId)
        }

        override fun cancelAll() = Unit
    }

    private fun createBoundEngine(
        httpProxy: PluginHttpProxy,
        transport: SandboxRpcTransport,
    ): IsolatedSandboxPluginJsEngine = IsolatedSandboxPluginJsEngine(
        httpProxy = httpProxy,
        bindServiceAction = { conn: ServiceConnection ->
            conn.onServiceConnected(
                ComponentName("com.amplayer.navidrome", "QuickJsSandboxService"),
                FakeSandboxBinder().asBinder(),
            )
            true
        },
        unbindServiceAction = { },
        rpcTransport = transport,
        ioDispatcher = Dispatchers.IO,
    )

    @Test
    fun `cancelPluginTasks immediately dispatches cancelEval while blocking execute is active`() = runBlocking {
        val httpProxy = RecordingHttpProxy()
        val executeEntered = CountDownLatch(1)
        val unblockExecute = CountDownLatch(1)
        val startedEvalId = AtomicReference<String?>(null)
        val cancelledEvalIds = Collections.synchronizedList(mutableListOf<String>())

        val transport = object : SandboxRpcTransport {
            override fun isAlive(sandbox: IQuickJsSandbox): Boolean = (sandbox as FakeSandboxBinder).alive.get()

            override fun cancelEval(sandbox: IQuickJsSandbox, evalId: String) {
                cancelledEvalIds.add(evalId)
                unblockExecute.countDown()
            }

            override suspend fun execute(
                sandbox: IQuickJsSandbox,
                request: PluginJsEvalRequest,
                httpProxy: PluginHttpProxy,
                activeHttpCount: AtomicInteger,
                json: Json,
            ): PluginJsEvalResult {
                startedEvalId.set(request.evalId)
                executeEntered.countDown()
                // Mimics blocking synchronous Binder IPC that coroutine cancellation alone cannot interrupt.
                val releasedByCancel = unblockExecute.await(10, TimeUnit.SECONDS)
                return if (releasedByCancel) {
                    PluginJsEvalResult(ok = false, errorCode = PluginJsEvalResult.ERROR_EVAL_CANCELLED)
                } else {
                    PluginJsEvalResult(ok = true, resultJson = "timed_out_waiting_cancel")
                }
            }
        }

        val engine = createBoundEngine(httpProxy = httpProxy, transport = transport)
        try {
            val evalJob = async(Dispatchers.IO) {
                engine.evaluate(
                    PluginJsEvalRequest(
                        pluginId = "hot_reload_plugin",
                        mode = PluginEvalMode.EVAL_RAW,
                        scriptCode = "return 1;",
                    ),
                )
            }

            assertTrue("execute should enter promptly", executeEntered.await(10, TimeUnit.SECONDS))
            val activeEvalId = startedEvalId.get()!!

            val startNs = System.nanoTime()
            engine.cancelPluginTasks("hot_reload_plugin")
            val failure = runCatching { evalJob.await() }.exceptionOrNull()
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

            assertTrue("Expected CancellationException, got $failure", failure is CancellationException)
            assertTrue("cancelPluginTasks must unblock execute promptly, took ${elapsedMs}ms", elapsedMs < 5_000L)
            assertEquals(listOf(activeEvalId), cancelledEvalIds)
            assertEquals(listOf(activeEvalId), httpProxy.cancelledEvalIds)
            assertEquals(listOf("hot_reload_plugin"), httpProxy.cancelledPlugins)
        } finally {
            engine.close()
        }
    }

    @Test
    fun `coroutine cancellation immediately dispatches cancelEval without waiting for blocking execute`() = runBlocking {
        val httpProxy = RecordingHttpProxy()
        val executeEntered = CountDownLatch(1)
        val cancelEvalReceived = CountDownLatch(1)
        val startedEvalId = AtomicReference<String?>(null)
        val cancelledEvalIds = Collections.synchronizedList(mutableListOf<String>())

        val transport = object : SandboxRpcTransport {
            override fun isAlive(sandbox: IQuickJsSandbox): Boolean = (sandbox as FakeSandboxBinder).alive.get()

            override fun cancelEval(sandbox: IQuickJsSandbox, evalId: String) {
                cancelledEvalIds.add(evalId)
                cancelEvalReceived.countDown()
            }

            override suspend fun execute(
                sandbox: IQuickJsSandbox,
                request: PluginJsEvalRequest,
                httpProxy: PluginHttpProxy,
                activeHttpCount: AtomicInteger,
                json: Json,
            ): PluginJsEvalResult {
                startedEvalId.set(request.evalId)
                executeEntered.countDown()
                // Only returns once host actively sends cancelEval over Binder.
                cancelEvalReceived.await(10, TimeUnit.SECONDS)
                return PluginJsEvalResult(ok = false, errorCode = PluginJsEvalResult.ERROR_EVAL_CANCELLED)
            }
        }

        val engine = createBoundEngine(httpProxy = httpProxy, transport = transport)
        try {
            val evalJob = async(Dispatchers.IO) {
                engine.evaluate(
                    PluginJsEvalRequest(
                        pluginId = "switch_source_plugin",
                        mode = PluginEvalMode.EVAL_RAW,
                        scriptCode = "return 1;",
                    ),
                )
            }

            assertTrue("execute should enter promptly", executeEntered.await(10, TimeUnit.SECONDS))
            val activeEvalId = startedEvalId.get()!!

            val startNs = System.nanoTime()
            evalJob.cancel()
            assertTrue(
                "cancelEval must be dispatched immediately on coroutine cancellation",
                cancelEvalReceived.await(5, TimeUnit.SECONDS),
            )
            evalJob.join()
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

            assertTrue("Cancelled eval should unwind promptly, took ${elapsedMs}ms", elapsedMs < 5_000L)
            assertEquals(listOf(activeEvalId), cancelledEvalIds)
            assertEquals(listOf(activeEvalId), httpProxy.cancelledEvalIds)
        } finally {
            engine.close()
        }
    }

    @Test
    fun `normal completion does not invoke cancelEval and unregisters active eval tracking`() = runBlocking {
        val httpProxy = RecordingHttpProxy()
        val cancelEvalCount = AtomicInteger(0)

        val transport = object : SandboxRpcTransport {
            override fun isAlive(sandbox: IQuickJsSandbox): Boolean = (sandbox as FakeSandboxBinder).alive.get()
            override fun cancelEval(sandbox: IQuickJsSandbox, evalId: String) {
                cancelEvalCount.incrementAndGet()
            }

            override suspend fun execute(
                sandbox: IQuickJsSandbox,
                request: PluginJsEvalRequest,
                httpProxy: PluginHttpProxy,
                activeHttpCount: AtomicInteger,
                json: Json,
            ): PluginJsEvalResult = PluginJsEvalResult(ok = true, resultJson = "42")
        }

        val engine = createBoundEngine(httpProxy = httpProxy, transport = transport)
        try {
            val result = engine.evaluate(
                PluginJsEvalRequest(
                    pluginId = "clean_plugin",
                    mode = PluginEvalMode.EVAL_RAW,
                    scriptCode = "return 42;",
                ),
            )
            assertTrue(result.ok)
            assertEquals("42", result.resultJson)
            assertEquals(0, cancelEvalCount.get())
            assertTrue(httpProxy.cancelledEvalIds.isEmpty())

            // Completed evals must be unregistered so later cancelPluginTasks does not emit stale cancelEval.
            engine.cancelPluginTasks("clean_plugin")
            assertEquals(0, cancelEvalCount.get())
            assertTrue(httpProxy.cancelledEvalIds.isEmpty())
        } finally {
            engine.close()
        }
    }

    @Test
    fun `cancelAll dispatches cancelEval across all active plugins`() = runBlocking {
        val httpProxy = RecordingHttpProxy()
        val bothEntered = CountDownLatch(2)
        val latchesByEvalId = ConcurrentHashMap<String, CountDownLatch>()
        val cancelledEvalIds = ConcurrentHashMap.newKeySet<String>()

        val transport = object : SandboxRpcTransport {
            override fun isAlive(sandbox: IQuickJsSandbox): Boolean = (sandbox as FakeSandboxBinder).alive.get()

            override fun cancelEval(sandbox: IQuickJsSandbox, evalId: String) {
                cancelledEvalIds.add(evalId)
                latchesByEvalId[evalId]?.countDown()
            }

            override suspend fun execute(
                sandbox: IQuickJsSandbox,
                request: PluginJsEvalRequest,
                httpProxy: PluginHttpProxy,
                activeHttpCount: AtomicInteger,
                json: Json,
            ): PluginJsEvalResult {
                val gate = CountDownLatch(1)
                latchesByEvalId[request.evalId] = gate
                bothEntered.countDown()
                gate.await(10, TimeUnit.SECONDS)
                return PluginJsEvalResult(ok = false, errorCode = PluginJsEvalResult.ERROR_EVAL_CANCELLED)
            }
        }

        val engine = createBoundEngine(httpProxy = httpProxy, transport = transport)
        try {
            val jobA = async(Dispatchers.IO) {
                engine.evaluate(
                    PluginJsEvalRequest(pluginId = "plugin_a", mode = PluginEvalMode.EVAL_RAW, scriptCode = "return 1;"),
                )
            }
            val jobB = async(Dispatchers.IO) {
                engine.evaluate(
                    PluginJsEvalRequest(pluginId = "plugin_b", mode = PluginEvalMode.EVAL_RAW, scriptCode = "return 2;"),
                )
            }

            assertTrue("Both blocking evals should enter", bothEntered.await(10, TimeUnit.SECONDS))
            val expectedIds = latchesByEvalId.keys.toSet()
            assertEquals(2, expectedIds.size)

            engine.cancelAll()
            jobA.join()
            jobB.join()

            assertEquals(expectedIds, cancelledEvalIds.toSet())
            assertEquals(expectedIds, httpProxy.cancelledEvalIds.toSet())
        } finally {
            engine.close()
        }
    }
}
