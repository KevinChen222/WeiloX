package com.amplayer.navidrome.automation.streaming

import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupManager
import com.amplayer.navidrome.backup.BackupSectionSelection
import com.amplayer.navidrome.backup.BackupTransfer
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

internal fun interface BackupSnapshotProvider {
    suspend fun snapshot(
        selection: BackupSectionSelection,
        includeSelfHostedPluginCredentials: Boolean,
    ): AmPlayerBackupPayload
}

/**
 * Streams credential-stripped Backup v6 JSON directly over ADB `ContentProvider.openFile("r")`,
 * bypassing Android SAF and enforcing zero plaintext credential leakage.
 */
@Singleton
class AdbBackupStreamingExporter internal constructor(
    private val snapshotProvider: BackupSnapshotProvider,
    private val sessionManager: AdbAutomationSessionManager,
    private val nowMsProvider: () -> Long = System::currentTimeMillis,
) {
    @Inject
    internal constructor(
        backupTransfer: BackupTransfer,
        sessionManager: AdbAutomationSessionManager,
    ) : this(
        snapshotProvider = BackupSnapshotProvider { selection, includeSelfHosted ->
            backupTransfer.snapshot(
                selection = selection,
                includeSelfHostedPluginCredentials = includeSelfHosted,
            )
        },
        sessionManager = sessionManager,
    )

    /**
     * Validates session scope and query parameters synchronously before opening a read pipe.
     */
    fun validateExportRequest(
        queryParams: Map<String, String>,
        sessionOverride: AdbSessionSnapshot? = null,
    ): ParsedBackupStreamingOptions {
        val session = sessionOverride ?: sessionManager.currentSnapshot()
        if (!session.isActive) {
            throw SecurityException(
                "${AutomationErrorCodes.SESSION_INACTIVE}: ADB automation session is inactive or expired",
            )
        }
        if (REQUIRED_EXPORT_SCOPE !in session.grantedScopes) {
            throw SecurityException(
                "${AutomationErrorCodes.SCOPE_DENIED}: Missing required scope '${REQUIRED_EXPORT_SCOPE.wireName}' for backup export",
            )
        }
        return AdbBackupSectionParser.parse(queryParams)
    }

    /**
     * Produces a credential-stripped, post-serialization verified Backup v6 JSON document.
     */
    suspend fun exportBackupJson(
        queryParams: Map<String, String>,
        sessionOverride: AdbSessionSnapshot? = null,
    ): String {
        val options = validateExportRequest(queryParams, sessionOverride)
        return exportValidatedOptions(options)
    }

    /**
     * Streams validated Backup v6 JSON bytes directly to [outputStream].
     */
    suspend fun streamBackupJson(
        options: ParsedBackupStreamingOptions,
        outputStream: OutputStream,
    ): Int {
        val encodedBytes = exportValidatedOptions(options).toByteArray(Charsets.UTF_8)
        require(encodedBytes.size <= BackupManager.MAX_BACKUP_BYTES) {
            "backup_too_large: Exported backup exceeds ${BackupManager.MAX_BACKUP_BYTES} byte limit"
        }
        var offset = 0
        while (offset < encodedBytes.size) {
            val chunk = minOf(STREAM_CHUNK_BYTES, encodedBytes.size - offset)
            outputStream.write(encodedBytes, offset, chunk)
            offset += chunk
        }
        outputStream.flush()
        return encodedBytes.size
    }

    internal suspend fun exportValidatedOptions(options: ParsedBackupStreamingOptions): String {
        // Never request Subsonic server credentials or self-hosted plugin credentials over ADB.
        val safeSelection = options.selection.copy(
            servers = false,
            includeSelfHostedPluginCredentials = false,
        )
        val rawPayload = if (safeSelection.hasAnySelected) {
            snapshotProvider.snapshot(
                selection = safeSelection,
                includeSelfHostedPluginCredentials = false,
            )
        } else {
            // Caller requested only the legacy `servers` section; return an empty credential-free
            // Backup v6 envelope without ever reading Subsonic credential storage.
            AmPlayerBackupPayload(
                schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
                exportedAtEpochMs = nowMsProvider(),
                includedSections = setOf(BackupSectionSelection.SECTION_SERVERS),
                servers = emptyList(),
            )
        }
        return AdbBackupRedactionGuard.encodeSanitizedAndVerify(rawPayload)
    }

    companion object {
        val REQUIRED_EXPORT_SCOPE: AdbAutomationScope = AdbAutomationScope.DIAGNOSTICS
        const val MIME_TYPE_BACKUP_JSON: String = "application/json"
        private const val STREAM_CHUNK_BYTES: Int = 16 * 1024
    }
}
