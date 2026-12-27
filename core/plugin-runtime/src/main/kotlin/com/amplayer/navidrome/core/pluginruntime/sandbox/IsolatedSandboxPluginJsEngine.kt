package com.amplayer.navidrome.core.pluginruntime.sandbox

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.DeadObjectException
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.pluginruntime.diagnostics.PluginDiagnosticConsoleForwarder
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginBundleDigest
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginSandboxKeepAlive
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.pluginTrafficContext
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

internal interface SandboxRpcTransport {
    fun isAlive(sandbox: IQuickJsSandbox): Boolean

    suspend fun execute(
        sandbox: IQuickJsSandbox,
        request: PluginJsEvalRequest,
        httpProxy: PluginHttpProxy,
        activeHttpCount: AtomicInteger,
        json: Json,
    ): PluginJsEvalResult

    suspend fun execute(
        sandbox: IQuickJsSandbox,
        request: PluginJsEvalRequest,
        httpProxy: PluginHttpProxy,
        activeHttpCount: AtomicInteger,
        json: Json,
        endpointOutcomeReporter: SandboxEndpointOutcomeReporter,
    ): PluginJsEvalResult = execute(sandbox, request, httpProxy, activeHttpCount, json)

    fun cancelEval(sandbox: IQuickJsSandbox, evalId: String)
}

internal object AidlPipeSandboxRpcTransport : SandboxRpcTransport {
    override fun isAlive(sandbox: IQuickJsSandbox): Boolean =
        runCatching { sandbox.asBinder()?.isBinderAlive == true }.getOrDefault(false)

    override fun cancelEval(sandbox: IQuickJsSandbox, evalId: String) {
        if (evalId.isNotBlank()) runCatching { sandbox.cancelEval(evalId) }
    }

    override suspend fun execute(
        sandbox: IQuickJsSandbox,
        request: PluginJsEvalRequest,
        httpProxy: PluginHttpProxy,
        activeHttpCount: AtomicInteger,
        json: Json,
    ): PluginJsEvalResult = execute(sandbox, request, httpProxy, activeHttpCount, json, SandboxEndpointOutcomeReporter.NO_OP)

