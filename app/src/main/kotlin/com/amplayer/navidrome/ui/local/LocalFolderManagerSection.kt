package com.amplayer.navidrome.ui.local

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmCard
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.local.LocalFolderScanStatus
import com.amplayer.navidrome.local.LocalFolderStats
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private const val FolderChangeTimeoutMillis = 5_000L

/** A request is confirmed by the caller's persisted folder list. */
internal data class LocalFolderChange(val uri: String, val expectedEnabled: Boolean?) {
    fun isAppliedTo(folders: List<LocalFolderStats>): Boolean =
        folders.firstOrNull { it.uri == uri }?.enabled == expectedEnabled
}

/**
 * Signal emitted only after the user genuinely confirms folder removal in the unified
 * confirmation overlay, allowing [LocalFolderManagerCard] to enter busy/pending tracking without
 * starting a premature timeout before confirmation.
 */
@Immutable
data class ConfirmedLocalFolderRemoval(
    val uri: String,
    val requestId: Long,
)

internal fun pendingChangeForConfirmedRemoval(
    removal: ConfirmedLocalFolderRemoval?,
    lastHandledRequestId: Long,
    folders: List<LocalFolderStats>,
): LocalFolderChange? {
    if (removal == null || removal.requestId <= lastHandledRequestId) return null
    val change = LocalFolderChange(removal.uri, null)
    return change.takeUnless { it.isAppliedTo(folders) }
}

internal enum class LocalFolderSelection {
    ADD,
    ENABLE,
    ALREADY_ADDED,
    RESCAN_AFTER_GRANT,
}

internal fun localFolderSelection(folders: List<LocalFolderStats>, uri: String): LocalFolderSelection {
    val existing = folders.firstOrNull { it.uri == uri } ?: return LocalFolderSelection.ADD
    return when {
        !existing.enabled -> LocalFolderSelection.ENABLE
        existing.status == LocalFolderScanStatus.PENDING_RECONNECT -> LocalFolderSelection.RESCAN_AFTER_GRANT
        else -> LocalFolderSelection.ALREADY_ADDED
    }
}

/**
 * Reusable multi-folder management card for Local Music Folder mode.
 *
 * Allows users to append additional SAF directories without wiping existing ones, view each
 * folder's path, scan status, and track count, toggle folders on/off, remove individual folders,
 * and trigger an immediate library rescan.
 */
