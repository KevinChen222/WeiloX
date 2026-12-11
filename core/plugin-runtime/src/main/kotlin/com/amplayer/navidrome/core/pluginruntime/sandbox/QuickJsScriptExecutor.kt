package com.amplayer.navidrome.core.pluginruntime.sandbox

import com.amplayer.navidrome.core.pluginruntime.bridge.PluginCheerioBridge
import com.amplayer.navidrome.core.pluginruntime.bridge.PluginCryptoBridge
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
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
 * Core QuickJS evaluation engine shared by [QuickJsSandboxService] (Android `:source_sandbox`
 * isolated process) and [InProcessQuickJsEngine] (JVM unit tests).
 *
 * Enforces:
 * - Hard heap limit (`32 MiB`) and JS call stack limit (`1 MiB`) on a `2 MiB` OS worker thread.
 * - Dual watchdog: single JS execution turn (`3s`) and total invocation wall-clock (`20s`).
 * - Complete clean-room MusicFree + LX Music v2.0+ shims (`sandbox_bootstrap.js`).
 */
class QuickJsScriptExecutor(
    private val cryptoBridge: PluginCryptoBridge = PluginCryptoBridge(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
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
                    settled = settled,
                )

                val evalOutcome = runBlocking {
                    jsTurnStartNanos.set(System.nanoTime())
                    qjs.evaluate<Any?>(loadBootstrapScript(), filename = "sandbox_bootstrap.js")

                    if (request.userVariablesJson.isNotBlank()) {
                        val escapedVars = json.encodeToString(request.userVariablesJson)
                        qjs.evaluate<Any?>(
                            "globalThis.__setUserVariables($escapedVars);",
                            filename = "vars.js",
                        )
                    }
                    if (!request.lxScriptInfoJson.isNullOrBlank()) {
                        val escapedInfo = json.encodeToString(request.lxScriptInfoJson)
                        qjs.evaluate<Any?>(
                            "globalThis.__configureLxScriptInfo($escapedInfo);",
                            filename = "lx_info.js",
                        )
                    }

                    val runnerScript = buildRunnerScript(request)
                    jsTurnStartNanos.set(System.nanoTime())
                    qjs.evaluate<Any?>(runnerScript, filename = "${request.pluginId}.runner.js")

                    if (settled.get()) {
                        val err = settledError.get()
                        if (err != null) {
                            PluginJsEvalResult(
                                ok = false,
                                errorMessage = err,
                                errorCode = settledErrorCode.get() ?: "JS_ERROR",
                            )
                        } else {
                            PluginJsEvalResult(ok = true, resultJson = settledResultJson.get() ?: "null")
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
            }
            Unit
        }

        qjs.function("__hostRejectResult") { args ->
            if (settled.compareAndSet(false, true)) {
                settledError.set(args.getOrNull(0)?.toString() ?: "Unknown JavaScript error")
                settledErrorCode.set(args.getOrNull(1)?.toString()?.trim()?.takeIf { it.isNotEmpty() })
            }
            Unit
        }
    }

    private fun buildRunnerScript(request: PluginJsEvalRequest): String {
        val encodedScript = json.encodeToString(request.scriptCode)
        return when (request.mode) {
            PluginEvalMode.EVAL_RAW -> """
                (function() {
                  var __code = $encodedScript;
                  Promise.resolve()
                    .then(function() {
                      var fn = new Function('require', 'env', 'process', 'Buffer', 'URL', 'URLSearchParams', 'lx', 'console', __code);
                      return fn(globalThis.require, globalThis.env, globalThis.process, globalThis.Buffer, globalThis.URL, globalThis.URLSearchParams, globalThis.lx, globalThis.console);
                    })
                    .then(function(res) {
                      __hostResolveResult(JSON.stringify(res === undefined ? null : res));
                    }, function(err) {
                      __hostRejectResult(err && err.stack ? String(err.message || err) + '\n' + String(err.stack) : String(err));
                    });
                })();
            """.trimIndent()

            PluginEvalMode.INSPECT_PLUGIN -> """
                (function() {
                  var __code = $encodedScript;
                  Promise.resolve()
                    .then(async function() {
                      var module = { exports: {} };
                      var exports = module.exports;
                      var fn = new Function('module', 'exports', 'require', 'env', 'process', 'Buffer', 'URL', 'URLSearchParams', 'lx', 'console', __code);
                      fn(module, exports, globalThis.require, globalThis.env, globalThis.process, globalThis.Buffer, globalThis.URL, globalThis.URLSearchParams, globalThis.lx, globalThis.console);
                      // Allow microtasks (e.g., async lx.send('inited', ...)) to flush.
                      await Promise.resolve();
                      var exported = module.exports && module.exports.default ? module.exports.default : module.exports;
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
                        'getAvailableQualities'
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
                          hint: typeof p.webAuth.hint === 'string' ? p.webAuth.hint : null
                        };
                      }
                      var qrAuth = null;
                      if (p.qrAuth && typeof p.qrAuth === 'object' && typeof p.qrAuth.createQr === 'function' && typeof p.qrAuth.pollQr === 'function') {
                        qrAuth = {
                          pollIntervalMs: typeof p.qrAuth.pollIntervalMs === 'number' ? p.qrAuth.pollIntervalMs : 2000,
                          hint: typeof p.qrAuth.hint === 'string' ? p.qrAuth.hint : null
                        };
                      }
                      var userVariables = [];
                      if (Array.isArray(p.userVariables)) {
                        for (var j = 0; j < p.userVariables.length; j++) {
                          var uv = p.userVariables[j];
                          if (uv && typeof uv.key === 'string' && uv.key.trim()) {
                            userVariables.push({
                              key: uv.key.trim(),
                              name: typeof uv.name === 'string' && uv.name.trim() ? uv.name.trim() : uv.key.trim(),
                              hint: typeof uv.hint === 'string' ? uv.hint : null,
                              secret: !!uv.secret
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
                      return {
                        format: 'MUSICFREE',
                        platform: typeof p.platform === 'string' ? p.platform : null,
                        author: typeof p.author === 'string' ? p.author : null,
                        version: typeof p.version === 'string' ? p.version : (typeof p.appVersion === 'string' ? p.appVersion : null),
                        description: typeof p.description === 'string' ? p.description : (typeof p.hint === 'string' ? p.hint : null),
                        srcUrl: typeof p.srcUrl === 'string' ? p.srcUrl : null,
                        cacheControl: typeof p.cacheControl === 'string' ? p.cacheControl : null,
                        audioByteCachePolicy: typeof p.audioByteCachePolicy === 'string' ? p.audioByteCachePolicy : null,
                        supportedSearchType: Array.isArray(p.supportedSearchType) ? p.supportedSearchType.map(String) : [],
                        methods: methods,
                        userVariables: userVariables,
                        webAuth: webAuth,
                        qrAuth: qrAuth,
                        requestPolicy: requestPolicy
                      };
                    })
                    .then(function(res) {
                      __hostResolveResult(JSON.stringify(res));
                    }, function(err) {
                      __hostRejectResult(err && err.message ? String(err.message) : String(err));
                    });
                })();
            """.trimIndent()

            PluginEvalMode.CALL_MUSICFREE_METHOD -> {
                val methodPathJson = json.encodeToString(request.methodPath.orEmpty())
                val argsJsonLit = json.encodeToString(request.argsJson)
                """
                (function() {
                  var __code = $encodedScript;
                  var __methodPath = $methodPathJson;
                  var __args = JSON.parse($argsJsonLit);
                  Promise.resolve()
                    .then(async function() {
                      var module = { exports: {} };
                      var exports = module.exports;
                      var fn = new Function('module', 'exports', 'require', 'env', 'process', 'Buffer', 'URL', 'URLSearchParams', 'lx', 'console', __code);
                      fn(module, exports, globalThis.require, globalThis.env, globalThis.process, globalThis.Buffer, globalThis.URL, globalThis.URLSearchParams, globalThis.lx, globalThis.console);
                      var plugin = module.exports && module.exports.default ? module.exports.default : module.exports;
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
                      __hostResolveResult(JSON.stringify(res === undefined ? null : res));
                    }, function(err) {
                      var code = err && typeof err === 'object' && typeof err.code === 'string' && err.code.trim() ? err.code.trim() : '';
                      var msg = err && typeof err === 'object' && err.message ? String(err.message) : (code ? code : String(err));
                      __hostRejectResult(msg, code);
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
                  var __code = $encodedScript;
                  var __source = $sourceKeyJson;
                  var __action = $actionJson;
                  var __info = JSON.parse($infoJsonLit);
                  Promise.resolve()
                    .then(async function() {
                      var module = { exports: {} };
                      var exports = module.exports;
                      var fn = new Function('module', 'exports', 'require', 'env', 'process', 'Buffer', 'URL', 'URLSearchParams', 'lx', 'console', __code);
                      fn(module, exports, globalThis.require, globalThis.env, globalThis.process, globalThis.Buffer, globalThis.URL, globalThis.URLSearchParams, globalThis.lx, globalThis.console);
                      await Promise.resolve();
                      return await globalThis.__invokeLxRequest(__source, __action, __info);
                    })
                    .then(function(res) {
                      __hostResolveResult(JSON.stringify(res === undefined ? null : res));
                    }, function(err) {
                      var code = err && typeof err === 'object' && typeof err.code === 'string' && err.code.trim() ? err.code.trim() : '';
                      var msg = err && typeof err === 'object' && err.message ? String(err.message) : (code ? code : String(err));
                      __hostRejectResult(msg, code);
                    });
                })();
                """.trimIndent()
            }
        }
    }

    private companion object {
        const val WATCHDOG_POLL_MS: Long = 50L
        const val WORKER_OS_STACK_BYTES: Long = 2L * 1024L * 1024L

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
    }
}
