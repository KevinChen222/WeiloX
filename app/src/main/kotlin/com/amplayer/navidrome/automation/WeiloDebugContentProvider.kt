package com.amplayer.navidrome.automation

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.BadParcelableException
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import com.amplayer.navidrome.automation.streaming.AdbStreamingEntryPoint
import com.amplayer.navidrome.core.automation.capture.RecordingUploadRegistration
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorResponse
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.transport.AdbCallerGuard
import com.amplayer.navidrome.core.automation.transport.CallerValidationResult
import com.amplayer.navidrome.core.automation.transport.DebugDiagnosticsRouteHandler
import com.amplayer.navidrome.core.automation.transport.DebugProviderDispatcher
import com.amplayer.navidrome.core.automation.transport.DispatchResult
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import dagger.hilt.android.EntryPointAccessors
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString

class WeiloDebugContentProvider : ContentProvider() {

    private val ioScope: CoroutineScope by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    // Android invokes ContentProvider.onCreate() before Application.onCreate(), including in
    // android:isolatedProcess="true" sandbox processes; never touch Hilt or storage here.
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String {
        requireAuthorizedCaller()
        resolveStreamingRouterOrNull()?.getStreamingMimeType(uri)?.let { return it }
        val normalizedPath = DebugProviderDispatcher.normalizePath(uri.path)
        return when {
            normalizedPath.startsWith(DebugDiagnosticsRouteHandler.PATH_ARTIFACTS_PREFIX) ->
                DispatchResult.CONTENT_TYPE_ZIP
            normalizedPath.startsWith(DebugDiagnosticsRouteHandler.PATH_READY_PREFIX) ||
                normalizedPath.startsWith(DebugDiagnosticsRouteHandler.PATH_NEXT_SHOT_PREFIX) ||
                normalizedPath.startsWith(DebugDiagnosticsRouteHandler.PATH_DONE_PREFIX) ->
                DispatchResult.CONTENT_TYPE_TEXT_PLAIN
            else -> MIME_TYPE_JSON
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        requireAuthorizedCaller()
        throw UnsupportedOperationException("Query is not supported; use openFile or call")
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        requireAuthorizedCaller()
        throw UnsupportedOperationException("Insert is not supported; use call")
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        requireAuthorizedCaller()
        throw UnsupportedOperationException("Update is not supported; use call")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        requireAuthorizedCaller()
        throw UnsupportedOperationException("Delete is not supported; use call")
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        requireAuthorizedCaller()
        if (mode != MODE_READ_ONLY && mode != MODE_WRITE_ONLY) {
            throw UnsupportedOperationException(
                "Only read ('r') and write ('w') modes are supported, received '$mode'",
            )
        }
        val token = Binder.clearCallingIdentity()
        return try {
            val dispatcher = resolveEntryPoint().debugProviderDispatcher()
            val normalizedPath = DebugProviderDispatcher.normalizePath(uri.path)
            resolveStreamingRouterOrNull()?.openStreamingFile(uri, mode)?.let { return it }
            when (mode) {
                MODE_READ_ONLY -> if (dispatcher.isArtifactStreamPath(normalizedPath)) {
                    openAsyncArtifactZipReadPipe(
                        dispatcher = dispatcher,
                        normalizedPath = normalizedPath,
                    )
                } else {
                    val queryParams = WeiloDebugBundleMapper.extractQueryParams(uri)
                    openAsyncDispatchReadPipe(
                        dispatcher = dispatcher,
                        normalizedPath = normalizedPath,
                        queryParams = queryParams,
                    )
                }
                MODE_WRITE_ONLY -> {
                    val shotTarget = dispatcher.parseShotWritePath(normalizedPath)
                    val recordingId = if (shotTarget == null) dispatcher.parseRecordingWritePath(normalizedPath) else null
                    when {
                        shotTarget != null -> openAsyncShotWritePipe(dispatcher, shotTarget.requestId, shotTarget.node)
                        recordingId != null -> openAsyncRecordingWritePipe(dispatcher, recordingId)
                        else -> throw UnsupportedOperationException("Unsupported write URI path: $normalizedPath")
                    }
                }
                else -> throw UnsupportedOperationException("Unsupported openFile mode '$mode'")
            }
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        requireAuthorizedCaller()
        val token = Binder.clearCallingIdentity()
        return try {
            val dispatcher = resolveEntryPoint().debugProviderDispatcher()
            val safeExtras = WeiloDebugBundleMapper.toExtrasMap(extras)
            val timeoutMs = if (
                method.equals(DebugDiagnosticsRouteHandler.METHOD_START, ignoreCase = true) ||
                method.equals(METHOD_GOTO, ignoreCase = true) ||
                (method.equals(METHOD_ACT, ignoreCase = true) && !safeExtras["capture"].isNullOrBlank())
            ) {
                LONG_CALL_DISPATCH_TIMEOUT_MS
            } else {
                CALL_DISPATCH_TIMEOUT_MS
            }
            val result = runBlocking(Dispatchers.IO) {
                val outcome = runSuspendCatching {
                    withTimeoutOrNull(timeoutMs) {
                        dispatcher.dispatchCall(
                            method = method,
                            arg = arg,
                            extras = safeExtras,
                        )
                    }
                }
                outcome.fold(
                    onSuccess = { dispatched ->
                        dispatched ?: DispatchResult(
                            ok = false,
                            statusCode = HTTP_GATEWAY_TIMEOUT,
                            json = encodeProviderErrorJson(
                                errorCode = AutomationErrorCodes.EXECUTION_FAILED,
                                message = "Automation call timed out",
                                retryable = true,
                            ),
                            errorCode = AutomationErrorCodes.EXECUTION_FAILED,
                        )
                    },
                    onFailure = { err ->
                        DispatchResult(
                            ok = false,
                            statusCode = HTTP_INTERNAL_ERROR,
                            json = encodeProviderErrorJson(
                                errorCode = AutomationErrorCodes.EXECUTION_FAILED,
                                message = err.message ?: "Automation call dispatch failed",
                                retryable = false,
                            ),
                            errorCode = AutomationErrorCodes.EXECUTION_FAILED,
                        )
                    },
                )
            }
            WeiloDebugBundleMapper.toResultBundle(result)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun openAsyncArtifactZipReadPipe(
        dispatcher: DebugProviderDispatcher,
        normalizedPath: String,
    ): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]
        // Stream binary ZIP archive directly into the pipe with zero text/JSON framing so
        // `adb exec-out` writes a valid archive even for large multi-shot bundles.
        ioScope.launch {
            var streamClosed = false
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { output ->
                    streamClosed = true
                    runSuspendCatching {
                        withTimeoutOrNull(ARTIFACT_STREAM_TIMEOUT_MS) {
                            dispatcher.streamArtifactZip(normalizedPath, output)
                        }
                    }
                    output.flush()
                }
            } catch (_: IOException) {
                // Peer closed the read side (EPIPE) before ZIP streaming completed.
            } finally {
                if (!streamClosed) {
                    closeQuietly(writeEnd)
                }
            }
        }
        return readEnd
    }

    private fun openAsyncShotWritePipe(
        dispatcher: DebugProviderDispatcher,
        requestId: String,
        node: Int,
    ): ParcelFileDescriptor = openAsyncWritePipe(
        timeoutMs = SHOT_WRITE_TIMEOUT_MS,
        onStream = { input -> dispatcher.handleWriteShot(requestId, node, input) },
    )

    private fun openAsyncRecordingWritePipe(
        dispatcher: DebugProviderDispatcher,
        requestId: String,
    ): ParcelFileDescriptor {
        // Register ingestion barrier BEFORE returning the write FD so /v1/artifacts awaits upload completion.
        val accepted = when (val reg = dispatcher.registerRecordingUpload(requestId)) {
            is RecordingUploadRegistration.Accepted -> reg
            is RecordingUploadRegistration.Rejected -> if (reg.statusCode == HTTP_FORBIDDEN) {
                throw SecurityException("${reg.errorCode}: ${reg.message}")
            } else {
                throw IllegalStateException("${reg.errorCode}: ${reg.message}")
            }
        }
        return openAsyncWritePipe(
            timeoutMs = RECORDING_WRITE_TIMEOUT_MS,
            onStream = { input -> dispatcher.handleWriteRecording(requestId, input) },
            onFinished = { accepted.ingestionBarrier.complete(Unit) },
        )
    }

    private fun openAsyncWritePipe(
        timeoutMs: Long,
        onStream: suspend (java.io.InputStream) -> Unit,
        onFinished: () -> Unit = {},
    ): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]
        ioScope.launch {
            var streamClosed = false
            try {
                ParcelFileDescriptor.AutoCloseInputStream(readEnd).use { input ->
                    streamClosed = true
                    runSuspendCatching { withTimeoutOrNull(timeoutMs) { onStream(input) } }
                }
            } catch (_: IOException) {
            } finally {
                if (!streamClosed) closeQuietly(readEnd)
                onFinished()
            }
        }
        return writeEnd
    }

    private fun openAsyncDispatchReadPipe(
        dispatcher: DebugProviderDispatcher,
        normalizedPath: String,
        queryParams: Map<String, String>,
    ): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]
        // Stream response on a dedicated IO coroutine so large JSON payloads and result waits
        // never block a binder thread or deadlock on the kernel pipe buffer.
        ioScope.launch {
            var streamClosed = false
            try {
                val payloadJson = resolveReadPayloadJson(dispatcher, normalizedPath, queryParams)
                ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { output ->
                    streamClosed = true
                    output.write(payloadJson.toByteArray(Charsets.UTF_8))
                    output.flush()
                }
            } catch (_: IOException) {
                // Peer closed the read side before draining completed.
            } finally {
                if (!streamClosed) {
                    closeQuietly(writeEnd)
                }
            }
        }
        return readEnd
    }

    private suspend fun resolveReadPayloadJson(
        dispatcher: DebugProviderDispatcher,
        normalizedPath: String,
        queryParams: Map<String, String>,
    ): String {
        val timeoutMs = if (
            normalizedPath.startsWith(DebugDiagnosticsRouteHandler.PATH_NEXT_SHOT_PREFIX) ||
            normalizedPath.startsWith(DebugDiagnosticsRouteHandler.PATH_DONE_PREFIX)
        ) {
            NEXT_SHOT_READ_TIMEOUT_MS
        } else {
            READ_DISPATCH_TIMEOUT_MS
        }
        val outcome = runSuspendCatching {
            withTimeoutOrNull(timeoutMs) {
                dispatcher.dispatchReadUri(normalizedPath, queryParams)
            }
        }
        return outcome.fold(
            onSuccess = { dispatched ->
                dispatched?.json ?: encodeProviderErrorJson(
                    errorCode = AutomationErrorCodes.EXECUTION_FAILED,
                    message = "Automation read request timed out",
                    retryable = true,
                )
            },
            onFailure = { err ->
                encodeProviderErrorJson(
                    errorCode = AutomationErrorCodes.EXECUTION_FAILED,
                    message = err.message ?: "Automation read dispatch failed",
                    retryable = false,
                )
            },
        )
    }

    private fun requireAuthorizedCaller() {
        val validation = AdbCallerGuard.validateCaller(
            isIsolated = Process.isIsolated(),
            callingUid = Binder.getCallingUid(),
        )
        if (validation is CallerValidationResult.Denied) {
            throw SecurityException(validation.reason)
        }
    }

    private fun resolveStreamingRouterOrNull() = context?.applicationContext?.let {
        EntryPointAccessors.fromApplication(it, AdbStreamingEntryPoint::class.java).adbStreamingTransferRouter()
    }

    private fun resolveEntryPoint(): AdbAutomationEntryPoint {
        val appContext = checkNotNull(context?.applicationContext) {
            "WeiloDebugContentProvider context is unavailable"
        }
        return EntryPointAccessors.fromApplication(appContext, AdbAutomationEntryPoint::class.java)
    }

    private fun closeQuietly(pfd: ParcelFileDescriptor) {
        try {
            pfd.close()
        } catch (_: IOException) {
            // Peer already closed the pipe descriptor.
        }
    }

    private fun encodeProviderErrorJson(
        errorCode: String,
        message: String,
        retryable: Boolean,
    ): String = AutomationJson.encodeToString(
        AutomationErrorResponse(
            errorCode = errorCode,
            message = message,
            retryable = retryable,
        ),
    )

    companion object {
        const val MIME_TYPE_JSON: String = "application/json"
        const val MODE_READ_ONLY: String = "r"
        const val MODE_WRITE_ONLY: String = "w"
        private const val METHOD_GOTO: String = "goto"
        private const val METHOD_ACT: String = "act"
        private const val READ_DISPATCH_TIMEOUT_MS: Long = 15_000L
        private const val NEXT_SHOT_READ_TIMEOUT_MS: Long = 65_000L
        private const val ARTIFACT_STREAM_TIMEOUT_MS: Long = 60_000L
        private const val SHOT_WRITE_TIMEOUT_MS: Long = 30_000L
        private const val RECORDING_WRITE_TIMEOUT_MS: Long = 60_000L
        private const val CALL_DISPATCH_TIMEOUT_MS: Long = 15_000L
        private const val LONG_CALL_DISPATCH_TIMEOUT_MS: Long = 65_000L
        private const val HTTP_FORBIDDEN: Int = 403
        private const val HTTP_INTERNAL_ERROR: Int = 500
        private const val HTTP_GATEWAY_TIMEOUT: Int = 504
    }
}

