package com.amplayer.navidrome.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.local.LocalFolderLibraryManager
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.ImmutableList

@Immutable
data class PendingTofuCertificate(
    val draft: ServerDraft,
    val sha256Fingerprint: String,
    val subject: String,
    val issuer: String,
)

@Immutable
data class ServerFormUiState(
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null,
    val pendingTofuCert: PendingTofuCertificate? = null,
)

@Composable
fun ServerManagementScreen(
    servers: ImmutableList<ServerConfig>,
    activeServerId: ServerId?,
    formState: ServerFormUiState,
    onBack: () -> Unit,
    onSubmitDraft: (ServerDraft) -> Unit,
    onConfirmTofuCert: () -> Unit,
    onDismissTofuCert: () -> Unit,
    onSelectServer: (ServerId) -> Unit,
    onDeleteServer: (ServerId) -> Unit,
    onSelectLocalFolder: (folderUri: String, existingId: ServerId?) -> Unit = { _, _ -> },
    onAppendLocalFolder: (folderUri: String, targetId: ServerId) -> Unit = { _, _ -> },
    onRescanLocalFolder: (ServerConfig) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    // Keep the list state above the subpage so returning restores the previous position.
    var showAddServer by rememberSaveable { mutableStateOf(false) }
    val onPageBack: () -> Unit = {
        if (showAddServer) {
            showAddServer = false
        } else {
            onBack()
        }
    }
    BackHandler(onBack = onPageBack)

    val context = LocalContext.current
    var pendingReplaceLocalId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingAppendLocalId by rememberSaveable { mutableStateOf<String?>(null) }
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        val replaceId = pendingReplaceLocalId?.let { ServerId(it) }
        val appendId = pendingAppendLocalId?.let { ServerId(it) }
        pendingReplaceLocalId = null
        pendingAppendLocalId = null
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            if (appendId != null) {
                onAppendLocalFolder(treeUri.toString(), appendId)
            } else {
                onSelectLocalFolder(treeUri.toString(), replaceId)
            }
        }
    }

    if (showAddServer) {
        AddServerScreen(
            formState = formState,
            onBack = onPageBack,
            onSubmitDraft = onSubmitDraft,
            onConfirmTofuCert = onConfirmTofuCert,
            onDismissTofuCert = onDismissTofuCert,
            modifier = modifier,
        )
        return
    }

    val colors = LocalAmM0Colors.current
    val cardShape = ContinuousRoundedRectangle(16.dp)
    val buttonShape = ContinuousRoundedRectangle(12.dp)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgGrouped)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        ServerPageTopBar(
            title = "服务器与本地音乐",
            onBack = onPageBack,
            backTag = "server_back_button",
            onAddServer = { showAddServer = true },
        )
        HorizontalDivider(thickness = 0.5.dp, color = colors.separatorHairline)

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .testTag("server_management_list"),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (servers.isNotEmpty()) {
                item(key = "saved_servers_header") {
                    Text(
                        text = "已保存曲库 (${servers.size})",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.labelPrimary,
                    )
                }

                items(items = servers, key = { it.id.value }) { server ->
                    val isActive = server.id == activeServerId
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(cardShape)
                            .background(colors.surfaceCard, cardShape)
                            .border(
                                width = if (isActive) 1.dp else 0.5.dp,
                                color = if (isActive) colors.brandPrimary else colors.cardBorder,
                                shape = cardShape,
                            )
                            .clickable { onSelectServer(server.id) }
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .background(
                                        if (isActive) colors.brandPrimary else colors.labelTertiary,
                                        CircleShape,
                                    ),
                            )
                            Text(
                                text = server.name,
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.labelPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (server.isLocalFolder) {
                                Box(
                                    modifier = Modifier
                                        .clip(ContinuousCapsule)
                                        .background(colors.surfaceElevated, ContinuousCapsule)
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                ) {
                                    Text(
                                        text = "本地",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.labelSecondary,
                                    )
                                }
                            }
                            if (isActive) {
                                Box(
                                    modifier = Modifier
                                        .clip(ContinuousCapsule)
                                        .background(colors.brandContainer, ContinuousCapsule)
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                ) {
                                    Text(
                                        text = "当前使用",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.brandPrimary,
                                    )
                                }
                            }
                            Text(
                                text = "删除",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.labelSecondary,
                                modifier = Modifier
                                    .clip(ContinuousRoundedRectangle(6.dp))
                                    .clickable { onDeleteServer(server.id) }
                                    .padding(horizontal = 6.dp, vertical = 3.dp),
                            )
                        }
                        Text(
                            text = if (server.isLocalFolder) {
                                LocalFolderLibraryManager.formatFolderSubtitle(server.primaryUrl)
                            } else {
                                "${server.username} @ ${server.primaryUrl}"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.labelSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (server.isLocalFolder) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "+ 添加文件夹",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.brandPrimary,
                                    modifier = Modifier
                                        .clip(ContinuousRoundedRectangle(6.dp))
                                        .clickable {
                                            pendingReplaceLocalId = null
                                            pendingAppendLocalId = server.id.value
                                            folderPickerLauncher.launch(null)
                                        }
                                        .padding(vertical = 2.dp),
                                )
                                Text(
                                    text = "重新扫描",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.brandPrimary,
                                    modifier = Modifier
                                        .clip(ContinuousRoundedRectangle(6.dp))
                                        .clickable { onRescanLocalFolder(server) }
                                        .padding(vertical = 2.dp),
                                )
                                Text(
                                    text = "重置文件夹",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.labelSecondary,
                                    modifier = Modifier
                                        .clip(ContinuousRoundedRectangle(6.dp))
                                        .clickable {
                                            pendingAppendLocalId = null
                                            pendingReplaceLocalId = server.id.value
                                            folderPickerLauncher.launch(null)
                                        }
                                        .padding(vertical = 2.dp),
                                )
                            }
                        } else {
                            val capSummary = buildList {
                                if (server.capabilities.isOpenSubsonic) add("OpenSubsonic")
                                server.capabilities.serverType?.let { add(it) }
                                if (server.capabilities.supportsFormPost) add("formPost")
                                if (server.capabilities.supportsTranscodeOffset) add("transcodeOffset")
                                if (server.capabilities.supportsSongLyrics) add("songLyrics")
                                if (server.hasPinnedCertificate) add("TOFU TLS")
                            }.joinToString(" · ")
                            if (capSummary.isNotEmpty()) {
                                Text(
                                    text = capSummary,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.brandPrimary,
                                )
                            }
                        }
                    }
                }
            }

            item(key = "local_music_folder_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(colors.surfaceCard, cardShape)
                        .border(0.5.dp, colors.cardBorder, cardShape)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "本地音乐模式",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.labelPrimary,
                    )
                    Text(
                        text = "选择一个或多个本地文件夹，自动汇总扫描歌曲与同名 LRC 歌词",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.labelSecondary,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("add_local_folder_button")
                            .clip(buttonShape)
                            .background(colors.brandContainer, buttonShape)
                            .clickable {
                                pendingReplaceLocalId = null
                                pendingAppendLocalId = null
                                folderPickerLauncher.launch(null)
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "新建本地音乐库",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.brandPrimary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            // Local folder operations also report failures through the shared form state.
            formState.errorMessage?.takeIf { it.isNotBlank() }?.let { message ->
                item(key = "server_management_error") { ServerFormError(message) }
            }
        }
    }
}

@Composable
internal fun ServerPageTopBar(
    title: String,
    onBack: () -> Unit,
    backTag: String,
    onAddServer: (() -> Unit)? = null,
) {
    val colors = LocalAmM0Colors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .background(colors.surfaceCard)
            .padding(horizontal = 16.dp),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .height(48.dp)
                .testTag(backTag)
                .clickable(role = Role.Button, onClick = onBack)
                .padding(horizontal = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("‹ 返回", style = MaterialTheme.typography.titleMedium, color = colors.brandPrimary)
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = colors.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 64.dp),
        )
        if (onAddServer != null) {
            IconButton(
                onClick = onAddServer,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .testTag("add_server_button"),
            ) {
                Icon(AmIcons.Plus, contentDescription = "添加服务器", tint = colors.brandPrimary)
            }
        }
    }
}
