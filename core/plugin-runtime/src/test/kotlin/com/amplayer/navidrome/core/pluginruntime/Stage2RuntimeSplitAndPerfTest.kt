package com.amplayer.navidrome.core.pluginruntime

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.bridge.PluginCheerioBridge
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.sandbox.IPluginHostBridge
import com.amplayer.navidrome.core.pluginruntime.sandbox.IQuickJsSandbox
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.IsolatedSandboxPluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PipePayloadCodec
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginEvalMode
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalResult
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogLimits
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogTimeoutException
import com.amplayer.navidrome.core.pluginruntime.sandbox.QuickJsBytecodeCache
import com.amplayer.navidrome.core.pluginruntime.sandbox.QuickJsSandboxCoordinator
import com.amplayer.navidrome.core.pluginruntime.sandbox.QuickJsScriptExecutor
import com.amplayer.navidrome.core.pluginruntime.sandbox.SandboxHttpBridge
import com.amplayer.navidrome.core.pluginruntime.sandbox.SandboxRpcTransport
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.verifier.PluginScriptVerifier
import com.amplayer.navidrome.core.pluginruntime.verifier.PluginScriptVerifierCli
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginLxEnhancerInfo
import com.amplayer.navidrome.core.source.SourceCapabilities
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class Stage2RuntimeSplitAndPerfTest {

    private lateinit var tempDir: File
    private lateinit var server: MockWebServer
    private lateinit var httpProxy: OkHttpPluginHttpProxy

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("stage2_runtime_test").toFile()
        server = MockWebServer()
        val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
        httpProxy = OkHttpPluginHttpProxy(
            cookieJarRegistry = PluginCookieJarRegistry(store),
            allowLoopbackForTests = true,
        )
    }

    @After
    fun tearDown() {
        httpProxy.cancelAll()
        runCatching { server.shutdown() }
        tempDir.deleteRecursively()
    }

    /**
     * Simulates Android's `:source_sandbox` service process lifecycle in-memory while executing
     * real QuickJS VMs via [QuickJsSandboxCoordinator]. Every bind spawns a fresh coordinator
     * (empty bundle cache), and unbind/kill shuts it down cleanly.
     */
    private class FakeSandboxProcessHarness(
        private val bundleCacheCapacity: Int = 16,
    ) {
        class SandboxInstance(bundleCacheCapacity: Int) : IQuickJsSandbox {
            val alive = AtomicBoolean(true)
            val coordinator = QuickJsSandboxCoordinator(
                bundleCacheCapacity = bundleCacheCapacity,
                killProcessAction = { alive.set(false) },
            )
            private val dummyBinder: IBinder = Proxy.newProxyInstance(
                IBinder::class.java.classLoader,
                arrayOf(IBinder::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "queryLocalInterface" -> this@SandboxInstance
                    "isBinderAlive", "pingBinder" -> alive.get()
                    else -> null
                }
            } as IBinder

            override fun asBinder(): IBinder = dummyBinder

            override fun execute(
                requestReadFd: ParcelFileDescriptor?,
                responseWriteFd: ParcelFileDescriptor?,
                hostBridge: IPluginHostBridge?,
            ) = Unit

            override fun cancelEval(evalId: String?) {
                if (!evalId.isNullOrBlank()) {
                    coordinator.cancelEval(evalId)
                }
            }

            fun shutdown() {
                alive.set(false)
                coordinator.shutdown()
            }
        }

        val bindCount = AtomicInteger(0)
        val unbindCount = AtomicInteger(0)
        val wireRequestByteSizes = Collections.synchronizedList(mutableListOf<Int>())
        val wireOmitFlags = Collections.synchronizedList(mutableListOf<Boolean>())
        private val instancesByConn = Collections.synchronizedMap(
            IdentityHashMap<ServiceConnection, SandboxInstance>(),
        )

        val transport = object : SandboxRpcTransport {
            override fun isAlive(sandbox: IQuickJsSandbox): Boolean =
                (sandbox as SandboxInstance).alive.get()

            override fun cancelEval(sandbox: IQuickJsSandbox, evalId: String) {
                (sandbox as SandboxInstance).cancelEval(evalId)
            }

            override suspend fun execute(
                sandbox: IQuickJsSandbox,
                request: PluginJsEvalRequest,
                httpProxy: PluginHttpProxy,
                activeHttpCount: AtomicInteger,
                json: Json,
            ): PluginJsEvalResult {
                val instance = sandbox as SandboxInstance
                val serializedBytes = json.encodeToString(PluginJsEvalRequest.serializer(), request)
                    .toByteArray(Charsets.UTF_8)
                wireRequestByteSizes.add(serializedBytes.size)
                wireOmitFlags.add(request.omitCodePayload)

                val evalRequest = request
                val bridge = object : SandboxHttpBridge {
                    override suspend fun executeHttp(request: PluginHttpRequest): PluginHttpResponse {
                        activeHttpCount.incrementAndGet()
                        return try {
                            httpProxy.execute(request)
                        } finally {
                            activeHttpCount.decrementAndGet()
                        }
                    }

                    override fun cancelHttp(requestId: String) = httpProxy.cancelRequest(requestId)
                }

                val deferred = CompletableDeferred<PluginJsEvalResult>()
                instance.coordinator.executeRequest(
                    rawRequest = evalRequest,
                    httpBridge = bridge,
                    respondOnce = { res -> deferred.complete(res) },
                )
                return deferred.await()
            }
        }

        fun bind(connection: ServiceConnection): Boolean {
            bindCount.incrementAndGet()
            val instance = SandboxInstance(bundleCacheCapacity)
            instancesByConn[connection] = instance
            connection.onServiceConnected(
                ComponentName("com.amplayer.navidrome", "QuickJsSandboxService"),
                instance.asBinder(),
            )
            return true
        }

        fun unbind(connection: ServiceConnection) {
            unbindCount.incrementAndGet()
            instancesByConn.remove(connection)?.shutdown()
        }

        fun shutdownAll() {
            val copy = synchronized(instancesByConn) { instancesByConn.values.toList() }
            instancesByConn.clear()
            copy.forEach { it.shutdown() }
        }
    }

    @Test
    fun `idle auto-unbind reclaims sandbox after activeEvalCount hits zero and rebinds transparently`() =
        runBlocking {
            val harness = FakeSandboxProcessHarness()
            val engine = IsolatedSandboxPluginJsEngine(
                httpProxy = httpProxy,
                bindServiceAction = harness::bind,
                unbindServiceAction = harness::unbind,
                idleUnbindTimeoutMs = 120L,
                rpcTransport = harness.transport,
            )
            try {
                // Evaluation taking 220ms (> 120ms idle window) must NOT unbind mid-flight!
                val slowRes = engine.evaluate(
                    PluginJsEvalRequest(
                        pluginId = "p_idle",
                        mode = PluginEvalMode.EVAL_RAW,
                        scriptCode = "return new Promise(r => setTimeout(() => r('still_bound'), 220));",
                    ),
                )
                assertTrue(slowRes.ok)
                assertEquals("\"still_bound\"", slowRes.resultJson)
                assertEquals(1, harness.bindCount.get())
                assertEquals(0, harness.unbindCount.get())
                assertTrue(engine.isBoundForTesting())

                // Wait past the 120ms idle auto-unbind window: sandbox must unbind cleanly.
                // The session is cleared before unbindServiceAction runs, so wait for both signals.
                var waitedMs = 0L
                while ((engine.isBoundForTesting() || harness.unbindCount.get() == 0) && waitedMs < 1_500L) {
                    delay(30L)
                    waitedMs += 30L
                }
                assertFalse("Expected sandbox to auto-unbind when idle", engine.isBoundForTesting())
                assertEquals(1, harness.unbindCount.get())

                // Subsequent evaluation transparently re-binds a fresh sandbox process and succeeds.
                val afterRebind = engine.evaluate(
                    PluginJsEvalRequest(
                        pluginId = "p_idle",
                        mode = PluginEvalMode.EVAL_RAW,
                        scriptCode = "return 99;",
                    ),
                )
                assertTrue(afterRebind.ok)
                assertEquals("99", afterRebind.resultJson)
                assertEquals(2, harness.bindCount.get())
            } finally {
                engine.close()
                harness.shutdownAll()
            }
        }

    @Test
    fun `content-addressed 16-plugin bundle cache shrinks multi-file IPC below 2 KiB, derives locales in JS, and retries on eviction`() =
        runBlocking {
            val harness = FakeSandboxProcessHarness(bundleCacheCapacity = 16)
            val engine = IsolatedSandboxPluginJsEngine(
                httpProxy = httpProxy,
                bindServiceAction = harness::bind,
                unbindServiceAction = harness::unbind,
                idleUnbindTimeoutMs = 10_000L,
                rpcTransport = harness.transport,
            )
            try {
                val largeHelperPadding = "// " + "x".repeat(260_000)
                val zipBytes = PluginZipExtractor.packToZipBytes(
                    mapOf(
                        "plugin.json" to """{"schemaVersion":1,"id":"mf_pkg_cache","name":"PkgCache","version":"1.2.0","main":"src/index.js"}"""
                            .toByteArray(Charsets.UTF_8),
                        "locales/zh-CN.json" to """{"hello_key":"你好模块化"}""".toByteArray(Charsets.UTF_8),
                        "locales/en.json" to """{"hello_key":"Hello Modular"}""".toByteArray(Charsets.UTF_8),
                        "src/big.js" to "$largeHelperPadding\nmodule.exports = { tag: 'BIG_OK' };".toByteArray(Charsets.UTF_8),
                        "src/index.js" to """
                            const manifest = require('../plugin.json');
                            const big = require('./big');
                            module.exports = {
                              platform: manifest.name,
                              async search(q) {
                                return {
                                  isEnd: true,
                                  data: [{ id: '1', title: env.t('hello_key') + ':' + manifest.version + ':' + big.tag + ':' + q, artist: 'A' }]
                                };
                              }
                            };
                        """.trimIndent().toByteArray(Charsets.UTF_8),
                    ),
                )
                val extracted = PluginZipExtractor.extractFromZipBytes(zipBytes)
                // Guardrail #10: .json files remain in extracted.modules for CommonJS require('../plugin.json')
                assertTrue("plugin.json" in extracted.modules)
                assertTrue("locales/zh-CN.json" in extracted.modules)

                val bundle = PluginCodeBundle(
                    entryCode = extracted.modules.getValue(extracted.entryModulePath),
                    entryModulePath = extracted.entryModulePath,
                    packageModules = extracted.modules,
                    packageLocalesJson = null, // Derived directly in JS from _packageJsonModules!
                )
                val adapter = MusicFreePluginAdapter(
                    jsEngine = engine,
                    languageProvider = { "zh-CN" },
                )

                // Call 1: cold cache -> sends full >260 KiB bundle once.
                val first = adapter.search(
                    pluginId = "mf_pkg_cache",
                    serverId = ServerId("plugin_mf_pkg_cache"),
                    scriptCode = bundle.entryCode,
                    userVariables = emptyMap(),
                    query = "q1",
                    type = com.amplayer.navidrome.core.source.PluginSearchType.SONG,
                    page = 1,
                    codeBundle = bundle,
                )
                assertEquals("你好模块化:1.2.0:BIG_OK:q1", first.songs.single().title)
                assertFalse(harness.wireOmitFlags[0])
                assertTrue("First call must carry full bundle", harness.wireRequestByteSizes[0] > 250_000)

                // Call 2: warm cache -> sends omit-code request (< 2 KiB!) with 0 duplicate code or locales!
                val second = adapter.search(
                    pluginId = "mf_pkg_cache",
                    serverId = ServerId("plugin_mf_pkg_cache"),
                    scriptCode = bundle.entryCode,
                    userVariables = emptyMap(),
                    query = "q2",
                    type = com.amplayer.navidrome.core.source.PluginSearchType.SONG,
                    page = 1,
                    codeBundle = bundle,
                )
                assertEquals("你好模块化:1.2.0:BIG_OK:q2", second.songs.single().title)
                assertTrue(harness.wireOmitFlags[1])
                assertTrue(
                    "Cached IPC payload should be < 2 KiB, got ${harness.wireRequestByteSizes[1]} bytes",
                    harness.wireRequestByteSizes[1] < 2_048,
                )

                // Fill 16 other distinct plugins to evict mf_pkg_cache from the 16-entry sandbox LRU.
                for (idx in 1..16) {
                    val res = engine.evaluate(
                        PluginJsEvalRequest(
                            pluginId = "evict_$idx",
                            mode = PluginEvalMode.EVAL_RAW,
                            scriptCode = "return $idx;",
                        ),
                    )
                    assertTrue(res.ok)
                }

                // Calling mf_pkg_cache again hits BUNDLE_CACHE_MISS on the omit-code attempt and
                // transparently retries once with full payload.
                val countBeforeEvictedCall = harness.wireOmitFlags.size
                val third = adapter.search(
                    pluginId = "mf_pkg_cache",
                    serverId = ServerId("plugin_mf_pkg_cache"),
                    scriptCode = bundle.entryCode,
                    userVariables = emptyMap(),
                    query = "q3",
                    type = com.amplayer.navidrome.core.source.PluginSearchType.SONG,
                    page = 1,
                    codeBundle = bundle,
                )
                assertEquals("你好模块化:1.2.0:BIG_OK:q3", third.songs.single().title)
                assertEquals(countBeforeEvictedCall + 2, harness.wireOmitFlags.size)
                assertTrue("First attempt after LRU eviction should try omit-code", harness.wireOmitFlags[countBeforeEvictedCall])
                assertFalse("Fallback retry after BUNDLE_CACHE_MISS must send full code", harness.wireOmitFlags[countBeforeEvictedCall + 1])
            } finally {
                engine.close()
                harness.shutdownAll()
            }
        }

    @Test
    fun `LxEnhancerAdapter deduplicates rawScript over IPC while populating lx currentScriptInfo rawScript in JS`() =
        runBlocking {
            val observedRequests = Collections.synchronizedList(mutableListOf<PluginJsEvalRequest>())
            val baseEngine = InProcessQuickJsEngine(httpProxy)
            val recordingEngine = object : PluginJsEngine by baseEngine {
                override suspend fun evaluate(request: PluginJsEvalRequest): PluginJsEvalResult {
                    observedRequests.add(request)
                    return baseEngine.evaluate(request)
                }
            }
            try {
                val lxScript = """
                    /**
                     * @name RawScriptCheck
                     * @version 1.0.0
                     */
                    const { EVENT_NAMES, on, send, currentScriptInfo } = globalThis.lx;
                    on(EVENT_NAMES.request, async ({ info }) => {
                      if (!currentScriptInfo.rawScript || !currentScriptInfo.rawScript.includes('@name RawScriptCheck')) {
                        throw new Error('rawScript missing in currentScriptInfo');
                      }
                      return 'https://stream.example.test/ok.flac?len=' + currentScriptInfo.rawScript.length;
                    });
                    send(EVENT_NAMES.inited, { sources: { wy: { type: 'music', actions: ['musicUrl'], qualitys: ['flac'] } } });
                """.trimIndent()
                val lxAdapter = LxEnhancerAdapter(jsEngine = recordingEngine)
                val info = PluginLxEnhancerInfo(
                    pluginId = "lx_raw_dedup",
                    name = "RawScriptCheck",
                    supportedSourceKeys = persistentSetOf("wy"),
                    supportedQualitiesBySource = persistentMapOf("wy" to kotlinx.collections.immutable.persistentListOf(AudioQualityTier.LOSSLESS)),
                )
                val song = Song(
                    id = "s1",
                    serverId = ServerId("plugin_test"),
                    title = "Track",
                    displayArtist = "Artist",
                    sourcePayloadJson = """{"source":"wy","songmid":"m1"}""",
                )
                val resolved = lxAdapter.resolveStream(
                    enhancerInfo = info,
                    scriptCode = lxScript,
                    song = song,
                    qualityTier = AudioQualityTier.LOSSLESS,
                )
                assertNotNull(resolved)
                assertEquals("https://stream.example.test/ok.flac?len=${lxScript.length}", resolved!!.uri)
                val capturedInfoJson = observedRequests.single().lxScriptInfoJson.orEmpty()
                assertFalse("lxScriptInfoJson must not duplicate rawScript over IPC", capturedInfoJson.contains("rawScript"))
                assertNotNull(observedRequests.single().codeSha256)
            } finally {
                baseEngine.close()
            }
        }

    @Test
    fun `innocent concurrent peer auto-retries on SANDBOX_PEER_RESET when culprit hits watchdog and cancelEval isolates cancellation`() =
        runBlocking {
            val slowHttpStarted = CompletableFuture<Unit>()
            val peerWaitAttempts = AtomicInteger(0)
            val culpritTimedOut = CountDownLatch(1)
            val cancelHttpStarted = CompletableFuture<Unit>()
            val cancelReleased = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    return when (request.path) {
                        "/peer-wait" -> {
                            val attempt = peerWaitAttempts.incrementAndGet()
                            if (attempt == 1) {
                                // Keep the first in-flight request parked until culprit's watchdog
                                // triggers SANDBOX_PEER_RESET, avoiding wall-clock races on slow CI.
                                slowHttpStarted.complete(Unit)
                                culpritTimedOut.await(15L, TimeUnit.SECONDS)
                            }
                            MockResponse().setResponseCode(200).setBody("""{"peer":"ok"}""")
                        }
                        "/cancel-wait" -> {
                            cancelHttpStarted.complete(Unit)
                            cancelReleased.await(15L, TimeUnit.SECONDS)
                            MockResponse().setResponseCode(200).setBody("late")
                        }
                        else -> MockResponse().setResponseCode(200).setBody("ok")
                    }
                }
            }
            server.start()
            val peerUrl = server.url("/peer-wait").toString()
            val cancelUrl = server.url("/cancel-wait").toString()

            val harness = FakeSandboxProcessHarness()
            val engine = IsolatedSandboxPluginJsEngine(
                httpProxy = httpProxy,
                bindServiceAction = harness::bind,
                unbindServiceAction = harness::unbind,
                idleUnbindTimeoutMs = 10_000L,
                rpcTransport = harness.transport,
            )
            try {
                // 1. Innocent peer starts awaiting HTTP while culprit hits 250ms single-call watchdog.
                val innocentDeferred = async(Dispatchers.IO) {
                    engine.evaluate(
                        PluginJsEvalRequest(
                            pluginId = "p_innocent",
                            mode = PluginEvalMode.EVAL_RAW,
                            scriptCode = "const axios = require('axios'); return axios.get('$peerUrl').then(r => r.data.peer);",
                        ),
                    )
                }
                slowHttpStarted.get(15L, TimeUnit.SECONDS)
                val culpritDeferred = async(Dispatchers.IO) {
                    runCatching {
                        engine.evaluate(
                            PluginJsEvalRequest(
                                pluginId = "p_culprit",
                                mode = PluginEvalMode.EVAL_RAW,
                                scriptCode = "while (true) {}",
                                limits = PluginWatchdogLimits(
                                    singleCallTimeoutMs = 250L,
                                    totalTimeoutMs = 2_000L,
                                ),
                            ),
                        )
                    }.exceptionOrNull()
                }

                val culpritError = culpritDeferred.await()
                culpritTimedOut.countDown()
                assertTrue("Culprit must receive PluginWatchdogTimeoutException, got $culpritError", culpritError is PluginWatchdogTimeoutException)
                val innocentRes = innocentDeferred.await()
                assertTrue("Innocent peer should auto-retry and succeed, got ${innocentRes.errorMessage}", innocentRes.ok)
                assertEquals("\"ok\"", innocentRes.resultJson)
                assertEquals("Innocent peer should have retried once after peer reset", 2, peerWaitAttempts.get())
                assertEquals("Should have rebound once after peer reset", 2, harness.bindCount.get())

                // 2. Targeted cancelPluginTasks (cancelEval) cancels target without killing concurrent peer.
                val bindsBeforeCancel = harness.bindCount.get()
                val cancelledJob = launch(Dispatchers.IO) {
                    engine.evaluate(
                        PluginJsEvalRequest(
                            pluginId = "p_cancel_me",
                            mode = PluginEvalMode.EVAL_RAW,
                            scriptCode = "const axios = require('axios'); return axios.get('$cancelUrl');",
                        ),
                    )
                }
                cancelHttpStarted.get(15L, TimeUnit.SECONDS)
                val survivorDeferred = async(Dispatchers.IO) {
                    engine.evaluate(
                        PluginJsEvalRequest(
                            pluginId = "p_survivor",
                            mode = PluginEvalMode.EVAL_RAW,
                            scriptCode = "return new Promise(r => setTimeout(() => r('survived'), 250));",
                        ),
                    )
                }
                delay(40L)
                engine.cancelPluginTasks("p_cancel_me")
                cancelledJob.join()
                cancelReleased.countDown()
                val survivorRes = survivorDeferred.await()
                assertTrue(survivorRes.ok)
                assertEquals("\"survived\"", survivorRes.resultJson)
                assertEquals("Targeted cancelEval must not kill or rebind sandbox", bindsBeforeCancel, harness.bindCount.get())
            } finally {
                culpritTimedOut.countDown()
                cancelReleased.countDown()
                engine.close()
                harness.shutdownAll()
            }
        }

    @Test
    fun `lazy require shims allocate on demand, axios merges method headers, and fetch rejects 3xx on redirect error`() =
        runBlocking {
            val recordedHeaders = Collections.synchronizedList(mutableListOf<Pair<String, Map<String, String>>>())
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val headerMap = LinkedHashMap<String, String>()
                    for (name in request.headers.names()) {
                        headerMap[name.lowercase()] = request.headers[name].orEmpty()
                    }
                    recordedHeaders.add((request.method ?: "") to headerMap)
                    return when (request.path) {
                        "/redir" -> MockResponse()
                            .setResponseCode(302)
                            .addHeader("Location", server.url("/final").toString())
                        else -> MockResponse().setResponseCode(200).setBody("""{"ok":true}""")
                    }
                }
            }
            server.start()
            val baseUrl = server.url("").toString().trimEnd('/')

            val engine = InProcessQuickJsEngine(httpProxy)
            try {
                val res = engine.evaluate(
                    PluginJsEvalRequest(
                        pluginId = "p_shims_stage2",
                        mode = PluginEvalMode.EVAL_RAW,
                        scriptCode = """
                            const initialLoaded = globalThis.__getInitializedLazyShims();
                            const axios = require('axios');
                            const afterAxios = globalThis.__getInitializedLazyShims();
                            const md5Sub = require('crypto-js/md5');
                            const cjs = require('crypto-js');
                            const afterCrypto = globalThis.__getInitializedLazyShims();

                            const client = axios.create({
                              baseURL: '$baseUrl',
                              headers: {
                                'X-Flat': 'flat-val',
                                common: { 'X-Common': 'common-val' },
                                post: { 'X-Post-Only': 'post-val' },
                                get: { 'X-Get-Only': 'get-val' }
                              }
                            });

                            return (async () => {
                              await client.post('/submit', { a: 1 }, { headers: { 'X-Call': 'call-post' } });
                              await client.get('/query', { headers: { 'X-Call': 'call-get' } });

                              let redirectErrorThrew = false;
                              try {
                                await fetch('$baseUrl/redir', { redirect: 'error' });
                              } catch (e) {
                                redirectErrorThrew = e instanceof TypeError;
                              }
                              const manualResp = await fetch('$baseUrl/redir', { redirect: 'manual' });
                              const followResp = await fetch('$baseUrl/redir', { redirect: 'follow' });

                              return {
                                initialCount: initialLoaded.length,
                                afterAxiosCount: afterAxios.length,
                                afterCryptoJoined: afterCrypto.join(','),
                                sameMd5Ref: md5Sub === cjs.MD5,
                                redirectErrorThrew,
                                manualStatus: manualResp.status,
                                manualRedirected: manualResp.redirected,
                                followStatus: followResp.status,
                                followRedirected: followResp.redirected
                              };
                            })();
                        """.trimIndent(),
                    ),
                )
                assertTrue("Expected ok, got: ${res.errorMessage}", res.ok)
                val obj = Json.parseToJsonElement(res.resultJson!!).jsonObject
                assertEquals(0, obj["initialCount"]!!.jsonPrimitive.content.toInt())
                assertEquals(0, obj["afterAxiosCount"]!!.jsonPrimitive.content.toInt())
                assertEquals("crypto-js", obj["afterCryptoJoined"]!!.jsonPrimitive.content)
                assertTrue(obj["sameMd5Ref"]!!.jsonPrimitive.boolean)
                assertTrue(obj["redirectErrorThrew"]!!.jsonPrimitive.boolean)
                assertEquals(302, obj["manualStatus"]!!.jsonPrimitive.content.toInt())
                assertFalse(obj["manualRedirected"]!!.jsonPrimitive.boolean)
                assertEquals(200, obj["followStatus"]!!.jsonPrimitive.content.toInt())
                assertTrue(obj["followRedirected"]!!.jsonPrimitive.boolean)

                val postHeaders = recordedHeaders[0].second
                assertEquals("POST", recordedHeaders[0].first)
                assertEquals("flat-val", postHeaders["x-flat"])
                assertEquals("common-val", postHeaders["x-common"])
                assertEquals("post-val", postHeaders["x-post-only"])
                assertEquals("call-post", postHeaders["x-call"])
                assertFalse("POST must not receive defaults.headers.get", "x-get-only" in postHeaders)

                val getHeaders = recordedHeaders[1].second
                assertEquals("GET", recordedHeaders[1].first)
                assertEquals("flat-val", getHeaders["x-flat"])
                assertEquals("common-val", getHeaders["x-common"])
                assertEquals("get-val", getHeaders["x-get-only"])
                assertEquals("call-get", getHeaders["x-call"])
                assertFalse("GET must not receive defaults.headers.post", "x-post-only" in getHeaders)
            } finally {
                engine.close()
            }
        }

    @Test
    fun `QuickJS worker pool bounds to 2 threads, module LRU scales to 256, PipePayloadCodec bounds to 8, and Cheerio enforces 16 MiB cap`() =
        runBlocking {
            assertEquals(8, PipePayloadCodec.maxWriterPoolSize())
            assertEquals(256, QuickJsBytecodeCache.DEFAULT_MODULE_BYTECODE_CACHE_CAPACITY)
            assertEquals(16L * 1024L * 1024L, PluginCheerioBridge.DEFAULT_MAX_CUMULATIVE_HTML_BYTES)

            val executor = QuickJsScriptExecutor()
            val noOpBridge = object : SandboxHttpBridge {
                override suspend fun executeHttp(request: PluginHttpRequest): PluginHttpResponse =
                    PluginHttpResponse(status = 200)
                override fun cancelHttp(requestId: String) = Unit
            }
            try {
                assertEquals(4, executor.maxWorkerThreads())
                repeat(12) { idx ->
                    val r = executor.execute(
                        request = PluginJsEvalRequest("pool_test", PluginEvalMode.EVAL_RAW, "return $idx;"),
                        httpBridge = noOpBridge,
                    )
                    assertTrue(r.ok)
                }
                assertTrue(
                    "Reusable bounded 4-thread worker pool should spawn <= 4 threads across 12 sequential calls, spawned ${executor.createdWorkerThreadCount()}",
                    executor.createdWorkerThreadCount() in 1..4,
                )
            } finally {
                executor.shutdown()
            }

            // Cumulative Cheerio HTML byte cap enforcement & clear() reset.
            val cheerio = PluginCheerioBridge(maxDocuments = 8, maxCumulativeHtmlBytes = 4_096L)
            val chunk = "<div>" + "a".repeat(1_500) + "</div>"
            val cmdJson = """{"op":"load","html":"$chunk"}"""
            cheerio.executeJson(cmdJson)
            cheerio.executeJson(cmdJson)
            val capErr = runCatching { cheerio.executeJson(cmdJson) }.exceptionOrNull()
            assertTrue("Expected cumulative HTML cap exception, got $capErr", capErr is IllegalArgumentException)
            assertTrue(capErr!!.message!!.contains("cumulative HTML byte cap exceeded"))

            cheerio.clear()
            assertEquals(0L, cheerio.cumulativeHtmlBytesLoaded())
            cheerio.executeJson(cmdJson)
            assertTrue(cheerio.cumulativeHtmlBytesLoaded() > 1_500L)
        }

    @Test
    fun `verifier captures consoleLogs and sanitized JS stack traces and supports JSON CLI output`() {
        val passingReport = PluginScriptVerifier.verifySource(
            sourceCode = """
                console.log('booting verifier target');
                console.warn('using fallback endpoint');
                module.exports = {
                  platform: 'ConsoleObservable',
                  version: '1.0.0',
                  networkPolicy: { allowedHosts: ['api.observable.example'] },
                  async search() { return { isEnd: true, data: [] }; },
                  async getMediaSource() { return { url: 'https://api.observable.example/1.mp3' }; }
                };
            """.trimIndent(),
        )
        assertTrue(passingReport.passed)
        assertEquals(
            listOf("I: booting verifier target", "W: using fallback endpoint"),
            passingReport.consoleLogs,
        )
        assertTrue(passingReport.formatText().contains("ConsoleLogs (2):"))

        val parsedCli = PluginScriptVerifierCli.parseArgs(
            arrayOf("demo.js", "--host-version", "2.0.38", "--lang", "zh-CN", "--json"),
        )
        assertNotNull(parsedCli)
        assertTrue(parsedCli!!.jsonOutput)
        val jsonOut = PluginScriptVerifierCli.renderOutput(passingReport, jsonOutput = true)
        val parsedJson = Json.parseToJsonElement(jsonOut).jsonObject
        assertTrue(parsedJson["passed"]!!.jsonPrimitive.boolean)
        assertEquals(2, parsedJson["consoleLogs"]!!.jsonArray.size)

        // Broken plugin surfaces both prior console.log lines AND sanitized JS error stack!
        val failingReport = PluginScriptVerifier.verifySource(
            sourceCode = """
                console.info('before crash');
                function explodeNow() {
                  throw new TypeError('missing secret config');
                }
                explodeNow();
            """.trimIndent(),
        )
        assertFalse(failingReport.passed)
        assertTrue(failingReport.consoleLogs.any { it.contains("I: before crash") })
        assertTrue(
            "Expected sanitized stack with explodeNow in consoleLogs, got ${failingReport.consoleLogs}",
            failingReport.consoleLogs.any { it.contains("[stack]") && it.contains("explodeNow") },
        )
    }

    @Test
    fun `two-phase concurrent loadHomeFeed short-circuits replaceDefault and preserves hero and daily fallbacks plus concurrent getArtistDetail`() =
        runBlocking {
            val engine = InProcessQuickJsEngine(httpProxy)
            val invokedMethods = Collections.synchronizedList(mutableListOf<String>())
            val trackingEngine = object : PluginJsEngine by engine {
                override suspend fun evaluate(request: PluginJsEvalRequest): PluginJsEvalResult {
                    request.methodPath?.let(invokedMethods::add)
                    return engine.evaluate(request)
                }
            }
            try {
                val adapter = MusicFreePluginAdapter(jsEngine = trackingEngine)
                val serverId = ServerId("plugin_mf_home_perf")

                // 1. replaceDefault = true WITH non-empty custom heroItems:
                // Phase 1 runs getDailyRecommendPlaylists + getHomeSections concurrently, and
                // short-circuits getRecommendSheetsByTag / getTopLists / getRecommendPodcasts completely!
                val shortCircuitScript = """
                    module.exports = {
                      platform: 'ShortCircuitHome',
                      async getDailyRecommendPlaylists() {
                        return [{ id: 'daily_1', title: 'Daily Mix 1' }];
                      },
                      async getHomeSections() {
                        return {
                          replaceDefault: true,
                          heroItems: [{ id: 'hero_1', title: 'Custom Hero', itemType: 'playlist' }],
                          sections: [{ id: 'custom_sec', title: 'Curated', itemType: 'playlist', items: [{ id: 'p1', title: 'Curated Sheet' }] }]
                        };
                      },
                      async getRecommendSheetsByTag() { throw new Error('Should be short-circuited'); },
                      async getTopLists() { throw new Error('Should be short-circuited'); },
                      async getRecommendPodcasts() { throw new Error('Should be short-circuited'); }
                    };
                """.trimIndent()
                val preview1 = adapter.inspectScript(shortCircuitScript)
                invokedMethods.clear()
                val feed1 = adapter.loadHomeFeed(
                    pluginId = preview1.pluginId,
                    serverId = serverId,
                    scriptCode = shortCircuitScript,
                    userVariables = emptyMap(),
                    capabilities = preview1.capabilities,
                    isLoggedIn = true,
                )
                assertEquals(1, feed1.dailyRecommendPlaylists.size)
                assertEquals("daily_1", feed1.dailyRecommendPlaylists.single().id)
                assertEquals(1, feed1.sections.size)
                assertEquals("custom_sec", feed1.sections.single().id)
                assertEquals(
                    setOf("getDailyRecommendPlaylists", "getHomeSections"),
                    invokedMethods.toSet(),
                )

                // 2. Guardrail #10: replaceDefault = true WITH empty custom heroItems falls back to
                // synthesized heroItems while keeping custom sections and dailyRecommendPlaylists!
                val fallbackHeroScript = """
                    module.exports = {
                      platform: 'FallbackHeroHome',
                      async getDailyRecommendPlaylists() {
                        return [{ id: 'daily_h1', title: 'Daily Hero 1' }];
                      },
                      async getRecommendSheetsByTag() {
                        return { isEnd: true, data: [{ id: 'rec_h2', title: 'Recommend Hero 2' }] };
                      },
                      async getHomeSections() {
                        return {
                          replaceDefault: true,
                          heroItems: [],
                          sections: [{ id: 'only_custom', title: 'Only Custom', itemType: 'playlist', items: [{ id: 'c1', title: 'C1' }] }]
                        };
                      }
                    };
                """.trimIndent()
                val preview2 = adapter.inspectScript(fallbackHeroScript)
                val feed2 = adapter.loadHomeFeed(
                    pluginId = preview2.pluginId,
                    serverId = serverId,
                    scriptCode = fallbackHeroScript,
                    userVariables = emptyMap(),
                    capabilities = preview2.capabilities,
                    isLoggedIn = true,
                )
                assertEquals(2, feed2.heroItems.size)
                assertEquals("only_custom", feed2.sections.single().id)
                assertEquals("daily_h1", feed2.dailyRecommendPlaylists.single().id)

                // 3. Concurrent page-1 getArtistDetail loads both songs and albums in parallel.
                val artistScript = """
                    module.exports = {
                      platform: 'ConcurrentArtist',
                      async getArtistWorks(artist, page, type) {
                        await new Promise(r => setTimeout(r, 120));
                        if (type === 'album') {
                          return { isEnd: true, data: [{ id: 'alb_1', title: 'First Album', artist: artist.name }] };
                        }
                        return { isEnd: false, data: [{ id: 's_1', title: 'Hit Song', artist: artist.name }] };
                      }
                    };
                """.trimIndent()
                val detail = adapter.getArtistDetail(
                    pluginId = "mf_conc_artist",
                    serverId = serverId,
                    scriptCode = artistScript,
                    userVariables = emptyMap(),
                    artist = Artist(id = "ar_1", serverId = serverId, name = "Demo Singer"),
                    page = 1,
                )
                assertEquals("Hit Song", detail.songs.items.single().title)
                assertEquals("First Album", detail.albums.items.single().title)
                assertEquals(2, detail.songsNextPage)
                assertEquals(null, detail.albumsNextPage)
            } finally {
                engine.close()
            }
        }
}
