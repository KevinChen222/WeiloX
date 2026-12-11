package com.amplayer.navidrome.core.pluginruntime.sandbox

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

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
    private val executor = QuickJsScriptExecutor()

    private val binder = object : IQuickJsSandbox.Stub() {
        override fun execute(
            requestReadFd: ParcelFileDescriptor,
            responseWriteFd: ParcelFileDescriptor,
            hostBridge: IPluginHostBridge,
        ) {
            val result: PluginJsEvalResult = try {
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
                                PluginHttpResponse(
                                    status = 0,
                                    error = t.message ?: "Host HTTP bridge error",
                                )
                            } finally {
                                runCatching { reqFd.close() }
                            }
                        }

                    override fun cancelHttp(requestId: String) {
                        runCatching { hostBridge.cancelHttp(requestId) }
                    }
                }

                runBlocking(Dispatchers.IO) {
                    executor.execute(
                        request = evalRequest,
                        httpBridge = bridgeAdapter,
                        onWatchdogTimeout = { _, _ ->
                            // Hard-kill the isolated sandbox process immediately to guarantee zero
                            // runaway CPU or lingering native QuickJS loop.
                            Process.killProcess(Process.myPid())
                        },
                    )
                }
            } catch (t: PluginWatchdogTimeoutException) {
                PluginJsEvalResult(
                    ok = false,
                    errorMessage = t.message,
                    errorCode = t.errorCode,
                )
            } catch (t: Throwable) {
                PluginJsEvalResult(
                    ok = false,
                    errorMessage = t.message ?: t::class.java.simpleName,
                    errorCode = "SANDBOX_IPC_ERROR",
                )
            }

            val responseBytes = json.encodeToString(PluginJsEvalResult.serializer(), result)
                .toByteArray(Charsets.UTF_8)
            runCatching {
                PipePayloadCodec.writeFramedBytes(responseWriteFd, responseBytes)
            }.onFailure {
                runCatching { responseWriteFd.close() }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }
}
