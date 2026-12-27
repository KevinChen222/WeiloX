package com.amplayer.navidrome.automation

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import com.amplayer.navidrome.automation.streaming.AdbStreamingEntryPoint
import com.amplayer.navidrome.core.automation.plugins.AdbPluginInstallCoordinator
import com.amplayer.navidrome.core.automation.plugins.AdbPluginInstallErrorCodes
import com.amplayer.navidrome.core.automation.plugins.PluginTransferRegistration
import com.amplayer.navidrome.core.automation.transport.AdbCallerGuard
import com.amplayer.navidrome.core.automation.transport.CallerValidationResult
import com.amplayer.navidrome.core.automation.transport.RequestIdValidationResult
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class WeiloPluginDevContentProvider : ContentProvider() {

    private val ioScope: CoroutineScope by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    // Android invokes ContentProvider.onCreate() before Application.onCreate(), including in
    // android:isolatedProcess="true" sandbox processes; never touch Hilt or storage here.
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String {
        requireAuthorizedCaller()
        if (PluginDevUriRoute.parse(uri.path) is PluginDevUriRoute.PluginExport) {
            val token = Binder.clearCallingIdentity()
            return try {
                resolveStreamingEntryPoint().adbStreamingTransferRouter()
                    .getStreamingMimeType(uri) ?: MIME_TYPE_JSON
            } finally {
                Binder.restoreCallingIdentity(token)
            }
        }
        return MIME_TYPE_JSON
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        requireAuthorizedCaller()
        throw UnsupportedOperationException("Query is not supported; use openFile")
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        requireAuthorizedCaller()
        throw UnsupportedOperationException("Insert is not supported; use openFile")
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        requireAuthorizedCaller()
        throw UnsupportedOperationException("Update is not supported; use openFile")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        requireAuthorizedCaller()
        throw UnsupportedOperationException("Delete is not supported; use openFile")
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        requireAuthorizedCaller()
        throw UnsupportedOperationException("Call is not supported; use openFile")
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        requireAuthorizedCaller()
        val route = PluginDevUriRoute.parse(uri.path)
            ?: throw IllegalArgumentException("Unsupported plugin dev URI path: ${uri.path}")
        if (route is PluginDevUriRoute.PluginExport) {
            val token = Binder.clearCallingIdentity()
            return try {
                resolveStreamingEntryPoint().adbStreamingTransferRouter()
                    .openPluginExportFile(uri = uri, mode = mode)
            } finally {
                Binder.restoreCallingIdentity(token)
            }
        }
        if (route !is PluginDevUriRoute.PendingList) {
            val idCheck = AdbCallerGuard.validateRequestId(route.requestId)
            if (idCheck is RequestIdValidationResult.Invalid) {
                throw IllegalArgumentException(idCheck.reason)
            }
        }

        val token = Binder.clearCallingIdentity()
        return try {
            val appContext = requireAppContext()
            val coordinator = EntryPointAccessors.fromApplication(
                appContext,
                AdbAutomationEntryPoint::class.java,
            ).adbPluginInstallCoordinator()
            when (route) {
                is PluginDevUriRoute.Upload -> {
                    if (mode != MODE_WRITE_ONLY) {
                        throw UnsupportedOperationException(
                            "Upload endpoint requires write mode ('w'), received '$mode'",
                        )
                    }
                    openUploadPipe(appContext, coordinator, route)
                }
                is PluginDevUriRoute.Result -> {
                    if (mode != MODE_READ_ONLY) {
                        throw UnsupportedOperationException(
                            "Result endpoint requires read mode ('r'), received '$mode'",
                        )
                    }
                    val timeoutMs = extractTimeoutMs(uri)
                    openAsyncResultReadPipe(
                        coordinator = coordinator,
                        requestId = route.requestId,
                        timeoutMs = timeoutMs,
                    )
                }
                is PluginDevUriRoute.PendingList -> {
                    if (mode != MODE_READ_ONLY) {
                        throw UnsupportedOperationException(
                            "Pending list endpoint requires read mode ('r'), received '$mode'",
                        )
                    }
                    AdbCallerGuard.openUtf8ReadPipe(
                        payload = coordinator.listPendingJson(),
                        ioDispatcher = Dispatchers.IO,
                        coroutineScope = ioScope,
                    )
                }
                is PluginDevUriRoute.PluginExport -> error("Unreachable: handled above")
            }
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun openUploadPipe(
        appContext: Context,
        coordinator: AdbPluginInstallCoordinator,
        route: PluginDevUriRoute.Upload,
    ): ParcelFileDescriptor {
        val registration = coordinator.registerIncomingTransfer(
            requestId = route.requestId,
            previewOnly = route.previewOnly,
        )
        val accepted = when (registration) {
            is PluginTransferRegistration.Accepted -> registration
            is PluginTransferRegistration.Rejected -> {
                val code = registration.result.errorCode ?: AdbPluginInstallErrorCodes.UPLOAD_FAILED
                val message = "$code: ${registration.result.hint ?: "transfer rejected"}"
                if (
                    code == AdbPluginInstallErrorCodes.SESSION_INACTIVE ||
                    code == AdbPluginInstallErrorCodes.SCOPE_DENIED
                ) {
                    throw SecurityException(message)
                }
                throw IllegalStateException(message)
            }
        }

        val pipe = try {
            ParcelFileDescriptor.createPipe()
        } catch (err: IOException) {
            coordinator.reportUploadFailure(
                requestId = route.requestId,
                errorCode = AdbPluginInstallErrorCodes.UPLOAD_FAILED,
                failedStage = AdbPluginInstallErrorCodes.STAGE_UPLOAD,
                hint = err.message ?: err.javaClass.simpleName,
            )
            throw err
        }
        val readEnd = pipe[0]
        val writeEnd = pipe[1]

        ioScope.launch {
            var tempFile: File? = null
            try {
                val ingestionOutcome = runSuspendCatching {
                    val stagingFile = File.createTempFile(TEMP_PREFIX, TEMP_SUFFIX, appContext.cacheDir)
                    tempFile = stagingFile
                    val exceededCap = streamPipeToBoundedFile(readEnd, stagingFile, HARD_UPLOAD_CAP_BYTES)
                    if (exceededCap) {
                        coordinator.reportUploadFailure(
                            requestId = route.requestId,
                            errorCode = AdbPluginInstallErrorCodes.PAYLOAD_TOO_LARGE,
                            failedStage = AdbPluginInstallErrorCodes.STAGE_UPLOAD,
                            hint = "Upload stream exceeded hard limit ($HARD_UPLOAD_CAP_BYTES bytes)",
                        )
                    } else {
                        val payloadBytes = stagingFile.readBytes()
                        coordinator.ingestUploadedBytes(
                            requestId = route.requestId,
                            bytes = payloadBytes,
                            previewOnly = route.previewOnly,
                        )
                    }
                }
                ingestionOutcome.onFailure { err ->
                    coordinator.reportUploadFailure(
                        requestId = route.requestId,
                        errorCode = AdbPluginInstallErrorCodes.UPLOAD_FAILED,
                        failedStage = AdbPluginInstallErrorCodes.STAGE_UPLOAD,
                        hint = err.message ?: err.javaClass.simpleName,
                    )
                }
            } finally {
                tempFile?.delete()
                closeQuietly(readEnd)
                accepted.uploadBarrier.complete(Unit)
            }
        }
        return writeEnd
    }

    private fun streamPipeToBoundedFile(
        readEnd: ParcelFileDescriptor,
        targetFile: File,
        maxBytes: Int,
    ): Boolean {
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        var total = 0L
        var exceeded = false
        ParcelFileDescriptor.AutoCloseInputStream(readEnd).use { input ->
            FileOutputStream(targetFile).use { output ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) {
                        exceeded = true
                        break
                    }
                    output.write(buffer, 0, read)
                }
                output.flush()
            }
        }
        return exceeded
    }

    private fun openAsyncResultReadPipe(
        coordinator: AdbPluginInstallCoordinator,
        requestId: String,
        timeoutMs: Long,
    ): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]
        ioScope.launch {
            var streamClosed = false
            try {
                val resultJson = coordinator.awaitResultJson(
                    requestId = requestId,
                    timeoutMs = timeoutMs,
                )
                ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { output ->
                    streamClosed = true
                    output.write(resultJson.toByteArray(Charsets.UTF_8))
                    output.flush()
                }
            } catch (_: IOException) {
                // Peer closed the read side before draining completed.
            } finally {
                if (!streamClosed) closeQuietly(writeEnd)
            }
        }
        return readEnd
    }

    private fun extractTimeoutMs(uri: Uri): Long {
        if (!uri.isHierarchical) return AdbPluginInstallCoordinator.DEFAULT_AWAIT_RESULT_TIMEOUT_MS
        return resolveWaitOrTimeoutMs(
            waitMsParam = uri.getQueryParameter(QUERY_WAIT_MS),
            timeoutMsParam = uri.getQueryParameter(QUERY_TIMEOUT_MS),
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

    private fun requireAppContext(): Context =
        checkNotNull(context?.applicationContext) {
            "WeiloPluginDevContentProvider context is unavailable"
        }

    private fun resolveStreamingEntryPoint(): AdbStreamingEntryPoint =
        EntryPointAccessors.fromApplication(
            requireAppContext(),
            AdbStreamingEntryPoint::class.java,
        )

    private fun closeQuietly(pfd: ParcelFileDescriptor) {
        try {
            pfd.close()
        } catch (_: IOException) {
            // Peer already closed the pipe descriptor.
        }
    }

    companion object {
        const val MIME_TYPE_JSON: String = "application/json"
        const val MODE_READ_ONLY: String = "r"
        const val MODE_WRITE_ONLY: String = "w"
        const val HARD_UPLOAD_CAP_BYTES: Int = AdbPluginInstallCoordinator.MAX_ZIP_BYTES + 65_536
        private const val STREAM_BUFFER_BYTES: Int = 16 * 1024
        private const val QUERY_WAIT_MS: String = "waitMs"
        private const val QUERY_TIMEOUT_MS: String = "timeoutMs"
        private const val TEMP_PREFIX: String = "adb_plugin_upload_"
        private const val TEMP_SUFFIX: String = ".bin"

        internal fun resolveWaitOrTimeoutMs(
            waitMsParam: String?,
            timeoutMsParam: String?,
        ): Long {
            val raw = waitMsParam?.trim()?.toLongOrNull()
                ?: timeoutMsParam?.trim()?.toLongOrNull()
                ?: return AdbPluginInstallCoordinator.DEFAULT_AWAIT_RESULT_TIMEOUT_MS
            return raw.coerceIn(
                AdbPluginInstallCoordinator.MIN_AWAIT_RESULT_TIMEOUT_MS,
                AdbPluginInstallCoordinator.MAX_AWAIT_RESULT_TIMEOUT_MS,
            )
        }
    }
}

internal sealed interface PluginDevUriRoute {
    val requestId: String
    val previewOnly: Boolean

    data class Upload(
        override val requestId: String,
        override val previewOnly: Boolean,
    ) : PluginDevUriRoute

    data class Result(
        override val requestId: String,
        override val previewOnly: Boolean,
    ) : PluginDevUriRoute

    data object PendingList : PluginDevUriRoute {
        override val requestId: String = ""
        override val previewOnly: Boolean = false
    }

    data object PluginExport : PluginDevUriRoute {
        override val requestId: String = ""
        override val previewOnly: Boolean = false
    }

    companion object {
        fun parse(rawPath: String?): PluginDevUriRoute? {
            val segments = rawPath
                ?.trim()
                ?.trim('/')
                ?.split('/')
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            if (segments.size < 3 || segments[0] != "v1") return null
            if (segments.size == 3 && segments[1] == "plugins" && segments[2] == "export") {
                return PluginExport
            }
            val normalized = if (
                segments.size >= 4 &&
                segments[1] == "plugins" &&
                (segments[2] == "install" || segments[2] == "preview")
            ) {
                segments.subList(2, segments.size)
            } else {
                segments.subList(1, segments.size)
            }
            if (normalized.size !in 2..3) return null
            val kind = normalized[0]
            if (kind == "install" && normalized.size == 2 && normalized[1] == "pending") {
                return PendingList
            }
            val previewOnly = when (kind) {
                "install" -> false
                "preview" -> true
                else -> return null
            }
            val requestId = normalized[1]
            return when (normalized.size) {
                2 -> Upload(requestId = requestId, previewOnly = previewOnly)
                3 -> if (normalized[2] == "result") {
                    Result(requestId = requestId, previewOnly = previewOnly)
                } else {
                    null
                }
                else -> null
            }
        }
    }
}