    override suspend fun execute(
        sandbox: IQuickJsSandbox,
        request: PluginJsEvalRequest,
        httpProxy: PluginHttpProxy,
        activeHttpCount: AtomicInteger,
        json: Json,
        endpointOutcomeReporter: SandboxEndpointOutcomeReporter,
    ): PluginJsEvalResult = withContext(Dispatchers.IO) {
        val trafficCtx = coroutineContext.pluginTrafficContext()
        val reqBytes = json.encodeToString(PluginJsEvalRequest.serializer(), request).toByteArray(Charsets.UTF_8)
        val reqReadFd = PipePayloadCodec.createReadablePipe(reqBytes)
        val respPipe = ParcelFileDescriptor.createPipe()
        val respReadFd = respPipe[0]
        val respWriteFd = respPipe[1]
        val hostBridge = object : IPluginHostBridge.Stub() {
            override fun executeHttp(requestReadFd: ParcelFileDescriptor): ParcelFileDescriptor {
                activeHttpCount.incrementAndGet()
                return try {
                    val rawReq = PipePayloadCodec.readFramedBytes(requestReadFd)
                    val httpReq = json.decodeFromString(PluginHttpRequest.serializer(), rawReq.toString(Charsets.UTF_8)).copy(
                        pluginId = request.pluginId, evalId = request.evalId, priority = request.priority,
                        accountScopeKey = request.accountScopeKey ?: trafficCtx?.accountScopeKey,
                        endpointTag = request.endpointTag ?: trafficCtx?.endpointTag,
                        isAgentRequest = request.isAgentRequest || (trafficCtx?.isAgentRequest == true),
                        maxTotalWaitMs = request.maxTotalWaitMs ?: trafficCtx?.maxTotalWaitMs,
                    )
                    val runCtx = if (trafficCtx != null) Dispatchers.IO + trafficCtx else Dispatchers.IO
                    val httpResp = runBlocking(runCtx) { httpProxy.execute(httpReq) }
                    PipePayloadCodec.createReadablePipe(json.encodeToString(PluginHttpResponse.serializer(), httpResp).toByteArray(Charsets.UTF_8))
                } catch (t: Throwable) {
                    val errResp = (t as? PluginSourceException)?.toPluginHttpErrorResponse()
                        ?: PluginHttpResponse(status = 0, error = t.message ?: "Host HTTP execution error")
                    PipePayloadCodec.createReadablePipe(json.encodeToString(PluginHttpResponse.serializer(), errResp).toByteArray(Charsets.UTF_8))
                } finally {
                    activeHttpCount.decrementAndGet()
                }
            }

            override fun cancelHttp(requestId: String) {
                httpProxy.cancelRequest(requestId)
            }

            override fun getCookiesForUrl(url: String?): String {
                val target = url?.trim().orEmpty()
                if (target.isEmpty()) return "{}"
                val cookies = runCatching { httpProxy.getCookiesForUrl(request.pluginId, target) }.getOrDefault(emptyMap())
                return if (cookies.isEmpty()) "{}" else json.encodeToString(MapSerializer(String.serializer(), String.serializer()), cookies)
            }

            override fun reportEndpointOutcome(
                pluginId: String?,
                endpointId: String?,
                ok: Boolean,
                latencyMs: Long,
                statusCode: Int,
                errorCode: String?,
            ) {
                val epId = endpointId?.trim().orEmpty()
                if (epId.isNotEmpty()) {
                    endpointOutcomeReporter.reportOutcome(request.pluginId, epId, ok, latencyMs, statusCode, errorCode)
                }
            }
        }

        // Read response concurrently so payloads > 64 KiB never fill the Linux pipe buffer.
        val readerDeferred = async(Dispatchers.IO) {
            try {
                PipePayloadCodec.readFramedBytes(respReadFd)
            } catch (io: IOException) {
                if (!isActive) throw CancellationException("Sandbox response pipe cancelled", io)
                throw io
            }
        }

        try {
            sandbox.execute(reqReadFd, respWriteFd, hostBridge)
            runSuspendCatching { respWriteFd.close() }
            val responseBytes = readerDeferred.await()
            json.decodeFromString(PluginJsEvalResult.serializer(), responseBytes.toString(Charsets.UTF_8))
        } catch (t: Throwable) {
            readerDeferred.cancel()
            runSuspendCatching { respWriteFd.close() }
            runSuspendCatching { respReadFd.close() }
            throw t
        } finally {
            runSuspendCatching { reqReadFd.close() }
            runSuspendCatching { respWriteFd.close() }
            runSuspendCatching { respReadFd.close() }
        }
    }
}

/**
 * Production Android [PluginJsEngine] communicating with [QuickJsSandboxService]
 * (`android:isolatedProcess="true"`, `:source_sandbox`) over AIDL + length-prefixed
 * `ParcelFileDescriptor` pipes.
 *
 * Manages:
 * - Reference-counted binding lifecycle under [bindMutex] with automatic idle unbind after
 *   [idleUnbindTimeoutMs] (default `45s`) so Android reclaims `:source_sandbox` (`0 MB` idle RAM)
 *   and transparently re-binds on the next evaluation.
 * - Content-addressed `(pluginId, codeSha256)` code deduplication across IPC with automatic
 *   single-retry fallback on [PluginJsEvalResult.ERROR_BUNDLE_CACHE_MISS].
 * - Targeted per-evaluation cancellation (`cancelEval`) and automatic single-retry recovery for
 *   innocent concurrent calls interrupted by a peer's watchdog reset (`SANDBOX_PEER_RESET`).
 */
