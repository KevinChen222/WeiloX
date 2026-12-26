package com.amplayer.navidrome.core.pluginruntime.sandbox

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.pluginruntime.bridge.PluginCheerioBridge
import com.amplayer.navidrome.core.pluginruntime.bridge.PluginCryptoBridge
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Host network bridge invoked by [QuickJsScriptExecutor] whenever sandboxed JS calls `axios`,
 * `fetch`, or `lx.request`.
 */
interface SandboxHttpBridge {
    suspend fun executeHttp(request: PluginHttpRequest): PluginHttpResponse
    fun cancelHttp(requestId: String)
    fun getCookiesForUrl(pluginId: String, url: String): Map<String, String> = emptyMap()
    fun reportEndpointOutcome(
        pluginId: String,
        endpointId: String,
        ok: Boolean,
        latencyMs: Long,
        statusCode: Int,
        errorCode: String?,
    ) {}
}

/**
 * Core QuickJS evaluation engine shared by [QuickJsSandboxService] (`:source_sandbox` isolated
 * process) and [InProcessQuickJsEngine] (JVM unit tests).
 *
 * Enforces `64 MiB` heap and `1 MiB` JS call-stack quotas on a reusable bounded 4-thread `2 MiB`
 * OS-stack worker pool, dual single-turn (`3s`) and total (`20s`) watchdogs, precompiled
 * bootstrap/runner bytecode via [QuickJsBytecodeCache], and fresh per-call [QuickJs] VM isolation.
 */
