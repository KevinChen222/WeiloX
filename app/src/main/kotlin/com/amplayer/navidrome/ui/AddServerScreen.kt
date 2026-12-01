package com.amplayer.navidrome.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle

@Composable
internal fun AddServerScreen(
    formState: ServerFormUiState,
    onBack: () -> Unit,
    onSubmitDraft: (ServerDraft) -> Unit,
    onConfirmTofuCert: () -> Unit,
    onDismissTofuCert: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalAmM0Colors.current
    val focusManager = LocalFocusManager.current
    val backToManagement = {
        focusManager.clearFocus()
        onBack()
    }
    val cardShape = ContinuousRoundedRectangle(16.dp)
    val buttonShape = ContinuousRoundedRectangle(12.dp)

    var name by rememberSaveable { mutableStateOf("Home Navidrome") }
    var primaryUrl by rememberSaveable { mutableStateOf("") }
    var fallbackUrl by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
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
            .navigationBarsPadding()
            .testTag("add_server_screen"),
    ) {
        ServerPageTopBar(
            title = "添加服务器",
            onBack = backToManagement,
            backTag = "add_server_back_button",
        )
        HorizontalDivider(thickness = 0.5.dp, color = colors.separatorHairline)

        // Apply the IME inset outside the scroll viewport, so lower fields can scroll above it.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .testTag("add_server_form_scroll")
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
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
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("server_name_input")
                        .scrollIntoViewOnFocus(),
                )

                OutlinedTextField(
                    value = primaryUrl,
                    onValueChange = { primaryUrl = it },
                    label = { Text("主地址（支持 /navidrome 子路径）") },
                    placeholder = { Text("https://nas.example.com:4533") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("server_url_input")
                        .scrollIntoViewOnFocus(),
                )

                OutlinedTextField(
                    value = fallbackUrl,
                    onValueChange = { fallbackUrl = it },
                    label = { Text("备用外网地址（可选）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("server_fallback_url_input")
                        .scrollIntoViewOnFocus(),
                )

                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("用户名") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("server_username_input")
                        .scrollIntoViewOnFocus(),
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
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("server_secret_input")
                        .scrollIntoViewOnFocus(),
                )
            }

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

                formState.errorMessage?.takeIf { it.isNotBlank() }?.let { ServerFormError(it) }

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
                            focusManager.clearFocus()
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

@Composable
private fun Modifier.scrollIntoViewOnFocus(): Modifier {
    val requester = remember { BringIntoViewRequester() }
    var isFocused by remember { mutableStateOf(false) }

    val keyboardInset = if (isFocused) WindowInsets.ime.getBottom(LocalDensity.current) else 0
    LaunchedEffect(isFocused, keyboardInset) {
        if (isFocused) requester.bringIntoView()
    }
    return bringIntoViewRequester(requester).onFocusChanged { isFocused = it.isFocused }
}

@Composable
internal fun ServerFormError(message: String) {
    val colors = LocalAmM0Colors.current
    Text(
        text = message,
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
