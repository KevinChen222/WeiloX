package com.amplayer.navidrome.ui.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.R
import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupExportCounts
import com.amplayer.navidrome.backup.BackupManager
import com.amplayer.navidrome.backup.BackupRestoreAvailability
import com.amplayer.navidrome.backup.BackupRestoreException
import com.amplayer.navidrome.backup.BackupRestoreStage
import com.amplayer.navidrome.backup.BackupSectionSelection
import com.amplayer.navidrome.backup.BackupTransfer
import com.amplayer.navidrome.backup.V2DowngradeIssueKind
import com.amplayer.navidrome.backup.V2ExportAssessment
import com.amplayer.navidrome.backup.V2ServerDowngradeIssue
import com.amplayer.navidrome.backup.computeRestoreAvailability
import com.amplayer.navidrome.core.model.ServerKind
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface BackupState {
    data object Idle : BackupState
    data object PickingFile : BackupState
    data class Working(val message: String) : BackupState
    data class SelectingExport(
        val counts: BackupExportCounts,
        val selection: BackupSectionSelection = BackupSectionSelection.All,
    ) : BackupState

    class ConfirmImport(
        val payload: AmPlayerBackupPayload,
        val availability: BackupRestoreAvailability = payload.computeRestoreAvailability(),
        val selection: BackupSectionSelection = availability.availableSelection,
    ) : BackupState

    class ConfirmV2Downgrade(
        val fullPayload: AmPlayerBackupPayload,
        val primaryOnlyV2Payload: AmPlayerBackupPayload,
        val issues: List<V2ServerDowngradeIssue>,
    ) : BackupState

    data class Notice(val message: String, val isError: Boolean = false) : BackupState

    val canChooseFile: Boolean get() = this is Idle || this is Notice
}