class QuickJsScriptExecutor(
    cryptoBridge: PluginCryptoBridge = PluginCryptoBridge(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    bytecodeCacheCapacity: Int = QuickJsBytecodeCache.DEFAULT_SCRIPT_BYTECODE_CACHE_CAPACITY,
    moduleBytecodeCacheCapacity: Int = QuickJsBytecodeCache.DEFAULT_MODULE_BYTECODE_CACHE_CAPACITY,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val bytecodeCache = QuickJsBytecodeCache(
        scriptBytecodeCacheCapacity = bytecodeCacheCapacity,
        moduleBytecodeCacheCapacity = moduleBytecodeCacheCapacity,
    )
    private val hostBindings = QuickJsHostBindings(json = json, cryptoBridge = cryptoBridge)
    private val poolLock = Any()
    private val workerThreadSeq = AtomicInteger(0)

    @Volatile
    private var workerPool: ThreadPoolExecutor = createWorkerPool()

    private val watchdogScheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "weilox-qjs-watchdog").apply { isDaemon = true }
        }

    internal fun bytecodeCacheSnapshot(): BytecodeCacheStats = bytecodeCache.snapshot()

    internal fun clearBytecodeCache() = bytecodeCache.clear()

    internal fun createdWorkerThreadCount(): Int = workerThreadSeq.get()

    internal fun maxWorkerThreads(): Int = MAX_WORKER_THREADS

    suspend fun execute(
        request: PluginJsEvalRequest,
        httpBridge: SandboxHttpBridge,
        isCancelled: () -> Boolean = { false },
        onWatchdogTimeout: (isSingleCall: Boolean, reason: String) -> Unit = { _, _ -> },
    ): PluginJsEvalResult {
        val limits = request.limits
        val completion = CompletableDeferred<PluginJsEvalResult>()
        val timedOut = AtomicBoolean(false)
        val finished = AtomicBoolean(false)
        val activeHostIo = AtomicInteger(0)
        val startedOnWorker = AtomicBoolean(false)
        val evalStartNanos = System.nanoTime()
        val jsTurnStartNanos = AtomicLong(evalStartNanos)
        val activeRequestIds = java.util.Collections.synchronizedSet(HashSet<String>())

        val watchdogFuture = watchdogScheduler.scheduleAtFixedRate(
            {
                if (finished.get()) return@scheduleAtFixedRate
                if (isCancelled() && finished.compareAndSet(false, true)) {
                    synchronized(activeRequestIds) {
                        activeRequestIds.forEach { reqId -> runSuspendCatching { httpBridge.cancelHttp(reqId) } }
                    }
                    completion.complete(
                        PluginJsEvalResult(
                            ok = false,
                            errorMessage = "Evaluation cancelled",
                            errorCode = PluginJsEvalResult.ERROR_EVAL_CANCELLED,
                        ),
                    )
                    return@scheduleAtFixedRate
                }
                // Read startedOnWorker before jsTurnStartNanos so the worker's reset happens-before this check.
                val workerStarted = startedOnWorker.get()
                val turnStartNanos = jsTurnStartNanos.get()
                val now = System.nanoTime()
                val totalElapsedMs = (now - evalStartNanos) / 1_000_000L
                val jsTurnElapsedMs = (now - turnStartNanos) / 1_000_000L
                val isTotalExpired = totalElapsedMs >= limits.totalTimeoutMs
                val isSingleExpired = workerStarted &&
                    activeHostIo.get() == 0 &&
                    jsTurnElapsedMs >= limits.singleCallTimeoutMs

                if ((isTotalExpired || isSingleExpired) && timedOut.compareAndSet(false, true)) {
                    finished.set(true)
                    val isSingle = !isTotalExpired
                    val reason = if (isSingle) {
                        "Plugin JS single-call watchdog exceeded (${limits.singleCallTimeoutMs}ms)"
                    } else {
                        "Plugin JS total execution watchdog exceeded (${limits.totalTimeoutMs}ms)"
                    }
                    synchronized(activeRequestIds) {
                        activeRequestIds.forEach { reqId -> runSuspendCatching { httpBridge.cancelHttp(reqId) } }
                    }
                    completion.completeExceptionally(
                        PluginWatchdogTimeoutException(reason, isSingleCallLimit = isSingle),
                    )
                    runSuspendCatching { onWatchdogTimeout(isSingle, reason) }
                }
            },
            WATCHDOG_POLL_MS,
            WATCHDOG_POLL_MS,
            TimeUnit.MILLISECONDS,
        )

        val multiFile = isMultiFilePackage(request)
        val (packageJsonModulesJson, jsModules) = splitPackageModules(request, multiFile)
        val envInitJson = json.encodeToString(
            SandboxEnvInitPayload.serializer(),
            SandboxEnvInitPayload(
                language = request.language.takeIf { it.isNotBlank() },
                packageLocalesJson = request.packageLocalesJson?.takeIf { it.isNotBlank() },
                userVariablesJson = request.userVariablesJson.takeIf { it.isNotBlank() },
                storageJson = request.storageJson.takeIf { it.isNotBlank() },
                lxScriptInfoJson = request.lxScriptInfoJson?.takeIf { it.isNotBlank() },
                lxFallbackRawScript = if (!request.lxScriptInfoJson.isNullOrBlank()) request.scriptCode else null,
                packageJsonModulesJson = packageJsonModulesJson,
                registerQueuePaths = jsModules.map { it.first },
                clientUserAgent = request.clientUserAgent?.takeIf { it.isNotBlank() },
                clientAcceptLanguage = request.clientAcceptLanguage?.takeIf { it.isNotBlank() },
                packageId = request.packageId,
                instanceId = request.instanceId?.takeIf { it.isNotBlank() },
                endpoints = parseEndpointsJson(request.endpointsJson),
                network = parseNetworkStateJson(request.networkStateJson),
            ),
        )
        val runnerConfigJson = json.encodeToString(
            SandboxRunnerConfigPayload.serializer(),
            SandboxRunnerConfigPayload(
                mode = request.mode.name,
                multiFile = multiFile,
                entryModulePath = request.entryModulePath,
                methodPath = request.methodPath,
                argsJson = request.argsJson,
                lxSourceKey = request.lxSourceKey,
                lxAction = request.lxAction,
                lxInfoJson = request.lxInfoJson,
            ),
        )

        val activePool = workerPool
        val workerJob = activePool.submit {
            // Start single-call watchdog accounting only after leaving the workerPool queue.
            jsTurnStartNanos.set(System.nanoTime())
            startedOnWorker.set(true)
            val cheerioBridge = PluginCheerioBridge()
            val httpBodyStore = ConcurrentHashMap<String, String>()
            var quickJs: QuickJs? = null
            try {
                val qjs = QuickJs.create(jobDispatcher = ioDispatcher)
                quickJs = qjs
                qjs.memoryLimit = limits.memoryLimitBytes
                qjs.maxStackSize = limits.maxStackSizeBytes

                val settlement = QuickJsEvalSettlement()
                hostBindings.bind(
                    qjs = qjs,
                    pluginId = request.pluginId,
                    evalId = request.evalId,
                    priority = request.priority,
                    accountScopeKey = request.accountScopeKey,
                    endpointTag = request.endpointTag,
                    isAgentRequest = request.isAgentRequest,
                    maxTotalWaitMs = request.maxTotalWaitMs,
                    envInitJson = envInitJson,
                    runnerConfigJson = runnerConfigJson,
                    httpBridge = httpBridge,
                    httpBodyStore = httpBodyStore,
                    cheerioBridge = cheerioBridge,
                    activeHostIo = activeHostIo,
                    jsTurnStartNanos = jsTurnStartNanos,
                    activeRequestIds = activeRequestIds,
                    isCancelled = isCancelled,
                    settlement = settlement,
                )

                val outcome = runBlocking {
                    jsTurnStartNanos.set(System.nanoTime())
                    val coreBytecode = bytecodeCache.getOrCompileCoreBytecode(qjs)
                    qjs.evaluate<Any?>(coreBytecode.bootstrap)
                    qjs.evaluate<Any?>(coreBytecode.runners)
                    qjs.evaluate<Any?>(coreBytecode.initEnvTrigger)

                    jsTurnStartNanos.set(System.nanoTime())
                    if (multiFile) {
                        for ((path, source) in jsModules) {
                            val modBytecode = bytecodeCache.getOrCompilePackageModuleBytecode(
                                qjs = qjs,
                                modulePath = path,
                                sourceCode = source,
                                packageCodeSha256 = request.codeSha256,
                            )
                            qjs.evaluate<Any?>(modBytecode)
                        }
                    } else {
                        val pluginBytecode = bytecodeCache.getOrCompilePluginBytecode(qjs, request)
                        qjs.evaluate<Any?>(pluginBytecode)
                    }

                    jsTurnStartNanos.set(System.nanoTime())
                    qjs.evaluate<Any?>(coreBytecode.executeRunnerTrigger)

                    buildSettledOutcome(request.mode, settlement)
                }

                if (finished.compareAndSet(false, true)) {
                    completion.complete(outcome)
                }
            } catch (ce: CancellationException) {
                if (finished.compareAndSet(false, true)) {
                    completion.cancel(ce)
                }
                throw ce
            } catch (t: Throwable) {
                if (finished.compareAndSet(false, true)) {
                    val fallbackLogs = drainLogsAfterCrash(quickJs, timedOut.get(), t)
                    completion.complete(
                        PluginJsEvalResult(
                            ok = false,
                            errorMessage = t.message ?: t::class.java.simpleName,
                            errorCode = classifyThrowableCode(t),
                            consoleLogs = fallbackLogs,
                        ),
                    )
                }
            } finally {
                httpBodyStore.clear()
                cheerioBridge.clear()
                if (!timedOut.get()) {
                    runSuspendCatching { quickJs?.close() }
                }
            }
        }

        return try {
            completion.await()
        } finally {
            finished.set(true)
            watchdogFuture.cancel(false)
            if (timedOut.get()) {
                retireWedgedPoolIfSame(activePool)
            } else {
                workerJob.cancel(false)
            }
        }
    }

    fun shutdown() {
        watchdogScheduler.shutdownNow()
        synchronized(poolLock) {
            workerPool.shutdownNow()
        }
    }

    private fun buildSettledOutcome(
        mode: PluginEvalMode,
        settlement: QuickJsEvalSettlement,
    ): PluginJsEvalResult {
        if (!settlement.settled.get()) {
            return PluginJsEvalResult(
                ok = false,
                errorMessage = "Plugin script completed without settling a result",
                errorCode = "UNSETTLED_PROMISE",
            )
        }
        val storagePatch = if (mode == PluginEvalMode.INSPECT_PLUGIN) {
            null
        } else {
            settlement.storagePatchJson.get()?.takeIf { it.isNotBlank() }
        }
        val logs = settlement.consoleLogs.get()
        val err = settlement.errorMessage.get()
        return if (err != null) {
            PluginJsEvalResult(
                ok = false,
                errorMessage = err,
                errorCode = settlement.errorCode.get() ?: "JS_ERROR",
                storagePatchJson = storagePatch,
                consoleLogs = logs,
                errorHttpStatus = settlement.errorHttpStatus.get(),
                errorRetryAfterMs = settlement.errorRetryAfterMs.get(),
                errorRetryAfterHeader = settlement.errorRetryAfterHeader.get(),
                errorUnknownRecovery = settlement.errorUnknownRecovery.get(),
            )
        } else {
            PluginJsEvalResult(
                ok = true,
                resultJson = settlement.resultJson.get() ?: "null",
                storagePatchJson = storagePatch,
                consoleLogs = logs,
            )
        }
    }

    private fun drainLogsAfterCrash(
        qjs: QuickJs?,
        wasTimedOut: Boolean,
        error: Throwable,
    ): List<String> {
        val logs = ArrayList<String>()
        if (qjs != null && !wasTimedOut) {
            val drainedRaw = runCatching {
                runBlocking {
                    qjs.evaluate<String?>("globalThis.__drainConsoleLogs ? globalThis.__drainConsoleLogs() : null;")
                }
            }.getOrNull()
            logs.addAll(hostBindings.parseConsoleLogsJson(drainedRaw))
        }
        val rawMsg = error.message.orEmpty()
        if (rawMsg.contains("\n")) {
            val compactStack = rawMsg.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.contains("sandbox_bootstrap.js") && !it.contains("sandbox_runners.js") }
                .take(8)
                .joinToString(" | ")
                .take(496)
            if (compactStack.isNotEmpty()) {
                logs.add("E: [stack] $compactStack")
            }
        }
        return logs
    }

    private fun parseEndpointsJson(raw: String?): List<SandboxEndpointInfo> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(SandboxEndpointInfo.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    private fun parseNetworkStateJson(raw: String?): SandboxNetworkInfo {
        if (raw.isNullOrBlank()) return SandboxNetworkInfo()
        return runCatching {
            json.decodeFromString(SandboxNetworkInfo.serializer(), raw)
        }.getOrDefault(SandboxNetworkInfo())
    }

    private fun classifyThrowableCode(t: Throwable): String = when {
        t is QuickJsException && t.message?.contains("out of memory", ignoreCase = true) == true ->
            "JS_OUT_OF_MEMORY"
        t is QuickJsException && t.message?.contains("stack", ignoreCase = true) == true ->
            "JS_STACK_OVERFLOW"
        t is QuickJsException -> "JS_EXCEPTION"
        else -> "SANDBOX_ERROR"
    }

    private fun isMultiFilePackage(request: PluginJsEvalRequest): Boolean =
        request.mode != PluginEvalMode.EVAL_RAW &&
            request.packageModules.isNotEmpty() &&
            !request.entryModulePath.isNullOrBlank()

    private fun splitPackageModules(
        request: PluginJsEvalRequest,
        multiFile: Boolean,
    ): Pair<String?, List<Pair<String, String>>> {
        if (!multiFile) return null to emptyList()
        val jsonModules = LinkedHashMap<String, String>()
        val jsModules = ArrayList<Pair<String, String>>()
        for (path in request.packageModules.keys.sorted()) {
            val content = request.packageModules.getValue(path)
            if (path.endsWith(".json", ignoreCase = true)) {
                jsonModules[path] = content.removePrefix("\uFEFF")
            } else if (path.endsWith(".js", ignoreCase = true) || path.endsWith(".cjs", ignoreCase = true)) {
                jsModules.add(path to content)
            }
        }
        val jsonMapStr = if (jsonModules.isEmpty()) null else json.encodeToString(jsonModules)
        return jsonMapStr to jsModules
    }

    private fun createWorkerPool(): ThreadPoolExecutor = ThreadPoolExecutor(
        MAX_WORKER_THREADS,
        MAX_WORKER_THREADS,
        WORKER_KEEP_ALIVE_SECONDS,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
    ) { runnable ->
        Thread(
            null,
            runnable,
            "weilox-qjs-worker-${workerThreadSeq.incrementAndGet()}",
            WORKER_OS_STACK_BYTES,
        ).apply { isDaemon = true }
    }.apply {
        allowCoreThreadTimeOut(true)
    }

    private fun retireWedgedPoolIfSame(wedgedPool: ThreadPoolExecutor) {
        synchronized(poolLock) {
            if (workerPool === wedgedPool) {
                workerPool = createWorkerPool()
                wedgedPool.shutdownNow()
            }
        }
    }

    private companion object {
        const val WATCHDOG_POLL_MS: Long = 50L
        const val WORKER_OS_STACK_BYTES: Long = 2L * 1024L * 1024L
        const val MAX_WORKER_THREADS: Int = 4
        const val WORKER_KEEP_ALIVE_SECONDS: Long = 30L
    }
}
