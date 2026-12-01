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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.model.AuthMode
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
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val colors = LocalAmM0Colors.current
    val cardShape = ContinuousRoundedRectangle(16.dp)
    val buttonShape = ContinuousRoundedRectangle(12.dp)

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

    var name by rememberSaveable { mutableStateOf("Home Navidrome") }
    var primaryUrl by rememberSaveable { mutableStateOf("") }
    var fallbackUrl by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var secret by rememberSaveable { mutableStateOf("") }
    var authMode by rememberSaveable { mutableStateOf(AuthMode.SUBSONIC_TOKEN_SALT) }
    var allowInsecureHttp by rememberSaveable { mutableStateOf(false) }

    formState.pendingTofuCert?.let { pending ->
        AlertDialog(
            onDismissRequest = onDismissTofuCert,
            containerColor = colors.surfaceCard,
            titleContentColor = colors.labelPrimary,
            textContentColor = colors.labelSecondary,
            title = {
                Text(
                    text = "信任自签 HTTPS 证书（TOFU）",
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "服务端返回了未受系统根证书信任的 TLS 证书。请核对以下 SHA-256 指纹，确认后将按服务器维度永久钉扎：",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "主题：${pending.subject}",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.labelPrimary,
                    )
                    Text(
                        text = "签发者：${pending.issuer}",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.labelPrimary,
                    )
                    Text(
                        text = pending.sha256Fingerprint,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                        color = colors.brandPrimary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ContinuousRoundedRectangle(8.dp))
                            .background(colors.surfaceElevated)
                            .padding(8.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmTofuCert,
                    modifier = Modifier.testTag("server_tofu_confirm_button"),
                ) {
                    Text("信任并重试", color = colors.brandPrimary, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissTofuCert) {
                    Text("取消", color = colors.labelSecondary)
                }
            },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgGrouped)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Inline Apple Music Navigation Bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .background(colors.surfaceCard)
                .padding(horizontal = 16.dp),
        ) {
            Text(
                text = "‹ 返回",
                style = MaterialTheme.typography.titleMedium,
                color = colors.brandPrimary,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .testTag("server_back_button")
                    .clip(ContinuousRoundedRectangle(8.dp))
                    .clickable(onClick = onBack)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
            )
            Text(
                text = "服务器与本地音乐",
                style = MaterialTheme.typography.titleMedium,
                color = colors.labelPrimary,
                modifier = Modifier.align(Alignment.Center),
            )
        }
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

            item(key = "add_server_form") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(colors.surfaceCard, cardShape)
                        .border(0.5.dp, colors.cardBorder, cardShape)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "添加 Navidrome / OpenSubsonic 服务器",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.labelPrimary,
                    )

                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("服务器名称") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_name_input"),
                    )

                    OutlinedTextField(
                        value = primaryUrl,
                        onValueChange = { primaryUrl = it },
                        label = { Text("主地址（支持 /navidrome 子路径）") },
                        placeholder = { Text("https://nas.example.com:4533") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_url_input"),
                    )

                    OutlinedTextField(
                        value = fallbackUrl,
                        onValueChange = { fallbackUrl = it },
                        label = { Text("备用外网地址（可选）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_fallback_url_input"),
                    )

                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("用户名") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_username_input"),
                    )

                    // Auth mode selector
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ContinuousCapsule)
                            .background(colors.surfaceElevated, ContinuousCapsule)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        AuthModeOption(
                            label = "MD5 密码",
                            selected = authMode == AuthMode.SUBSONIC_TOKEN_SALT,
                            onClick = { authMode = AuthMode.SUBSONIC_TOKEN_SALT },
                            modifier = Modifier.weight(1f),
                        )
                        AuthModeOption(
                            label = "API Key",
                            selected = authMode == AuthMode.OPEN_SUBSONIC_API_KEY,
                            onClick = { authMode = AuthMode.OPEN_SUBSONIC_API_KEY },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    OutlinedTextField(
                        value = secret,
                        onValueChange = { secret = it },
                        label = {
                            Text(
                                if (authMode == AuthMode.SUBSONIC_TOKEN_SALT) "密码（Keystore AES-GCM 加密）"
                                else "API Key（Keystore AES-GCM 加密）",
                            )
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_secret_input"),
                    )
                }
            }

            item(key = "add_server_actions") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(colors.surfaceCard, cardShape)
                        .border(0.5.dp, colors.cardBorder, cardShape)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "允许局域网 HTTP 明文连接",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = colors.labelPrimary,
                            )
                            Text(
                                text = "仅建议在家庭内网或 WireGuard/Tailscale 隧道中开启",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.labelSecondary,
                            )
                        }
                        Switch(
                            checked = allowInsecureHttp,
                            onCheckedChange = { allowInsecureHttp = it },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = colors.brandPrimary,
                            ),
                            modifier = Modifier.testTag("server_allow_http_toggle"),
                        )
                    }

                    if (!formState.errorMessage.isNullOrBlank()) {
                        Text(
                            text = formState.errorMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.brandPrimary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("server_error_message")
                                .clip(ContinuousRoundedRectangle(10.dp))
                                .background(colors.brandContainer)
                                .padding(10.dp),
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_save_button")
                            .clip(buttonShape)
                            .background(
                                if (formState.isSubmitting) colors.brandContainer else colors.brandPrimary,
                                buttonShape,
                            )
                            .clickable(enabled = !formState.isSubmitting) {
                                onSubmitDraft(
                                    ServerDraft(
                                        name = name.trim().ifBlank { "Navidrome" },
                                        primaryUrl = primaryUrl.trim(),
                                        fallbackUrl = fallbackUrl.trim().takeIf { it.isNotEmpty() },
                                        username = username.trim(),
                                        secret = secret,
                                        authMode = authMode,
                                        allowInsecureHttp = allowInsecureHttp,
                                    ),
                                )
                            }
                            .padding(vertical = 13.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (formState.isSubmitting) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = colors.brandPrimary,
                                )
                                Text(
                                    text = "正在探测 OpenSubsonic 扩展与鉴权…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.brandPrimary,
                                )
                            }
                        } else {
                            Text(
                                text = "测试连接并保存",
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AuthModeOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalAmM0Colors.current
    Box(
        modifier = modifier
            .clip(ContinuousCapsule)
            .background(if (selected) colors.surfaceCard else Color.Transparent, ContinuousCapsule)
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) colors.brandPrimary else colors.labelSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
