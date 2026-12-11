package com.amplayer.navidrome.ui.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.R
import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupManager
import com.amplayer.navidrome.backup.BackupRestoreException
import com.amplayer.navidrome.backup.BackupRestoreStage
import com.amplayer.navidrome.backup.BackupTransfer
import com.amplayer.navidrome.backup.V2DowngradeIssueKind
import com.amplayer.navidrome.backup.V2ExportAssessment
import com.amplayer.navidrome.backup.V2ServerDowngradeIssue
import com.amplayer.navidrome.data.recommendations.DailyRecommendationSnapshotExporter
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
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
    class ConfirmImport(val payload: AmPlayerBackupPayload) : BackupState
    class ConfirmV2Downgrade(
        val fullPayload: AmPlayerBackupPayload,
        val primaryOnlyV2Payload: AmPlayerBackupPayload,
        val issues: List<V2ServerDowngradeIssue>,
    ) : BackupState
    data class Notice(val message: String, val isError: Boolean = false) : BackupState

    val canChooseFile: Boolean get() = this is Idle || this is Notice
}

@HiltViewModel
internal class BackupViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val transfer: BackupTransfer,
    private val snapshotExporter: DailyRecommendationSnapshotExporter,
) : ViewModel() {
    private val mutableState = MutableStateFlow<BackupState>(BackupState.Idle)
    val state = mutableState.asStateFlow()

    @Volatile
    private var preparedExportPayload: AmPlayerBackupPayload? = null

    fun chooseFile(launch: () -> Unit) {
        if (!state.value.canChooseFile) return
        preparedExportPayload = null
        mutableState.value = BackupState.PickingFile
        try {
            launch()
        } catch (_: Exception) {
            mutableState.value = BackupState.Notice("无法打开系统文件选择器，请重试。", isError = true)
        }
    }

    fun requestV2Export(launchCreateFile: (suggestedFileName: String) -> Unit) {
        if (!state.value.canChooseFile) return
        preparedExportPayload = null
        mutableState.value = BackupState.Working("正在检查 v2 兼容性…")
        viewModelScope.launch {
            val assessment = try {
                withContext(Dispatchers.IO) { transfer.prepareV2Export() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = BackupState.Notice("导出失败。请检查服务器凭据后重试。", isError = true)
                return@launch
            }
            when (assessment) {
                is V2ExportAssessment.Lossless -> {
                    preparedExportPayload = assessment.payload
                    mutableState.value = BackupState.PickingFile
                    try {
                        launchCreateFile("WeiloX_backup_v2.json")
                    } catch (_: Exception) {
                        preparedExportPayload = null
                        mutableState.value = BackupState.Notice("无法打开系统文件选择器，请重试。", isError = true)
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
        val fileName = if (exportAsFull) "WeiloX_backup_v5.json" else "WeiloX_backup_v2_primary.json"
        mutableState.value = BackupState.PickingFile
        try {
            launchCreateFile(fileName)
        } catch (_: Exception) {
            preparedExportPayload = null
            mutableState.value = BackupState.Notice("无法打开系统文件选择器，请重试。", isError = true)
        }
    }

    fun requestRecoSnapshotExport(launchCreateFile: (suggestedFileName: String) -> Unit) {
        if (!state.value.canChooseFile) return
        preparedExportPayload = null
        mutableState.value = BackupState.Working(context.getString(R.string.settings_reco_snapshot_export_working))
        viewModelScope.launch {
            val suggestedName = try {
                withContext(Dispatchers.IO) { snapshotExporter.suggestFileNameForActiveServer() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (suggestedName == null) {
                mutableState.value = BackupState.Notice(
                    context.getString(R.string.settings_reco_snapshot_export_no_server),
                    isError = true,
                )
                return@launch
            }
            mutableState.value = BackupState.PickingFile
            try {
                launchCreateFile(suggestedName)
            } catch (_: Exception) {
                mutableState.value = BackupState.Notice("无法打开系统文件选择器，请重试。", isError = true)
            }
        }
    }

    fun exportRecoSnapshotTo(uri: Uri?) {
        if (uri == null) return dismiss()
        runOperation(
            progress = context.getString(R.string.settings_reco_snapshot_export_working),
            failure = context.getString(R.string.settings_reco_snapshot_export_failed),
        ) {
            var lastReported = 0
            val summary = snapshotExporter.exportActiveServerToUri(context, uri) { written ->
                if (written - lastReported >= SNAPSHOT_PROGRESS_STEP) {
                    lastReported = written
                    mutableState.value = BackupState.Working(
                        context.getString(R.string.settings_reco_snapshot_export_progress, written),
                    )
                }
            }
            BackupState.Notice(
                context.getString(
                    R.string.settings_reco_snapshot_export_success,
                    summary.serverName,
                    summary.songCount,
                    summary.listenEventCount,
                    formatSnapshotByteSize(summary.compressedBytes),
                ),
            )
        }
    }

    fun dismiss() {
        if (state.value !is BackupState.Working) {
            preparedExportPayload = null
            mutableState.value = BackupState.Idle
        }
    }

    fun exportTo(uri: Uri?) {
        if (uri == null) return dismiss()
        val stagedPayload = preparedExportPayload
        preparedExportPayload = null
        runOperation("正在导出备份…", "导出失败。请检查服务器凭据和保存位置后重试。") {
            val payload = stagedPayload ?: transfer.snapshot()
            BackupManager.writeToUri(context, uri, payload).getOrThrow()
            val versionTag = "v${payload.schemaVersion}"
            BackupState.Notice("备份（$versionTag）已导出。请妥善保管含密码的文件。")
        }
    }

    fun readFrom(uri: Uri?) {
        if (uri == null) return dismiss()
        runOperation("正在读取备份…", "无法读取此文件。请选择有效的 WeiloX JSON 备份。") {
            BackupState.ConfirmImport(BackupManager.readFromUri(context, uri).getOrThrow())
        }
    }

    fun confirmRestore() {
        val pending = state.value as? BackupState.ConfirmImport ?: return
        runOperation("正在恢复备份…", "恢复未完成，部分偏好可能已更新。请检查备份后重试。") {
            try {
                transfer.restore(pending.payload)
                BackupState.Notice(if (pending.payload.schemaVersion == 1) "已恢复旧版备份中的偏好。" else "备份已恢复。")
            } catch (error: BackupRestoreException) {
                BackupState.Notice(formatBackupRestoreFailureMessage(error), isError = true)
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
}

private const val SNAPSHOT_PROGRESS_STEP = 5_000

internal fun formatSnapshotByteSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

internal fun formatV2DowngradeWarningMessage(issues: List<V2ServerDowngradeIssue>): String = buildString {
    append("以下服务器包含逐线独立的证书钉扎或 HTTP 明文策略，无法无损降级为 v2 备份：\n")
    issues.forEach { issue ->
        val reasonText = issue.reasons.joinToString("、") { kind ->
            when (kind) {
                V2DowngradeIssueKind.MIXED_HTTP_POLICY -> "部分线路启用了独立 HTTP 明文策略"
                V2DowngradeIssueKind.MULTIPLE_DISTINCT_PINS -> "多条 HTTPS 线路钉扎了不同证书指纹"
                V2DowngradeIssueKind.MIXED_TLS_MODES -> "同时包含系统信任 HTTPS 与自签 TOFU 证书线路"
            }
        }
        append("• ").append(issue.serverName).append("：").append(reasonText).append('\n')
    }
    append("建议导出完整 v5 备份；若需兼容旧版本，也可仅导出兼容主线（其余不兼容线路、插件清单及本地听歌偏好不会写入 v2）。")
}

internal fun formatBackupRestoreFailureMessage(error: BackupRestoreException): String {
    if (error.appliedStages.isEmpty()) {
        return "恢复失败，未修改现有设置。请检查备份文件后重试。"
    }
    val appliedLabels = listOf(
        BackupRestoreStage.PLAYBACK,
        BackupRestoreStage.APPEARANCE,
        BackupRestoreStage.LYRICS,
        BackupRestoreStage.SERVERS,
        BackupRestoreStage.LISTENING_PROFILE,
        BackupRestoreStage.PLUGINS,
    )
        .filter { it in error.appliedStages }
        .joinToString("、") { it.toDisplayLabel() }
    val failedLabel = error.failedStage.toDisplayLabel()
    return "${appliedLabels}已生效，但${failedLabel}恢复失败。可直接重新导入同一备份文件重试。"
}

private fun BackupRestoreStage.toDisplayLabel(): String = when (this) {
    BackupRestoreStage.VALIDATION -> "备份校验"
    BackupRestoreStage.PLAYBACK -> "播放设置"
    BackupRestoreStage.APPEARANCE -> "外观主题"
    BackupRestoreStage.LYRICS -> "歌词偏好"
    BackupRestoreStage.SERVERS -> "服务器列表"
    BackupRestoreStage.LISTENING_PROFILE -> "听歌偏好记录"
    BackupRestoreStage.PLUGINS -> "插件清单"
}
