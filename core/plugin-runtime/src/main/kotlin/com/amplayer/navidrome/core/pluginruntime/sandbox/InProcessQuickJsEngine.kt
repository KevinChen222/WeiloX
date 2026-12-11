package com.amplayer.navidrome.core.pluginruntime.sandbox

import com.amplayer.navidrome.core.pluginruntime.bridge.PluginCryptoBridge
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope

/**
 * In-process [PluginJsEngine] running the exact same [QuickJsScriptExecutor] and shims as
 * [QuickJsSandboxService], designed for JVM unit tests and deterministic watchdog testing.
 */
class InProcessQuickJsEngine(
    private val httpProxy: PluginHttpProxy,
    cryptoBridge: PluginCryptoBridge = PluginCryptoBridge(),
) : PluginJsEngine {

    private val executor = QuickJsScriptExecutor(
        cryptoBridge = cryptoBridge,
        ioDispatcher = Dispatchers.IO,
    )
    private val activeJobsByPlugin = ConcurrentHashMap<String, MutableSet<Job>>()

    private val httpBridge = object : SandboxHttpBridge {
        override suspend fun executeHttp(request: PluginHttpRequest): PluginHttpResponse =
            httpProxy.execute(request)

        override fun cancelHttp(requestId: String) = httpProxy.cancelRequest(requestId)
    }

    override suspend fun evaluate(request: PluginJsEvalRequest): PluginJsEvalResult = coroutineScope {
        val jobs = activeJobsByPlugin.computeIfAbsent(request.pluginId) {
            java.util.Collections.synchronizedSet(HashSet())
        }
        val currentJob = coroutineContext[Job]
        if (currentJob != null) jobs.add(currentJob)
        try {
            executor.execute(
                request = request,
                httpBridge = httpBridge,
            )
        } catch (t: CancellationException) {
            httpProxy.cancelPlugin(request.pluginId)
            throw t
        } finally {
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

    override fun close() {
        cancelAll()
        executor.shutdown()
    }
}
