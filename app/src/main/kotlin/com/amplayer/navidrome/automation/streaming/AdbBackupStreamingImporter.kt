package com.amplayer.navidrome.automation.streaming

import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupManager
import com.amplayer.navidrome.backup.BackupRestoreException
import com.amplayer.navidrome.backup.BackupRestoreSummary
import com.amplayer.navidrome.backup.BackupSectionSelection
import com.amplayer.navidrome.backup.BackupTransfer
import com.amplayer.navidrome.core.automation.protocol.AUTOMATION_PROTOCOL_VERSION
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.automation.transport.AdbCallerGuard
import com.amplayer.navidrome.core.automation.transport.RequestIdValidationResult
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

internal fun interface BackupRestoreExecutor {
    suspend fun restore(
        payload: AmPlayerBackupPayload,
        selection: BackupSectionSelection,
    ): BackupRestoreSummary
}

/**
 * Sanitized JSON receipt returned by `/v1/backup/import/result?requestId=<id>`.
 * Never contains credentials, tokens, or raw exception payload fragments.
 */
@Serializable
data class AdbBackupImportResult(
    val ok: Boolean,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val requestId: String,
    val status: String,
    val restoredSchemaVersion: Int? = null,
    val restoredSections: List<String> = emptyList(),
    val restoredLocalFolderCount: Int = 0,
    val restoredPluginCount: Int = 0,
    val restoredPluginInstanceConfigCount: Int = 0,
    val migratedLegacySubsonicServerCount: Int = 0,
    val deferredLegacySubsonicServerCount: Int = 0,
    val errorCode: String? = null,
    val message: String? = null,
)

/**
 * Active streaming import registration returned synchronously before opening the pipe write end.
 */
data class BackupImportTransferTicket(
    val requestId: String,
    val options: ParsedBackupStreamingOptions,
    val completionBarrier: CompletableDeferred<Unit>,
)

/**
 * Controlled ADB streaming Backup v6 importer gated by [AdbBackupImportAuthorizationGate].
 */
