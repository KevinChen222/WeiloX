package com.amplayer.navidrome.core.pluginruntime

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.pluginruntime.http.PluginTrafficPriority
import com.amplayer.navidrome.core.pluginruntime.manager.PluginStreamAndLyricsCoordinator
import com.amplayer.navidrome.core.pluginruntime.sandbox.IPluginHostBridge
import com.amplayer.navidrome.core.pluginruntime.sandbox.IQuickJsSandbox
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.IsolatedSandboxPluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginEvalMode
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalResult
import com.amplayer.navidrome.core.pluginruntime.sandbox.QuickJsBytecodeCache
import com.amplayer.navidrome.core.pluginruntime.sandbox.QuickJsSandboxCoordinator
import com.amplayer.navidrome.core.pluginruntime.sandbox.QuickJsScriptExecutor
import com.amplayer.navidrome.core.pluginruntime.sandbox.SandboxHttpBridge
import com.amplayer.navidrome.core.pluginruntime.sandbox.SandboxRpcTransport
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginSecretCipher
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginLxEnhancerInfo
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.StreamResolutionHints
import com.dokar.quickjs.QuickJs
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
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

class PluginRuntimePerfIssue4Test {

    private lateinit var tempDir: File
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("issue4_perf_test").toFile()
        server = MockWebServer()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
        tempDir.deleteRecursively()
    }

    // --- P0.1: Ref-counted cancellation propagation in PluginStreamAndLyricsCoordinator ---

    @Test
    fun `ref-counted stream and lyrics flights cancel only when last waiter cancels`() = runBlocking {
        val flightScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val engine = InProcessQuickJsEngine(noOpHttpProxy())
        val serverId = ServerId.forPlugin("refcount_p1")
        val song = Song(id = "s1", serverId = serverId, title = "Track", displayArtist = "Artist")

        val streamStarted = CompletableDeferred<Unit>()
        val streamCancelled = CompletableDeferred<Unit>()
        val lyricsStarted = CompletableDeferred<Unit>()
        val lyricsCancelled = CompletableDeferred<Unit>()
        val releaseSharedStream = CompletableDeferred<Unit>()
        val resolveCount = AtomicInteger(0)

        val fakeSource = object : MusicSource by unusedSourceProxy() {
            override val serverId: ServerId = serverId

            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                hints: StreamResolutionHints,
            ): ResolvedStreamMedia? {
                val n = resolveCount.incrementAndGet()
                if (n == 1) {
                    streamStarted.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        streamCancelled.complete(Unit)
                    }
                } else {
                    releaseSharedStream.await()
                    return ResolvedStreamMedia(uri = "https://cdn.example.test/shared_$n.flac")
                }
            }

            override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics? {
                lyricsStarted.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    lyricsCancelled.complete(Unit)
                }
            }
        }

        val coordinator = PluginStreamAndLyricsCoordinator(
            sourceLookup = { if (it == serverId) fakeSource else null },
            pluginRecordLookup = { null },
            musicFreeAdapter = MusicFreePluginAdapter(jsEngine = engine),
            flightScope = flightScope,
            clockMs = System::currentTimeMillis,
        )

        try {
            // 1. Single stream waiter cancelled -> underlying flight cancels immediately.
            val singleStreamJob = launch {
                coordinator.resolveStream(song, AudioQualityTier.LOSSLESS)
            }
            withTimeout(2_000L) { streamStarted.await() }
            singleStreamJob.cancelAndJoin()
            withTimeout(2_000L) { streamCancelled.await() }

            // 2. Single lyrics waiter cancelled -> underlying lyrics flight cancels immediately.
            val singleLyricsJob = launch {
                coordinator.fetchRawLyrics(song)
            }
            withTimeout(2_000L) { lyricsStarted.await() }
            singleLyricsJob.cancelAndJoin()
            withTimeout(2_000L) { lyricsCancelled.await() }

            // 3. Two concurrent waiters share one stream flight: cancelling caller A must NOT cancel caller B!
            val waiterA = async {
                coordinator.resolveStream(song, AudioQualityTier.HIGH)
            }
            val waiterB = async {
                coordinator.resolveStream(song, AudioQualityTier.HIGH)
            }
            delay(60L)
            assertEquals("Both callers should share a single flight", 2, resolveCount.get())
            waiterA.cancelAndJoin()
            delay(40L)
            releaseSharedStream.complete(Unit)
            val resultB = withTimeout(2_000L) { waiterB.await() }
            assertEquals("https://cdn.example.test/shared_2.flac", resultB?.uri)
        } finally {
            flightScope.cancel()
            engine.close()
        }
    }

    // --- P0.1: QuickJS 4-thread worker pool concurrency ---

    @Test
    fun `QuickJsScriptExecutor supports 4 parallel worker threads`() = runBlocking {
        val executor = QuickJsScriptExecutor()
        val noOpBridge = object : SandboxHttpBridge {
            override suspend fun executeHttp(request: PluginHttpRequest): PluginHttpResponse =
                PluginHttpResponse(status = 200)

            override fun cancelHttp(requestId: String) = Unit
        }
        try {
            assertEquals(4, executor.maxWorkerThreads())
            val results = (1..4).map { idx ->
                async(Dispatchers.IO) {
                    executor.execute(
                        request = PluginJsEvalRequest(
                            pluginId = "p_pool_$idx",
                            mode = PluginEvalMode.EVAL_RAW,
                            scriptCode = "return new Promise(r => setTimeout(() => r($idx), 80));",
                        ),
                        httpBridge = noOpBridge,
                    )
                }
            }.awaitAll()
            assertTrue(results.all { it.ok })
            assertEquals(listOf("1", "2", "3", "4"), results.map { it.resultJson })
            assertTrue(
                "Expected <= 4 worker threads, got ${executor.createdWorkerThreadCount()}",
                executor.createdWorkerThreadCount() in 1..4,
            )
        } finally {
            executor.shutdown()
        }
    }

    // --- P0.1: Traffic prioritization (reserved HIGH lane + priority queue + 429 safety) ---

    @Test
    fun `PluginTrafficController reserves high-priority slot, prioritizes HIGH over queued NORMAL, and honors 429`() =
        runBlocking {
            val normalEntered = CountDownLatch(1)
            val releaseNormal = CountDownLatch(1)
            val executionOrder = Collections.synchronizedList(mutableListOf<String>())

            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    executionOrder.add(path)
                    return when {
                        path == "/normal-hold" -> {
                            normalEntered.countDown()
                            releaseNormal.await(5, TimeUnit.SECONDS)
                            MockResponse().setResponseCode(200).setBody("normal-held")
                        }
                        path == "/rate-limit" -> MockResponse().setResponseCode(429).addHeader("Retry-After", "2")
                        else -> MockResponse().setResponseCode(200).setBody("ok")
                    }
                }
            }
            server.start()

            val virtualNow = AtomicLong(100_000L)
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

            // 1. maxConcurrentRequests = 2 -> 1 slot reserved for HIGH!
            // Slow NORMAL occupies the single NORMAL slot; HIGH must complete immediately without waiting.
            proxy.updatePluginPolicy("p_prio2", PluginRequestPolicy(maxConcurrentRequests = 2))
            val heldNormal = async(Dispatchers.IO) {
                proxy.execute(
                    PluginHttpRequest(
                        pluginId = "p_prio2",
                        requestId = "n1",
                        url = server.url("/normal-hold").toString(),
                        priority = PluginTrafficPriority.NORMAL,
                    ),
                )
            }
            assertTrue(normalEntered.await(3, TimeUnit.SECONDS))

            val highFast = withTimeout(1_500L) {
                proxy.execute(
                    PluginHttpRequest(
                        pluginId = "p_prio2",
                        requestId = "h1",
                        url = server.url("/high-stream").toString(),
                        priority = PluginTrafficPriority.HIGH,
                    ),
                )
            }
            assertEquals(200, highFast.status)
            releaseNormal.countDown()
            assertEquals(200, heldNormal.await().status)

            // 2. maxConcurrentRequests = 1 -> HIGH jumps ahead of queued NORMAL requests!
            val hold1Entered = CountDownLatch(1)
            val releaseHold1 = CountDownLatch(1)
            val order1 = Collections.synchronizedList(mutableListOf<String>())
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    order1.add(path)
                    if (path == "/hold1") {
                        hold1Entered.countDown()
                        releaseHold1.await(5, TimeUnit.SECONDS)
                    }
                    return MockResponse().setResponseCode(200).setBody("ok")
                }
            }
            proxy.updatePluginPolicy("p_prio1", PluginRequestPolicy(maxConcurrentRequests = 1))
            val holder = async(Dispatchers.IO) {
                proxy.execute(
                    PluginHttpRequest(
                        pluginId = "p_prio1",
                        url = server.url("/hold1").toString(),
                        priority = PluginTrafficPriority.NORMAL,
                    ),
                )
            }
            assertTrue(hold1Entered.await(3, TimeUnit.SECONDS))
            val queuedNormal = async(Dispatchers.IO) {
                proxy.execute(
                    PluginHttpRequest(
                        pluginId = "p_prio1",
                        url = server.url("/queued-normal").toString(),
                        priority = PluginTrafficPriority.NORMAL,
                    ),
                )
            }
            delay(50L)
            val queuedHigh = async(Dispatchers.IO) {
                proxy.execute(
                    PluginHttpRequest(
                        pluginId = "p_prio1",
                        url = server.url("/queued-high").toString(),
                        priority = PluginTrafficPriority.HIGH,
                    ),
                )
            }
            delay(50L)
            releaseHold1.countDown()
            awaitAll(holder, queuedNormal, queuedHigh)
            assertEquals(listOf("/hold1", "/queued-high", "/queued-normal"), order1)

            // 3. HTTP 429 Retry-After cooldown is still honored by HIGH priority requests.
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.path == "/429") {
                        MockResponse().setResponseCode(429).addHeader("Retry-After", "2")
                    } else {
                        MockResponse().setResponseCode(200).setBody("ok")
                    }
            }
            recordedDelays.clear()
            proxy.updatePluginPolicy("p_429", PluginRequestPolicy(maxConcurrentRequests = 4, respectRetryAfter = true))
            assertEquals(429, proxy.execute(PluginHttpRequest(pluginId = "p_429", url = server.url("/429").toString())).status)
            assertEquals(
                200,
                proxy.execute(
                    PluginHttpRequest(
                        pluginId = "p_429",
                        url = server.url("/ok").toString(),
                        priority = PluginTrafficPriority.HIGH,
                    ),
                ).status,
            )
            assertEquals(listOf(2_000L), recordedDelays)
        }

    // --- P0.1 + P0.2: Adapter priority tagging & chunked-range metadata parsing ---

    @Test
    fun `MusicFreePluginAdapter and LxEnhancerAdapter tag stream calls HIGH and parse chunked Range options`() =
        runBlocking {
            val capturedRequests = Collections.synchronizedList(mutableListOf<PluginJsEvalRequest>())
            val baseEngine = InProcessQuickJsEngine(noOpHttpProxy())
            val recordingEngine = object : PluginJsEngine by baseEngine {
                override suspend fun evaluate(request: PluginJsEvalRequest): PluginJsEvalResult {
                    capturedRequests.add(request)
                    return baseEngine.evaluate(request)
                }
            }
            try {
                val mfScript = """
                    module.exports = {
                      platform: 'ChunkDemo',
                      async getMediaSource(item, quality) {
                        return {
                          url: 'https://cdn.example.test/song.flac',
                          preferChunkedRange: true,
                          chunkSizeBytes: 524288
                        };
                      },
                      async getLyric(item) {
                        return { rawLrc: '[00:00.00]Hello' };
                      }
                    };
                """.trimIndent()
                val song = Song(
                    id = "s1",
                    serverId = ServerId.forPlugin("chunk_demo"),
                    title = "Track",
                    displayArtist = "Artist",
                    sourcePayloadJson = """{"source":"wy","songmid":"m1"}""",
                )
                val mfAdapter = MusicFreePluginAdapter(jsEngine = recordingEngine)
                val mfStream = mfAdapter.getMediaSource(
                    pluginId = "chunk_demo",
                    scriptCode = mfScript,
                    userVariables = emptyMap(),
                    song = song,
                    qualityTier = AudioQualityTier.LOSSLESS,
                )
                assertNotNull(mfStream)
                assertEquals(true, mfStream!!.preferChunkedRange)
                assertEquals(524_288L, mfStream.chunkSizeBytes)
                assertEquals(PluginTrafficPriority.HIGH, capturedRequests.last().priority)

                mfAdapter.getLyric(
                    pluginId = "chunk_demo",
                    scriptCode = mfScript,
                    userVariables = emptyMap(),
                    song = song,
                )
                assertEquals(PluginTrafficPriority.NORMAL, capturedRequests.last().priority)

                val lxScript = """
                    /**
                     * @name LxChunkDemo
                     * @version 1.0.0
                     */
                    const { EVENT_NAMES, on, send } = globalThis.lx;
                    on(EVENT_NAMES.request, async ({ action }) => {
                      if (action === 'musicUrl') {
                        return { url: 'https://cdn.example.test/lx.flac', preferChunkedRange: false, chunkSizeBytes: 2097152 };
                      }
                      return { lyric: '[00:00.00]Lx' };
                    });
                    send(EVENT_NAMES.inited, { sources: { wy: { type: 'music', actions: ['musicUrl', 'lyric'], qualitys: ['flac'] } } });
                """.trimIndent()
                val lxAdapter = LxEnhancerAdapter(jsEngine = recordingEngine)
                val lxInfo = PluginLxEnhancerInfo(
                    pluginId = "lx_chunk_demo",
                    name = "LxChunkDemo",
                    supportedSourceKeys = persistentSetOf("wy"),
                    supportedQualitiesBySource = persistentMapOf("wy" to persistentListOf(AudioQualityTier.LOSSLESS)),
                )
                val lxStream = lxAdapter.resolveStream(
                    enhancerInfo = lxInfo,
                    scriptCode = lxScript,
                    song = song,
                    qualityTier = AudioQualityTier.LOSSLESS,
                )
                assertNotNull(lxStream)
                assertEquals(false, lxStream!!.preferChunkedRange)
                assertEquals(2_097_152L, lxStream.chunkSizeBytes)
                assertEquals(PluginTrafficPriority.HIGH, capturedRequests.last().priority)

                lxAdapter.fetchLyrics(enhancerInfo = lxInfo, scriptCode = lxScript, song = song)
                assertEquals(PluginTrafficPriority.NORMAL, capturedRequests.last().priority)
            } finally {
                baseEngine.close()
            }
        }

    // --- P1.3: IsolatedSandboxPluginJsEngine active plugin playback keep-alive ---

    @Test
    fun `IsolatedSandboxPluginJsEngine extends idle keep-alive during active plugin playback and reclaims quickly when inactive`() =
        runBlocking {
            val harness = FakeSandboxHarness()
            val engine = IsolatedSandboxPluginJsEngine(
                httpProxy = noOpHttpProxy(),
                bindServiceAction = harness::bind,
                unbindServiceAction = harness::unbind,
                idleUnbindTimeoutMs = 100L,
                activePlaybackIdleUnbindTimeoutMs = 1_500L,
                rpcTransport = harness.transport,
            )
            try {
                assertEquals(45_000L, IsolatedSandboxPluginJsEngine.DEFAULT_IDLE_UNBIND_TIMEOUT_MS)
                assertEquals(600_000L, IsolatedSandboxPluginJsEngine.ACTIVE_PLAYBACK_IDLE_UNBIND_TIMEOUT_MS)

                engine.setPluginPlaybackActive(true)
                val res = engine.evaluate(
                    PluginJsEvalRequest(
                        pluginId = "p_keepalive",
                        mode = PluginEvalMode.EVAL_RAW,
                        scriptCode = "return 42;",
                    ),
                )
                assertTrue(res.ok)
                assertTrue(engine.isBoundForTesting())

                // Wait well past the short 100ms idle timeout -> MUST stay bound while playback is active!
                delay(280L)
                assertTrue("Sandbox must stay bound during active plugin playback", engine.isBoundForTesting())
                assertEquals(0, harness.unbindCount.get())

                // Pause/stop playback -> immediately re-arms fast 100ms reclaim timer and unbinds cleanly!
                engine.setPluginPlaybackActive(false)
                var waitedMs = 0L
                while ((engine.isBoundForTesting() || harness.unbindCount.get() == 0) && waitedMs < 1_000L) {
                    delay(25L)
                    waitedMs += 25L
                }
                assertFalse("Sandbox must unbind promptly once plugin playback becomes inactive", engine.isBoundForTesting())
                assertEquals(1, harness.unbindCount.get())
            } finally {
                engine.close()
                harness.shutdownAll()
            }
        }

    // --- P2.2: Async serial coalescing disk flush for PluginEncryptedStorage ---

    @Test
    fun `PluginEncryptedStorage updates memory synchronously, coalesces rapid writes serially, and flushes cleanly`() =
        runBlocking {
            val encryptCalls = AtomicInteger(0)
            val firstEncryptEntered = CountDownLatch(1)
            val allowFirstEncrypt = CountDownLatch(1)
            val baseCipher = AesGcmJvmPluginSecretCipher()
            val countingCipher = object : PluginSecretCipher {
                override fun encrypt(plaintext: String): String {
                    val call = encryptCalls.incrementAndGet()
                    if (call == 1) {
                        firstEncryptEntered.countDown()
                        allowFirstEncrypt.await(5, TimeUnit.SECONDS)
                    }
                    return baseCipher.encrypt(plaintext)
                }

                override fun decrypt(ciphertext: String): String = baseCipher.decrypt(ciphertext)
            }

            val fileStore = PluginEncryptedFileStore(tempDir, countingCipher)
            val storage = PluginEncryptedStorage(fileStore)

            // Write 1 starts slow background encryption; caller returns immediately!
            storage.set("p_async", "counter", JsonPrimitive(1))
            assertTrue(firstEncryptEntered.await(3, TimeUnit.SECONDS))

            // Rapid writes 2..20 while write 1 is blocked on disk I/O:
            // Must NOT block caller and must coalesce into a single follow-up disk write!
            for (i in 2..20) {
                storage.set("p_async", "counter", JsonPrimitive(i))
            }
            assertEquals("20", storage.getString("p_async", "counter"))

            allowFirstEncrypt.countDown()
            storage.flushPlugin("p_async")

            // Only 2 encryptions should have occurred (initial write 1 + single coalesced final write 20)!
            assertEquals(2, encryptCalls.get())

            // Reload from disk with a fresh instance -> must observe final coalesced value 20!
            val reloaded = PluginEncryptedStorage(PluginEncryptedFileStore(tempDir, baseCipher))
            assertEquals("20", reloaded.getString("p_async", "counter"))

            // clear() wipes file cleanly and prevents stale resurrection.
            storage.clear("p_async")
            val rawFile = File(tempDir, "secrets/p_async/kv_storage.enc")
            assertFalse(rawFile.exists())
            assertTrue(PluginEncryptedStorage(PluginEncryptedFileStore(tempDir, baseCipher)).getAll("p_async").isEmpty())
        }

    // --- P2.3: QuickJsBytecodeCache package-level (codeSha256, modulePath) key ---

    @Test
    fun `QuickJsBytecodeCache skips per-module SHA-256 hashing when package codeSha256 is provided`() {
        val cache = QuickJsBytecodeCache()
        val qjs = QuickJs.create(jobDispatcher = Dispatchers.IO)
        try {
            val moduleA = "module.exports = { a: 1 };"
            val moduleB = "module.exports = { b: 2 };"
            val pkgSha = "deadbeef0123456789abcdef"

            // First compile with codeSha256 -> cache miss, 0 content SHA-256 computations!
            val b1 = cache.getOrCompilePackageModuleBytecode(qjs, "src/a.js", moduleA, packageCodeSha256 = pkgSha)
            val b2 = cache.getOrCompilePackageModuleBytecode(qjs, "src/b.js", moduleB, packageCodeSha256 = pkgSha)
            assertEquals(0L, cache.contentHashComputationsForTesting())

            // Repeat calls with same (pkgSha, modulePath) -> cache hit, still 0 content hashes!
            val b1Hit = cache.getOrCompilePackageModuleBytecode(qjs, "src/a.js", moduleA, packageCodeSha256 = pkgSha)
            val b2Hit = cache.getOrCompilePackageModuleBytecode(qjs, "src/b.js", moduleB, packageCodeSha256 = pkgSha)
            assertTrue(b1 === b1Hit)
            assertTrue(b2 === b2Hit)
            assertEquals(0L, cache.contentHashComputationsForTesting())
            assertEquals(2L, cache.snapshot().scriptHits)

            // Blank codeSha256 falls back to content SHA-256 hashing.
            cache.getOrCompilePackageModuleBytecode(qjs, "src/a.js", moduleA, packageCodeSha256 = null)
            assertEquals(1L, cache.contentHashComputationsForTesting())
        } finally {
            qjs.close()
        }
    }

    private fun noOpHttpProxy(): PluginHttpProxy = object : PluginHttpProxy {
        override suspend fun execute(request: PluginHttpRequest): PluginHttpResponse = PluginHttpResponse(status = 200)
        override fun cancelRequest(requestId: String) = Unit
        override fun cancelPlugin(pluginId: String) = Unit
        override fun cancelAll() = Unit
    }

    private fun unusedSourceProxy(): MusicSource = Proxy.newProxyInstance(
        MusicSource::class.java.classLoader,
        arrayOf(MusicSource::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "equals" -> false
            "hashCode" -> 0
            "toString" -> "UnusedMusicSourceProxy"
            else -> error("Unexpected call to MusicSource.${method.name}")
        }
    } as MusicSource

    private class FakeSandboxHarness {
        class Instance : IQuickJsSandbox {
            val alive = AtomicBoolean(true)
            val coordinator = QuickJsSandboxCoordinator(killProcessAction = { alive.set(false) })
            private val binder: IBinder = Proxy.newProxyInstance(
                IBinder::class.java.classLoader,
                arrayOf(IBinder::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "queryLocalInterface" -> this@Instance
                    "isBinderAlive", "pingBinder" -> alive.get()
                    else -> null
                }
            } as IBinder

            override fun asBinder(): IBinder = binder
            override fun execute(req: ParcelFileDescriptor?, resp: ParcelFileDescriptor?, host: IPluginHostBridge?) = Unit
            override fun cancelEval(evalId: String?) {
                if (!evalId.isNullOrBlank()) coordinator.cancelEval(evalId)
            }

            fun shutdown() {
                alive.set(false)
                coordinator.shutdown()
            }
        }

        val bindCount = AtomicInteger(0)
        val unbindCount = AtomicInteger(0)
        private val instances = Collections.synchronizedMap(IdentityHashMap<ServiceConnection, Instance>())

        val transport = object : SandboxRpcTransport {
            override fun isAlive(sandbox: IQuickJsSandbox): Boolean = (sandbox as Instance).alive.get()
            override fun cancelEval(sandbox: IQuickJsSandbox, evalId: String) = (sandbox as Instance).cancelEval(evalId)
            override suspend fun execute(
                sandbox: IQuickJsSandbox,
                request: PluginJsEvalRequest,
                httpProxy: PluginHttpProxy,
                activeHttpCount: AtomicInteger,
                json: Json,
            ): PluginJsEvalResult {
                val instance = sandbox as Instance
                val deferred = CompletableDeferred<PluginJsEvalResult>()
                instance.coordinator.executeRequest(
                    rawRequest = request,
                    httpBridge = object : SandboxHttpBridge {
                        override suspend fun executeHttp(request: PluginHttpRequest): PluginHttpResponse =
                            httpProxy.execute(request)

                        override fun cancelHttp(requestId: String) = httpProxy.cancelRequest(requestId)
                    },
                    respondOnce = { deferred.complete(it) },
                )
                return deferred.await()
            }
        }

        fun bind(connection: ServiceConnection): Boolean {
            bindCount.incrementAndGet()
            val instance = Instance()
            instances[connection] = instance
            connection.onServiceConnected(
                ComponentName("com.amplayer.navidrome", "QuickJsSandboxService"),
                instance.asBinder(),
            )
            return true
        }

        fun unbind(connection: ServiceConnection) {
            unbindCount.incrementAndGet()
            instances.remove(connection)?.shutdown()
        }

        fun shutdownAll() {
            val copy = synchronized(instances) { instances.values.toList() }
            instances.clear()
            copy.forEach { it.shutdown() }
        }
    }
}
