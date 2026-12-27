package com.amplayer.navidrome.core.pluginruntime.sandbox

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.amplayer.navidrome.core.pluginruntime.di.AsyncDefaultUserAgentProvider
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxOffMainDispatchTest {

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

    @Test
    fun `IsolatedSandboxPluginJsEngine runs binding, UA resolution, and HTTP proxy strictly off main thread`() =
        runBlocking {
            val mainThreadName = "fake-android-main"
            val fakeMainExecutor = Executors.newSingleThreadExecutor { r ->
                Thread(r, mainThreadName).apply { isDaemon = true }
            }
            val fakeMainDispatcher = fakeMainExecutor.asCoroutineDispatcher()
            try {
                val observedThreads = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
                val firstHttpStarted = CountDownLatch(1)
                val releaseHttp = CompletableDeferred<Unit>()
                val rawWebViewUa =
                    "Mozilla/5.0 (Linux; Android 15; RMX5062; wv) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Version/4.0 Chrome/136.0.0.0 Mobile Safari/537.36"
                val expectedCleanUa =
                    "Mozilla/5.0 (Linux; Android 15; RMX5062) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36"
                val uaResolvedLatch = CountDownLatch(1)

                val uaProvider = AsyncDefaultUserAgentProvider(
                    resolveRawUserAgent = {
                        // Mirror WebSettings.getDefaultUserAgent(context) posting Chromium init onto main.
                        val mainInit = CountDownLatch(1)
                        fakeMainExecutor.execute { mainInit.countDown() }
                        assertTrue("Main thread blocked during UA init", mainInit.await(5, TimeUnit.SECONDS))
                        uaResolvedLatch.countDown()
                        rawWebViewUa
                    },
                    ioDispatcher = Dispatchers.IO,
                )

                val trackingHttpProxy = object : PluginHttpProxy {
                    override fun resolveClientUserAgent(pluginId: String): String {
                        observedThreads += "resolveClientUserAgent" to Thread.currentThread().name
                        return uaProvider()
                    }

                    override fun resolveClientAcceptLanguage(pluginId: String): String {
                        observedThreads += "resolveClientAcceptLanguage" to Thread.currentThread().name
                        return OkHttpPluginHttpProxy.DEFAULT_ACCEPT_LANGUAGE
                    }

                    override suspend fun execute(request: PluginHttpRequest): PluginHttpResponse {
                        observedThreads += "httpProxy.execute" to Thread.currentThread().name
                        firstHttpStarted.countDown()
                        releaseHttp.await()
                        return PluginHttpResponse(status = 200, bodyText = """{"ok":true}""")
                    }

                    override fun cancelRequest(requestId: String) = Unit
                    override fun cancelPlugin(pluginId: String) = Unit
                    override fun cancelAll() = Unit
                }

                val trackingEndpoints = object : SandboxEndpointContextProvider {
                    override fun endpointsJsonFor(pluginId: String): String? {
                        observedThreads += "endpointsJsonFor" to Thread.currentThread().name
                        return null
                    }

                    override fun networkStateJson(): String {
                        observedThreads += "networkStateJson" to Thread.currentThread().name
                        return """{"type":"wifi","isMetered":false,"label":"Wi-Fi"}"""
                    }
                }

                val lastWireUa = AtomicReference<String?>(null)
                val transport = object : SandboxRpcTransport {
                    override fun isAlive(sandbox: IQuickJsSandbox): Boolean = (sandbox as FakeSandboxBinder).alive.get()
                    override fun cancelEval(sandbox: IQuickJsSandbox, evalId: String) = Unit
                    override suspend fun execute(
                        sandbox: IQuickJsSandbox,
                        request: PluginJsEvalRequest,
                        httpProxy: PluginHttpProxy,
                        activeHttpCount: AtomicInteger,
                        json: Json,
                    ): PluginJsEvalResult {
                        observedThreads += "rpcTransport.execute" to Thread.currentThread().name
                        lastWireUa.set(request.clientUserAgent)
                        val resp = httpProxy.execute(
                            PluginHttpRequest(
                                pluginId = request.pluginId,
                                url = "https://example.test/api",
                                evalId = request.evalId,
                            ),
                        )
                        return PluginJsEvalResult(ok = resp.status == 200, resultJson = resp.bodyText)
                    }
                }

                val engine = IsolatedSandboxPluginJsEngine(
                    httpProxy = trackingHttpProxy,
                    bindServiceAction = { conn: ServiceConnection ->
                        observedThreads += "bindServiceAction" to Thread.currentThread().name
                        // Real Android delivers ServiceConnection.onServiceConnected on the main thread.
                        fakeMainExecutor.execute {
                            conn.onServiceConnected(
                                ComponentName("com.amplayer.navidrome", "QuickJsSandboxService"),
                                FakeSandboxBinder().asBinder(),
                            )
                        }
                        true
                    },
                    unbindServiceAction = { },
                    rpcTransport = transport,
                    endpointContextProvider = trackingEndpoints,
                )

                try {
                    // Launch 4 concurrent evaluations FROM fake-main (reproducing ViewModel/Main callers
                    // racing on bindMutex + onServiceConnected + resolveClientUserAgent).
                    val evalJobs = (1..4).map { idx ->
                        async(fakeMainDispatcher) {
                            engine.evaluate(
                                PluginJsEvalRequest(
                                    pluginId = "navidrome_test",
                                    mode = PluginEvalMode.EVAL_RAW,
                                    scriptCode = "return $idx;",
                                ),
                            )
                        }
                    }

                    assertTrue(
                        "HTTP proxy callback should start promptly without deadlocking",
                        firstHttpStarted.await(5, TimeUnit.SECONDS),
                    )

                    // While sandbox HTTP callbacks are in-flight, fake-main MUST stay completely responsive.
                    val mainResponsive = CountDownLatch(1)
                    fakeMainExecutor.execute { mainResponsive.countDown() }
                    assertTrue(
                        "Main thread was blocked while sandbox HTTP execution was in-flight",
                        mainResponsive.await(1, TimeUnit.SECONDS),
                    )

                    releaseHttp.complete(Unit)
                    val results = evalJobs.awaitAll()
                    assertTrue("All concurrent evals must succeed", results.all { it.ok })

                    val mainThreadViolations = observedThreads.filter { (_, thread) -> thread == mainThreadName }
                    assertTrue(
                        "Expected zero sandbox/HTTP calls on $mainThreadName, found: $mainThreadViolations",
                        mainThreadViolations.isEmpty(),
                    )
                    assertTrue(observedThreads.any { it.first == "bindServiceAction" })
                    assertTrue(observedThreads.any { it.first == "resolveClientUserAgent" })
                    assertTrue(observedThreads.any { it.first == "httpProxy.execute" })

                    // Wait for background UA resolution and verify subsequent eval carries sanitized UA.
                    assertTrue(uaResolvedLatch.await(5, TimeUnit.SECONDS))
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                    while (uaProvider() != expectedCleanUa && System.nanoTime() < deadline) {
                        Thread.sleep(10L)
                    }
                    val followUp = withContext(fakeMainDispatcher) {
                        engine.evaluate(
                            PluginJsEvalRequest(
                                pluginId = "navidrome_test",
                                mode = PluginEvalMode.EVAL_RAW,
                                scriptCode = "return 99;",
                            ),
                        )
                    }
                    assertTrue(followUp.ok)
                    assertEquals(expectedCleanUa, lastWireUa.get())
                } finally {
                    engine.close()
                }
            } finally {
                fakeMainDispatcher.close()
                fakeMainExecutor.shutdownNow()
            }
        }

    @Test
    fun `InProcessQuickJsEngine runs UA resolution and HTTP callbacks off caller main thread`() = runBlocking {
        val mainThreadName = "fake-inprocess-main"
        val fakeMainExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, mainThreadName).apply { isDaemon = true }
        }
        val fakeMainDispatcher = fakeMainExecutor.asCoroutineDispatcher()
        try {
            val observedThreads = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
            val httpEntered = CountDownLatch(1)
            val releaseHttp = CompletableDeferred<Unit>()

            val trackingProxy = object : PluginHttpProxy {
                override fun resolveClientUserAgent(pluginId: String): String {
                    observedThreads += "resolveClientUserAgent" to Thread.currentThread().name
                    return OkHttpPluginHttpProxy.DEFAULT_USER_AGENT
                }

                override fun resolveClientAcceptLanguage(pluginId: String): String {
                    observedThreads += "resolveClientAcceptLanguage" to Thread.currentThread().name
                    return OkHttpPluginHttpProxy.DEFAULT_ACCEPT_LANGUAGE
                }

                override suspend fun execute(request: PluginHttpRequest): PluginHttpResponse {
                    observedThreads += "httpProxy.execute" to Thread.currentThread().name
                    httpEntered.countDown()
                    releaseHttp.await()
                    return PluginHttpResponse(
                        status = 200,
                        url = request.url,
                        headers = mapOf("content-type" to "application/json"),
                        bodyText = """{"pong":true}""",
                    )
                }

                override fun cancelRequest(requestId: String) = Unit
                override fun cancelPlugin(pluginId: String) = Unit
                override fun cancelAll() = Unit
            }

            val engine = InProcessQuickJsEngine(httpProxy = trackingProxy)
            try {
                val evalDeferred = async(fakeMainDispatcher) {
                    engine.evaluate(
                        PluginJsEvalRequest(
                            pluginId = "inprocess_off_main",
                            mode = PluginEvalMode.EVAL_RAW,
                            scriptCode = """
                                return (async () => {
                                  const resp = await fetch('https://example.test/ping');
                                  const data = await resp.json();
                                  return { pong: data.pong, ua: env.userAgent };
                                })();
                            """.trimIndent(),
                        ),
                    )
                }

                assertTrue("HTTP callback should start off main thread", httpEntered.await(5, TimeUnit.SECONDS))

                val mainProbeDone = CountDownLatch(1)
                fakeMainExecutor.execute { mainProbeDone.countDown() }
                assertTrue(
                    "Main thread must stay unblocked while QuickJS HTTP bridge is executing",
                    mainProbeDone.await(1, TimeUnit.SECONDS),
                )

                releaseHttp.complete(Unit)
                val result = evalDeferred.await()
                assertTrue("Expected ok result, got: ${result.errorMessage}", result.ok)

                val mainThreadViolations = observedThreads.filter { (_, thread) -> thread == mainThreadName }
                assertTrue(
                    "Expected zero proxy/HTTP callbacks on $mainThreadName, found: $mainThreadViolations",
                    mainThreadViolations.isEmpty(),
                )
                assertFalse(observedThreads.isEmpty())
            } finally {
                engine.close()
            }
        } finally {
            fakeMainDispatcher.close()
            fakeMainExecutor.shutdownNow()
        }
    }
}