class IsolatedSandboxPluginJsEngine internal constructor(
    private val httpProxy: PluginHttpProxy,
    private val bindServiceAction: (ServiceConnection) -> Boolean,
    private val unbindServiceAction: (ServiceConnection) -> Unit,
    private val bindTimeoutMs: Long = BIND_TIMEOUT_MS,
    private val idleUnbindTimeoutMs: Long = DEFAULT_IDLE_UNBIND_TIMEOUT_MS,
    private val activePlaybackIdleUnbindTimeoutMs: Long = ACTIVE_PLAYBACK_IDLE_UNBIND_TIMEOUT_MS,
    private val rpcTransport: SandboxRpcTransport = AidlPipeSandboxRpcTransport,
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
    private val endpointContextProvider: SandboxEndpointContextProvider = SandboxEndpointContextProvider.NO_OP,
    private val endpointOutcomeReporter: SandboxEndpointOutcomeReporter = SandboxEndpointOutcomeReporter.NO_OP,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PluginJsEngine, PluginSandboxKeepAlive {

    constructor(
        context: Context,
        httpProxy: PluginHttpProxy,
        diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
        endpointContextProvider: SandboxEndpointContextProvider = SandboxEndpointContextProvider.NO_OP,
        endpointOutcomeReporter: SandboxEndpointOutcomeReporter = SandboxEndpointOutcomeReporter.NO_OP,
    ) : this(
        httpProxy = httpProxy,
        bindServiceAction = { conn -> context.bindService(Intent(context, QuickJsSandboxService::class.java), conn, Context.BIND_AUTO_CREATE) },
        unbindServiceAction = { conn -> try { context.unbindService(conn) } catch (_: IllegalArgumentException) {} },
        bindTimeoutMs = BIND_TIMEOUT_MS,
        idleUnbindTimeoutMs = DEFAULT_IDLE_UNBIND_TIMEOUT_MS,
        activePlaybackIdleUnbindTimeoutMs = ACTIVE_PLAYBACK_IDLE_UNBIND_TIMEOUT_MS,
        rpcTransport = AidlPipeSandboxRpcTransport,
        diagnosticLogger = diagnosticLogger,
        endpointContextProvider = endpointContextProvider,
        endpointOutcomeReporter = endpointOutcomeReporter,
    )

    internal fun reportEndpointOutcome(
        pluginId: String,
        endpointId: String,
        ok: Boolean,
        latencyMs: Long,
        statusCode: Int,
        errorCode: String?,
    ) = endpointOutcomeReporter.reportOutcome(pluginId, endpointId, ok, latencyMs, statusCode, errorCode)

    private class SandboxSession(val sandbox: IQuickJsSandbox, val connection: ServiceConnection, val generation: Long) {
        val knownCachedBundles: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val timedOutEvalIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val peerResetTriggered = AtomicBoolean(false)
    }

    private class ActiveEvalEntry(val evalId: String, val session: SandboxSession) {
        val cancelDispatched = AtomicBoolean(false)
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val engineScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val bindMutex = Mutex()
    private val stateLock = Any()
    private val generationSeq = AtomicLong(0L)
    private val activeJobsByPlugin = ConcurrentHashMap<String, MutableSet<Job>>()
    private val activeEvalsByPlugin = ConcurrentHashMap<String, MutableSet<ActiveEvalEntry>>()

    private fun dispatchEvalCancellation(entry: ActiveEvalEntry) {
        if (!entry.cancelDispatched.compareAndSet(false, true)) return
        httpProxy.cancelEval(entry.evalId)
        engineScope.launch {
            runSuspendCatching { rpcTransport.cancelEval(entry.session.sandbox, entry.evalId) }
        }
    }

    @Volatile
    private var currentSession: SandboxSession? = null

    private var activeEvalCount: Int = 0
    private var idleUnbindJob: Job? = null
    private var isPluginPlaybackActive: Boolean = false

    @Volatile private var closed: Boolean = false

    internal fun isBoundForTesting(): Boolean = synchronized(stateLock) { currentSession != null }

    internal fun activeEvalCountForTesting(): Int = synchronized(stateLock) { activeEvalCount }

    override fun setPluginPlaybackActive(active: Boolean) {
        val scheduleGen: Long?
        val timeoutMs: Long
        synchronized(stateLock) {
            if (isPluginPlaybackActive == active) return
            isPluginPlaybackActive = active
            if (closed || activeEvalCount > 0 || currentSession == null) return
            scheduleGen = currentSession?.generation
            timeoutMs = currentIdleUnbindTimeoutMsLocked()
        }
        if (scheduleGen != null) {
            rescheduleIdleUnbind(scheduleGen, timeoutMs)
        }
    }

    override suspend fun evaluate(request: PluginJsEvalRequest): PluginJsEvalResult = withContext(ioDispatcher) {
        check(!closed) { "IsolatedSandboxPluginJsEngine has been closed" }
        val pluginJobs = activeJobsByPlugin.computeIfAbsent(request.pluginId) {
            java.util.Collections.synchronizedSet(HashSet())
        }
        val currentJob = coroutineContext[Job]
        if (currentJob != null) pluginJobs.add(currentJob)

        val codeSha = request.codeSha256?.trim()?.takeIf { it.isNotEmpty() }
            ?: PluginBundleDigest.compute(
                scriptCode = request.scriptCode,
                entryModulePath = request.entryModulePath,
                packageModules = request.packageModules,
            )
        val bundleCacheKey = "${request.pluginId}:$codeSha"
        val hasInlinePackageLocales = request.packageModules.keys.any { path ->
            path.startsWith("locales/", ignoreCase = true) && path.endsWith(".json", ignoreCase = true)
        }
        val totalLimitMs = request.limits.totalTimeoutMs + HOST_WATCHDOG_GRACE_MS

        val evalLabel = request.methodPath ?: request.lxAction?.let { "lx:$it" } ?: request.mode.name
        var peerResetRetried = false
        try {
            while (true) {
                val session = acquireEvalSession(request.pluginId)
                var retryAfterPeerReset = false
                try {
                    var forceFullPayload = false
                    while (true) {
                        val evalId = UUID.randomUUID().toString()
                        val activeHttpCount = AtomicInteger(0)
                        val canOmitCode = !forceFullPayload &&
                            (bundleCacheKey in session.knownCachedBundles) &&
                            (request.scriptCode.isNotEmpty() || request.packageModules.isNotEmpty())
                        val effectiveUa = request.clientUserAgent?.takeIf { it.isNotBlank() }
                            ?: httpProxy.resolveClientUserAgent(request.pluginId)
                        val effectiveAcceptLang = request.clientAcceptLanguage?.takeIf { it.isNotBlank() }
                            ?: httpProxy.resolveClientAcceptLanguage(request.pluginId)
                        val effectiveEndpoints = request.endpointsJson?.takeIf { it.isNotBlank() }
                            ?: endpointContextProvider.endpointsJsonFor(request.pluginId)
                        val effectiveNetwork = request.networkStateJson?.takeIf { it.isNotBlank() }
                            ?: endpointContextProvider.networkStateJson()
                        val wireRequest = if (canOmitCode) {
                            request.copy(
                                evalId = evalId, codeSha256 = codeSha, omitCodePayload = true,
                                scriptCode = "", packageModules = emptyMap(), packageLocalesJson = null,
                                clientUserAgent = effectiveUa, clientAcceptLanguage = effectiveAcceptLang,
                                endpointsJson = effectiveEndpoints, networkStateJson = effectiveNetwork,
                            )
                        } else {
                            request.copy(
                                evalId = evalId, codeSha256 = codeSha, omitCodePayload = false,
                                packageLocalesJson = if (hasInlinePackageLocales) null else request.packageLocalesJson,
                                clientUserAgent = effectiveUa, clientAcceptLanguage = effectiveAcceptLang,
                                endpointsJson = effectiveEndpoints, networkStateJson = effectiveNetwork,
                            )
                        }

                        if (!isActive) throw CancellationException()
                        val activeEntry = ActiveEvalEntry(evalId = evalId, session = session)
                        val pluginEvals = activeEvalsByPlugin.computeIfAbsent(request.pluginId) {
                            ConcurrentHashMap.newKeySet()
                        }
                        pluginEvals.add(activeEntry)
                        val result: PluginJsEvalResult = try {
                            withTimeout(totalLimitMs) {
                                val evalCompleted = AtomicBoolean(false)
                                val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
                                    suspendCancellableCoroutine<Nothing> { cont ->
                                        cont.invokeOnCancellation {
                                            if (!evalCompleted.get()) dispatchEvalCancellation(activeEntry)
                                        }
                                    }
                                }
                                try {
                                    rpcTransport.execute(
                                        sandbox = session.sandbox, request = wireRequest, httpProxy = httpProxy,
                                        activeHttpCount = activeHttpCount, json = json, endpointOutcomeReporter = endpointOutcomeReporter,
                                    )
                                } finally {
                                    evalCompleted.set(true)
                                    cancelWatcher.cancel()
                                }
                            }
                        } catch (timeout: TimeoutCancellationException) {
                            session.timedOutEvalIds.add(evalId)
                            session.peerResetTriggered.set(true)
                            dispatchEvalCancellation(activeEntry)
                            diagnosticLogger.log(
                                PluginLogLevel.ERROR, PluginLogCategory.SANDBOX, request.pluginId, "sandbox_timeout",
                                "Host watchdog timeout on $evalLabel (${request.limits.totalTimeoutMs}ms)",
                                "singleCall=${activeHttpCount.get() == 0} gen=${session.generation}",
                            )
                            invalidateSession(session, reason = "host_watchdog_timeout")
                            throw PluginWatchdogTimeoutException(
                                message = "Isolated sandbox host watchdog exceeded (${request.limits.totalTimeoutMs}ms)",
                                isSingleCallLimit = activeHttpCount.get() == 0,
                                cause = timeout,
                            )
                        } catch (cancel: CancellationException) {
                            dispatchEvalCancellation(activeEntry)
                            throw cancel
                        } catch (dead: DeadObjectException) {
                            val causedByPeer = session.peerResetTriggered.get() || session.timedOutEvalIds.any { it != evalId }
                            diagnosticLogger.log(
                                PluginLogLevel.ERROR, PluginLogCategory.SANDBOX, request.pluginId, "sandbox_process_died",
                                "Isolated sandbox process terminated during $evalLabel",
                                "causedByPeer=$causedByPeer willRetry=${causedByPeer && !peerResetRetried} gen=${session.generation}",
                            )
                            invalidateSession(session, reason = "dead_object")
                            if (causedByPeer && !peerResetRetried) {
                                retryAfterPeerReset = true
                                break
                            }
                            throw PluginWatchdogTimeoutException(
                                message = "Isolated sandbox process terminated during execution (watchdog or memory limit)",
                                isSingleCallLimit = activeHttpCount.get() == 0,
                                cause = dead,
                            )
                        } catch (remote: RemoteException) {
                            val causedByPeer = session.peerResetTriggered.get() || session.timedOutEvalIds.any { it != evalId }
                            diagnosticLogger.log(
                                PluginLogLevel.ERROR, PluginLogCategory.SANDBOX, request.pluginId, "sandbox_remote_exception",
                                "Isolated sandbox IPC failed on $evalLabel: ${remote.message ?: remote.javaClass.simpleName}",
                                "causedByPeer=$causedByPeer willRetry=${causedByPeer && !peerResetRetried} gen=${session.generation}",
                            )
                            invalidateSession(session, reason = "remote_exception")
                            if (causedByPeer && !peerResetRetried) {
                                retryAfterPeerReset = true
                                break
                            }
                            throw PluginWatchdogTimeoutException(
                                message = "Isolated sandbox IPC failed: ${remote.message}",
                                isSingleCallLimit = activeHttpCount.get() == 0,
                                cause = remote,
                            )
                        } finally {
                            pluginEvals.remove(activeEntry)
                        }

                        if (result.consoleLogs.isNotEmpty() &&
                            result.errorCode != PluginJsEvalResult.ERROR_BUNDLE_CACHE_MISS
                        ) {
                            PluginDiagnosticConsoleForwarder.recordEvalConsoleLogs(
                                logger = diagnosticLogger,
                                pluginId = request.pluginId,
                                contextLabel = evalLabel,
                                consoleLogs = result.consoleLogs,
                            )
                        }

                        when (result.errorCode) {
                            PluginJsEvalResult.ERROR_BUNDLE_CACHE_MISS -> {
                                session.knownCachedBundles.remove(bundleCacheKey)
                                if (!forceFullPayload) {
                                    forceFullPayload = true
                                    continue
                                }
                                return@withContext result
                            }

                            PluginJsEvalResult.ERROR_WATCHDOG_SINGLE_CALL,
                            PluginJsEvalResult.ERROR_WATCHDOG_TOTAL,
                            -> {
                                session.timedOutEvalIds.add(evalId)
                                session.peerResetTriggered.set(true)
                                httpProxy.cancelEval(evalId)
                                diagnosticLogger.log(
                                    level = PluginLogLevel.ERROR,
                                    category = PluginLogCategory.SANDBOX,
                                    pluginId = request.pluginId,
                                    event = "sandbox_watchdog",
                                    message = result.errorMessage ?: "Isolated sandbox watchdog exceeded on $evalLabel",
                                    detail = "code=${result.errorCode} gen=${session.generation}",
                                )
                                invalidateSession(session, reason = "sandbox_watchdog")
                                throw PluginWatchdogTimeoutException(
                                    message = result.errorMessage ?: "Isolated sandbox watchdog exceeded",
                                    isSingleCallLimit = result.errorCode == PluginJsEvalResult.ERROR_WATCHDOG_SINGLE_CALL,
                                )
                            }

                            PluginJsEvalResult.ERROR_SANDBOX_PEER_RESET -> {
                                session.peerResetTriggered.set(true)
                                diagnosticLogger.log(
                                    level = PluginLogLevel.WARN,
                                    category = PluginLogCategory.SANDBOX,
                                    pluginId = request.pluginId,
                                    event = "sandbox_peer_reset",
                                    message = "Sandbox reset by peer watchdog during $evalLabel",
                                    detail = "willRetry=${!peerResetRetried} gen=${session.generation}",
                                )
                                invalidateSession(session, reason = "peer_reset")
                                if (!peerResetRetried) {
                                    retryAfterPeerReset = true
                                    break
                                }
                                throw PluginScriptException(
                                    message = result.errorMessage ?: "Isolated sandbox reset by peer",
                                    errorCode = PluginJsEvalResult.ERROR_SANDBOX_PEER_RESET,
                                )
                            }

                            else -> {
                                if (request.scriptCode.isNotEmpty() || request.packageModules.isNotEmpty()) {
                                    session.knownCachedBundles.add(bundleCacheKey)
                                }
                                return@withContext result
                            }
                        }
                    }
                } finally {
                    withContext(NonCancellable) {
                        releaseEvalSession()
                    }
                }

                if (retryAfterPeerReset && !peerResetRetried) {
                    peerResetRetried = true
                    continue
                }
                error("Unreachable evaluation loop exit")
            }
            @Suppress("UNREACHABLE_CODE")
            error("Unreachable evaluation exit")
        } finally {
            if (currentJob != null) pluginJobs.remove(currentJob)
        }
    }

    override fun cancelPluginTasks(pluginId: String) {
        httpProxy.cancelPlugin(pluginId)
        activeEvalsByPlugin[pluginId]?.toList()?.forEach(::dispatchEvalCancellation)
        activeJobsByPlugin.remove(pluginId)?.let { jobs ->
            synchronized(jobs) {
                jobs.forEach { it.cancel() }
                jobs.clear()
            }
        }
    }

    override fun cancelAll() {
        httpProxy.cancelAll()
        val pluginIds = HashSet<String>(activeJobsByPlugin.keys).apply { addAll(activeEvalsByPlugin.keys) }
        for (key in pluginIds) {
            cancelPluginTasks(key)
        }
    }

    override fun close() {
        closed = true
        cancelAll()
        val connToUnbind = synchronized(stateLock) {
            idleUnbindJob?.cancel()
            idleUnbindJob = null
            val existing = currentSession
            currentSession = null
            existing?.connection
        }
        if (connToUnbind != null) {
            unbindServiceAction(connToUnbind)
        }
        engineScope.cancel()
    }

    private suspend fun acquireEvalSession(requestingPluginId: String? = null): SandboxSession = bindMutex.withLock {
        check(!closed) { "IsolatedSandboxPluginJsEngine has been closed" }
        synchronized(stateLock) {
            idleUnbindJob?.cancel()
            idleUnbindJob = null
        }
        val session = ensureBoundSessionLocked(requestingPluginId)
        synchronized(stateLock) {
            activeEvalCount += 1
        }
        session
    }

    private suspend fun releaseEvalSession() = bindMutex.withLock {
        val (shouldUnbindImmediately, scheduleGen, timeoutMs) = synchronized(stateLock) {
            activeEvalCount = (activeEvalCount - 1).coerceAtLeast(0)
            val effectiveTimeoutMs = currentIdleUnbindTimeoutMsLocked()
            if (closed) {
                Triple(true, null, 0L)
            } else if (activeEvalCount == 0 && currentSession != null && effectiveTimeoutMs > 0L) {
                Triple(false, currentSession?.generation, effectiveTimeoutMs)
            } else {
                Triple(false, null, 0L)
            }
        }

        if (shouldUnbindImmediately) {
            unbindSandboxLocked(reason = "closed")
            return@withLock
        }

        if (scheduleGen != null) {
            rescheduleIdleUnbind(scheduleGen, timeoutMs)
        }
    }

    private fun currentIdleUnbindTimeoutMsLocked(): Long =
        if (isPluginPlaybackActive) activePlaybackIdleUnbindTimeoutMs else idleUnbindTimeoutMs

    private fun rescheduleIdleUnbind(scheduleGen: Long, timeoutMs: Long) {
        synchronized(stateLock) {
            idleUnbindJob?.cancel()
            idleUnbindJob = null
            if (closed || timeoutMs <= 0L || activeEvalCount > 0 || currentSession?.generation != scheduleGen) {
                return
            }
            idleUnbindJob = engineScope.launch {
                delay(timeoutMs)
                bindMutex.withLock {
                    val shouldUnbindIdle = synchronized(stateLock) {
                        !closed &&
                            activeEvalCount == 0 &&
                            currentSession?.generation == scheduleGen
                    }
                    if (shouldUnbindIdle) {
                        unbindSandboxLocked(reason = "idle_timeout_${timeoutMs}ms")
                    }
                }
            }
        }
    }

    private suspend fun invalidateSession(
        failedSession: SandboxSession,
        reason: String = "invalidated",
    ) = bindMutex.withLock {
        val matches = synchronized(stateLock) {
            currentSession?.generation == failedSession.generation
        }
        if (matches) {
            unbindSandboxLocked(reason = reason)
        }
    }

    private suspend fun ensureBoundSessionLocked(requestingPluginId: String? = null): SandboxSession {
        val existing = synchronized(stateLock) { currentSession }
        if (existing != null && rpcTransport.isAlive(existing.sandbox)) return existing
        unbindSandboxLocked(reason = if (existing != null) "binder_dead" else "rebind")

        val generation = generationSeq.incrementAndGet()
        val bindStartNanos = System.nanoTime()
        val connected = CompletableDeferred<IQuickJsSandbox>()
        lateinit var connection: ServiceConnection
        connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val iface = IQuickJsSandbox.Stub.asInterface(service)
                if (iface != null) {
                    if (connected.isActive) connected.complete(iface)
                } else if (connected.isActive) {
                    connected.completeExceptionally(
                        IllegalStateException("QuickJsSandboxService returned null binder"),
                    )
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                synchronized(stateLock) { if (currentSession?.generation == generation) currentSession = null }
                diagnosticLogger.log(
                    level = PluginLogLevel.WARN,
                    category = PluginLogCategory.SANDBOX,
                    pluginId = null,
                    event = "sandbox_disconnected",
                    message = "Isolated QuickJsSandboxService disconnected (gen=$generation)",
                )
                if (connected.isActive) {
                    connected.completeExceptionally(
                        IllegalStateException("Isolated QuickJsSandboxService disconnected during bind"),
                    )
                }
            }

            override fun onBindingDied(name: ComponentName?) {
                synchronized(stateLock) { if (currentSession?.generation == generation) currentSession = null }
                diagnosticLogger.log(
                    level = PluginLogLevel.ERROR,
                    category = PluginLogCategory.SANDBOX,
                    pluginId = null,
                    event = "sandbox_binding_died",
                    message = "Isolated QuickJsSandboxService binding died (gen=$generation)",
                )
                if (connected.isActive) {
                    connected.completeExceptionally(
                        IllegalStateException("Isolated QuickJsSandboxService binding died before connecting"),
                    )
                }
            }

            override fun onNullBinding(name: ComponentName?) {
                synchronized(stateLock) { if (currentSession?.generation == generation) currentSession = null }
                diagnosticLogger.log(
                    level = PluginLogLevel.ERROR,
                    category = PluginLogCategory.SANDBOX,
                    pluginId = null,
                    event = "sandbox_null_binding",
                    message = "Isolated QuickJsSandboxService returned null binding (gen=$generation)",
                )
                if (connected.isActive) {
                    connected.completeExceptionally(
                        IllegalStateException("Isolated QuickJsSandboxService returned null binding"),
                    )
                }
            }
        }

        if (!bindServiceAction(connection)) {
            diagnosticLogger.log(
                level = PluginLogLevel.ERROR,
                category = PluginLogCategory.SANDBOX,
                pluginId = requestingPluginId,
                event = "sandbox_bind_failed",
                message = "bindService returned false for QuickJsSandboxService (gen=$generation)",
            )
            throw IllegalStateException("Failed to bind isolated QuickJsSandboxService")
        }

        val boundIface = try {
            withTimeout(bindTimeoutMs) { connected.await() }
        } catch (timeout: TimeoutCancellationException) {
            unbindServiceAction(connection)
            diagnosticLogger.log(PluginLogLevel.ERROR, PluginLogCategory.SANDBOX, requestingPluginId, "sandbox_bind_timeout", "Timed out binding QuickJsSandboxService (${bindTimeoutMs}ms, gen=$generation)")
            throw IllegalStateException("Timed out binding isolated QuickJsSandboxService (${bindTimeoutMs}ms)", timeout)
        } catch (t: Throwable) {
            unbindServiceAction(connection)
            diagnosticLogger.log(
                level = PluginLogLevel.ERROR,
                category = PluginLogCategory.SANDBOX,
                pluginId = requestingPluginId,
                event = "sandbox_bind_failed",
                message = "Failed binding QuickJsSandboxService: ${t.message ?: t.javaClass.simpleName}",
            )
            throw t
        }

        val bindDurationMs = ((System.nanoTime() - bindStartNanos) / 1_000_000L).coerceAtLeast(0L)
        diagnosticLogger.log(PluginLogLevel.INFO, PluginLogCategory.SANDBOX, requestingPluginId, "sandbox_ready", "Isolated sandbox bound (gen=$generation, ${bindDurationMs}ms)")
        val newSession = SandboxSession(sandbox = boundIface, connection = connection, generation = generation)
        synchronized(stateLock) { currentSession = newSession }
        return newSession
    }

    private fun unbindSandboxLocked(reason: String = "unbind") {
        val existing = synchronized(stateLock) {
            idleUnbindJob?.cancel(); idleUnbindJob = null
            val prev = currentSession; currentSession = null; prev
        }
        if (existing != null) {
            diagnosticLogger.log(PluginLogLevel.DEBUG, PluginLogCategory.SANDBOX, null, "sandbox_unbind", "Unbound isolated sandbox (gen=${existing.generation}, reason=$reason)")
            unbindServiceAction(existing.connection)
        }
    }

    companion object {
        const val DEFAULT_IDLE_UNBIND_TIMEOUT_MS: Long = 45_000L
        const val ACTIVE_PLAYBACK_IDLE_UNBIND_TIMEOUT_MS: Long = 600_000L
        private const val BIND_TIMEOUT_MS: Long = 5_000L
        private const val HOST_WATCHDOG_GRACE_MS: Long = 1_500L
    }
}
