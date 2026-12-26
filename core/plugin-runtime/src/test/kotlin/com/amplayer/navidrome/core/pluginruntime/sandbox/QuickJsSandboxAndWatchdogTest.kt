package com.amplayer.navidrome.core.pluginruntime.sandbox

import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class QuickJsSandboxAndWatchdogTest {

    private lateinit var tempDir: java.io.File
    private lateinit var engine: InProcessQuickJsEngine

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("qjs_sandbox_test").toFile()
        val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
        val httpProxy = OkHttpPluginHttpProxy(PluginCookieJarRegistry(store))
        engine = InProcessQuickJsEngine(httpProxy)
    }

    @After
    fun tearDown() {
        engine.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun `sandbox exposes all section 3 shims and blocks forbidden node modules`() = runBlocking {
        val script = """
            const CryptoJS = require('crypto-js');
            const md5Only = require('crypto-js/md5');
            const cheerio = require('cheerio');
            const qs = require('qs');
            const he = require('he');
            const dayjs = require('dayjs');
            const bigInt = require('big-integer');

            // CryptoJS AES-CBC + AES-ECB + MD5 + HMAC
            const key = CryptoJS.enc.Utf8.parse('0123456789abcdef');
            const iv = CryptoJS.enc.Utf8.parse('0102030405060708');
            const cbcEnc = CryptoJS.AES.encrypt('hello-sandbox', key, { iv, mode: CryptoJS.mode.CBC, padding: CryptoJS.pad.Pkcs7 });
            const cbcDec = CryptoJS.AES.decrypt(cbcEnc.toString(), key, { iv, mode: CryptoJS.mode.CBC, padding: CryptoJS.pad.Pkcs7 }).toString(CryptoJS.enc.Utf8);
            const ecbHex = CryptoJS.AES.encrypt('hello-ecb', key, { mode: CryptoJS.mode.ECB, padding: CryptoJS.pad.Pkcs7 }).ciphertext.toString();
            const ecbDec = CryptoJS.AES.decrypt({ ciphertext: CryptoJS.enc.Hex.parse(ecbHex) }, key, { mode: CryptoJS.mode.ECB, padding: CryptoJS.pad.Pkcs7 }).toString(CryptoJS.enc.Utf8);
            const md5 = md5Only('hello').toString();

            // Cheerio via Jsoup
            const ${'$'} = cheerio.load('<ul><li data-k="a">Alpha</li><li data-k="b">Beta</li></ul>');
            const items = [];
            ${'$'}('li').each((idx, el) => { items.push(${'$'}(el).attr('data-k') + ':' + ${'$'}(el).text()); });

            // qs, he, dayjs, big-integer
            const qsOut = qs.stringify({ a: '1', b: 'x y' });
            const heOut = he.decode('Rock &amp; Roll &#x266B;');
            const dayOut = dayjs.unix(1700000000).format('YYYY');
            const modPowOut = bigInt('1234567890abcdef', 16).modPow(bigInt('10001', 16), bigInt('ffffffffffffffffffffffffffff', 16)).toString(16);

            // Buffer, URL, atob/btoa, TextEncoder/Decoder, env, process
            const bufHex = Buffer.from('ABC', 'utf8').toString('hex');
            const urlObj = new URL('https://example.test/p?q=1&k=v');
            const te = new TextDecoder().decode(new TextEncoder().encode('你好WeiloX'));
            const b64rt = atob(btoa('weilo'));
            const vars = env.getUserVariables();

            let fsBlocked = false;
            try { require('fs'); } catch (_) { fsBlocked = true; }

            return new Promise((resolve) => {
              setTimeout(() => {
                resolve({
                  cbcDec,
                  ecbDec,
                  md5,
                  items: items.join(','),
                  qsOut,
                  heOut,
                  dayOut,
                  modPowNonEmpty: modPowOut.length > 0,
                  bufHex,
                  urlK: urlObj.searchParams.get('k'),
                  te,
                  b64rt,
                  userVar: vars.apiKey,
                  hasProcessEnv: typeof process.env === 'object',
                  fsBlocked
                });
              }, 20);
            });
        """.trimIndent()

        val result = engine.evaluate(
            PluginJsEvalRequest(
                pluginId = "test_shims",
                mode = PluginEvalMode.EVAL_RAW,
                scriptCode = script,
                userVariablesJson = """{"apiKey":"uv_42"}""",
            ),
        )
        assertTrue("Expected ok result, got: ${result.errorMessage}", result.ok)
        val obj = Json.parseToJsonElement(result.resultJson!!).jsonObject
        assertEquals("hello-sandbox", obj["cbcDec"]!!.jsonPrimitive.content)
        assertEquals("hello-ecb", obj["ecbDec"]!!.jsonPrimitive.content)
        assertEquals("5d41402abc4b2a76b9719d911017c592", obj["md5"]!!.jsonPrimitive.content)
        assertEquals("a:Alpha,b:Beta", obj["items"]!!.jsonPrimitive.content)
        assertEquals("a=1&b=x%20y", obj["qsOut"]!!.jsonPrimitive.content)
        assertEquals("Rock & Roll ♫", obj["heOut"]!!.jsonPrimitive.content)
        assertEquals("2023", obj["dayOut"]!!.jsonPrimitive.content)
        assertTrue(obj["modPowNonEmpty"]!!.jsonPrimitive.boolean)
        assertEquals("414243", obj["bufHex"]!!.jsonPrimitive.content)
        assertEquals("v", obj["urlK"]!!.jsonPrimitive.content)
        assertEquals("你好WeiloX", obj["te"]!!.jsonPrimitive.content)
        assertEquals("weilo", obj["b64rt"]!!.jsonPrimitive.content)
        assertEquals("uv_42", obj["userVar"]!!.jsonPrimitive.content)
        assertTrue(obj["hasProcessEnv"]!!.jsonPrimitive.boolean)
        assertTrue(obj["fsBlocked"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun `infinite synchronous loop is terminated by single-call watchdog`() = runBlocking {
        val startMs = System.currentTimeMillis()
        var caught: PluginWatchdogTimeoutException? = null
        try {
            engine.evaluate(
                PluginJsEvalRequest(
                    pluginId = "loop_plugin",
                    mode = PluginEvalMode.EVAL_RAW,
                    scriptCode = "while (true) {}",
                    limits = PluginWatchdogLimits(
                        singleCallTimeoutMs = 300L,
                        totalTimeoutMs = 2_000L,
                    ),
                ),
            )
        } catch (ex: PluginWatchdogTimeoutException) {
            caught = ex
        }
        val elapsedMs = System.currentTimeMillis() - startMs
        assertTrue("Watchdog should have thrown PluginWatchdogTimeoutException", caught != null)
        assertTrue("Expected single-call timeout flag", caught!!.isSingleCallLimit)
        assertTrue("Watchdog took too long (${elapsedMs}ms)", elapsedMs < 1_500L)
    }

    @Test
    fun `memory limit and stack limit prevent runaway allocation and recursion`() = runBlocking {
        val memRes = engine.evaluate(
            PluginJsEvalRequest(
                pluginId = "oom_plugin",
                mode = PluginEvalMode.EVAL_RAW,
                scriptCode = "var arr = []; for (var i = 0; i < 1000; i++) arr.push('A'.repeat(1024 * 1024)); return arr.length;",
                limits = PluginWatchdogLimits(
                    singleCallTimeoutMs = 2_000L,
                    totalTimeoutMs = 5_000L,
                    memoryLimitBytes = 8L * 1024L * 1024L,
                ),
            ),
        )
        assertFalse("Memory bomb should fail safely", memRes.ok)

        val stackRes = engine.evaluate(
            PluginJsEvalRequest(
                pluginId = "stack_plugin",
                mode = PluginEvalMode.EVAL_RAW,
                scriptCode = "function recurse(n) { return recurse(n + 1) + 1; } return recurse(0);",
                limits = PluginWatchdogLimits(
                    singleCallTimeoutMs = 2_000L,
                    totalTimeoutMs = 5_000L,
                    maxStackSizeBytes = 256L * 1024L,
                ),
            ),
        )
        assertFalse("Infinite recursion should fail safely", stackRes.ok)
    }

    @Test
    fun `large 4_14 MiB CJK getStarred2 JSON parses cleanly over fetch and axios with default limits`() = runBlocking {
        val (starredJson, expectedSongCount) = buildRealisticStarred2Json(targetUtf8Bytes = 4_141_736)
        assertTrue(
            "Payload should be ~4.14 MB UTF-8",
            starredJson.toByteArray(StandardCharsets.UTF_8).size >= 4_140_000,
        )

        val stubProxy = object : PluginHttpProxy {
            override suspend fun execute(request: PluginHttpRequest): PluginHttpResponse =
                PluginHttpResponse(
                    status = 200,
                    statusText = "OK",
                    url = request.url,
                    headers = mapOf("content-type" to "application/json"),
                    bodyText = starredJson,
                )

            override fun cancelRequest(requestId: String) = Unit
            override fun cancelPlugin(pluginId: String) = Unit
            override fun cancelAll() = Unit
        }
        val largeEngine = InProcessQuickJsEngine(stubProxy)
        try {
            val fetchScript = """
                return (async () => {
                  const resp = await fetch('http://127.0.0.1:4533/rest/getStarred2', { method: 'POST' });
                  const bodyText = await resp.text();
                  const parsed = JSON.parse(bodyText);
                  const songs = parsed['subsonic-response'].starred2.song;
                  return { count: songs.length, firstTitle: songs[0].title, bodyUsed: resp.bodyUsed };
                })();
            """.trimIndent()
            val fetchRes = largeEngine.evaluate(
                PluginJsEvalRequest(
                    pluginId = "navidrome_large_fetch",
                    mode = PluginEvalMode.EVAL_RAW,
                    scriptCode = fetchScript,
                ),
            )
            assertTrue("Expected fetch 4.14 MB JSON to succeed, got: ${fetchRes.errorMessage}", fetchRes.ok)
            val fetchObj = Json.parseToJsonElement(fetchRes.resultJson!!).jsonObject
            assertEquals(expectedSongCount, fetchObj["count"]!!.jsonPrimitive.int)
            assertTrue(fetchObj["bodyUsed"]!!.jsonPrimitive.boolean)

            val axiosScript = """
                return (async () => {
                  const axios = require('axios');
                  const resp = await axios.post('http://127.0.0.1:4533/rest/getStarred2');
                  const songs = resp.data['subsonic-response'].starred2.song;
                  return { count: songs.length };
                })();
            """.trimIndent()
            val axiosRes = largeEngine.evaluate(
                PluginJsEvalRequest(
                    pluginId = "navidrome_large_axios",
                    mode = PluginEvalMode.EVAL_RAW,
                    scriptCode = axiosScript,
                ),
            )
            assertTrue("Expected axios 4.14 MB JSON to succeed, got: ${axiosRes.errorMessage}", axiosRes.ok)
            val axiosObj = Json.parseToJsonElement(axiosRes.resultJson!!).jsonObject
            assertEquals(expectedSongCount, axiosObj["count"]!!.jsonPrimitive.int)

            val cloneScript = """
                return (async () => {
                  const resp = await fetch('http://127.0.0.1:4533/rest/getStarred2', { method: 'POST' });
                  const cloned = resp.clone();
                  const [t1, t2] = await Promise.all([resp.text(), cloned.text()]);
                  return { sameLength: t1.length === t2.length, len: t1.length };
                })();
            """.trimIndent()
            val cloneRes = largeEngine.evaluate(
                PluginJsEvalRequest(
                    pluginId = "navidrome_clone",
                    mode = PluginEvalMode.EVAL_RAW,
                    scriptCode = cloneScript,
                ),
            )
            assertTrue("Expected cloned handle-backed Response to succeed, got: ${cloneRes.errorMessage}", cloneRes.ok)
            val cloneObj = Json.parseToJsonElement(cloneRes.resultJson!!).jsonObject
            assertTrue(cloneObj["sameLength"]!!.jsonPrimitive.boolean)
            assertEquals(starredJson.length, cloneObj["len"]!!.jsonPrimitive.int)
        } finally {
            largeEngine.close()
        }
    }

    @Test
    fun `worker pool queue wait does not trip single-call watchdog`() = runBlocking {
        val executor = QuickJsScriptExecutor()
        try {
            val workerSlots = executor.maxWorkerThreads()
            val allWorkersOccupied = CountDownLatch(workerSlots)
            val releaseWorkers = CompletableDeferred<Unit>()

            val blockingBridge = object : SandboxHttpBridge {
                override suspend fun executeHttp(request: PluginHttpRequest): PluginHttpResponse {
                    allWorkersOccupied.countDown()
                    releaseWorkers.await()
                    return PluginHttpResponse(
                        status = 200,
                        statusText = "OK",
                        url = request.url,
                        headers = mapOf("content-type" to "application/json"),
                        bodyText = """{"ok":true}""",
                    )
                }

                override fun cancelHttp(requestId: String) = Unit
            }

            val blockerJobs = (1..workerSlots).map { idx ->
                async(Dispatchers.IO) {
                    executor.execute(
                        request = PluginJsEvalRequest(
                            pluginId = "queue_blocker_$idx",
                            mode = PluginEvalMode.EVAL_RAW,
                            scriptCode = "return (async () => { const r = await fetch('https://example.test/slow'); return r.status; })();",
                            limits = PluginWatchdogLimits(
                                singleCallTimeoutMs = 1_500L,
                                totalTimeoutMs = 10_000L,
                            ),
                        ),
                        httpBridge = blockingBridge,
                    )
                }
            }

            assertTrue(
                "All $workerSlots worker threads should be occupied in host HTTP I/O",
                allWorkersOccupied.await(5, TimeUnit.SECONDS),
            )

            // Queue a 5th evaluation whose singleCallTimeoutMs (250ms) is shorter than its queue wait (~400ms).
            val queuedJob = async(Dispatchers.IO) {
                executor.execute(
                    request = PluginJsEvalRequest(
                        pluginId = "queued_eval",
                        mode = PluginEvalMode.EVAL_RAW,
                        scriptCode = "return { queuedOk: true };",
                        limits = PluginWatchdogLimits(
                            singleCallTimeoutMs = 250L,
                            totalTimeoutMs = 5_000L,
                        ),
                    ),
                    httpBridge = blockingBridge,
                )
            }

            delay(400L)
            releaseWorkers.complete(Unit)

            val queuedRes = queuedJob.await()
            val blockerResults = blockerJobs.awaitAll()
            assertTrue("Queued eval should succeed without WATCHDOG_SINGLE_CALL_TIMEOUT: ${queuedRes.errorMessage}", queuedRes.ok)
            assertTrue(blockerResults.all { it.ok })
        } finally {
            executor.shutdown()
        }
    }

    private fun buildRealisticStarred2Json(targetUtf8Bytes: Int): Pair<String, Int> {
        val sb = StringBuilder(targetUtf8Bytes + 4096)
        sb.append(
            """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","openSubsonic":true,"starred2":{"artist":[],"album":[],"song":[""",
        )
        var utf8Len = sb.toString().toByteArray(StandardCharsets.UTF_8).size
        var count = 0
        while (utf8Len < targetUtf8Bytes - 1024) {
            val item = buildString(900) {
                if (count > 0) append(',')
                append("""{"id":"s""").append(count).append("""abcdef0123456789"""")
                append(""","parent":"p""").append(count / 10).append("""","isDir":false""")
                append(""","title":"华语流行经典金曲测试标题 """).append(count).append('"')
                append(""","album":"精选无损专辑名称 """).append(count / 10).append('"')
                append(""","artist":"华语歌手乐队 """).append(count / 25).append('"')
                append(""","track":""").append((count % 12) + 1)
                append(""","year":2024,"genre":"流行 Pop","coverArt":"mf-""").append(count).append('"')
                append(""","size":38000000,"contentType":"audio/flac","suffix":"flac","duration":240,"bitRate":960""")
                append(""","path":"音乐库/歌手/专辑/Track_""").append(count).append(""".flac"""")
                append(""","playCount":4,"discNumber":1,"created":"2025-01-01T00:00:00Z"""")
                append(""","albumId":"al""").append(count / 10).append("""","artistId":"ar""").append(count / 25).append('"')
                append(""","type":"music","mediaType":"song","isVideo":false""")
                append(""","genres":[{"name":"流行"}],"artists":[{"id":"ar""").append(count / 25)
                append("""","name":"歌手""").append(count / 25).append(""""}]""")
                append(""","albumArtists":[{"id":"ar""").append(count / 25)
                append("""","name":"歌手""").append(count / 25).append(""""}]""")
                append(""","replayGain":{"trackGain":-6.5,"albumGain":-7.1,"trackPeak":0.98,"albumPeak":0.99}""")
                append(""","channelCount":2,"samplingRate":44100,"bitDepth":16,"starred":"2025-06-01T12:00:00Z"}""")
            }
            sb.append(item)
            utf8Len += item.toByteArray(StandardCharsets.UTF_8).size
            count++
        }
        sb.append("]}}}")
        return sb.toString() to count
    }
}