@Singleton
class AdbBackupStreamingImporter internal constructor(
    private val restoreExecutor: BackupRestoreExecutor,
    private val sessionManager: AdbAutomationSessionManager,
    private val authorizationGate: AdbBackupImportAuthorizationGate,
    private val requireForegroundUnlocked: Boolean = true,
) {
    @Inject
    internal constructor(
        backupTransfer: BackupTransfer,
        sessionManager: AdbAutomationSessionManager,
        authorizationGate: AdbBackupImportAuthorizationGate,
    ) : this(
        restoreExecutor = BackupRestoreExecutor { payload, selection ->
            backupTransfer.restore(payload = payload, selection = selection)
        },
        sessionManager = sessionManager,
        authorizationGate = authorizationGate,
        requireForegroundUnlocked = true,
    )

    private val resultLock = Any()
    private val generatedRequestSeq = AtomicLong(0L)
    private val activeBarriers = LinkedHashMap<String, CompletableDeferred<Unit>>()
    private val resultsByRequestId = object : LinkedHashMap<String, AdbBackupImportResult>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, AdbBackupImportResult>?,
        ): Boolean = size > MAX_TRACKED_RESULTS
    }

    init {
        sessionManager.addRevocationListener {
            synchronized(resultLock) {
                resultsByRequestId.clear()
            }
        }
    }

    /**
     * Validates high-risk authorization, single-use confirmation token, and section filters
     * synchronously BEFORE opening a write pipe, consuming the single-use grant on acceptance.
     */
    fun prepareImport(
        queryParams: Map<String, String>,
        sessionOverride: AdbSessionSnapshot? = null,
    ): BackupImportTransferTicket {
        val session = sessionOverride ?: sessionManager.currentSnapshot()
        val requestId = resolveRequestId(queryParams[QUERY_REQUEST_ID])
        val options = AdbBackupSectionParser.parse(queryParams)

        authorizationGate.validateAndConsume(
            session = session,
            requestedSections = options.requestedSectionKeys,
            confirmIntent = queryParams[AdbBackupImportAuthorizationGate.QUERY_CONFIRM],
            confirmToken = queryParams[AdbBackupImportAuthorizationGate.QUERY_CONFIRM_TOKEN],
            requireForegroundUnlocked = requireForegroundUnlocked,
        )

        val barrier = CompletableDeferred<Unit>()
        synchronized(resultLock) {
            activeBarriers[requestId] = barrier
        }
        return BackupImportTransferTicket(
            requestId = requestId,
            options = options,
            completionBarrier = barrier,
        )
    }

    /**
     * Streams bounded Backup v6 JSON bytes from [inputStream], validates via [BackupManager.decode]
     * prior to any store mutation, applies selected sections, and stores a sanitized receipt.
     */
    suspend fun ingestAndRestore(
        ticket: BackupImportTransferTicket,
        inputStream: InputStream,
    ): AdbBackupImportResult {
        val outcome = runSuspendCatching {
            val rawUtf8 = readBoundedUtf8(inputStream, BackupManager.MAX_BACKUP_BYTES)
            val payload = BackupManager.decode(rawUtf8).getOrThrow()
            val summary = restoreExecutor.restore(payload, ticket.options.selection)
            AdbBackupImportResult(
                ok = true,
                requestId = ticket.requestId,
                status = STATUS_RESTORED,
                restoredSchemaVersion = summary.restoredSchemaVersion,
                restoredSections = ticket.options.requestedSectionKeys.sorted(),
                restoredLocalFolderCount = summary.restoredLocalFolderCount,
                restoredPluginCount = summary.restoredPluginCount,
                restoredPluginInstanceConfigCount = summary.restoredPluginInstanceConfigCount,
                migratedLegacySubsonicServerCount = summary.migratedLegacySubsonicServerCount,
                deferredLegacySubsonicServerCount = summary.deferredLegacySubsonicServerCount,
            )
        }
        val result = outcome.fold(
            onSuccess = { it },
            onFailure = { err -> mapFailureResult(ticket.requestId, err) },
        )
        synchronized(resultLock) {
            resultsByRequestId[ticket.requestId] = result
            activeBarriers.remove(ticket.requestId)
        }
        ticket.completionBarrier.complete(Unit)
        return result
    }

    /**
     * Awaits and returns the sanitized JSON receipt for [rawRequestId].
     */
    suspend fun awaitResultJson(
        rawRequestId: String?,
        timeoutMs: Long = DEFAULT_AWAIT_RESULT_TIMEOUT_MS,
        sessionOverride: AdbSessionSnapshot? = null,
    ): String {
        val session = sessionOverride ?: sessionManager.currentSnapshot()
        if (!session.isActive) {
            throw SecurityException(
                "${AutomationErrorCodes.SESSION_INACTIVE}: ADB automation session is inactive or expired",
            )
        }
        val idCheck = AdbCallerGuard.validateRequestId(rawRequestId)
        if (idCheck is RequestIdValidationResult.Invalid) {
            throw IllegalArgumentException("${idCheck.errorCode}: ${idCheck.reason}")
        }
        val validId = (idCheck as RequestIdValidationResult.Valid).requestId
        val barrier = synchronized(resultLock) { activeBarriers[validId] }
        if (barrier != null) {
            withTimeoutOrNull(timeoutMs.coerceIn(0L, MAX_AWAIT_RESULT_TIMEOUT_MS)) {
                barrier.await()
            }
        }
        val result = synchronized(resultLock) { resultsByRequestId[validId] }
            ?: AdbBackupImportResult(
                ok = false,
                requestId = validId,
                status = STATUS_NOT_FOUND,
                errorCode = AutomationErrorCodes.REQUEST_NOT_FOUND,
                message = "No streaming backup import result found for requestId '$validId'",
            )
        return AutomationJson.encodeToString(result)
    }

    private fun resolveRequestId(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return "backup-import-${generatedRequestSeq.incrementAndGet()}"
        }
        return when (val check = AdbCallerGuard.validateRequestId(trimmed)) {
            is RequestIdValidationResult.Valid -> check.requestId
            is RequestIdValidationResult.Invalid ->
                throw IllegalArgumentException("${check.errorCode}: ${check.reason}")
        }
    }

    private fun readBoundedUtf8(inputStream: InputStream, maxBytes: Int): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        while (true) {
            val remaining = maxBytes - output.size() + 1
            val read = inputStream.read(buffer, 0, minOf(buffer.size, remaining))
            if (read < 0) break
            if (output.size() + read > maxBytes) {
                throw PayloadTooLargeException("Backup import payload exceeded $maxBytes byte limit")
            }
            output.write(buffer, 0, read)
        }
        if (output.size() == 0) {
            throw IllegalArgumentException("Backup import payload is empty")
        }
        return output.toByteArray().decodeToString(throwOnInvalidSequence = true)
    }

    private fun mapFailureResult(requestId: String, err: Throwable): AdbBackupImportResult = when (err) {
        is PayloadTooLargeException -> AdbBackupImportResult(
            ok = false,
            requestId = requestId,
            status = STATUS_FAILED,
            errorCode = ERROR_PAYLOAD_TOO_LARGE,
            message = "Backup import stream exceeded size limit",
        )
        is BackupRestoreException -> AdbBackupImportResult(
            ok = false,
            requestId = requestId,
            status = STATUS_FAILED,
            errorCode = ERROR_RESTORE_FAILED,
            message = "Backup restore failed at stage ${err.failedStage.name}",
        )
        is IllegalArgumentException -> AdbBackupImportResult(
            ok = false,
            requestId = requestId,
            status = STATUS_FAILED,
            errorCode = AutomationErrorCodes.BAD_REQUEST,
            message = "Invalid Backup v6 payload",
        )
        else -> AdbBackupImportResult(
            ok = false,
            requestId = requestId,
            status = STATUS_FAILED,
            errorCode = AutomationErrorCodes.EXECUTION_FAILED,
            message = "Streaming backup import failed (${err.javaClass.simpleName})",
        )
    }

    private class PayloadTooLargeException(message: String) : IllegalStateException(message)

    companion object {
        const val QUERY_REQUEST_ID: String = "requestId"
        const val QUERY_TIMEOUT_MS: String = "timeoutMs"
        const val STATUS_RESTORED: String = "restored"
        const val STATUS_FAILED: String = "failed"
        const val STATUS_NOT_FOUND: String = "not_found"
        const val ERROR_PAYLOAD_TOO_LARGE: String = "payload_too_large"
        const val ERROR_RESTORE_FAILED: String = "restore_failed"
        const val DEFAULT_AWAIT_RESULT_TIMEOUT_MS: Long = 15_000L
        private const val MAX_AWAIT_RESULT_TIMEOUT_MS: Long = 60_000L
        private const val STREAM_BUFFER_BYTES: Int = 16 * 1024
        private const val MAX_TRACKED_RESULTS: Int = 32
    }
}
