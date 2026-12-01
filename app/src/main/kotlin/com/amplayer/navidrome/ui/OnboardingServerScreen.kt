package com.amplayer.navidrome.ui

import android.content.Intent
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.amplayer.navidrome.R
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.components.AmCard
import com.amplayer.navidrome.core.designsystem.components.AmSegmentedControl
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.local.LocalFolderLibraryManager
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

private val AuthModeLabels: ImmutableList<String> = persistentListOf(
    "MD5 密码",
    "API Key",
)

/**
 * Pure, distraction-free Apple Music first-launch onboarding screen for connecting a Navidrome /
 * OpenSubsonic server (shown whenever no active server is signed in).
 */
@Composable
fun OnboardingServerScreen(
    savedServers: ImmutableList<ServerConfig>,
    formState: ServerFormUiState,
    onSubmitDraft: (ServerDraft) -> Unit,
    onSelectSavedServer: (ServerId) -> Unit,
    onConfirmTofuCert: () -> Unit,
    onDismissTofuCert: () -> Unit,
    onOpenLicenses: () -> Unit,
    onSelectLocalFolder: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val cardShape = ContinuousRoundedRectangle(20.dp)
    val buttonShape = ContinuousRoundedRectangle(14.dp)

    val localFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            onSelectLocalFolder(treeUri.toString())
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
                    style = AmTheme.typography.headline,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "服务端返回了未受系统根证书信任的 TLS 证书。确认后将按服务器维度永久钉扎此 SHA-256 指纹：",
                        style = AmTheme.typography.subhead,
                    )
                    Text(
                        text = "主题：${pending.subject}",
                        style = AmTheme.typography.caption1,
                        color = colors.labelPrimary,
                    )
                    Text(
                        text = "签发者：${pending.issuer}",
                        style = AmTheme.typography.caption1,
                        color = colors.labelPrimary,
                    )
                    Text(
                        text = pending.sha256Fingerprint,
                        style = AmTheme.typography.caption1.tabularNumbers.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        color = colors.brandPrimary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AmShapes.SearchField)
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

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("onboarding_server_screen")
            .background(colors.bgGroupedPrimary)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "onboarding_hero") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp, bottom = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(68.dp)
                        .clip(ContinuousRoundedRectangle(18.dp))
                        .background(
                            Brush.linearGradient(
                                colors = listOf(Color(0xFFFA233B), Color(0xFFFB5C74)),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "♫",
                        fontSize = 34.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                }
                Text(
                    text = stringResource(R.string.welcome_to_app, stringResource(R.string.app_name)),
                    style = AmTheme.typography.title1,
                    color = colors.labelPrimary,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "连接 Navidrome 或 OpenSubsonic 服务器，或选择本地文件夹开始听歌。",
                    style = AmTheme.typography.subhead,
                    color = colors.labelSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }

        if (savedServers.isNotEmpty()) {
            item(key = "onboarding_saved_header") {
                Text(
                    text = "快速登录已保存服务器",
                    style = AmTheme.typography.headline,
                    color = colors.labelPrimary,
                )
            }
            items(items = savedServers, key = { "saved_${it.id.value}" }) { server ->
                AmCard(
                    shape = ContinuousRoundedRectangle(14.dp),
                    onClick = { onSelectSavedServer(server.id) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = server.name,
                                style = AmTheme.typography.headline,
                                color = colors.labelPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (server.isLocalFolder) {
                                    "本地文件夹 · ${LocalFolderLibraryManager.formatFolderSubtitle(server.primaryUrl)}"
                                } else {
                                    "${server.username} @ ${server.primaryUrl}"
                                },
                                style = AmTheme.typography.caption1,
                                color = colors.labelSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = "连接 ›",
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.brandPrimary,
                        )
                    }
                }
            }
        }

        item(key = "add_server_form") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(colors.surfaceCard, cardShape)
                    .border(0.5.dp, colors.glassBorderHighlight, cardShape)
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "添加 Navidrome 服务器",
                    style = AmTheme.typography.headline,
                    color = colors.labelPrimary,
                )

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("服务器名称") },
                    singleLine = true,
                    shape = AmShapes.SearchField,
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
                    shape = AmShapes.SearchField,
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
                    shape = AmShapes.SearchField,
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
                    shape = AmShapes.SearchField,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("server_username_input"),
                )

                AmSegmentedControl(
                    options = AuthModeLabels,
                    selectedIndex = if (authMode == AuthMode.SUBSONIC_TOKEN_SALT) 0 else 1,
                    onSelectIndex = { idx ->
                        authMode = if (idx == 0) AuthMode.SUBSONIC_TOKEN_SALT else AuthMode.OPEN_SUBSONIC_API_KEY
                    },
                )

                OutlinedTextField(
                    value = secret,
                    onValueChange = { secret = it },
                    label = {
                        Text(
                            if (authMode == AuthMode.SUBSONIC_TOKEN_SALT) "密码（Keystore 加密存储）"
                            else "API Key（Keystore 加密存储）",
                        )
                    },
                    singleLine = true,
                    shape = AmShapes.SearchField,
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
                    .border(0.5.dp, colors.glassBorderHighlight, cardShape)
                    .padding(18.dp),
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
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                            color = colors.labelPrimary,
                        )
                        Text(
                            text = "家庭内网或 Tailscale/WireGuard 隧道按需开启",
                            style = AmTheme.typography.caption1,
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
                        style = AmTheme.typography.subhead,
                        color = colors.brandPrimary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_error_message")
                            .clip(AmShapes.SearchField)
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
                        .padding(vertical = 14.dp),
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
                                text = "正在连接 Navidrome…",
                                style = AmTheme.typography.subhead,
                                color = colors.brandPrimary,
                            )
                        }
                    } else {
                        Text(
                            text = "连接并进入音乐库",
                            style = AmTheme.typography.headline,
                            color = Color.White,
                        )
                    }
                }
            }
        }

        item(key = "onboarding_local_folder") {
            AmCard(
                shape = cardShape,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("onboarding_local_folder_button")
                        .clickable { localFolderLauncher.launch(null) }
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "本地音乐模式",
                            style = AmTheme.typography.headline,
                            color = colors.labelPrimary,
                        )
                        Text(
                            text = "直接选择并监听设备中的音乐文件夹",
                            style = AmTheme.typography.caption1,
                            color = colors.labelSecondary,
                        )
                    }
                    Text(
                        text = "选择文件夹 ›",
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.brandPrimary,
                    )
                }
            }
        }

        item(key = "onboarding_footer") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(top = 4.dp, bottom = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "开源许可与致谢 · GPL-3.0-or-later",
                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
                    color = colors.brandPrimary,
                    modifier = Modifier
                        .testTag("open_licenses_button")
                        .clip(AmShapes.Pill)
                        .clickable {
                            DebugEventRecorder.log("ONBOARDING", "Open licenses")
                            onOpenLicenses()
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}
