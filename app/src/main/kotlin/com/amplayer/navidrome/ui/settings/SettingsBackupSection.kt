package com.amplayer.navidrome.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.core.designsystem.components.AmCard
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.ui.SettingsSectionHeader
import com.kyant.capsule.ContinuousRoundedRectangle

/** Register SAF callbacks at screen level so scrolling the entry off-screen cannot unregister them. */
@Composable
internal fun rememberSettingsBackupSection(onboarding: Boolean = false): @Composable () -> Unit {
    val model: BackupViewModel = viewModel(key = if (onboarding) "onboardingBackup" else "settingsBackup")
    val state by model.state.collectAsStateWithLifecycle()
    val colors = AmTheme.colors
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), model::exportTo)
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), model::readFrom)
    val launchImport = {
        model.chooseFile { importPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
    }

    (state as? BackupState.ConfirmImport)?.let { pending ->
        val payload = pending.payload
        val localCount = payload.servers.count { it.kindName == ServerKind.LOCAL_FOLDER.name }
        AlertDialog(
            onDismissRequest = model::dismiss,
            containerColor = colors.surfaceCard,
            title = { Text("恢复备份", color = colors.labelPrimary) },
            text = {
                Text(
                    if (payload.schemaVersion == 1) {
                        "这份旧版备份可以恢复偏好设置，但没有服务器密码。请重新添加服务器。"
                    } else {
                        buildString {
                            append("将导入 ${payload.servers.size - localCount} 台在线服务器及其凭据，并应用备份中的偏好设置。相同 ID 的来源将被更新。")
                            if (localCount > 0) append("另有 $localCount 个本地音乐库，重装后需重新授权文件夹。")
                        }
                    },
                    color = colors.labelSecondary,
                )
            },
            confirmButton = { TextButton(onClick = model::confirmRestore) { Text("恢复", color = colors.brandPrimary) } },
            dismissButton = { TextButton(onClick = model::dismiss) { Text("取消", color = colors.labelSecondary) } },
        )
    }

    return {
        if (onboarding) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AmCard(
                    shape = ContinuousRoundedRectangle(20.dp),
                    modifier = Modifier.fillMaxWidth().testTag("onboarding_backup_import"),
                    onClick = launchImport,
                ) {
                    Text(
                        "导入备份",
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.brandPrimary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                    )
                }
                BackupStatus(state)
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsSectionHeader("备份与恢复")
                AmCard(shape = ContinuousRoundedRectangle(18.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text("迁移音乐来源与偏好设置", style = AmTheme.typography.headline, color = colors.labelPrimary)
                        Text(
                            "JSON 文件包含明文密码或 API Key。请保存到私人位置，勿与他人分享。",
                            style = AmTheme.typography.caption1,
                            color = colors.labelSecondary,
                        )
                        BackupStatus(state)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                onClick = { model.chooseFile { exportPicker.launch("WeiloX_backup.json") } },
                                modifier = Modifier.testTag("settings_backup_export"),
                                enabled = state.canChooseFile,
                            ) { Text("导出备份", color = colors.brandPrimary) }
                            TextButton(
                                onClick = launchImport,
                                modifier = Modifier.testTag("settings_backup_import"),
                                enabled = state.canChooseFile,
                            ) { Text("导入备份", color = colors.brandPrimary) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BackupStatus(state: BackupState) {
    val status = when (state) {
        is BackupState.Working -> state.message
        is BackupState.Notice -> state.message
        else -> return
    }
    Text(
        status,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = AmTheme.typography.subhead,
        color = if (state is BackupState.Notice && state.isError) AmTheme.colors.destructive else AmTheme.colors.labelPrimary,
    )
    if (state is BackupState.Working) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = AmTheme.colors.brandPrimary)
    }
}
