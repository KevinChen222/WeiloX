package com.amplayer.navidrome.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupManager
import com.amplayer.navidrome.core.designsystem.components.AmCard
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.ui.SettingsSectionHeader
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface BackupState {
    data object Idle : BackupState
    data object PickingFile : BackupState
    data class Working(val message: String) : BackupState
    data class ConfirmImport(val payload: AmPlayerBackupPayload) : BackupState
    data class Notice(val message: String, val isError: Boolean = false) : BackupState

    val canChooseFile: Boolean get() = this is Idle || this is Notice
}

/** Call at screen level and render the returned content in the list item. */
@Composable
internal fun rememberSettingsBackupSection(
    onBuildBackupPayload: () -> AmPlayerBackupPayload,
    onRestoreBackupPayload: (AmPlayerBackupPayload) -> Unit,
): @Composable () -> Unit {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val buildPayload by rememberUpdatedState(onBuildBackupPayload)
    val restorePayload by rememberUpdatedState(onRestoreBackupPayload)
    var state by remember { mutableStateOf<BackupState>(BackupState.Idle) }

    fun runOperation(progress: String, failure: String, operation: suspend () -> BackupState) {
        state = BackupState.Working(progress)
        scope.launch {
            state = try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                BackupState.Notice(failure, isError = true)
            }
        }
    }

    fun chooseFile(launch: () -> Unit) {
        if (!state.canChooseFile) return
        state = BackupState.PickingFile
        try {
            launch()
        } catch (_: Exception) {
            state = BackupState.Notice("无法打开系统文件选择器，请重试。", isError = true)
        }
    }

    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) {
            state = BackupState.Idle
        } else {
            runOperation("正在导出备份…", "导出失败，无法生成或写入备份。请重试或选择其他保存位置。") {
                val payload = buildPayload()
                withContext(Dispatchers.IO) { BackupManager.writeToUri(context, uri, payload).getOrThrow() }
                BackupState.Notice("备份已导出。")
            }
        }
    }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
            state = BackupState.Idle
        } else {
            runOperation("正在读取备份…", "无法读取此文件。请选择有效的 WeiloX JSON 备份。") {
                val payload = withContext(Dispatchers.IO) { BackupManager.readFromUri(context, uri).getOrThrow() }
                BackupState.ConfirmImport(payload)
            }
        }
    }

    return {
        SettingsBackupSection(
            state = state,
            onExport = { chooseFile { exportPicker.launch("WeiloX_backup.json") } },
            onImport = {
                chooseFile { importPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
            },
            onCancelImport = {
                if (state is BackupState.ConfirmImport) state = BackupState.Idle
            },
            onConfirmImport = {
                val pending = state as? BackupState.ConfirmImport
                if (pending != null) {
                    runOperation("正在提交恢复请求…", "提交恢复失败，部分设置可能已更新。") {
                        restorePayload(pending.payload)
                        BackupState.Notice("已提交设置恢复请求。")
                    }
                }
            },
        )
    }
}

@Composable
private fun SettingsBackupSection(
    state: BackupState,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onCancelImport: () -> Unit,
    onConfirmImport: () -> Unit,
) {
    val colors = AmTheme.colors
    val actionColors = ButtonDefaults.textButtonColors(
        contentColor = colors.brandPrimary,
        disabledContentColor = colors.labelTertiary,
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsSectionHeader("备份与恢复")
        AmCard(shape = ContinuousRoundedRectangle(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "可恢复主题、响度归一化、歌曲交叉淡化和歌词偏好。",
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                )
                Text(
                    "备份也包含服务器地址、用户名和网络音质，仅供查阅。密码和令牌不会导出。",
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                )

                val status = when (state) {
                    BackupState.Idle -> null
                    BackupState.PickingFile -> "请在系统文件选择器中选择文件或保存位置。"
                    is BackupState.Working -> state.message
                    is BackupState.ConfirmImport -> "要用备份覆盖当前设备上的上述设置吗？"
                    is BackupState.Notice -> state.message
                }
                if (status != null) {
                    Text(
                        text = status,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = AmTheme.typography.subhead,
                        color = if (state is BackupState.Notice && state.isError) colors.destructive else colors.labelPrimary,
                    )
                }
                if (state is BackupState.Working) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = colors.brandPrimary)
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state is BackupState.ConfirmImport) {
                        TextButton(onClick = onCancelImport, colors = actionColors) { Text("取消") }
                        TextButton(
                            onClick = onConfirmImport,
                            colors = ButtonDefaults.textButtonColors(contentColor = colors.destructive),
                        ) { Text("确认覆盖") }
                    } else {
                        TextButton(
                            onClick = onExport,
                            modifier = Modifier.testTag("settings_backup_export"),
                            enabled = state.canChooseFile,
                            colors = actionColors,
                        ) { Text("导出备份") }
                        TextButton(
                            onClick = onImport,
                            modifier = Modifier.testTag("settings_backup_import"),
                            enabled = state.canChooseFile,
                            colors = actionColors,
                        ) { Text("导入备份") }
                    }
                }
            }
        }
    }
}
