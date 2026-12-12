package com.amplayer.navidrome.core.pluginruntime.sandbox

import com.amplayer.navidrome.core.pluginruntime.bridge.PluginCheerioBridge
import com.amplayer.navidrome.core.pluginruntime.bridge.PluginCryptoBridge
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Host network bridge invoked by [QuickJsScriptExecutor] whenever sandboxed JS calls `axios`
 * or `lx.request`.
 */
interface SandboxHttpBridge {
    suspend fun executeHttp(request: PluginHttpRequest): PluginHttpResponse
    fun cancelHttp(requestId: String)
}

/**
 * Diagnostics snapshot for [QuickJsScriptExecutor]'s SHA-256 LRU compiled bytecode cache.
 */
internal data class BytecodeCacheStats(
    val bootstrapCompiled: Boolean,
    val bootstrapHits: Long,
    val bootstrapMisses: Long,
    val scriptCacheSize: Int,
    val scriptHits: Long,
    val scriptMisses: Long,
)

/**
 * Core QuickJS evaluation engine shared by [QuickJsSandboxService] (Android `:source_sandbox`
 * isolated process) and [InProcessQuickJsEngine] (JVM unit tests).
 *
 * Enforces:
 * - Hard heap limit (`32 MiB`) and JS call stack limit (`1 MiB`) on a `2 MiB` OS worker thread.
 * - Dual watchdog: single JS execution turn (`3s`) and total invocation wall-clock (`20s`).
 * - Complete clean-room MusicFree + LX Music v2.0+ shims (`sandbox_bootstrap.js`).
 * - SHA-256 LRU compiled QuickJS bytecode cache (capacity `8` scripts + bootstrap) while still
 *   instantiating a brand-new isolated [QuickJs] runtime per invocation (zero state leakage).
 */
