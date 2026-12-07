package com.amplayer.navidrome.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.designsystem.components.AmCard
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import ui.feice.mochi.basic.MochiButtonStyle
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.ui.SettingsSectionHeader
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.persistentListOf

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
        val remoteCount = payload.servers.size - localCount
        val totalEndpoints = payload.servers
            .filter { it.kindName != ServerKind.LOCAL_FOLDER.name }
            .sumOf { profile ->
                if (profile.endpoints.isNotEmpty()) profile.endpoints.size
                else 1 + profile.fallbackUrls.ifEmpty { listOfNotNull(profile.fallbackUrl) }.size
            }
        AlertDialog(
            onDismissRequest = model::dismiss,
            containerColor = colors.surfaceCard,
            title = { Text("恢复备份（v${payload.schemaVersion}）", color = colors.labelPrimary) },
            text = {
                Text(
                    if (payload.schemaVersion == 1) {
                        "这份旧版 v1 备份可以恢复偏好设置，但没有服务器密码。请重新添加服务器。"
                    } else {
                        buildString {
                            append("将导入 $remoteCount 台在线服务器")
                            if (totalEndpoints > remoteCount) {
                                append("（共 $totalEndpoints 条连接线路）")
                            }
                            append("及其凭据，并应用备份中的偏好设置。相同 ID 的来源将被更新。")
                            if (localCount > 0) append("另有 $localCount 个本地音乐库，重装后需重新授权文件夹。")
                        }
                    },
                    color = colors.labelSecondary,
                )
            },
            confirmButton = {
                WeiloMochiButton(
                    onClick = model::confirmRestore,
                    style = MochiButtonStyle.Text,
                    minHeight = 40.dp,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    yieldToScroll = true,
                ) {
                    Text("恢复", style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), color = colors.brandText)
                }
            },
            dismissButton = {
                WeiloMochiButton(
                    onClick = model::dismiss,
                    style = MochiButtonStyle.Text,
                    minHeight = 40.dp,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    yieldToScroll = true,
                ) {
                    Text("取消", style = AmTheme.typography.subhead, color = colors.labelSecondary)
                }
            },
        )
    }

    (state as? BackupState.ConfirmV2Downgrade)?.let { downgrade ->
        AlertDialog(
            onDismissRequest = model::dismiss,
            containerColor = colors.surfaceCard,
            title = { Text("无法无损降级为 v2 备份", color = colors.labelPrimary) },
            text = {
                Text(
                    text = formatV2DowngradeWarningMessage(downgrade.issues),
                    style = AmTheme.typography.subhead,
                    color = colors.labelSecondary,
                )
            },
            confirmButton = {
                WeiloMochiButton(
                    onClick = {
                        model.confirmV2DowngradeChoice(exportAsV3 = true) { fileName ->
                            exportPicker.launch(fileName)
                        }
                    },
                    style = MochiButtonStyle.Text,
                    minHeight = 40.dp,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    yieldToScroll = true,
                    modifier = Modifier.testTag("settings_backup_downgrade_export_v3"),
                ) {
                    Text("导出 v3（推荐）", style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), color = colors.brandText)
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    WeiloMochiButton(
                        onClick = {
                            model.confirmV2DowngradeChoice(exportAsV3 = false) { fileName ->
                                exportPicker.launch(fileName)
                            }
                        },
                        style = MochiButtonStyle.Text,
                        minHeight = 40.dp,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        yieldToScroll = true,
                        modifier = Modifier.testTag("settings_backup_downgrade_export_primary_v2"),
                    ) {
                        Text("仅导出兼容主线 (v2)", style = AmTheme.typography.subhead, color = colors.labelPrimary)
                    }
                    WeiloMochiButton(
                        onClick = model::dismiss,
                        style = MochiButtonStyle.Text,
                        minHeight = 40.dp,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        yieldToScroll = true,
                    ) {
                        Text("取消", style = AmTheme.typography.subhead, color = colors.labelSecondary)
                    }
                }
            },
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
                        color = colors.brandText,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                    )
                }
                BackupStatus(state)
            }
        } else {
            val backupMenuActions = remember {
                persistentListOf(
                    AmContextMenuAction(
                        id = "export_v3",
                        label = "导出备份 (v3)",
                        groupId = 0,
                        testTag = "settings_backup_menu_export_v3",
                    ),
                    AmContextMenuAction(
                        id = "export_v2",
                        label = "导出兼容备份 (v2)",
                        groupId = 0,
                        testTag = "settings_backup_export_v2",
                    ),
                    AmContextMenuAction(
                        id = "import",
                        label = "从备份恢复",
                        groupId = 1,
                        testTag = "settings_backup_import",
                    ),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsSectionHeader("备份与恢复")
                AmCard(shape = ContinuousRoundedRectangle(18.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        SettingsLiquidActionMenuRow(
                            title = "备份与恢复",
                            currentValue = if (state is BackupState.Working) "处理中…" else "操作",
                            trailingIcon = AmIcons.MoreHorizontal,
                            actions = backupMenuActions,
                            onAction = { action ->
                                when (action.id) {
                                    "export_v3" -> model.chooseFile {
                                        exportPicker.launch("WeiloX_backup_v3.json")
                                    }
                                    "export_v2" -> model.requestV2Export { fileName ->
                                        exportPicker.launch(fileName)
                                    }
                                    "import" -> launchImport()
                                }
                            },
                            triggerTestTag = "settings_backup_export",
                            anchorId = "settings_backup_actions",
                            enabled = state.canChooseFile,
                        )
                        BackupStatus(state)
                    }
                }
            }
        }
    }
}