@Composable
fun LocalFolderManagerCard(
    folders: ImmutableList<LocalFolderStats>,
    isScanning: Boolean,
    onAddFolder: (folderUri: String) -> Unit,
    onToggleFolderEnabled: (folderUri: String, enabled: Boolean) -> Unit,
    onRemoveFolder: (folderUri: String) -> Unit,
    onRescan: () -> Unit,
    modifier: Modifier = Modifier,
    confirmedRemoval: ConfirmedLocalFolderRemoval? = null,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val cardShape = ContinuousRoundedRectangle(18.dp)
    val buttonShape = ContinuousRoundedRectangle(12.dp)

    val folderSnapshot = remember(folders) { ArrayList(folders.map { "${it.enabled}:${it.uri}" }) }
    val latestFolders by rememberUpdatedState(folders)
    var pickerSnapshot by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var pending by remember { mutableStateOf<LocalFolderChange?>(null) }
    var unconfirmed by remember { mutableStateOf<LocalFolderChange?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var handledRemovalId by remember { mutableLongStateOf(confirmedRemoval?.requestId ?: 0L) }
    val busy = isScanning || pending != null || pickerSnapshot != null
    val enabledCount = folders.count { it.enabled }
    val readyCount = folders.count { it.enabled && it.status == LocalFolderScanStatus.READY }
    val unavailableCount = folders.count { it.enabled && it.status == LocalFolderScanStatus.PENDING_RECONNECT }
    val readySongs = folders.filter { it.enabled && it.status == LocalFolderScanStatus.READY }.sumOf { it.songCount }
    val canRescan = !busy && enabledCount > 0

    fun requestChange(change: LocalFolderChange, request: () -> Unit) {
        if (isScanning || pending != null || change.isAppliedTo(folders)) return
        notice = null
        unconfirmed = null
        pending = change
        request()
    }

    LaunchedEffect(confirmedRemoval?.requestId) {
        val removal = confirmedRemoval ?: return@LaunchedEffect
        val nextPending = pendingChangeForConfirmedRemoval(
            removal = removal,
            lastHandledRequestId = handledRemovalId,
            folders = latestFolders,
        )
        handledRemovalId = maxOf(handledRemovalId, removal.requestId)
        if (nextPending != null) {
            notice = null
            unconfirmed = null
            pending = nextPending
        }
    }

    LaunchedEffect(pending) {
        val change = pending ?: return@LaunchedEffect
        val applied = withTimeoutOrNull(FolderChangeTimeoutMillis) {
            snapshotFlow { change.isAppliedTo(latestFolders) }.first { it }
        } == true
        if (!applied && !change.isAppliedTo(latestFolders)) {
            unconfirmed = change
        }
        pending = null
    }
    LaunchedEffect(unconfirmed, folderSnapshot) {
        if (unconfirmed?.isAppliedTo(folders) == true) unconfirmed = null
    }

    val addFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        val requestedSnapshot = pickerSnapshot
        pickerSnapshot = null
        if (treeUri == null || requestedSnapshot == null) return@rememberLauncherForActivityResult
        if (requestedSnapshot != folderSnapshot || isScanning || pending != null) {
            notice = "目录状态已变化，请重新选择。"
            return@rememberLauncherForActivityResult
        }
        if (treeUri.scheme != ContentResolver.SCHEME_CONTENT || treeUri.authority.isNullOrEmpty() ||
            !DocumentsContract.isTreeUri(treeUri)
        ) {
            notice = "请选择可授权的本地音乐文件夹。"
            return@rememberLauncherForActivityResult
        }
        val folderUri = treeUri.toString()
        val selection = localFolderSelection(folders, folderUri)
        if (!persistFolderReadPermission(context.contentResolver, treeUri)) {
            notice = "无法保存此目录的读取权限，请重新授权。"
            return@rememberLauncherForActivityResult
        }
        when (selection) {
            LocalFolderSelection.ADD -> requestChange(LocalFolderChange(folderUri, true)) { onAddFolder(folderUri) }
            LocalFolderSelection.ENABLE -> requestChange(LocalFolderChange(folderUri, true)) {
                onToggleFolderEnabled(folderUri, true)
            }
            LocalFolderSelection.RESCAN_AFTER_GRANT -> onRescan()
            LocalFolderSelection.ALREADY_ADDED -> notice = "此目录已添加。"
        }
    }

    AmCard(
        shape = cardShape,
        modifier = modifier
            .fillMaxWidth()
            .testTag("local_folder_manager_card"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "已配置音乐目录 (${folders.size})",
                        style = AmTheme.typography.headline,
                        color = colors.labelPrimary,
                    )
                    Text(
                        text = when {
                            folders.isEmpty() -> "添加本地文件夹以建立音乐库"
                            isScanning -> "正在扫描 $enabledCount 个已启用目录…"
                            enabledCount == 0 -> "所有目录均已停用"
                            readyCount == enabledCount -> "已启用 $enabledCount/${folders.size} 个目录 · 共 $readySongs 首"
                            else -> "已启用 $enabledCount/${folders.size} 个目录 · $readyCount 个已扫描"
                        },
                        style = AmTheme.typography.caption1.tabularNumbers,
                        color = colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (folders.isNotEmpty()) {
                AmHairlineDivider()
                Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    folders.forEachIndexed { index, folder ->
                        LocalFolderItemRow(
                            folder = folder,
                            onToggleEnabled = { checked ->
                                requestChange(LocalFolderChange(folder.uri, checked)) {
                                    onToggleFolderEnabled(folder.uri, checked)
                                }
                            },
                            onRemove = {
                                if (!busy) {
                                    notice = null
                                    unconfirmed = null
                                    onRemoveFolder(folder.uri)
                                }
                            },
                            actionsEnabled = !busy,
                            isScanning = isScanning,
                        )
                        if (index < folders.lastIndex) {
                            AmHairlineDivider()
                        }
                    }
                }
            }

            AmHairlineDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .testTag("local_folder_add_button")
                        .clip(buttonShape)
                        .background(colors.brandContainer, buttonShape)
                        .clickable(enabled = !busy) {
                            if (pending == null && pickerSnapshot == null) {
                                notice = null
                                pickerSnapshot = folderSnapshot
                                try {
                                    addFolderLauncher.launch(null)
                                } catch (_: ActivityNotFoundException) {
                                    pickerSnapshot = null
                                    notice = "无法打开系统文件夹选择器。"
                                } catch (_: SecurityException) {
                                    pickerSnapshot = null
                                    notice = "无法打开系统文件夹选择器。"
                                }
                            }
                        }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (folders.isEmpty()) "+ 添加音乐文件夹" else "+ 添加文件夹",
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = if (busy) colors.labelTertiary else colors.brandText,
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .testTag("local_folder_rescan_button")
                        .clip(buttonShape)
                        .background(colors.surfaceElevated, buttonShape)
                        .clickable(enabled = canRescan) {
                            if (pending == null && pickerSnapshot == null) {
                                notice = null
                                onRescan()
                            }
                        }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isScanning) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = colors.brandPrimary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "扫描中…",
                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                                color = colors.labelSecondary,
                            )
                        }
                    } else {
                        Text(
                            text = "重新扫描",
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                            color = if (canRescan) colors.labelPrimary else colors.labelTertiary,
                        )
                    }
                }
            }
            val statusNotice = when {
                pending != null -> "正在等待目录更新…"
                notice != null -> notice
                unconfirmed?.isAppliedTo(folders) == false -> "暂未确认目录变更，请查看列表后重试。"
                unavailableCount > 0 && !isScanning -> "有 $unavailableCount 个目录待重连，已保留上次收录的曲目。重新连接存储设备或选择同一目录授权后重扫。"
                else -> null
            }
            if (statusNotice != null) {
                Text(
                    text = statusNotice,
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    modifier = Modifier.testTag("local_folder_notice").semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

private fun persistFolderReadPermission(resolver: ContentResolver, treeUri: Uri): Boolean = try {
    resolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    true
} catch (_: SecurityException) {
    false
} catch (_: IllegalArgumentException) {
    false
}

@Composable
fun LocalFolderItemRow(
    folder: LocalFolderStats,
    onToggleEnabled: (Boolean) -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    actionsEnabled: Boolean = true,
    isScanning: Boolean = true,
) {
    val colors = AmTheme.colors
    val status = when {
        !folder.enabled -> LocalFolderScanStatus.DISABLED
        folder.status == LocalFolderScanStatus.DISABLED -> LocalFolderScanStatus.IDLE
        else -> folder.status
    }
    val statusText = when (status) {
        LocalFolderScanStatus.SCANNING -> if (isScanning) "扫描中…" else "等待扫描结果"
        LocalFolderScanStatus.READY -> "${folder.songCount} 首"
        LocalFolderScanStatus.DISABLED -> "已停用"
        LocalFolderScanStatus.PENDING_RECONNECT -> "待重连"
        LocalFolderScanStatus.IDLE -> "待扫描"
    }
    val statusBg = when (status) {
        LocalFolderScanStatus.SCANNING, LocalFolderScanStatus.PENDING_RECONNECT -> colors.brandContainer
        LocalFolderScanStatus.READY -> colors.surfaceElevated
        LocalFolderScanStatus.DISABLED, LocalFolderScanStatus.IDLE -> colors.surfaceElevated.copy(alpha = 0.7f)
    }
    val statusFg = when (status) {
        LocalFolderScanStatus.SCANNING, LocalFolderScanStatus.PENDING_RECONNECT -> colors.brandText
        LocalFolderScanStatus.READY, LocalFolderScanStatus.DISABLED, LocalFolderScanStatus.IDLE -> colors.labelSecondary
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = folder.displayName,
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = if (folder.enabled) colors.labelPrimary else colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Box(
                    modifier = Modifier
                        .clip(ContinuousCapsule)
                        .background(statusBg, ContinuousCapsule)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = statusText,
                        style = AmTheme.typography.badgeMicro.tabularNumbers,
                        color = statusFg,
                    )
                }
            }
            Text(
                text = folder.subtitlePath,
                style = AmTheme.typography.caption1,
                color = colors.labelSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("local_folder_remove_${folder.uri}")
                    .clip(ContinuousRoundedRectangle(6.dp))
                    .clickable(
                        enabled = actionsEnabled,
                        role = Role.Button,
                        onClick = onRemove,
                    )
                    .padding(end = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = "移除此目录",
                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
                    color = if (actionsEnabled) colors.destructive else colors.labelTertiary,
                )
            }
        }

        Switch(
            checked = folder.enabled,
            onCheckedChange = onToggleEnabled,
            enabled = actionsEnabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = colors.brandPrimary,
            ),
            modifier = Modifier.semantics {
                contentDescription = "启用或停用目录 ${folder.displayName}"
            },
        )
    }
}
