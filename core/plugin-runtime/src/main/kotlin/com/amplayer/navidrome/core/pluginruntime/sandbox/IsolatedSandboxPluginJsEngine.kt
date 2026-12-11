package com.amplayer.navidrome.core.pluginruntime.sandbox

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.DeadObjectException
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Production Android [PluginJsEngine] communicating with [QuickJsSandboxService]
 * (`android:isolatedProcess="true"`, `:source_sandbox`) over AIDL + length-prefixed
 * `ParcelFileDescriptor` pipes.
 *
 * Automatically reconnects if `:source_sandbox` was killed by a watchdog timeout or low-memory
 * pressure, and enforces host-side cancellation + timeout supervision.
 */
class IsolatedSandboxPluginJsEngine internal constructor(
    private val httpProxy: PluginHttpProxy,
    private val bindServiceAction: (ServiceConnection) -> Boolean,
    private val unbindServiceAction: (ServiceConnection) -> Unit,
    private val bindTimeoutMs: Long = BIND_TIMEOUT_MS,
) : PluginJsEngine {

    constructor(
        context: Context,
        httpProxy: PluginHttpProxy,
    ) : this(
        httpProxy = httpProxy,
        bindServiceAction = { connection ->
            val intent = Intent(context, QuickJsSandboxService::class.java)
            context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        },
        unbindServiceAction = { connection ->
            try {
                context.unbindService(connection)
            } catch (_: Throwable) {
                // Service may already be unbound after process death.
            }
        },
        bindTimeoutMs = BIND_TIMEOUT_MS,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val bindMutex = Mutex()
    private val activeJobsByPlugin = ConcurrentHashMap<String, MutableSet<Job>>()

    @Volatile
    private var boundService: IQuickJsSandbox? = null

    @Volatile
    private var serviceConnection: ServiceConnection? = null

    @Volatile
    private var closed: Boolean = false

    override suspend fun evaluate(request: PluginJsEvalRequest): PluginJsEvalResult = coroutineScope {
        check(!closed) { "IsolatedSandboxPluginJsEngine has been closed" }
        val pluginJobs = activeJobsByPlugin.computeIfAbsent(request.pluginId) {
            java.util.Collections.synchronizedSet(HashSet())
        }
        val currentJob = coroutineContext[Job]
        if (currentJob != null) pluginJobs.add(currentJob)

        val activeHttpCount = AtomicInteger(0)
        val totalLimitMs = request.limits.totalTimeoutMs + HOST_WATCHDOG_GRACE_MS

        try {
            // Bind outside the JS watchdog timeout so startup/bind failures never get mislabeled
            // as JS watchdog timeouts.
            val sandbox = ensureBoundSandbox()
            withTimeout(totalLimitMs) {
                executeOverAidl(sandbox, request, activeHttpCount)
            }
        } catch (t: TimeoutCancellationException) {
            httpProxy.cancelPlugin(request.pluginId)
            unbindSandbox()
            throw PluginWatchdogTimeoutException(
                message = "Isolated sandbox host watchdog exceeded (${request.limits.totalTimeoutMs}ms)",
                isSingleCallLimit = activeHttpCount.get() == 0,
                cause = t,
            )
        } catch (t: CancellationException) {
            httpProxy.cancelPlugin(request.pluginId)
            throw t
        } finally {
            if (currentJob != null) pluginJobs.remove(currentJob)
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

    override fun close() {
        closed = true
        cancelAll()
        unbindSandbox()
    }

    private suspend fun executeOverAidl(
        sandbox: IQuickJsSandbox,
        request: PluginJsEvalRequest,
        activeHttpCount: AtomicInteger,
    ): PluginJsEvalResult = withContext(Dispatchers.IO) {
        val reqBytes = json.encodeToString(PluginJsEvalRequest.serializer(), request)
            .toByteArray(Charsets.UTF_8)
        val reqReadFd = PipePayloadCodec.createReadablePipe(reqBytes)
        val respPipe = ParcelFileDescriptor.createPipe()
        val respReadFd = respPipe[0]
        val respWriteFd = respPipe[1]

        val hostBridge = object : IPluginHostBridge.Stub() {
            override fun executeHttp(requestReadFd: ParcelFileDescriptor): ParcelFileDescriptor {
                activeHttpCount.incrementAndGet()
                return try {
                    val rawReq = PipePayloadCodec.readFramedBytes(requestReadFd)
                    val httpReq = json.decodeFromString(
                        PluginHttpRequest.serializer(),
                        rawReq.toString(Charsets.UTF_8),
                    ).copy(pluginId = request.pluginId)
                    val httpResp = runBlocking(Dispatchers.IO) {
                        httpProxy.execute(httpReq)
                    }
                    val respBytes = json.encodeToString(PluginHttpResponse.serializer(), httpResp)
                        .toByteArray(Charsets.UTF_8)
                    PipePayloadCodec.createReadablePipe(respBytes)
                } catch (t: Throwable) {
                    val errResp = PluginHttpResponse(
                        status = 0,
                        error = t.message ?: "Host HTTP execution error",
                    )
                    val respBytes = json.encodeToString(PluginHttpResponse.serializer(), errResp)
                        .toByteArray(Charsets.UTF_8)
                    PipePayloadCodec.createReadablePipe(respBytes)
                } finally {
                    activeHttpCount.decrementAndGet()
                }
            }

            override fun cancelHttp(requestId: String) {
                httpProxy.cancelRequest(requestId)
            }
        }

        // Read response concurrently so payloads > 64 KiB can never fill the Linux pipe buffer.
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
            val responseBytes = readerDeferred.await()
            json.decodeFromString(
                PluginJsEvalResult.serializer(),
                responseBytes.toString(Charsets.UTF_8),
            )
        } catch (dead: DeadObjectException) {
            readerDeferred.cancel()
            runCatching { respWriteFd.close() }
            runCatching { respReadFd.close() }
            unbindSandbox()
            throw PluginWatchdogTimeoutException(
                message = "Isolated sandbox process terminated during execution (watchdog or memory limit)",
                isSingleCallLimit = activeHttpCount.get() == 0,
                cause = dead,
            )
        } catch (t: Throwable) {
            readerDeferred.cancel()
            runCatching { respWriteFd.close() }
            runCatching { respReadFd.close() }
            if (t is CancellationException) throw t
            if (t is android.os.RemoteException) {
                unbindSandbox()
                throw PluginWatchdogTimeoutException(
                    message = "Isolated sandbox IPC failed: ${t.message}",
                    isSingleCallLimit = activeHttpCount.get() == 0,
                    cause = t,
                )
            }
            throw t
        } finally {
            runCatching { reqReadFd.close() }
            runCatching { respWriteFd.close() }
            runCatching { respReadFd.close() }
        }
    }

    private suspend fun ensureBoundSandbox(): IQuickJsSandbox = bindMutex.withLock {
        val current = boundService
        if (current != null && current.asBinder().isBinderAlive) {
            return@withLock current
        }
        unbindSandboxLocked()

        val connected = CompletableDeferred<IQuickJsSandbox>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val iface = IQuickJsSandbox.Stub.asInterface(service)
                if (iface != null) {
                    boundService = iface
                    if (connected.isActive) connected.complete(iface)
                } else if (connected.isActive) {
                    connected.completeExceptionally(
                        IllegalStateException("QuickJsSandboxService returned null binder"),
                    )
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                boundService = null
                if (connected.isActive) {
                    connected.completeExceptionally(
                        IllegalStateException("Isolated QuickJsSandboxService disconnected during bind"),
                    )
                }
            }

            override fun onBindingDied(name: ComponentName?) {
                boundService = null
                if (connected.isActive) {
                    connected.completeExceptionally(
                        IllegalStateException("Isolated QuickJsSandboxService binding died before connecting"),
                    )
                }
            }

            override fun onNullBinding(name: ComponentName?) {
                boundService = null
                if (connected.isActive) {
                    connected.completeExceptionally(
                        IllegalStateException("Isolated QuickJsSandboxService returned null binding"),
                    )
                }
            }
        }

        val ok = bindServiceAction(connection)
        if (!ok) {
            throw IllegalStateException("Failed to bind isolated QuickJsSandboxService")
        }
        serviceConnection = connection

        try {
            withTimeout(bindTimeoutMs) {
                connected.await()
            }
        } catch (timeout: TimeoutCancellationException) {
            unbindSandboxLocked()
            throw IllegalStateException(
                "Timed out binding isolated QuickJsSandboxService (${bindTimeoutMs}ms)",
                timeout,
            )
        } catch (t: Throwable) {
            unbindSandboxLocked()
            throw t
        }
    }

    private fun unbindSandbox() {
        val conn = serviceConnection
        boundService = null
        serviceConnection = null
        if (conn != null) {
            unbindServiceAction(conn)
        }
    }

    private fun unbindSandboxLocked() {
        unbindSandbox()
    }

    private companion object {
        const val BIND_TIMEOUT_MS: Long = 5_000L
        const val HOST_WATCHDOG_GRACE_MS: Long = 1_500L
    }
}
