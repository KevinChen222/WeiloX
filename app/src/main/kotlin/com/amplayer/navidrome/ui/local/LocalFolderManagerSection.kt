package com.amplayer.navidrome.ui.local

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.local.LocalFolderScanStatus
import com.amplayer.navidrome.local.LocalFolderStats
import com.kyant.capsule.ContinuousCapsule
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text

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
            notice = context.getString(com.amplayer.navidrome.R.string.local_folder_notice_state_changed)
            return@rememberLauncherForActivityResult
        }
        if (treeUri.scheme != ContentResolver.SCHEME_CONTENT || treeUri.authority.isNullOrEmpty() ||
            !DocumentsContract.isTreeUri(treeUri)
        ) {
            notice = context.getString(com.amplayer.navidrome.R.string.local_folder_notice_pick_grantable)
            return@rememberLauncherForActivityResult
        }
        val folderUri = treeUri.toString()
        val selection = localFolderSelection(folders, folderUri)
        if (!persistFolderReadPermission(context.contentResolver, treeUri)) {
            notice = context.getString(com.amplayer.navidrome.R.string.local_folder_notice_persist_permission_failed)
            return@rememberLauncherForActivityResult
        }
        when (selection) {
            LocalFolderSelection.ADD -> requestChange(LocalFolderChange(folderUri, true)) { onAddFolder(folderUri) }
            LocalFolderSelection.ENABLE -> requestChange(LocalFolderChange(folderUri, true)) {
                onToggleFolderEnabled(folderUri, true)
            }
            LocalFolderSelection.RESCAN_AFTER_GRANT -> onRescan()
            LocalFolderSelection.ALREADY_ADDED -> notice = context.getString(com.amplayer.navidrome.R.string.local_folder_notice_already_added)
        }
    }

    WeiloMochiListCard(
        showDividers = false, animateHeight = false,
        modifier = modifier.fillMaxWidth().testTag("local_folder_manager_card").automationTarget("servers.local.folders.card"),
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
                        text = androidx.compose.ui.res.stringResource(
                            com.amplayer.navidrome.R.string.local_folder_configured_header,
                            folders.size,
                        ),
                        style = AmTheme.typography.headline,
                        color = colors.labelPrimary,
                    )
                    Text(
                        text = when {
                            folders.isEmpty() -> androidx.compose.ui.res.stringResource(
                                com.amplayer.navidrome.R.string.local_folder_summary_empty,
                            )
                            isScanning -> androidx.compose.ui.res.stringResource(
                                com.amplayer.navidrome.R.string.local_folder_summary_scanning,
                                enabledCount,
                            )
                            enabledCount == 0 -> androidx.compose.ui.res.stringResource(
                                com.amplayer.navidrome.R.string.local_folder_summary_all_disabled,
                            )
                            readyCount == enabledCount -> androidx.compose.ui.res.stringResource(
                                com.amplayer.navidrome.R.string.local_folder_summary_ready,
                                enabledCount,
                                folders.size,
                                readySongs,
                            )
                            else -> androidx.compose.ui.res.stringResource(
                                com.amplayer.navidrome.R.string.local_folder_summary_partial,
                                enabledCount,
                                folders.size,
                                readyCount,
                            )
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
                WeiloMochiButton(
                    onClick = {
                        if (pending == null && pickerSnapshot == null) {
                            notice = null
                            pickerSnapshot = folderSnapshot
                            try {
                                addFolderLauncher.launch(null)
                            } catch (_: ActivityNotFoundException) {
                                pickerSnapshot = null
                                notice = context.getString(com.amplayer.navidrome.R.string.local_folder_picker_open_failed)
                            } catch (_: SecurityException) {
                                pickerSnapshot = null
                                notice = context.getString(com.amplayer.navidrome.R.string.local_folder_picker_open_failed)
                            }
                        }
                    },
                    enabled = !busy,
                    style = MochiButtonStyle.Tonal,
                    minHeight = 42.dp,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    yieldToScroll = true,
                    modifier = Modifier.weight(1f).testTag("local_folder_add_button").automationTarget("servers.local.folders.add", enabled = !busy),
                ) {
                    Text(
                        text = if (folders.isEmpty()) {
                            androidx.compose.ui.res.stringResource(com.amplayer.navidrome.R.string.local_folder_add_first)
                        } else {
                            androidx.compose.ui.res.stringResource(com.amplayer.navidrome.R.string.local_folder_add_more)
                        },
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = if (busy) colors.labelTertiary else colors.brandText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                WeiloMochiButton(
                    onClick = {
                        if (pending == null && pickerSnapshot == null) {
                            notice = null
                            onRescan()
                        }
                    },
                    enabled = canRescan,
                    style = MochiButtonStyle.Outlined,
                    minHeight = 42.dp,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    yieldToScroll = true,
                    modifier = Modifier.weight(1f).testTag("local_folder_rescan_button").automationTarget("servers.local.folders.rescan", enabled = canRescan, onClick = onRescan),
                ) {
                    if (isScanning) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WeiloMochiActivityIndicator(
                                size = 14.dp,
                                color = colors.brandPrimary,
                            )
                            Text(
                                text = androidx.compose.ui.res.stringResource(com.amplayer.navidrome.R.string.local_folder_scanning),
                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                                color = colors.labelSecondary,
                            )
                        }
                    } else {
                        Text(
                            text = androidx.compose.ui.res.stringResource(com.amplayer.navidrome.R.string.local_folder_rescan),
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                            color = if (canRescan) colors.labelPrimary else colors.labelTertiary,
                        )
                    }
                }
            }
            val statusNotice = when {
                pending != null -> androidx.compose.ui.res.stringResource(com.amplayer.navidrome.R.string.local_folder_pending_update)
                notice != null -> notice
                unconfirmed?.isAppliedTo(folders) == false -> androidx.compose.ui.res.stringResource(
                    com.amplayer.navidrome.R.string.local_folder_unconfirmed_change,
                )
                unavailableCount > 0 && !isScanning -> androidx.compose.ui.res.stringResource(
                    com.amplayer.navidrome.R.string.local_folder_unavailable_notice,
                    unavailableCount,
                )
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
        LocalFolderScanStatus.SCANNING -> if (isScanning) {
            androidx.compose.ui.res.stringResource(com.amplayer.navidrome.R.string.local_folder_scanning)
        } else {
            androidx.compose.ui.res.stringResource(com.amplayer.navidrome.R.string.local_folder_status_waiting_result)
        }
        LocalFolderScanStatus.READY -> androidx.compose.ui.res.stringResource(
            com.amplayer.navidrome.R.string.local_folder_status_song_count,
            folder.songCount,
        )
        LocalFolderScanStatus.DISABLED -> androidx.compose.ui.res.stringResource(
            com.amplayer.navidrome.R.string.local_folder_status_disabled,
        )
        LocalFolderScanStatus.PENDING_RECONNECT -> androidx.compose.ui.res.stringResource(
            com.amplayer.navidrome.R.string.local_folder_status_pending_reconnect,
        )
        LocalFolderScanStatus.IDLE -> androidx.compose.ui.res.stringResource(
            com.amplayer.navidrome.R.string.local_folder_status_idle,
        )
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
    val toggleContentDesc = androidx.compose.ui.res.stringResource(
        com.amplayer.navidrome.R.string.local_folder_toggle_cd,
        folder.displayName,
    )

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
            WeiloMochiButton(
                onClick = onRemove,
                enabled = actionsEnabled,
                style = MochiButtonStyle.Text,
                destructive = true,
                minHeight = 36.dp,
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                yieldToScroll = true,
                modifier = Modifier.testTag("local_folder_remove_${folder.uri}"),
            ) {
                Text(
                    text = androidx.compose.ui.res.stringResource(com.amplayer.navidrome.R.string.local_folder_remove),
                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
                    color = if (actionsEnabled) colors.destructive else colors.labelTertiary,
                )
            }
        }

        WeiloMochiSwitch(
            checked = folder.enabled,
            onCheckedChange = onToggleEnabled,
            enabled = actionsEnabled,
            modifier = Modifier.semantics {
                contentDescription = toggleContentDesc
            },
        )
    }
}