class QuickJsScriptExecutor(
    private val cryptoBridge: PluginCryptoBridge = PluginCryptoBridge(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val bytecodeCacheCapacity: Int = DEFAULT_BYTECODE_CACHE_CAPACITY,
    private val moduleBytecodeCacheCapacity: Int = DEFAULT_MODULE_BYTECODE_CACHE_CAPACITY,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val bytecodeCacheLock = Any()
    private var cachedBootstrapSha256: String? = null
    private var cachedBootstrapBytecode: ByteArray? = null
    private val scriptBytecodeLru = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean =
            size > bytecodeCacheCapacity.coerceAtLeast(1)
    }
    private val moduleBytecodeLru = object : LinkedHashMap<String, ByteArray>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean =
            size > moduleBytecodeCacheCapacity.coerceAtLeast(1)
    }
    private val bootstrapCacheHits = AtomicLong(0L)
    private val bootstrapCacheMisses = AtomicLong(0L)
    private val scriptCacheHits = AtomicLong(0L)
    private val scriptCacheMisses = AtomicLong(0L)

    internal fun bytecodeCacheSnapshot(): BytecodeCacheStats = synchronized(bytecodeCacheLock) {
        BytecodeCacheStats(
            bootstrapCompiled = cachedBootstrapBytecode != null,
            bootstrapHits = bootstrapCacheHits.get(),
            bootstrapMisses = bootstrapCacheMisses.get(),
            scriptCacheSize = scriptBytecodeLru.size + moduleBytecodeLru.size,
            scriptHits = scriptCacheHits.get(),
            scriptMisses = scriptCacheMisses.get(),
        )
    }

    internal fun clearBytecodeCache() = synchronized(bytecodeCacheLock) {
        cachedBootstrapSha256 = null
        cachedBootstrapBytecode = null
        scriptBytecodeLru.clear()
        moduleBytecodeLru.clear()
        bootstrapCacheHits.set(0L)
        bootstrapCacheMisses.set(0L)
        scriptCacheHits.set(0L)
        scriptCacheMisses.set(0L)
    }

    private val watchdogScheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "weilox-qjs-watchdog").apply { isDaemon = true }
        }

    /**
     * Executes [request] inside a fresh QuickJS runtime and returns [PluginJsEvalResult].
     *
     * When the watchdog triggers (single-call JS CPU stall or total invocation timeout),
     * [onWatchdogTimeout] is invoked immediately (e.g., to `Process.killProcess` inside
     * `:source_sandbox`) and the returned deferred completes with [PluginWatchdogTimeoutException].
     */
    suspend fun execute(
        request: PluginJsEvalRequest,
        httpBridge: SandboxHttpBridge,
        onWatchdogTimeout: (isSingleCall: Boolean, reason: String) -> Unit = { _, _ -> },
    ): PluginJsEvalResult {
        val limits = request.limits
        val completion = CompletableDeferred<PluginJsEvalResult>()
        val timedOut = AtomicBoolean(false)
        val finished = AtomicBoolean(false)
        val activeHostIo = AtomicInteger(0)
        val evalStartNanos = System.nanoTime()
        val jsTurnStartNanos = AtomicLong(evalStartNanos)
        val activeRequestIds = java.util.Collections.synchronizedSet(HashSet<String>())

        val watchdogFuture = watchdogScheduler.scheduleAtFixedRate(
            {
                if (finished.get()) return@scheduleAtFixedRate
                val now = System.nanoTime()
                val totalElapsedMs = (now - evalStartNanos) / 1_000_000L
                val jsTurnElapsedMs = (now - jsTurnStartNanos.get()) / 1_000_000L

                val isTotalExpired = totalElapsedMs >= limits.totalTimeoutMs
                val isSingleExpired = activeHostIo.get() == 0 && jsTurnElapsedMs >= limits.singleCallTimeoutMs

                if ((isTotalExpired || isSingleExpired) && timedOut.compareAndSet(false, true)) {
                    finished.set(true)
                    val isSingle = !isTotalExpired
                    val reason = if (isSingle) {
                        "Plugin JS single-call watchdog exceeded (${limits.singleCallTimeoutMs}ms)"
                    } else {
                        "Plugin JS total execution watchdog exceeded (${limits.totalTimeoutMs}ms)"
                    }
                    synchronized(activeRequestIds) {
                        activeRequestIds.forEach { reqId -> runCatching { httpBridge.cancelHttp(reqId) } }
                    }
                    completion.completeExceptionally(
                        PluginWatchdogTimeoutException(reason, isSingleCallLimit = isSingle),
                    )
                    runCatching { onWatchdogTimeout(isSingle, reason) }
                }
            },
            WATCHDOG_POLL_MS,
            WATCHDOG_POLL_MS,
            TimeUnit.MILLISECONDS,
        )

        // Spawn a dedicated daemon thread with a 2 MiB OS stack so QuickJS's 1 MiB JS stack limit
        // triggers a clean JS RangeError instead of an OS native stack overflow on Android ART.
        val workerExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(null, runnable, "weilox-qjs-${request.pluginId.take(16)}", WORKER_OS_STACK_BYTES)
                .apply { isDaemon = true }
        }

        val workerJob = workerExecutor.submit {
            val cheerioBridge = PluginCheerioBridge()
            var quickJs: QuickJs? = null
            try {
                val qjs = QuickJs.create(jobDispatcher = ioDispatcher)
                quickJs = qjs
                qjs.memoryLimit = limits.memoryLimitBytes
                qjs.maxStackSize = limits.maxStackSizeBytes

                val settledResultJson = AtomicReference<String?>(null)
                val settledError = AtomicReference<String?>(null)
                val settledErrorCode = AtomicReference<String?>(null)
                val settledStoragePatchJson = AtomicReference<String?>(null)
                val settled = AtomicBoolean(false)

                bindHostPrimitives(
                    qjs = qjs,
                    pluginId = request.pluginId,
                    httpBridge = httpBridge,
                    cheerioBridge = cheerioBridge,
                    activeHostIo = activeHostIo,
                    jsTurnStartNanos = jsTurnStartNanos,
                    activeRequestIds = activeRequestIds,
                    settledResultJson = settledResultJson,
                    settledError = settledError,
                    settledErrorCode = settledErrorCode,
                    settledStoragePatchJson = settledStoragePatchJson,
                    settled = settled,
                )

                val evalOutcome = runBlocking {
                    jsTurnStartNanos.set(System.nanoTime())
                    val bootstrapBytecode = getOrCompileBootstrapBytecode(qjs)
                    qjs.evaluate<Any?>(bootstrapBytecode)

                    if (request.language.isNotBlank()) {
                        val escapedLang = json.encodeToString(request.language)
                        qjs.evaluate<Any?>(
                            "globalThis.__setLanguage($escapedLang);",
                            filename = "lang.js",
                        )
                    }
                    if (!request.packageLocalesJson.isNullOrBlank()) {
                        val escapedLocales = json.encodeToString(request.packageLocalesJson)
                        qjs.evaluate<Any?>(
                            "globalThis.__setPackageLocales($escapedLocales);",
                            filename = "locales.js",
                        )
                    }
                    if (request.userVariablesJson.isNotBlank()) {
                        val escapedVars = json.encodeToString(request.userVariablesJson)
                        qjs.evaluate<Any?>(
                            "globalThis.__setUserVariables($escapedVars);",
                            filename = "vars.js",
                        )
                    }
                    if (request.storageJson.isNotBlank()) {
                        val escapedStorage = json.encodeToString(request.storageJson)
                        qjs.evaluate<Any?>(
                            "globalThis.__setStorage($escapedStorage);",
                            filename = "storage.js",
                        )
                    }
                    if (!request.lxScriptInfoJson.isNullOrBlank()) {
                        val escapedInfo = json.encodeToString(request.lxScriptInfoJson)
                        qjs.evaluate<Any?>(
                            "globalThis.__configureLxScriptInfo($escapedInfo);",
                            filename = "lx_info.js",
                        )
                    }

                    jsTurnStartNanos.set(System.nanoTime())
                    if (isMultiFilePackage(request)) {
                        registerPackageModules(qjs, request.packageModules)
                    } else {
                        val pluginBytecode = getOrCompilePluginBytecode(qjs, request)
                        qjs.evaluate<Any?>(pluginBytecode)
                    }

                    val runnerScript = buildRunnerScript(request)
                    jsTurnStartNanos.set(System.nanoTime())
                    qjs.evaluate<Any?>(runnerScript, filename = "${request.pluginId}.runner.js")

                    if (settled.get()) {
                        val storagePatch = if (request.mode == PluginEvalMode.INSPECT_PLUGIN) {
                            null
                        } else {
                            settledStoragePatchJson.get()?.takeIf { it.isNotBlank() }
                        }
                        val err = settledError.get()
                        if (err != null) {
                            PluginJsEvalResult(
                                ok = false,
                                errorMessage = err,
                                errorCode = settledErrorCode.get() ?: "JS_ERROR",
                                storagePatchJson = storagePatch,
                            )
                        } else {
                            PluginJsEvalResult(
                                ok = true,
                                resultJson = settledResultJson.get() ?: "null",
                                storagePatchJson = storagePatch,
                            )
                        }
                    } else {
                        PluginJsEvalResult(
                            ok = false,
                            errorMessage = "Plugin script completed without settling a result",
                            errorCode = "UNSETTLED_PROMISE",
                        )
                    }
                }

                if (finished.compareAndSet(false, true)) {
                    completion.complete(evalOutcome)
                }
            } catch (t: Throwable) {
                if (finished.compareAndSet(false, true)) {
                    val code = when {
                        t is QuickJsException && t.message?.contains("out of memory", ignoreCase = true) == true ->
                            "JS_OUT_OF_MEMORY"
                        t is QuickJsException && t.message?.contains("stack", ignoreCase = true) == true ->
                            "JS_STACK_OVERFLOW"
                        t is QuickJsException -> "JS_EXCEPTION"
                        else -> "SANDBOX_ERROR"
                    }
                    completion.complete(
                        PluginJsEvalResult(
                            ok = false,
                            errorMessage = t.message ?: t::class.java.simpleName,
                            errorCode = code,
                        ),
                    )
                }
            } finally {
                cheerioBridge.clear()
                // Only close QuickJS if we weren't forcibly abandoned by the watchdog; closing while
                // native evaluate() is still inside C would block on jsMutex.
                if (!timedOut.get()) {
                    runCatching { quickJs?.close() }
                }
                workerExecutor.shutdownNow()
            }
        }

        return try {
            completion.await()
        } finally {
            finished.set(true)
            watchdogFuture.cancel(false)
            if (!timedOut.get()) {
                workerJob.cancel(true)
            }
        }
    }

    fun shutdown() {
        watchdogScheduler.shutdownNow()
    }

    private fun bindHostPrimitives(
        qjs: QuickJs,
        pluginId: String,
        httpBridge: SandboxHttpBridge,
        cheerioBridge: PluginCheerioBridge,
        activeHostIo: AtomicInteger,
        jsTurnStartNanos: AtomicLong,
        activeRequestIds: MutableSet<String>,
        settledResultJson: AtomicReference<String?>,
        settledError: AtomicReference<String?>,
        settledErrorCode: AtomicReference<String?>,
        settledStoragePatchJson: AtomicReference<String?>,
        settled: AtomicBoolean,
    ) {
        qjs.asyncFunction("__hostHttpRequest") { args ->
            val rawReqJson = args.getOrNull(0)?.toString().orEmpty()
            val parsedReq = json.decodeFromString(PluginHttpRequest.serializer(), rawReqJson)
                .copy(pluginId = pluginId)
            val reqId = parsedReq.requestId
            if (reqId.isNotEmpty()) activeRequestIds.add(reqId)
            activeHostIo.incrementAndGet()
            try {
                val resp = httpBridge.executeHttp(parsedReq)
                json.encodeToString(PluginHttpResponse.serializer(), resp)
            } finally {
                if (reqId.isNotEmpty()) activeRequestIds.remove(reqId)
                jsTurnStartNanos.set(System.nanoTime())
                activeHostIo.decrementAndGet()
            }
        }

        qjs.function("__hostHttpCancel") { args ->
            val reqId = args.getOrNull(0)?.toString().orEmpty()
            if (reqId.isNotEmpty()) {
                httpBridge.cancelHttp(reqId)
            }
            Unit
        }

        qjs.asyncFunction("__hostDelay") { args ->
            val ms = (args.getOrNull(0) as? Number)?.toLong()?.coerceIn(0L, 5_000L) ?: 0L
            activeHostIo.incrementAndGet()
            try {
                delay(ms)
                true
            } finally {
                jsTurnStartNanos.set(System.nanoTime())
                activeHostIo.decrementAndGet()
            }
        }

        qjs.function("__hostCryptoHash") { args ->
            cryptoBridge.hashBase64(
                algorithm = args.getOrNull(0)?.toString().orEmpty(),
                dataBase64 = args.getOrNull(1)?.toString().orEmpty(),
            )
        }

        qjs.function("__hostCryptoHmac") { args ->
            cryptoBridge.hmacBase64(
                algorithm = args.getOrNull(0)?.toString().orEmpty(),
                dataBase64 = args.getOrNull(1)?.toString().orEmpty(),
                keyBase64 = args.getOrNull(2)?.toString().orEmpty(),
            )
        }

        qjs.function("__hostCryptoPbkdf2") { args ->
            cryptoBridge.pbkdf2Base64(
                passwordBase64 = args.getOrNull(0)?.toString().orEmpty(),
                saltBase64 = args.getOrNull(1)?.toString().orEmpty(),
                iterations = (args.getOrNull(2) as? Number)?.toInt() ?: 1,
                keyLengthBytes = (args.getOrNull(3) as? Number)?.toInt() ?: 16,
                hashAlgorithm = args.getOrNull(4)?.toString() ?: "SHA1",
            )
        }

        qjs.function("__hostCryptoAes") { args ->
            cryptoBridge.aesCryptBase64(
                encrypt = (args.getOrNull(0) as? Boolean) ?: true,
                dataBase64 = args.getOrNull(1)?.toString().orEmpty(),
                keyBase64 = args.getOrNull(2)?.toString().orEmpty(),
                ivBase64 = args.getOrNull(3)?.toString()?.takeIf { it.isNotEmpty() },
                mode = args.getOrNull(4)?.toString() ?: "CBC",
                padding = args.getOrNull(5)?.toString() ?: "PKCS7",
            )
        }

        qjs.function("__hostCryptoRsa") { args ->
            cryptoBridge.rsaPublicEncryptBase64(
                dataBase64 = args.getOrNull(0)?.toString().orEmpty(),
                publicKeyPem = args.getOrNull(1)?.toString().orEmpty(),
                padding = args.getOrNull(2)?.toString() ?: "NOPADDING",
            )
        }

        qjs.function("__hostCryptoRandomBytes") { args ->
            cryptoBridge.randomBytesBase64((args.getOrNull(0) as? Number)?.toInt() ?: 16)
        }

        qjs.function("__hostZlibInflate") { args ->
            cryptoBridge.zlibInflateBase64(args.getOrNull(0)?.toString().orEmpty())
        }

        qjs.function("__hostZlibDeflate") { args ->
            cryptoBridge.zlibDeflateBase64(args.getOrNull(0)?.toString().orEmpty())
        }

        qjs.function("__hostCheerio") { args ->
            cheerioBridge.executeJson(args.getOrNull(0)?.toString().orEmpty())
        }

        qjs.function("__hostResolveResult") { args ->
            if (settled.compareAndSet(false, true)) {
                settledResultJson.set(args.getOrNull(0)?.toString() ?: "null")
                settledStoragePatchJson.set(args.getOrNull(1)?.toString()?.takeIf { it.isNotBlank() && it != "null" })
            }
            Unit
        }

        qjs.function("__hostRejectResult") { args ->
            if (settled.compareAndSet(false, true)) {
                settledError.set(args.getOrNull(0)?.toString() ?: "Unknown JavaScript error")
                settledErrorCode.set(args.getOrNull(1)?.toString()?.trim()?.takeIf { it.isNotEmpty() })
                settledStoragePatchJson.set(args.getOrNull(2)?.toString()?.takeIf { it.isNotBlank() && it != "null" })
            }
            Unit
        }
    }

    private fun getOrCompileBootstrapBytecode(qjs: QuickJs): ByteArray {
        val bootstrapText = loadBootstrapScript()
        val sha = sha256Hex(bootstrapText)
        synchronized(bytecodeCacheLock) {
            val cached = cachedBootstrapBytecode
            if (cached != null && cachedBootstrapSha256 == sha) {
                bootstrapCacheHits.incrementAndGet()
                return cached
            }
        }
        bootstrapCacheMisses.incrementAndGet()
        val compiled = qjs.compile(bootstrapText, filename = "sandbox_bootstrap.js", asModule = false)
        synchronized(bytecodeCacheLock) {
            cachedBootstrapSha256 = sha
            cachedBootstrapBytecode = compiled
        }
        return compiled
    }

    private fun isMultiFilePackage(request: PluginJsEvalRequest): Boolean =
        request.mode != PluginEvalMode.EVAL_RAW &&
            request.packageModules.isNotEmpty() &&
            !request.entryModulePath.isNullOrBlank()

    private suspend fun registerPackageModules(
        qjs: QuickJs,
        packageModules: Map<String, String>,
    ) {
        val jsonModules = LinkedHashMap<String, String>()
        val jsModules = ArrayList<Pair<String, String>>()
        for (path in packageModules.keys.sorted()) {
            val content = packageModules.getValue(path)
            if (path.endsWith(".json", ignoreCase = true)) {
                jsonModules[path] = content.removePrefix("\uFEFF")
            } else if (path.endsWith(".js", ignoreCase = true) || path.endsWith(".cjs", ignoreCase = true)) {
                jsModules.add(path to content)
            }
        }
        if (jsonModules.isNotEmpty()) {
            val mapJson = json.encodeToString(jsonModules)
            val escapedMapJson = json.encodeToString(mapJson)
            qjs.evaluate<Any?>(
                "globalThis.__setPackageJsonModules($escapedMapJson);",
                filename = "pkg_json_modules.js",
            )
        }
        if (jsModules.isNotEmpty()) {
            val pathsJson = json.encodeToString(jsModules.map { it.first })
            qjs.evaluate<Any?>(
                "globalThis.__setRegisterQueue($pathsJson);",
                filename = "pkg_register_queue.js",
            )
            for ((path, source) in jsModules) {
                val bytecode = getOrCompilePackageModuleBytecode(qjs, path, source)
                qjs.evaluate<Any?>(bytecode)
            }
        }
    }

    private fun getOrCompilePackageModuleBytecode(
        qjs: QuickJs,
        modulePath: String,
        sourceCode: String,
    ): ByteArray {
        val cleaned = sourceCode.removePrefix("\uFEFF")
        val cacheKey = "mod:" + sha256Hex(cleaned)
        synchronized(bytecodeCacheLock) {
            val cached = moduleBytecodeLru[cacheKey]
            if (cached != null) {
                scriptCacheHits.incrementAndGet()
                return cached
            }
        }
        scriptCacheMisses.incrementAndGet()
        val wrapped =
            "globalThis.__registerLastModule(function(module, exports, require, __filename, __dirname, env, process, Buffer, URL, URLSearchParams, lx, console) {\n$cleaned\n});"
        val compiled = qjs.compile(wrapped, filename = modulePath, asModule = false)
        synchronized(bytecodeCacheLock) {
            moduleBytecodeLru[cacheKey] = compiled
        }
        return compiled
    }

    private fun getOrCompilePluginBytecode(qjs: QuickJs, request: PluginJsEvalRequest): ByteArray {
        val isRaw = request.mode == PluginEvalMode.EVAL_RAW
        val cleaned = request.scriptCode.removePrefix("\uFEFF")
        val cacheKey = (if (isRaw) "raw:" else "cjs:") + sha256Hex(cleaned)
        synchronized(bytecodeCacheLock) {
            val cached = scriptBytecodeLru[cacheKey]
            if (cached != null) {
                scriptCacheHits.incrementAndGet()
                return cached
            }
        }
        scriptCacheMisses.incrementAndGet()
        val wrapped = if (isRaw) {
            "globalThis.__pluginEntry = function(require, env, process, Buffer, URL, URLSearchParams, lx, console) {\n$cleaned\n};"
        } else {
            "globalThis.__pluginEntry = function(module, exports, require, env, process, Buffer, URL, URLSearchParams, lx, console) {\n$cleaned\n};"
        }
        val filename = "${request.pluginId.ifBlank { "plugin" }}.js"
        val compiled = qjs.compile(wrapped, filename = filename, asModule = false)
        synchronized(bytecodeCacheLock) {
            scriptBytecodeLru[cacheKey] = compiled
        }
        return compiled
    }

    private fun buildRunnerScript(request: PluginJsEvalRequest): String {
        val multiFile = isMultiFilePackage(request)
        val loadExportedSnippet = if (multiFile) {
            val entryPathLit = json.encodeToString(request.entryModulePath.orEmpty())
            """
                var __rawExported = globalThis.__loadPackageEntry($entryPathLit);
                var exported = __rawExported && __rawExported.default ? __rawExported.default : __rawExported;
            """.trimIndent()
        } else {
            """
                var module = { exports: {} };
                var exports = module.exports;
                globalThis.__pluginEntry(module, exports, globalThis.require, globalThis.env, globalThis.process, globalThis.Buffer, globalThis.URL, globalThis.URLSearchParams, globalThis.lx, globalThis.console);
                var exported = module.exports && module.exports.default ? module.exports.default : module.exports;
            """.trimIndent()
        }

        return when (request.mode) {
            PluginEvalMode.EVAL_RAW -> """
                (function() {
                  Promise.resolve()
                    .then(function() {
                      return globalThis.__pluginEntry(globalThis.require, globalThis.env, globalThis.process, globalThis.Buffer, globalThis.URL, globalThis.URLSearchParams, globalThis.lx, globalThis.console);
                    })
                    .then(function(res) {
                      __hostResolveResult(JSON.stringify(res === undefined ? null : res), globalThis.__drainStoragePatch());
                    }, function(err) {
                      var msg = err && err.stack ? String(err.message || err) + '\n' + String(err.stack) : String(err);
                      var code = err && typeof err === 'object' && typeof err.code === 'string' && err.code.trim() ? err.code.trim() : '';
                      __hostRejectResult(msg, code, globalThis.__drainStoragePatch());
                    });
                })();
            """.trimIndent()

            PluginEvalMode.INSPECT_PLUGIN -> """
                (function() {
                  Promise.resolve()
                    .then(async function() {
                      $loadExportedSnippet
                      // Allow microtasks (e.g., async lx.send('inited', ...)) to flush.
                      await Promise.resolve();
                      var lxState = globalThis.__getLxState();
                      var isLx = !!(lxState && (lxState.inited || lxState.hasRequestHandler)) && !(exported && typeof exported.platform === 'string' && exported.platform.length > 0);
                      if (isLx) {
                        return {
                          format: 'LX_ENHANCER',
                          lxInited: lxState.inited || null,
                          hasRequestHandler: !!lxState.hasRequestHandler
                        };
                      }
                      var p = exported && typeof exported === 'object' ? exported : {};
                      if (p.i18n && typeof p.i18n === 'object') {
                        globalThis.__setI18nCatalog(p.i18n);
                      }
                      var tr = function(val) {
                        return typeof val === 'string' ? globalThis.__translateText(val, p.i18n) : null;
                      };
                      var methods = [];
                      var candidates = [
                        'search', 'getMediaSource', 'getLyric', 'getAlbumInfo', 'getMusicSheetInfo',
                        'getArtistWorks', 'getTopLists', 'getTopListDetail', 'getRecommendSheetTags',
                        'getRecommendSheetsByTag', 'importMusicSheet', 'importMusicItem',
                        'getAuthStatus', 'logout',
                        'getUserPlaylists', 'getUserLikedSongs', 'getUserLikedSongIds',
                        'getUserSavedAlbums', 'getUserFollowedArtists', 'getUserRecentSongs',
                        'getDailyRecommendSongs', 'getDailyRecommendPlaylists', 'getPersonalFm',
                        'setSongLiked', 'checkCollectionSaved', 'setCollectionSaved',
                        'createPlaylist', 'deletePlaylist', 'addSongsToPlaylist', 'removeSongsFromPlaylist',
                        'getAvailableQualities',
                        'getSearchSuggestions', 'renamePlaylist', 'reorderPlaylistTracks',
                        'getPodcastInfo', 'getPodcastEpisodes', 'getUserSubscribedPodcasts', 'getRecommendPodcasts',
                        'getLibrarySections', 'getLibrarySectionItems', 'getHomeSections'
                      ];
                      for (var i = 0; i < candidates.length; i++) {
                        if (typeof p[candidates[i]] === 'function') methods.push(candidates[i]);
                      }
                      var webAuth = null;
                      if (p.webAuth && typeof p.webAuth === 'object' && typeof p.webAuth.loginUrl === 'string') {
                        webAuth = {
                          loginUrl: p.webAuth.loginUrl,
                          userAgent: typeof p.webAuth.userAgent === 'string' ? p.webAuth.userAgent : null,
                          cookieDomains: Array.isArray(p.webAuth.cookieDomains) ? p.webAuth.cookieDomains.map(String) : [],
                          requiredCookies: Array.isArray(p.webAuth.requiredCookies) ? p.webAuth.requiredCookies.map(String) : [],
                          captureCookies: Array.isArray(p.webAuth.captureCookies) ? p.webAuth.captureCookies.map(String) : [],
                          targetCookieVariable: typeof p.webAuth.targetCookieVariable === 'string' ? p.webAuth.targetCookieVariable : null,
                          hint: tr(p.webAuth.hint)
                        };
                      }
                      var qrAuth = null;
                      if (p.qrAuth && typeof p.qrAuth === 'object' && typeof p.qrAuth.createQr === 'function' && typeof p.qrAuth.pollQr === 'function') {
                        qrAuth = {
                          pollIntervalMs: typeof p.qrAuth.pollIntervalMs === 'number' ? p.qrAuth.pollIntervalMs : 2000,
                          hint: tr(p.qrAuth.hint)
                        };
                      }
                      var userVariables = [];
                      if (Array.isArray(p.userVariables)) {
                        for (var j = 0; j < p.userVariables.length; j++) {
                          var uv = p.userVariables[j];
                          if (uv && typeof uv.key === 'string' && uv.key.trim()) {
                            var rawName = typeof uv.name === 'string' && uv.name.trim() ? uv.name.trim() : uv.key.trim();
                            var opts = [];
                            if (Array.isArray(uv.options)) {
                              for (var oi = 0; oi < uv.options.length; oi++) {
                                var opt = uv.options[oi];
                                if (typeof opt === 'string') {
                                  opts.push({ value: opt, label: tr(opt) || opt });
                                } else if (opt && typeof opt === 'object' && opt.value != null) {
                                  var oVal = String(opt.value);
                                  var oLabel = typeof opt.label === 'string' && opt.label.trim() ? opt.label.trim() : oVal;
                                  opts.push({ value: oVal, label: tr(oLabel) || oLabel });
                                }
                              }
                            }
                            userVariables.push({
                              key: uv.key.trim(),
                              name: tr(rawName) || rawName,
                              hint: tr(uv.hint),
                              secret: !!uv.secret,
                              type: typeof uv.type === 'string' ? uv.type : null,
                              options: opts,
                              helpUrl: typeof uv.helpUrl === 'string' ? uv.helpUrl : (typeof uv.link === 'string' ? uv.link : null)
                            });
                          }
                        }
                      }
                      var requestPolicy = null;
                      if (p.requestPolicy && typeof p.requestPolicy === 'object') {
                        requestPolicy = {
                          maxConcurrentRequests: typeof p.requestPolicy.maxConcurrentRequests === 'number' ? p.requestPolicy.maxConcurrentRequests : null,
                          minRequestIntervalMs: typeof p.requestPolicy.minRequestIntervalMs === 'number' ? p.requestPolicy.minRequestIntervalMs : null,
                          respectRetryAfter: typeof p.requestPolicy.respectRetryAfter === 'boolean' ? p.requestPolicy.respectRetryAfter : null,
                          allowPreload: typeof p.requestPolicy.allowPreload === 'boolean' ? p.requestPolicy.allowPreload : null,
                          allowDownload: typeof p.requestPolicy.allowDownload === 'boolean' ? p.requestPolicy.allowDownload : null
                        };
                      }
                      var networkPolicy = null;
                      if (p.networkPolicy && typeof p.networkPolicy === 'object') {
                        networkPolicy = {
                          allowedHosts: Array.isArray(p.networkPolicy.allowedHosts) ? p.networkPolicy.allowedHosts.map(String) : [],
                          allowPrivateNetwork: typeof p.networkPolicy.allowPrivateNetwork === 'boolean' ? p.networkPolicy.allowPrivateNetwork : false
                        };
                      }
                      var requestHeaders = [];
                      if (Array.isArray(p.requestHeaders)) {
                        for (var r = 0; r < p.requestHeaders.length; r++) {
                          var rule = p.requestHeaders[r];
                          if (!rule || typeof rule !== 'object') continue;
                          var rHeaders = {};
                          if (rule.headers && typeof rule.headers === 'object') {
                            var hk = Object.keys(rule.headers);
                            for (var hi = 0; hi < hk.length; hi++) {
                              var hv = rule.headers[hk[hi]];
                              if (hv !== undefined && hv !== null) rHeaders[String(hk[hi])] = String(hv);
                            }
                          }
                          requestHeaders.push({
                            hosts: Array.isArray(rule.hosts) ? rule.hosts.map(String) : [],
                            kinds: Array.isArray(rule.kinds) ? rule.kinds.map(String) : [],
                            headers: rHeaders
                          });
                        }
                      }
                      var librarySections = [];
                      if (Array.isArray(p.librarySections)) {
                        for (var ls = 0; ls < p.librarySections.length; ls++) {
                          var sec = p.librarySections[ls];
                          if (!sec || typeof sec !== 'object') continue;
                          var rawSecTitle = typeof sec.title === 'string' ? sec.title : '';
                          var rawSecSub = typeof sec.subtitle === 'string' ? sec.subtitle : null;
                          librarySections.push({
                            id: typeof sec.id === 'string' ? sec.id : '',
                            title: rawSecTitle ? (tr(rawSecTitle) || rawSecTitle) : '',
                            subtitle: rawSecSub ? (tr(rawSecSub) || rawSecSub) : null,
                            icon: typeof sec.icon === 'string' ? sec.icon : null,
                            itemType: typeof sec.itemType === 'string' ? sec.itemType : null,
                            requiresAuth: typeof sec.requiresAuth === 'boolean' ? sec.requiresAuth : false,
                            showInFavorites: typeof sec.showInFavorites === 'boolean' ? sec.showInFavorites : false,
                            supportsPlayAll: typeof sec.supportsPlayAll === 'boolean' ? sec.supportsPlayAll : true
                          });
                        }
                      }
                      var hiddenLibraryCategories = Array.isArray(p.hiddenLibraryCategories)
                        ? p.hiddenLibraryCategories.map(String)
                        : [];
                      var rawCustomTabs = Array.isArray(p.customSearchTabs)
                        ? p.customSearchTabs
                        : (Array.isArray(p.customSearchTypes) ? p.customSearchTypes : []);
                      var customSearchTypes = [];
                      for (var ct = 0; ct < rawCustomTabs.length; ct++) {
                        var tab = rawCustomTabs[ct];
                        if (!tab || typeof tab !== 'object') continue;
                        var rawTabTitle = typeof tab.title === 'string' ? tab.title : '';
                        customSearchTypes.push({
                          id: typeof tab.id === 'string' ? tab.id : '',
                          title: rawTabTitle ? (tr(rawTabTitle) || rawTabTitle) : '',
                          itemType: typeof tab.itemType === 'string' ? tab.itemType : null
                        });
                      }
                      var minHostVersion = typeof p.minHostVersion === 'string' ? p.minHostVersion
                        : (typeof p.minAppVersion === 'string' ? p.minAppVersion : null);
                      var i18nLocales = globalThis.__getI18nLocales(p.i18n);
                      return {
                        format: 'MUSICFREE',
                        platform: typeof p.platform === 'string' ? p.platform : null,
                        author: typeof p.author === 'string' ? p.author : null,
                        version: typeof p.version === 'string' ? p.version : (typeof p.appVersion === 'string' ? p.appVersion : null),
                        description: typeof p.description === 'string' ? tr(p.description) : (typeof p.hint === 'string' ? tr(p.hint) : null),
                        srcUrl: typeof p.srcUrl === 'string' ? p.srcUrl : null,
                        cacheControl: typeof p.cacheControl === 'string' ? p.cacheControl : null,
                        audioByteCachePolicy: typeof p.audioByteCachePolicy === 'string' ? p.audioByteCachePolicy : null,
                        minHostVersion: minHostVersion,
                        supportedSearchType: Array.isArray(p.supportedSearchType) ? p.supportedSearchType.map(String) : [],
                        methods: methods,
                        userVariables: userVariables,
                        webAuth: webAuth,
                        qrAuth: qrAuth,
                        requestPolicy: requestPolicy,
                        networkPolicy: networkPolicy,
                        requestHeaders: requestHeaders,
                        librarySections: librarySections,
                        hiddenLibraryCategories: hiddenLibraryCategories,
                        customSearchTypes: customSearchTypes,
                        i18nLocales: i18nLocales
                      };
                    })
                    .then(function(res) {
                      __hostResolveResult(JSON.stringify(res), null);
                    }, function(err) {
                      __hostRejectResult(err && err.message ? String(err.message) : String(err), '', null);
                    });
                })();
            """.trimIndent()

            PluginEvalMode.CALL_MUSICFREE_METHOD -> {
                val methodPathJson = json.encodeToString(request.methodPath.orEmpty())
                val argsJsonLit = json.encodeToString(request.argsJson)
                """
                (function() {
                  var __methodPath = $methodPathJson;
                  var __args = JSON.parse($argsJsonLit);
                  Promise.resolve()
                    .then(async function() {
                      $loadExportedSnippet
                      var plugin = exported;
                      if (plugin && plugin.i18n && typeof plugin.i18n === 'object') {
                        globalThis.__setI18nCatalog(plugin.i18n);
                      }
                      var parts = __methodPath.split('.');
                      var owner = plugin;
                      var target = plugin;
                      for (var i = 0; i < parts.length; i++) {
                        owner = target;
                        target = target ? target[parts[i]] : undefined;
                      }
                      if (typeof target !== 'function') {
                        throw new Error('Plugin method not found: ' + __methodPath);
                      }
                      return await target.apply(owner, Array.isArray(__args) ? __args : []);
                    })
                    .then(function(res) {
                      __hostResolveResult(JSON.stringify(res === undefined ? null : res), globalThis.__drainStoragePatch());
                    }, function(err) {
                      var code = err && typeof err === 'object' && typeof err.code === 'string' && err.code.trim() ? err.code.trim() : '';
                      var msg = err && typeof err === 'object' && err.message ? String(err.message) : (code ? code : String(err));
                      __hostRejectResult(msg, code, globalThis.__drainStoragePatch());
                    });
                })();
                """.trimIndent()
            }

            PluginEvalMode.CALL_LX_REQUEST -> {
                val sourceKeyJson = json.encodeToString(request.lxSourceKey.orEmpty())
                val actionJson = json.encodeToString(request.lxAction ?: "musicUrl")
                val infoJsonLit = json.encodeToString(request.lxInfoJson ?: "{}")
                """
                (function() {
                  var __source = $sourceKeyJson;
                  var __action = $actionJson;
                  var __info = JSON.parse($infoJsonLit);
                  Promise.resolve()
                    .then(async function() {
                      $loadExportedSnippet
                      await Promise.resolve();
                      return await globalThis.__invokeLxRequest(__source, __action, __info);
                    })
                    .then(function(res) {
                      __hostResolveResult(JSON.stringify(res === undefined ? null : res), globalThis.__drainStoragePatch());
                    }, function(err) {
                      var code = err && typeof err === 'object' && typeof err.code === 'string' && err.code.trim() ? err.code.trim() : '';
                      var msg = err && typeof err === 'object' && err.message ? String(err.message) : (code ? code : String(err));
                      __hostRejectResult(msg, code, globalThis.__drainStoragePatch());
                    });
                })();
                """.trimIndent()
            }
        }
    }

    private companion object {
        const val WATCHDOG_POLL_MS: Long = 50L
        const val WORKER_OS_STACK_BYTES: Long = 2L * 1024L * 1024L
        const val DEFAULT_BYTECODE_CACHE_CAPACITY: Int = 8
        const val DEFAULT_MODULE_BYTECODE_CACHE_CAPACITY: Int = 64

        @Volatile
        private var cachedBootstrap: String? = null

        fun loadBootstrapScript(): String {
            cachedBootstrap?.let { return it }
            val stream = QuickJsScriptExecutor::class.java.classLoader
                ?.getResourceAsStream("plugin_runtime/sandbox_bootstrap.js")
                ?: error("Missing plugin_runtime/sandbox_bootstrap.js resource")
            val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            cachedBootstrap = text
            return text
        }

        fun sha256Hex(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
