package com.amplayer.navidrome.automation.streaming

import android.net.Uri
import android.os.ParcelFileDescriptor
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.automation.transport.AdbCallerGuard
import com.amplayer.navidrome.core.automation.transport.DebugProviderDispatcher
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Dedicated Hilt entry point for resolving [AdbStreamingTransferRouter] and
 * [AdbBackupImportAuthorizationGate] from `ContentProvider` classes without modifying
 * `AdbAutomationEntryPoint`.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface AdbStreamingEntryPoint {
    fun adbStreamingTransferRouter(): AdbStreamingTransferRouter
    fun adbBackupImportAuthorizationGate(): AdbBackupImportAuthorizationGate
}

/**
 * Optional pre-resolved session authentication context forwarded by a host `ContentProvider`.
 */
data class AdbStreamingSessionAuth(
    val sessionSnapshot: AdbSessionSnapshot? = null,
    val callerValidated: Boolean = true,
)

/**
 * Canonical streaming routes handled by [AdbStreamingTransferRouter].
 */
enum class StreamingTransferRoute(val path: String) {
    BACKUP_EXPORT(AdbStreamingTransferRouter.PATH_BACKUP_EXPORT),
    BACKUP_IMPORT(AdbStreamingTransferRouter.PATH_BACKUP_IMPORT),
    BACKUP_IMPORT_RESULT(AdbStreamingTransferRouter.PATH_BACKUP_IMPORT_RESULT),
    PLUGIN_EXPORT(AdbStreamingTransferRouter.PATH_PLUGINS_EXPORT),
}

/**
 * Unified, self-contained router facade for ADB streaming Backup v6 export/import and single
 * installed plugin package export across `WeiloDebugContentProvider` and
 * `WeiloPluginDevContentProvider`.
 */
