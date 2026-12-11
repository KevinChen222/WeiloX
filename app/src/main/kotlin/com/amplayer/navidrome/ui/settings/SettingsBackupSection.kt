package com.amplayer.navidrome.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.ServerKind
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.MochiDialogActionRole

/** Register SAF callbacks at screen level so scrolling the entry off-screen cannot unregister them. */
@Composable
internal fun rememberSettingsBackupSection(onboarding: Boolean = false): @Composable () -> Unit {
    val model: BackupViewModel = viewModel(key = if (onboarding) "onboardingBackup" else "settingsBackup")
    val state by model.state.collectAsStateWithLifecycle()
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), model::exportTo)
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), model::readFrom)
    val snapshotExportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/gzip"),
        model::exportRecoSnapshotTo,
    )
    val launchImport = {
        model.chooseFile { importPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
    }

    BackupRestoreConfirmDialog(
        pending = state as? BackupState.ConfirmImport,
        includeEndpointSummary = true,
        onConfirm = model::confirmRestore,
        onDismiss = model::dismiss,
    )

    val pendingDowngrade = state as? BackupState.ConfirmV2Downgrade
    var lastDowngrade by remember { mutableStateOf<BackupState.ConfirmV2Downgrade?>(null) }
    if (pendingDowngrade != null) {
        lastDowngrade = pendingDowngrade
    }
    val downgradeExportV5Label = stringResource(R.string.settings_backup_downgrade_export_v5)
    val downgradeExportV2Label = stringResource(R.string.settings_backup_downgrade_export_v2)
    lastDowngrade?.let { downgrade ->
        WeiloMochiDialog(
            visible = pendingDowngrade != null,
            onDismissRequest = model::dismiss,
            title = "无法无损降级为 v2 备份",
            message = formatV2DowngradeWarningMessage(downgrade.issues),
            actions = listOf(
                weiloDialogAction(
                    label = downgradeExportV5Label,
                    role = MochiDialogActionRole.Primary,
                    onClick = {
                        model.confirmV2DowngradeChoice(exportAsFull = true) { fileName ->
                            exportPicker.launch(fileName)
                        }
                    },
                ),
                weiloDialogAction(
                    label = downgradeExportV2Label,
                    role = MochiDialogActionRole.Default,
                    onClick = {
                        model.confirmV2DowngradeChoice(exportAsFull = false) { fileName ->
                            exportPicker.launch(fileName)
                        }
                    },
                ),
                weiloDialogAction(
                    label = "取消",
                    role = MochiDialogActionRole.Cancel,
                ),
            ),
        )
    }

    return {
        if (onboarding) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                WeiloMochiListCard(
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    WeiloMochiListButton(
                        text = "导入备份",
                        onClick = launchImport,
                        modifier = Modifier.testTag("onboarding_backup_import"),
                    )
                }
                BackupStatus(state)
            }
        } else {
            val exportV5Label = stringResource(R.string.settings_backup_menu_export_v5)
            val exportV2Label = stringResource(R.string.settings_backup_menu_export_v2)
            val importLabel = stringResource(R.string.settings_backup_menu_import)
            val recoSnapshotTitle = stringResource(R.string.settings_reco_snapshot_export_title)
            val recoSnapshotSubtitle = stringResource(R.string.settings_reco_snapshot_export_subtitle)
            val backupMenuActions = remember(exportV5Label, exportV2Label, importLabel) {
                persistentListOf(
                    AmContextMenuAction(
                        id = "export_v5",
                        label = exportV5Label,
                        groupId = 0,
                        testTag = "settings_backup_menu_export_v5",
                    ),
                    AmContextMenuAction(
                        id = "export_v2",
                        label = exportV2Label,
                        groupId = 0,
                        testTag = "settings_backup_export_v2",
                    ),
                    AmContextMenuAction(
                        id = "import",
                        label = importLabel,
                        groupId = 1,
                        testTag = "settings_backup_import",
                    ),
                )
            }
            WeiloMochiListSection(header = "备份与恢复") {
                SettingsLiquidActionMenuRow(
                    title = "备份与恢复",
                    currentValue = if (state is BackupState.Working) "处理中…" else "操作",
                    trailingIcon = AmIcons.MoreHorizontal,
                    actions = backupMenuActions,
                    onAction = { action ->
                        when (action.id) {
                            "export_v5" -> model.chooseFile {
                                exportPicker.launch("WeiloX_backup_v5.json")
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
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                WeiloMochiListRow(
                    title = recoSnapshotTitle,
                    subtitle = recoSnapshotSubtitle,
                    chevron = true,
                    enabled = state.canChooseFile,
                    modifier = Modifier.testTag("settings_reco_snapshot_export"),
                    onClick = {
                        model.requestRecoSnapshotExport { suggestedName ->
                            snapshotExportPicker.launch(suggestedName)
                        }
                    },
                )
                if (state is BackupState.Working || state is BackupState.Notice) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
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
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), model::readFrom)
    val launchImport = {
        model.chooseFile { importPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
    }

    BackupRestoreConfirmDialog(
        pending = state as? BackupState.ConfirmImport,
        includeEndpointSummary = false,
        onConfirm = model::confirmRestore,
        onDismiss = model::dismiss,
    )

    val statusContent: @Composable () -> Unit = {
        if (state is BackupState.Working || state is BackupState.Notice) {
            BackupStatus(state)
        }
    }
    return launchImport to statusContent
}

@Composable
private fun BackupRestoreConfirmDialog(
    pending: BackupState.ConfirmImport?,
    includeEndpointSummary: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    var lastPending by remember { mutableStateOf<BackupState.ConfirmImport?>(null) }
    if (pending != null) {
        lastPending = pending
    }
    val payload = lastPending?.payload ?: return
    val localCount = payload.servers.count { it.kindName == ServerKind.LOCAL_FOLDER.name }
    val remoteCount = payload.servers.count { it.kindName == ServerKind.SUBSONIC.name }
    val totalListeningEvents = payload.listeningProfiles.sumOf { it.events.size }
    val listeningSuffix = if (totalListeningEvents > 0) {
        stringResource(R.string.settings_backup_restore_listening_suffix, totalListeningEvents)
    } else {
        ""
    }
    val pluginManifestCount = payload.plugins.size
    val pluginsSuffix = if (pluginManifestCount > 0) {
        stringResource(R.string.settings_backup_restore_plugins_suffix, pluginManifestCount)
    } else {
        ""
    }
    val totalEndpoints = if (includeEndpointSummary) {
        payload.servers
            .filter { it.kindName == ServerKind.SUBSONIC.name }
            .sumOf { profile ->
                if (profile.endpoints.isNotEmpty()) profile.endpoints.size
                else 1 + profile.fallbackUrls.ifEmpty { listOfNotNull(profile.fallbackUrl) }.size
            }
    } else {
        remoteCount
    }
    val message = if (payload.schemaVersion == 1) {
        "这份旧版 v1 备份可以恢复偏好设置，但没有服务器密码。请重新添加服务器。"
    } else {
        buildString {
            append("将导入 $remoteCount 台在线服务器")
            if (includeEndpointSummary && totalEndpoints > remoteCount) {
                append("（共 $totalEndpoints 条连接线路）")
            }
            append("及其凭据，并应用备份中的偏好设置。相同 ID 的来源将被更新。")
            if (localCount > 0) append("另有 $localCount 个本地音乐库，重装后需重新授权文件夹。")
            if (listeningSuffix.isNotEmpty()) append(listeningSuffix)
            if (pluginsSuffix.isNotEmpty()) append(pluginsSuffix)
        }
    }
    WeiloMochiDialog(
        visible = pending != null,
        onDismissRequest = onDismiss,
        title = "恢复备份（v${payload.schemaVersion}）",
        message = message,
        actions = listOf(
            weiloDialogAction(
                label = "取消",
                role = MochiDialogActionRole.Cancel,
            ),
            weiloDialogAction(
                label = "恢复",
                role = MochiDialogActionRole.Primary,
                onClick = onConfirm,
            ),
        ),
    )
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