@HiltViewModel
internal class BackupViewModel internal constructor(
    private val context: Context?,
    private val transfer: BackupTransfer,
    private val writePayloadToUri: (Uri, AmPlayerBackupPayload) -> Result<Unit>,
    private val readPayloadFromUri: (Uri) -> Result<AmPlayerBackupPayload>,
    private val stringProvider: (Int, Array<out Any>) -> String,
) : ViewModel() {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        transfer: BackupTransfer,
    ) : this(
        context = context,
        transfer = transfer,
        writePayloadToUri = { uri, payload -> BackupManager.writeToUri(context, uri, payload) },
        readPayloadFromUri = { uri -> BackupManager.readFromUri(context, uri) },
        stringProvider = { resId, args ->
            if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args)
        },
    )

    private fun getText(resId: Int, vararg args: Any): String = stringProvider(resId, args)
    private val mutableState = MutableStateFlow<BackupState>(BackupState.Idle)
    val state = mutableState.asStateFlow()

    @Volatile
    private var preparedExportPayload: AmPlayerBackupPayload? = null

    @Volatile
    private var pendingExportSelection: BackupSectionSelection = BackupSectionSelection.All

    fun chooseFile(launch: () -> Unit) {
        if (!state.value.canChooseFile) return
        preparedExportPayload = null
        pendingExportSelection = BackupSectionSelection.All
        mutableState.value = BackupState.PickingFile
        try {
            launch()
        } catch (_: Exception) {
            mutableState.value = BackupState.Notice(
                getText(R.string.settings_backup_picker_open_failed),
                isError = true,
            )
        }
    }

    fun openExportOptions() {
        if (!state.value.canChooseFile) return
        preparedExportPayload = null
        pendingExportSelection = BackupSectionSelection.All
        mutableState.value = BackupState.Working(getText(R.string.settings_backup_inspecting_export))
        viewModelScope.launch {
            val counts = try {
                withContext(Dispatchers.IO) { transfer.inspectExportCounts() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                BackupExportCounts()
            }
            mutableState.value = BackupState.SelectingExport(
                counts = counts,
                selection = BackupSectionSelection.All,
            )
        }
    }

    fun updateExportSelection(next: BackupSectionSelection) {
        val current = state.value as? BackupState.SelectingExport ?: return
        val normalized = next.copy(
            includeLocalPluginScripts = if (next.plugins && current.counts.hasLocalOnlyPlugins) {
                next.includeLocalPluginScripts
            } else {
                false
            },
            includeSelfHostedPluginCredentials = if (next.plugins && current.counts.hasSelfHostedPlugins) {
                next.includeSelfHostedPluginCredentials
            } else {
                false
            },
        )
        mutableState.value = current.copy(selection = normalized)
    }

    fun confirmExportSelection(launchCreateFile: (suggestedFileName: String) -> Unit) {
        val current = state.value as? BackupState.SelectingExport ?: return
        if (!current.selection.hasAnySelected) return
        preparedExportPayload = null
        pendingExportSelection = current.selection
        mutableState.value = BackupState.PickingFile
        try {
            launchCreateFile(DEFAULT_EXPORT_FILE_NAME)
        } catch (_: Exception) {
            mutableState.value = BackupState.Notice(
                getText(R.string.settings_backup_picker_open_failed),
                isError = true,
            )
        }
    }

    fun requestV2Export(launchCreateFile: (suggestedFileName: String) -> Unit) {
        if (!state.value.canChooseFile) return
        preparedExportPayload = null
        pendingExportSelection = BackupSectionSelection.All
        mutableState.value = BackupState.Working(getText(R.string.settings_backup_checking_v2))
        viewModelScope.launch {
            val assessment = try {
                withContext(Dispatchers.IO) { transfer.prepareV2Export() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = BackupState.Notice(
                    getText(R.string.settings_backup_export_failed_creds),
                    isError = true,
                )
                return@launch
            }
            when (assessment) {
                is V2ExportAssessment.Lossless -> {
                    preparedExportPayload = assessment.payload
                    mutableState.value = BackupState.PickingFile
                    try {
                        launchCreateFile("WeiloX_backup_v2.json")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        preparedExportPayload = null
                        mutableState.value = BackupState.Notice(
                            getText(R.string.settings_backup_picker_open_failed),
                            isError = true,
                        )
                    }
                }

                is V2ExportAssessment.RequiresDecision -> {
                    mutableState.value = BackupState.ConfirmV2Downgrade(
                        fullPayload = assessment.fullPayload,
                        primaryOnlyV2Payload = assessment.primaryOnlyV2Payload,
                        issues = assessment.issues,
                    )
                }
            }
        }
    }

    fun confirmV2DowngradeChoice(
        exportAsFull: Boolean,
        launchCreateFile: (suggestedFileName: String) -> Unit,
    ) {
        val pending = state.value as? BackupState.ConfirmV2Downgrade ?: return
        preparedExportPayload = if (exportAsFull) pending.fullPayload else pending.primaryOnlyV2Payload
        val fileName = if (exportAsFull) DEFAULT_EXPORT_FILE_NAME else "WeiloX_backup_v2_primary.json"
        mutableState.value = BackupState.PickingFile
        try {
            launchCreateFile(fileName)
        } catch (_: Exception) {
            preparedExportPayload = null
            mutableState.value = BackupState.Notice(
                getText(R.string.settings_backup_picker_open_failed),
                isError = true,
            )
        }
    }

    fun dismiss() {
        if (state.value !is BackupState.Working && state.value !is BackupState.PickingFile) {
            preparedExportPayload = null
            pendingExportSelection = BackupSectionSelection.All
            mutableState.value = BackupState.Idle
        }
    }

    fun cancelFilePicker() {
        if (state.value is BackupState.PickingFile) {
            preparedExportPayload = null
            pendingExportSelection = BackupSectionSelection.All
            mutableState.value = BackupState.Idle
        }
    }

    fun exportTo(uri: Uri?) {
        if (uri == null) return cancelFilePicker()
        exportWithWriter { payload -> writePayloadToUri(uri, payload) }
    }

    internal fun exportWithWriter(writePayload: (AmPlayerBackupPayload) -> Result<Unit>) {
        val stagedPayload = preparedExportPayload
        val stagedSelection = pendingExportSelection
        preparedExportPayload = null
        pendingExportSelection = BackupSectionSelection.All
        runOperation(
            progress = getText(R.string.settings_backup_exporting),
            failure = getText(R.string.settings_backup_export_failed),
        ) {
            val payload = stagedPayload ?: transfer.snapshot(stagedSelection)
            writePayload(payload).getOrThrow()
            val versionTag = "v${payload.schemaVersion}"
            val includesCredentials = payload.servers.any { it.kindName == ServerKind.SUBSONIC.name } ||
                payload.pluginInstanceConfigs.any { it.selfHostedCredentials.isNotEmpty() }
            val noticeText = if (includesCredentials) {
                getText(R.string.backup_export_notice_with_credentials, versionTag)
            } else {
                getText(R.string.backup_export_notice_without_credentials, versionTag)
            }
            BackupState.Notice(noticeText)
        }
    }

    fun readFrom(uri: Uri?) {
        if (uri == null) return cancelFilePicker()
        runOperation(
            progress = getText(R.string.settings_backup_reading),
            failure = getText(R.string.settings_backup_read_failed),
        ) {
            val payload = readPayloadFromUri(uri).getOrThrow()
            val availability = payload.computeRestoreAvailability()
            BackupState.ConfirmImport(
                payload = payload,
                availability = availability,
                selection = availability.availableSelection,
            )
        }
    }

    fun updateRestoreSelection(next: BackupSectionSelection) {
        val pending = state.value as? BackupState.ConfirmImport ?: return
        val clamped = next.intersect(pending.availability.availableSelection)
        mutableState.value = BackupState.ConfirmImport(
            payload = pending.payload,
            availability = pending.availability,
            selection = clamped,
        )
    }

    fun confirmRestore() {
        val pending = state.value as? BackupState.ConfirmImport ?: return
        if (!pending.selection.hasAnySelected) return
        runOperation(
            progress = getText(R.string.settings_backup_restoring),
            failure = getText(R.string.settings_backup_restore_incomplete),
        ) {
            try {
                transfer.restore(pending.payload, pending.selection)
                val noticeText = if (pending.payload.schemaVersion == 1) {
                    getText(R.string.backup_restore_notice_v1_success)
                } else {
                    getText(R.string.backup_restore_notice_success)
                }
                BackupState.Notice(noticeText)
            } catch (error: BackupRestoreException) {
                BackupState.Notice(formatBackupRestoreFailureMessage(error, context), isError = true)
            }
        }
    }

    private fun runOperation(progress: String, failure: String, operation: suspend () -> BackupState) {
        if (state.value is BackupState.Working) return
        mutableState.value = BackupState.Working(progress)
        viewModelScope.launch {
            mutableState.value = try {
                withContext(Dispatchers.IO) { operation() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Parser and keystore exceptions can contain fragments of the backup.
                BackupState.Notice(failure, isError = true)
            }
        }
    }

    companion object {
        const val DEFAULT_EXPORT_FILE_NAME: String = "WeiloX_backup_v6.json"
    }
}

internal fun formatV2DowngradeWarningMessage(
    issues: List<V2ServerDowngradeIssue>,
    context: Context? = null,
): String = buildString {
    append(
        context?.getString(R.string.settings_backup_v2_warning_header)
            ?: "The following servers use per-route certificate pinning or HTTP cleartext policies that cannot be losslessly downgraded to v2:\n",
    )
    val separator = context?.getString(R.string.settings_backup_v2_reason_separator) ?: ", "
    issues.forEach { issue ->
        val reasonText = issue.reasons.joinToString(separator) { kind ->
            when (kind) {
                V2DowngradeIssueKind.MIXED_HTTP_POLICY ->
                    context?.getString(R.string.settings_backup_v2_reason_mixed_http)
                        ?: "Some routes enable separate HTTP cleartext policies"
                V2DowngradeIssueKind.MULTIPLE_DISTINCT_PINS ->
                    context?.getString(R.string.settings_backup_v2_reason_distinct_pins)
                        ?: "Multiple HTTPS routes pin different certificate fingerprints"
                V2DowngradeIssueKind.MIXED_TLS_MODES ->
                    context?.getString(R.string.settings_backup_v2_reason_mixed_tls)
                        ?: "Combines system-trusted HTTPS and self-signed TOFU certificate routes"
            }
        }
        val line = context?.getString(R.string.settings_backup_v2_issue_line, issue.serverName, reasonText)
            ?: "• ${issue.serverName}: $reasonText\n"
        append(line)
    }
    append(
        context?.getString(R.string.settings_backup_v2_warning_footer)
            ?: "Exporting a full v5 backup is recommended. For older app compatibility, you can also export compatible primary routes only (incompatible routes, plugin manifests, and local listening history will not be written to v2).",
    )
}

internal fun formatBackupRestoreFailureMessage(
    error: BackupRestoreException,
    context: Context? = null,
): String {
    if (error.appliedStages.isEmpty()) {
        return context?.getString(R.string.settings_backup_restore_failed_none_applied)
            ?: "Restore failed without modifying existing settings. Check the backup file and try again."
    }
    val separator = context?.getString(R.string.settings_backup_v2_reason_separator) ?: ", "
    val appliedLabels = listOf(
        BackupRestoreStage.PLAYBACK,
        BackupRestoreStage.APPEARANCE,
        BackupRestoreStage.LYRICS,
        BackupRestoreStage.SERVERS,
        BackupRestoreStage.LOCAL_SCANNER,
        BackupRestoreStage.LISTENING_PROFILE,
        BackupRestoreStage.PLUGINS,
    )
        .filter { it in error.appliedStages }
        .joinToString(separator) { it.toDisplayLabel(context) }
    val failedLabel = error.failedStage.toDisplayLabel(context)
    return context?.getString(R.string.settings_backup_restore_partial_failure, appliedLabels, failedLabel)
        ?: "$appliedLabels applied, but $failedLabel failed to restore. Re-import the same backup file to retry."
}

private fun BackupRestoreStage.toDisplayLabel(context: Context?): String = when (this) {
    BackupRestoreStage.VALIDATION -> context?.getString(R.string.settings_backup_stage_validation) ?: "backup validation"
    BackupRestoreStage.PLAYBACK -> context?.getString(R.string.settings_backup_stage_playback) ?: "playback settings"
    BackupRestoreStage.APPEARANCE -> context?.getString(R.string.settings_backup_stage_appearance) ?: "appearance & theme"
    BackupRestoreStage.LYRICS -> context?.getString(R.string.settings_backup_stage_lyrics) ?: "lyrics preferences"
    BackupRestoreStage.SERVERS -> context?.getString(R.string.settings_backup_stage_servers) ?: "server list"
    BackupRestoreStage.LOCAL_SCANNER -> context?.getString(R.string.settings_backup_stage_local_scanner) ?: "local scanner rules"
    BackupRestoreStage.LISTENING_PROFILE -> context?.getString(R.string.settings_backup_stage_listening_profile) ?: "listening history"
    BackupRestoreStage.PLUGINS -> context?.getString(R.string.settings_backup_stage_plugins) ?: "plugin manifest"
}