@Composable
internal fun rememberBackupImportTrigger(key: String = "serverManagerBackup"): Pair<() -> Unit, @Composable () -> Unit> {
    val model: BackupViewModel = viewModel(key = key)
    val state by model.state.collectAsStateWithLifecycle()
    val colors = AmTheme.colors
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
            title = { Text("恢复备份（v${payload.schemaVersion}）", color = colors.labelPrimary) },
            text = {
                Text(
                    if (payload.schemaVersion == 1) {
                        "这份旧版 v1 备份可以恢复偏好设置，但没有服务器密码。请重新添加服务器。"
                    } else {
                        buildString {
                            append("将导入 ${payload.servers.size - localCount} 台在线服务器及其凭据，并应用备份中的偏好设置。相同 ID 的来源将被更新。")
                            if (localCount > 0) append("另有 $localCount 个本地音乐库，重装后需重新授权文件夹。")
                        }
                    },
                    color = colors.labelSecondary,
                )
            },
            confirmButton = {
                WeiloMochiButton(
                    onClick = model::confirmRestore,
                    style = MochiButtonStyle.Text,
                    minHeight = 40.dp,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    yieldToScroll = true,
                ) {
                    Text("恢复", style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), color = colors.brandText)
                }
            },
            dismissButton = {
                WeiloMochiButton(
                    onClick = model::dismiss,
                    style = MochiButtonStyle.Text,
                    minHeight = 40.dp,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    yieldToScroll = true,
                ) {
                    Text("取消", style = AmTheme.typography.subhead, color = colors.labelSecondary)
                }
            },
        )
    }

    val statusContent: @Composable () -> Unit = {
        if (state is BackupState.Working || state is BackupState.Notice) {
            BackupStatus(state)
        }
    }
    return launchImport to statusContent
}

@Composable
private fun BackupStatus(state: BackupState) {
    val status = when (state) {
        is BackupState.Working -> state.message
        is BackupState.Notice -> state.message
        else -> return
    }
    if (state is BackupState.Working) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeiloMochiActivityIndicator(
                size = 16.dp,
                color = AmTheme.colors.brandPrimary,
            )
            Text(
                status,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = AmTheme.typography.subhead,
                color = AmTheme.colors.labelPrimary,
            )
        }
    } else {
        Text(
            status,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = AmTheme.typography.subhead,
            color = if (state is BackupState.Notice && state.isError) AmTheme.colors.destructive else AmTheme.colors.labelPrimary,
        )
    }
}
