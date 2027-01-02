package com.amplayer.navidrome.core.pluginruntime.sandbox

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Isolated-process evaluation coordinator shared between [QuickJsSandboxService] and JVM unit
 * tests. Manages the 16-plugin content-addressed [SandboxBundleCache], per-evaluation
 * cancellation (`cancelEval`), and peer-reset notifications prior to watchdog process termination.
 */
internal class QuickJsSandboxCoordinator(
    private val executor: QuickJsScriptExecutor = QuickJsScriptExecutor(),
    bundleCacheCapacity: Int = SandboxBundleCache.DEFAULT_MAX_ENTRIES,
    private val killProcessAction: () -> Unit = { Process.killProcess(Process.myPid()) },
) {
    private class ActiveEvalSlot(
        val evalId: String,
        val respondOnce: (PluginJsEvalResult) -> Unit,
    ) {
        val cancelled = AtomicBoolean(false)

        @Volatile
        var job: Job? = null
    }

    internal val bundleCache = SandboxBundleCache(maxEntries = bundleCacheCapacity)
    private val activeEvals = ConcurrentHashMap<String, ActiveEvalSlot>()
    private val watchdogResetting = AtomicBoolean(false)
    private val watchdogDeliveryLock = Any()

    suspend fun executeRequest(
        rawRequest: PluginJsEvalRequest,
        httpBridge: SandboxHttpBridge,
        respondOnce: (PluginJsEvalResult) -> Unit,
    ) {
        val hydrated = bundleCache.hydrateOrStore(rawRequest)
        if (hydrated == null) {
            respondOnce(
                PluginJsEvalResult(
                    ok = false,
                    errorMessage = "Sandbox bundle cache miss for plugin '${rawRequest.pluginId}'",
                    errorCode = PluginJsEvalResult.ERROR_BUNDLE_CACHE_MISS,
                ),
            )
            return
        }

        val evalId = hydrated.evalId.ifBlank { UUID.randomUUID().toString() }
        val slot = ActiveEvalSlot(evalId = evalId, respondOnce = respondOnce)
        activeEvals[evalId] = slot

        try {
            coroutineScope {
                slot.job = coroutineContext[Job]
                if (slot.cancelled.get()) {
                    slot.respondOnce(
                        PluginJsEvalResult(
                            ok = false,
                            errorMessage = "Evaluation cancelled before execution",
                            errorCode = PluginJsEvalResult.ERROR_EVAL_CANCELLED,
                        ),
                    )
                    return@coroutineScope
                }

                val outcome = executor.execute(
                    request = hydrated,
                    httpBridge = httpBridge,
                    isCancelled = slot.cancelled::get,
                    onWatchdogTimeout = { isSingle, reason ->
                        val shouldKill = synchronized(watchdogDeliveryLock) {
                            if (slot.cancelled.get()) {
                                false
                            } else {
                                // Serialize watchdog frame delivery against concurrent host
                                // invalidateSession()->shutdown() so neither peer-reset nor culprit
                                // timeout frames can be clobbered with ERROR_EVAL_CANCELLED or
                                // interrupted by executor.shutdown().
                                watchdogResetting.set(true)
                                val peers = activeEvals.values.filter { it.evalId != evalId }
                                for (other in peers) {
                                    other.respondOnce(
                                        PluginJsEvalResult(
                                            ok = false,
                                            errorMessage = "Isolated sandbox reset due to peer watchdog timeout",
                                            errorCode = PluginJsEvalResult.ERROR_SANDBOX_PEER_RESET,
                                        ),
                                    )
                                    other.job?.cancel()
                                }
                                slot.respondOnce(
                                    PluginJsEvalResult(
                                        ok = false,
                                        errorMessage = reason,
                                        errorCode = if (isSingle) {
                                            PluginJsEvalResult.ERROR_WATCHDOG_SINGLE_CALL
                                        } else {
                                            PluginJsEvalResult.ERROR_WATCHDOG_TOTAL
                                        },
                                    ),
                                )
                                true
                            }
                        }
                        if (shouldKill) {
                            killProcessAction()
                        }
                    },
                )
                slot.respondOnce(outcome)
            }
        } catch (cancelled: CancellationException) {
            slot.respondOnce(
                PluginJsEvalResult(
                    ok = false,
                    errorMessage = cancelled.message ?: "Evaluation cancelled",
                    errorCode = PluginJsEvalResult.ERROR_EVAL_CANCELLED,
                ),
            )
        } catch (watchdog: PluginWatchdogTimeoutException) {
            slot.respondOnce(
                PluginJsEvalResult(
                    ok = false,
                    errorMessage = watchdog.message,
                    errorCode = watchdog.errorCode,
                ),
            )
        } catch (t: Throwable) {
            slot.respondOnce(
                PluginJsEvalResult(
                    ok = false,
                    errorMessage = t.message ?: t::class.java.simpleName,
                    errorCode = "SANDBOX_IPC_ERROR",
                ),
            )
        } finally {
            activeEvals.remove(evalId, slot)
        }
    }

    fun cancelEval(evalId: String) {
        if (evalId.isBlank()) return
        val slot = activeEvals[evalId] ?: return
        if (slot.cancelled.compareAndSet(false, true)) {
            slot.respondOnce(
                PluginJsEvalResult(
                    ok = false,
                    errorMessage = "Evaluation cancelled by host",
                    errorCode = PluginJsEvalResult.ERROR_EVAL_CANCELLED,
                ),
            )
            slot.job?.cancel()
        }
    }

    fun activeEvalCount(): Int = activeEvals.size

    fun shutdown() {
        synchronized(watchdogDeliveryLock) {
            if (!watchdogResetting.get()) {
                for (slot in activeEvals.values) {
                    slot.cancelled.set(true)
                    slot.job?.cancel()
                }
                activeEvals.clear()
            }
        }
        bundleCache.clear()
        executor.shutdown()
    }
}