@Singleton
class AdbStreamingTransferRouter internal constructor(
    private val backupExporter: AdbBackupStreamingExporter,
    private val backupImporter: AdbBackupStreamingImporter,
    private val pluginExporter: AdbPluginExportStreamer,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    @Inject
    constructor(
        backupExporter: AdbBackupStreamingExporter,
        backupImporter: AdbBackupStreamingImporter,
        pluginExporter: AdbPluginExportStreamer,
    ) : this(
        backupExporter = backupExporter,
        backupImporter = backupImporter,
        pluginExporter = pluginExporter,
        ioDispatcher = Dispatchers.IO,
        ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    )

    /**
     * Resolves a normalized URI path to a streaming route, or returns `null` when the URI belongs
     * to another ContentProvider handler.
     */
    fun matchRoute(rawPath: String?): StreamingTransferRoute? {
        val normalized = DebugProviderDispatcher.normalizePath(rawPath)
        return when (normalized) {
            PATH_BACKUP_EXPORT -> StreamingTransferRoute.BACKUP_EXPORT
            PATH_BACKUP_IMPORT -> StreamingTransferRoute.BACKUP_IMPORT
            PATH_BACKUP_IMPORT_RESULT -> StreamingTransferRoute.BACKUP_IMPORT_RESULT
            PATH_PLUGINS_EXPORT -> StreamingTransferRoute.PLUGIN_EXPORT
            else -> null
        }
    }

    /**
     * Returns the MIME type for streaming endpoints, or `null` when [uri] is not a streaming route.
     */
    fun getStreamingMimeType(uri: Uri): String? = when (matchRoute(uri.path)) {
        StreamingTransferRoute.BACKUP_EXPORT,
        StreamingTransferRoute.BACKUP_IMPORT,
        StreamingTransferRoute.BACKUP_IMPORT_RESULT,
        -> AdbBackupStreamingExporter.MIME_TYPE_BACKUP_JSON
        StreamingTransferRoute.PLUGIN_EXPORT ->
            pluginExporter.resolveMimeType(extractQueryParams(uri)[AdbPluginExportStreamer.QUERY_PACKAGE_ID])
        null -> null
    }

    /**
     * Single entry point for `WeiloDebugContentProvider.openFile(...)`.
     *
     * Returns a streaming [ParcelFileDescriptor] when [uri] matches a backup/plugin streaming
     * route, or `null` when [uri] should fall through to existing automation endpoints.
     * Enforces caller validation, session scopes, confirmation gates, and input validation
     * synchronously before opening any pipe.
     */
    fun openStreamingFile(
        uri: Uri,
        mode: String,
        sessionAuth: AdbStreamingSessionAuth? = null,
    ): ParcelFileDescriptor? {
        val route = matchRoute(uri.path) ?: return null
        if (sessionAuth != null && !sessionAuth.callerValidated) {
            throw SecurityException("caller_denied: Caller validation failed")
        }
        val queryParams = extractQueryParams(uri)
        val sessionOverride = sessionAuth?.sessionSnapshot
        return when (route) {
            StreamingTransferRoute.BACKUP_EXPORT -> {
                requireMode(mode, MODE_READ_ONLY, route.path)
                openBackupExportPipe(queryParams, sessionOverride)
            }
            StreamingTransferRoute.BACKUP_IMPORT -> {
                requireMode(mode, MODE_WRITE_ONLY, route.path)
                openBackupImportPipe(queryParams, sessionOverride)
            }
            StreamingTransferRoute.BACKUP_IMPORT_RESULT -> {
                requireMode(mode, MODE_READ_ONLY, route.path)
                openBackupImportResultPipe(queryParams, sessionOverride)
            }
            StreamingTransferRoute.PLUGIN_EXPORT -> {
                requireMode(mode, MODE_READ_ONLY, route.path)
                openPluginExportPipe(queryParams, sessionOverride)
            }
        }
    }

    /**
     * Dedicated entry point for `WeiloPluginDevContentProvider` serving `/v1/plugins/export`.
     */
    fun openPluginExportFile(
        uri: Uri,
        mode: String,
        sessionAuth: AdbStreamingSessionAuth? = null,
    ): ParcelFileDescriptor {
        if (matchRoute(uri.path) != StreamingTransferRoute.PLUGIN_EXPORT) {
            throw IllegalArgumentException("Unsupported plugin export URI path: ${uri.path}")
        }
        return requireNotNull(openStreamingFile(uri, mode, sessionAuth))
    }

    private fun openBackupExportPipe(
        queryParams: Map<String, String>,
        sessionOverride: AdbSessionSnapshot?,
    ): ParcelFileDescriptor {
        val options = backupExporter.validateExportRequest(queryParams, sessionOverride)
        val encodedBytes = runBlocking(ioDispatcher) {
            withTimeoutOrNull(BACKUP_EXPORT_TIMEOUT_MS) {
                backupExporter.exportValidatedOptions(options).toByteArray(Charsets.UTF_8)
            }
        } ?: throw IOException("backup_export_timeout: Streaming backup export timed out")

        return openAsyncByteReadPipe(encodedBytes)
    }

    private fun openPluginExportPipe(
        queryParams: Map<String, String>,
        sessionOverride: AdbSessionSnapshot?,
    ): ParcelFileDescriptor {
        val packageId = pluginExporter.validateExportRequest(
            rawPackageId = queryParams[AdbPluginExportStreamer.QUERY_PACKAGE_ID],
            sessionOverride = sessionOverride,
        )
        // Resolve and verify the installed package synchronously before returning a read FD so
        // unknown packageId fails cleanly with FileNotFoundException instead of empty stdout.
        val artifact = runBlocking(ioDispatcher) {
            withTimeoutOrNull(PLUGIN_EXPORT_TIMEOUT_MS) {
                pluginExporter.resolveValidatedArtifact(packageId)
            }
        } ?: throw IOException("plugin_export_timeout: Plugin export timed out")

        return openAsyncByteReadPipe(artifact.bytes)
    }

    private fun openBackupImportPipe(
        queryParams: Map<String, String>,
        sessionOverride: AdbSessionSnapshot?,
    ): ParcelFileDescriptor {
        val ticket = backupImporter.prepareImport(queryParams, sessionOverride)
        val pipe = ParcelFileDescriptor.createPipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]
        ioScope.launch(ioDispatcher) {
            var streamClosed = false
            try {
                ParcelFileDescriptor.AutoCloseInputStream(readEnd).use { input ->
                    streamClosed = true
                    runSuspendCatching {
                        withTimeoutOrNull(BACKUP_IMPORT_TIMEOUT_MS) {
                            backupImporter.ingestAndRestore(ticket, input)
                        }
                    }
                }
            } catch (_: IOException) {
                // Caller closed write side prematurely.
            } finally {
                if (!streamClosed) {
                    closeQuietly(readEnd)
                }
                ticket.completionBarrier.complete(Unit)
            }
        }
        return writeEnd
    }

    private fun openBackupImportResultPipe(
        queryParams: Map<String, String>,
        sessionOverride: AdbSessionSnapshot?,
    ): ParcelFileDescriptor {
        val requestId = queryParams[AdbBackupStreamingImporter.QUERY_REQUEST_ID]
        val timeoutMs = queryParams[AdbBackupStreamingImporter.QUERY_TIMEOUT_MS]
            ?.trim()
            ?.toLongOrNull()
            ?: AdbBackupStreamingImporter.DEFAULT_AWAIT_RESULT_TIMEOUT_MS
        val resultJson = runBlocking(ioDispatcher) {
            backupImporter.awaitResultJson(
                rawRequestId = requestId,
                timeoutMs = timeoutMs,
                sessionOverride = sessionOverride,
            )
        }
        return AdbCallerGuard.openUtf8ReadPipe(
            payload = resultJson,
            ioDispatcher = ioDispatcher,
            coroutineScope = ioScope,
        )
    }

    private fun openAsyncByteReadPipe(bytes: ByteArray): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]
        ioScope.launch(ioDispatcher) {
            var streamClosed = false
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { output ->
                    streamClosed = true
                    var offset = 0
                    while (offset < bytes.size) {
                        val chunk = minOf(PIPE_CHUNK_BYTES, bytes.size - offset)
                        output.write(bytes, offset, chunk)
                        offset += chunk
                    }
                    output.flush()
                }
            } catch (_: IOException) {
                // Peer closed read side (EPIPE) before transfer completed.
            } finally {
                if (!streamClosed) {
                    closeQuietly(writeEnd)
                }
            }
        }
        return readEnd
    }

    private fun requireMode(actualMode: String, expectedMode: String, routePath: String) {
        if (actualMode != expectedMode) {
            throw UnsupportedOperationException(
                "Endpoint '$routePath' requires mode '$expectedMode', received '$actualMode'",
            )
        }
    }

    private fun extractQueryParams(uri: Uri): Map<String, String> {
        if (!uri.isHierarchical) return emptyMap()
        val names = uri.queryParameterNames
        if (names.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>(names.size)
        for (rawName in names) {
            val name = rawName.trim()
            if (name.isEmpty()) continue
            val value = uri.getQueryParameter(rawName) ?: continue
            out[name] = value
        }
        return out
    }

    private fun closeQuietly(pfd: ParcelFileDescriptor) {
        try {
            pfd.close()
        } catch (_: IOException) {
            // Pipe descriptor already closed.
        }
    }

    companion object {
        const val PATH_BACKUP_EXPORT: String = "/v1/backup/export"
        const val PATH_BACKUP_IMPORT: String = "/v1/backup/import"
        const val PATH_BACKUP_IMPORT_RESULT: String = "/v1/backup/import/result"
        const val PATH_PLUGINS_EXPORT: String = "/v1/plugins/export"

        const val MODE_READ_ONLY: String = "r"
        const val MODE_WRITE_ONLY: String = "w"

        private const val PIPE_CHUNK_BYTES: Int = 16 * 1024
        private const val BACKUP_EXPORT_TIMEOUT_MS: Long = 30_000L
        private const val BACKUP_IMPORT_TIMEOUT_MS: Long = 60_000L
        private const val PLUGIN_EXPORT_TIMEOUT_MS: Long = 30_000L
    }
}
