package com.amplayer.navidrome.core.pluginruntime.sandbox

import com.amplayer.navidrome.core.pluginruntime.bridge.PluginCryptoBridge
import com.amplayer.navidrome.core.pluginruntime.diagnostics.PluginDiagnosticConsoleForwarder
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginTrafficContext
import com.amplayer.navidrome.core.source.pluginTrafficContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext

/**
 * In-process [PluginJsEngine] running the exact same [QuickJsScriptExecutor], [SandboxBundleCache],
 * and shims as [QuickJsSandboxService], designed for JVM unit tests and offline verification.
 */
class InProcessQuickJsEngine(
    private val httpProxy: PluginHttpProxy,
    cryptoBridge: PluginCryptoBridge = PluginCryptoBridge(),
    bundleCacheCapacity: Int = SandboxBundleCache.DEFAULT_MAX_ENTRIES,
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
    private val endpointContextProvider: SandboxEndpointContextProvider = SandboxEndpointContextProvider.NO_OP,
    private val endpointOutcomeReporter: SandboxEndpointOutcomeReporter = SandboxEndpointOutcomeReporter.NO_OP,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PluginJsEngine {

    private val executor = QuickJsScriptExecutor(
        cryptoBridge = cryptoBridge,
        ioDispatcher = ioDispatcher,
    )
    private val bundleCache = SandboxBundleCache(maxEntries = bundleCacheCapacity)
    private val activeJobsByPlugin = ConcurrentHashMap<String, MutableSet<Job>>()
    private val trafficContextByEvalId = ConcurrentHashMap<String, PluginTrafficContext>()

    private val httpBridge = object : SandboxHttpBridge {
        override suspend fun executeHttp(request: PluginHttpRequest): PluginHttpResponse {
            val ctx = request.evalId.takeIf { it.isNotEmpty() }?.let { trafficContextByEvalId[it] }
            return if (ctx != null) {
                withContext(ctx) { httpProxy.execute(request) }
            } else {
                httpProxy.execute(request)
            }
        }

        override fun cancelHttp(requestId: String) = httpProxy.cancelRequest(requestId)

        override fun getCookiesForUrl(pluginId: String, url: String): Map<String, String> =
            httpProxy.getCookiesForUrl(pluginId, url)

        override fun reportEndpointOutcome(
            pluginId: String,
            endpointId: String,
            ok: Boolean,
            latencyMs: Long,
            statusCode: Int,
            errorCode: String?,
        ) {
            endpointOutcomeReporter.reportOutcome(pluginId, endpointId, ok, latencyMs, statusCode, errorCode)
        }
    }

    override suspend fun evaluate(request: PluginJsEvalRequest): PluginJsEvalResult = withContext(ioDispatcher) {
        val hydrated = bundleCache.hydrateOrStore(request)
            ?: return@withContext PluginJsEvalResult(
                ok = false,
                errorMessage = "Sandbox bundle cache miss for plugin '${request.pluginId}'",
                errorCode = PluginJsEvalResult.ERROR_BUNDLE_CACHE_MISS,
            )

        val evalId = hydrated.evalId.ifBlank { UUID.randomUUID().toString() }
        val trafficCtx = coroutineContext.pluginTrafficContext()
        if (trafficCtx != null) {
            trafficContextByEvalId[evalId] = trafficCtx
        }
        val effectiveUa = hydrated.clientUserAgent?.takeIf { it.isNotBlank() }
            ?: httpProxy.resolveClientUserAgent(hydrated.pluginId)
        val effectiveAcceptLang = hydrated.clientAcceptLanguage?.takeIf { it.isNotBlank() }
            ?: httpProxy.resolveClientAcceptLanguage(hydrated.pluginId)
        val effectiveEndpoints = hydrated.endpointsJson?.takeIf { it.isNotBlank() }
            ?: endpointContextProvider.endpointsJsonFor(hydrated.pluginId)
        val effectiveNetwork = hydrated.networkStateJson?.takeIf { it.isNotBlank() }
            ?: endpointContextProvider.networkStateJson()
        val evalRequest = hydrated.copy(
            evalId = evalId,
            clientUserAgent = effectiveUa,
            clientAcceptLanguage = effectiveAcceptLang,
            endpointsJson = effectiveEndpoints,
            networkStateJson = effectiveNetwork,
            accountScopeKey = hydrated.accountScopeKey ?: trafficCtx?.accountScopeKey,
            endpointTag = hydrated.endpointTag ?: trafficCtx?.endpointTag,
            isAgentRequest = hydrated.isAgentRequest || (trafficCtx?.isAgentRequest == true),
            maxTotalWaitMs = hydrated.maxTotalWaitMs ?: trafficCtx?.maxTotalWaitMs,
        )
        val jobs = activeJobsByPlugin.computeIfAbsent(evalRequest.pluginId) {
            java.util.Collections.synchronizedSet(HashSet())
        }
        val currentJob = coroutineContext[Job]
        if (currentJob != null) jobs.add(currentJob)
        val cancelled = AtomicBoolean(false)
        try {
            val result = executor.execute(
                request = evalRequest,
                httpBridge = httpBridge,
                isCancelled = cancelled::get,
            )
            if (result.consoleLogs.isNotEmpty()) {
                val contextLabel = evalRequest.methodPath
                    ?: evalRequest.lxAction?.let { "lx:$it" }
                    ?: evalRequest.mode.name
                PluginDiagnosticConsoleForwarder.recordEvalConsoleLogs(
                    logger = diagnosticLogger,
                    pluginId = evalRequest.pluginId,
                    contextLabel = contextLabel,
                    consoleLogs = result.consoleLogs,
                )
            }
            result
        } catch (t: CancellationException) {
            cancelled.set(true)
            httpProxy.cancelEval(evalId)
            throw t
        } finally {
            trafficContextByEvalId.remove(evalId)
            if (currentJob != null) jobs.remove(currentJob)
        }
    }

    override fun cancelPluginTasks(pluginId: String) {
        httpProxy.cancelPlugin(pluginId)
        activeJobsByPlugin.remove(pluginId)?.let { jobs ->
            synchronized(jobs) {
                jobs.forEach { it.cancel() }
                jobs.clear()
            }
        }
    }

    override fun cancelAll() {
        httpProxy.cancelAll()
        for (key in activeJobsByPlugin.keys.toList()) {
            cancelPluginTasks(key)
        }
    }

    internal fun bytecodeCacheSnapshot(): BytecodeCacheStats = executor.bytecodeCacheSnapshot()

    internal fun clearBytecodeCache() = executor.clearBytecodeCache()

    internal fun bundleCacheSize(): Int = bundleCache.size()

    override fun close() {
        cancelAll()
        bundleCache.clear()
        executor.shutdown()
    }
}