/**
 * Isolated Android service (`android:isolatedProcess="true"`, `android:process=":source_sandbox"`)
 * hosting QuickJS execution.
 *
 * The kernel strips network and storage permissions from this process; all HTTP calls traverse
 * [IPluginHostBridge] back to the host process's isolated OkHttp proxy, and any runaway JS loop
 * exceeding watchdog quotas kills this process cleanly via [Process.killProcess].
 */
class QuickJsSandboxService : Service() {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val coordinator = QuickJsSandboxCoordinator()

    private val binder = object : IQuickJsSandbox.Stub() {
        override fun execute(
            requestReadFd: ParcelFileDescriptor,
            responseWriteFd: ParcelFileDescriptor,
            hostBridge: IPluginHostBridge,
        ) {
            val responseDelivered = AtomicBoolean(false)
            fun deliverOnce(result: PluginJsEvalResult) {
                if (!responseDelivered.compareAndSet(false, true)) return
                val responseBytes = json.encodeToString(PluginJsEvalResult.serializer(), result)
                    .toByteArray(Charsets.UTF_8)
                runCatching {
                    PipePayloadCodec.writeFramedBytes(responseWriteFd, responseBytes)
                }.onFailure {
                    runCatching { responseWriteFd.close() }
                }
            }

            try {
                val requestBytes = PipePayloadCodec.readFramedBytes(requestReadFd)
                val evalRequest = json.decodeFromString(
                    PluginJsEvalRequest.serializer(),
                    requestBytes.toString(Charsets.UTF_8),
                )

                val bridgeAdapter = object : SandboxHttpBridge {
                    override suspend fun executeHttp(request: PluginHttpRequest): PluginHttpResponse =
                        withContext(Dispatchers.IO) {
                            val reqBytes = json.encodeToString(PluginHttpRequest.serializer(), request)
                                .toByteArray(Charsets.UTF_8)
                            val reqFd = PipePayloadCodec.createReadablePipe(reqBytes)
                            try {
                                val respFd = hostBridge.executeHttp(reqFd)
                                    ?: return@withContext PluginHttpResponse(
                                        status = 0,
                                        error = "Host HTTP bridge returned null response stream",
                                    )
                                val respBytes = PipePayloadCodec.readFramedBytes(respFd)
                                json.decodeFromString(
                                    PluginHttpResponse.serializer(),
                                    respBytes.toString(Charsets.UTF_8),
                                )
                            } catch (t: Throwable) {
                                if (t is CancellationException) throw t
                                PluginHttpResponse(
                                    status = 0,
                                    error = t.message ?: "Host HTTP bridge error",
                                )
                            } finally {
                                runSuspendCatching { reqFd.close() }
                            }
                        }

                    override fun cancelHttp(requestId: String) {
                        runCatching { hostBridge.cancelHttp(requestId) }
                    }

                    override fun getCookiesForUrl(pluginId: String, url: String): Map<String, String> {
                        val raw = runCatching { hostBridge.getCookiesForUrl(url) }.getOrNull()
                            ?.takeIf { it.isNotBlank() } ?: return emptyMap()
                        return runCatching {
                            json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), raw)
                        }.getOrDefault(emptyMap())
                    }

                    override fun reportEndpointOutcome(
                        pluginId: String,
                        endpointId: String,
                        ok: Boolean,
                        latencyMs: Long,
                        statusCode: Int,
                        errorCode: String?,
                    ) {
                        runCatching {
                            hostBridge.reportEndpointOutcome(
                                pluginId,
                                endpointId,
                                ok,
                                latencyMs,
                                statusCode,
                                errorCode,
                            )
                        }
                    }
                }

                runBlocking(Dispatchers.IO) {
                    coordinator.executeRequest(
                        rawRequest = evalRequest,
                        httpBridge = bridgeAdapter,
                        respondOnce = ::deliverOnce,
                    )
                }
            } catch (t: Throwable) {
                deliverOnce(
                    PluginJsEvalResult(
                        ok = false,
                        errorMessage = t.message ?: t::class.java.simpleName,
                        errorCode = "SANDBOX_IPC_ERROR",
                    ),
                )
            }
        }

        override fun cancelEval(evalId: String?) {
            if (!evalId.isNullOrBlank()) {
                coordinator.cancelEval(evalId)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        coordinator.shutdown()
        super.onDestroy()
    }
}