object WeiloDebugBundleMapper {

    const val KEY_OK: String = "ok"
    const val KEY_STATUS_CODE: String = "statusCode"
    const val KEY_JSON: String = "json"
    const val KEY_ERROR_CODE: String = "errorCode"

    fun toExtrasMap(bundle: Bundle?): Map<String, String> {
        if (bundle == null) return emptyMap()
        val rawEntries = extractRawBundleEntries(bundle)
        return mapRawExtras(rawEntries)
    }

    fun mapRawExtras(rawEntries: Map<String, Any?>): Map<String, String> {
        if (rawEntries.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>(rawEntries.size)
        for ((rawKey, value) in rawEntries) {
            val key = rawKey.trim()
            if (key.isEmpty() || value == null) continue
            val mapped = when (value) {
                is String -> value
                is CharSequence -> value.toString()
                is Int,
                is Long,
                is Boolean,
                is Float,
                is Double,
                is Short,
                is Byte,
                is Char,
                -> value.toString()
                else -> null
            }
            if (mapped != null) {
                result[key] = mapped
            }
        }
        return result
    }

    fun extractQueryParams(uri: Uri): Map<String, String> {
        if (!uri.isHierarchical) return emptyMap()
        return extractQueryParams(uri.queryParameterNames) { name -> uri.getQueryParameter(name) }
    }

    internal fun extractQueryParams(
        parameterNames: Set<String>,
        valueLookup: (String) -> String?,
    ): Map<String, String> {
        if (parameterNames.isEmpty()) return emptyMap()
        val params = LinkedHashMap<String, String>(parameterNames.size)
        for (rawName in parameterNames) {
            val name = rawName.trim()
            if (name.isEmpty()) continue
            val value = valueLookup(rawName) ?: continue
            params[name] = value
        }
        return params
    }

    fun toResultEntries(result: DispatchResult): Map<String, Any> = buildMap {
        put(KEY_OK, result.ok)
        put(KEY_STATUS_CODE, result.statusCode)
        put(KEY_JSON, result.json)
        val errorCode = result.errorCode
        if (errorCode != null) {
            put(KEY_ERROR_CODE, errorCode)
        }
    }

    fun toResultBundle(result: DispatchResult): Bundle = Bundle().apply {
        putBoolean(KEY_OK, result.ok)
        putInt(KEY_STATUS_CODE, result.statusCode)
        putString(KEY_JSON, result.json)
        result.errorCode?.let { putString(KEY_ERROR_CODE, it) }
    }

    @Suppress("DEPRECATION")
    private fun extractRawBundleEntries(bundle: Bundle): Map<String, Any?> {
        val keys = try {
            bundle.keySet()
        } catch (_: BadParcelableException) {
            return emptyMap()
        }
        if (keys.isEmpty()) return emptyMap()
        val raw = LinkedHashMap<String, Any?>(keys.size)
        for (key in keys) {
            if (key.isNullOrBlank()) continue
            val value = try {
                bundle.get(key)
            } catch (_: BadParcelableException) {
                null
            }
            raw[key] = value
        }
        return raw
    }
}
