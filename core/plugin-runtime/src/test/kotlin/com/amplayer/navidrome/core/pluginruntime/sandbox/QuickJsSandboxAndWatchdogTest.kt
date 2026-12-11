package com.amplayer.navidrome.core.pluginruntime.sandbox

import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import java.nio.file.Files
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
}
