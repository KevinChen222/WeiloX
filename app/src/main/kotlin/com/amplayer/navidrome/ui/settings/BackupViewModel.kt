package com.amplayer.navidrome.ui.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupManager
import com.amplayer.navidrome.backup.BackupRestoreException
import com.amplayer.navidrome.backup.BackupRestoreStage
import com.amplayer.navidrome.backup.BackupTransfer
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
    class ConfirmImport(val payload: AmPlayerBackupPayload) : BackupState
    data class Notice(val message: String, val isError: Boolean = false) : BackupState

    val canChooseFile: Boolean get() = this is Idle || this is Notice
}

@HiltViewModel
internal class BackupViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val transfer: BackupTransfer,
) : ViewModel() {
    private val mutableState = MutableStateFlow<BackupState>(BackupState.Idle)
    val state = mutableState.asStateFlow()

    fun chooseFile(launch: () -> Unit) {
        if (!state.value.canChooseFile) return
        mutableState.value = BackupState.PickingFile
        try {
            launch()
        } catch (_: Exception) {
            mutableState.value = BackupState.Notice("无法打开系统文件选择器，请重试。", isError = true)
        }
    }

    fun dismiss() {
        if (state.value !is BackupState.Working) mutableState.value = BackupState.Idle
    }

    fun exportTo(uri: Uri?) {
        if (uri == null) return dismiss()
        runOperation("正在导出备份…", "导出失败。请检查服务器凭据和保存位置后重试。") {
            BackupManager.writeToUri(context, uri, transfer.snapshot()).getOrThrow()
            BackupState.Notice("备份已导出。请妥善保管含密码的文件。")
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

internal fun formatBackupRestoreFailureMessage(error: BackupRestoreException): String {
    if (error.appliedStages.isEmpty()) {
        return "恢复失败，未修改现有设置。请检查备份文件后重试。"
    }
    val appliedLabels = listOf(
        BackupRestoreStage.PLAYBACK,
        BackupRestoreStage.APPEARANCE,
        BackupRestoreStage.LYRICS,
        BackupRestoreStage.SERVERS,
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
}
