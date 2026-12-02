package com.amplayer.navidrome.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.SubsonicUrlNormalizer
import java.net.URI

@Composable
internal fun AddServerScreen(
    formState: ServerFormUiState,
    onBack: () -> Unit,
    onSubmitDraft: (ServerDraft, ServerMusicFolderSelection?) -> Unit,
    onConfirmTofuCert: () -> Unit,
    onDismissTofuCert: () -> Unit,
    modifier: Modifier = Modifier,
    server: ServerConfig? = null,
    onTestDraft: (ServerDraft) -> Unit = {},
    onInputChanged: () -> Unit = {},
    onDelete: () -> Unit = {},
) {
    val colors = LocalAmM0Colors.current
    val focus = LocalFocusManager.current
    val backdrop = rememberLiquidBackdrop()
    val busy = formState.isSubmitting
    val enabled = !busy && formState.pendingTofuCert == null
    var name by rememberSaveable { mutableStateOf(server?.name ?: "Home Navidrome") }
    var primaryUrl by rememberSaveable { mutableStateOf(server?.primaryUrl.orEmpty()) }
    var fallbackUrls by rememberSaveable { mutableStateOf(ArrayList(server?.fallbackUrls.orEmpty())) }
    var username by rememberSaveable { mutableStateOf(server?.username.orEmpty()) }
    var secret by remember { mutableStateOf("") }
    var authMode by rememberSaveable { mutableStateOf(server?.authMode ?: AuthMode.SUBSONIC_TOKEN_SALT) }
    var allowHttp by rememberSaveable { mutableStateOf(server?.allowInsecureHttp ?: false) }
    var folderId by rememberSaveable { mutableStateOf(server?.musicFolderId) }
    var pendingFallbackRemoval by rememberSaveable { mutableStateOf<Int?>(null) }
    var pendingServerRemoval by rememberSaveable { mutableStateOf(false) }
    val canKeepCredential = server != null && authMode == server.authMode
    val canSubmit = enabled && fallbackUrls.none(String::isBlank)

    fun draft(): ServerDraft {
        val endpoints = fallbackUrls.map(String::trim)
        val primary = primaryUrl.trim()
        return ServerDraft(
            id = server?.id,
            name = name.trim().ifBlank { "Navidrome" },
            primaryUrl = primary,
            fallbackUrls = endpoints,
            username = username.trim(),
            secret = secret,
            authMode = authMode,
            allowInsecureHttp = allowHttp,
            pinnedCertSha256 = formState.acceptedTestPin ?: server?.pinnedCertSha256?.takeIf {
                val pinnedAuthorities = (listOf(server.primaryUrl) + server.fallbackUrls)
                    .mapNotNullTo(mutableSetOf(), ::httpsAuthority)
                (listOf(primary) + endpoints).any { url ->
                    httpsAuthority(url)?.let(pinnedAuthorities::contains) == true
                }
            },
        )
    }

    ServerTofuDialog(formState.pendingTofuCert, onConfirmTofuCert, onDismissTofuCert)
    ServerConfirmationHost(
        modifier = modifier.fillMaxSize(),
        confirmation = when {
            pendingServerRemoval && server != null -> ServerConfirmation.deleteLibrary(server.name)
            pendingFallbackRemoval != null -> pendingFallbackRemoval?.let { index ->
                fallbackUrls.getOrNull(index)?.let { address ->
                    ServerConfirmation(
                        R.string.server_settings_delete_fallback_title,
                        R.string.server_settings_delete_fallback_body,
                        address.trim().ifBlank { stringResource(R.string.server_settings_fallback, index + 1) },
                    )
                }
            }
            else -> null
        },
        backdrop = backdrop,
        onDismiss = {
            pendingServerRemoval = false
            pendingFallbackRemoval = null
        },
        onConfirm = {
            if (pendingServerRemoval) {
                pendingServerRemoval = false
                onDelete()
            } else {
                pendingFallbackRemoval?.let { index ->
                    fallbackUrls = ArrayList(fallbackUrls).apply { removeAt(index) }
                    onInputChanged()
                }
                pendingFallbackRemoval = null
            }
        },
    ) { confirmationVisible ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(backdrop, enabled = confirmationVisible)
                .background(colors.bgGrouped)
                .statusBarsPadding()
                .navigationBarsPadding()
                .testTag("add_server_screen"),
        ) {
            ServerPageTopBar(
                title = stringResource(if (server == null) R.string.server_settings_add else R.string.server_settings_edit),
                onBack = { focus.clearFocus(); onBack() },
                backTag = "add_server_back_button",
                backEnabled = !busy,
            )
            HorizontalDivider(thickness = 0.5.dp, color = colors.separatorHairline)
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f).imePadding()
                    .verticalScroll(rememberScrollState()).testTag("add_server_form_scroll")
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.server_settings_remote), style = MaterialTheme.typography.titleMedium)
                ServerTextField(name, { name = it }, R.string.server_settings_name, "server_name_input", enabled)
                ServerTextField(primaryUrl, { primaryUrl = it; onInputChanged() }, R.string.server_settings_primary,
                    "server_url_input", enabled, keyboardType = KeyboardType.Uri)
                Text(stringResource(R.string.server_settings_fallback_help), style = MaterialTheme.typography.bodySmall)
                fallbackUrls.forEachIndexed { index, address ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = address,
                            onValueChange = { value ->
                                fallbackUrls = ArrayList(fallbackUrls).apply { set(index, value) }
                                onInputChanged()
                            },
                            label = { Text(stringResource(R.string.server_settings_fallback, index + 1)) },
                            supportingText = if (address.isBlank()) {
                                { Text(stringResource(R.string.server_settings_fallback_required)) }
                            } else null,
                            enabled = enabled,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                            modifier = Modifier.weight(1f).testTag("server_fallback_url_input_$index").scrollIntoViewOnFocus(),
                        )
                        TextButton(
                            onClick = { focus.clearFocus(); pendingFallbackRemoval = index },
                            enabled = enabled,
                            modifier = Modifier.testTag("server_remove_fallback_$index"),
                        ) { Text(stringResource(R.string.server_settings_delete), color = MaterialTheme.colorScheme.error) }
                    }
                }
                TextButton(
                    onClick = { fallbackUrls = ArrayList(fallbackUrls).apply { add("") } },
                    enabled = enabled,
                    modifier = Modifier.testTag("server_add_fallback_button"),
                ) { Text(stringResource(R.string.server_settings_fallback_add)) }

                ServerTextField(username, { username = it; onInputChanged() }, R.string.server_settings_username,
                    "server_username_input", enabled)
                Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AuthMode.entries.forEach { option ->
                        val apiKey = option == AuthMode.OPEN_SUBSONIC_API_KEY
                        Row(
                            modifier = Modifier.weight(1f).selectable(
                                selected = authMode == option,
                                enabled = enabled,
                                role = Role.RadioButton,
                                onClick = {
                                    if (authMode != option) {
                                        authMode = option
                                        secret = ""
                                        onInputChanged()
                                    }
                                },
                            ).testTag(if (apiKey) "server_auth_api_key" else "server_auth_password"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = authMode == option, onClick = null, enabled = enabled,
                                modifier = Modifier.padding(8.dp))
                            Text(stringResource(if (apiKey) R.string.server_settings_auth_key else R.string.server_settings_auth_password))
                        }
                    }
                }
                OutlinedTextField(
                    value = secret,
                    onValueChange = { secret = it; onInputChanged() },
                    enabled = enabled,
                    label = { Text(stringResource(if (authMode == AuthMode.SUBSONIC_TOKEN_SALT) R.string.server_settings_password else R.string.server_settings_auth_key)) },
                    supportingText = if (canKeepCredential) {
                        { Text(stringResource(R.string.server_settings_keep_credential)) }
                    } else null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().testTag("server_secret_input").scrollIntoViewOnFocus(),
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.server_settings_http))
                        Text(stringResource(R.string.server_settings_http_help), style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(
                        checked = allowHttp,
                        onCheckedChange = { allowHttp = it; onInputChanged() },
                        enabled = enabled,
                        modifier = Modifier.testTag("server_allow_http_toggle"),
                    )
                }
                if (server != null) {
                    HorizontalDivider()
                    Text(stringResource(R.string.server_settings_folder), style = MaterialTheme.typography.titleMedium)
                    Column(Modifier.selectableGroup()) {
                        FolderOption(stringResource(R.string.server_settings_folder_all), folderId == null, enabled,
                            "server_music_folder_all") { folderId = null }
                        val folders = formState.musicFolders.orEmpty()
                        folders.forEach { folder ->
                            FolderOption(folder.name, folderId == folder.id, enabled, "server_music_folder_${folder.id}") {
                                folderId = folder.id
                            }
                        }
                        val selectedId = folderId
                        if (selectedId != null && folders.none { it.id == selectedId }) {
                            FolderOption(selectedId, true, enabled, "server_music_folder_current") {}
                        }
                    }
                    if (formState.musicFolders == null) {
                        val hint = when {
                            draft().changesConnectionFrom(server) -> R.string.server_settings_folder_save_hint
                            formState.connectionTestPassed -> R.string.server_settings_folder_unavailable
                            else -> R.string.server_settings_folder_test_hint
                        }
                        Text(stringResource(hint), style = MaterialTheme.typography.bodySmall)
                    }
                }
                formState.errorMessage?.let { ServerFormError(it) }
                if (formState.connectionTestPassed) {
                    Text(stringResource(R.string.server_settings_test_success), modifier = Modifier.testTag("server_test_success"))
                }
                if (busy) Text(stringResource(R.string.server_settings_working))
                TextButton(
                    onClick = { focus.clearFocus(); onTestDraft(draft()) },
                    enabled = canSubmit,
                    modifier = Modifier.fillMaxWidth().testTag("server_test_button"),
                ) { Text(stringResource(R.string.server_settings_test)) }
                Button(
                    onClick = {
                        focus.clearFocus()
                        val selection = server?.takeIf { it.musicFolderId != folderId }?.let { ServerMusicFolderSelection(folderId) }
                        onSubmitDraft(draft(), selection)
                    },
                    enabled = canSubmit,
                    modifier = Modifier.fillMaxWidth().testTag("server_save_button"),
                ) { Text(stringResource(R.string.server_settings_save)) }
                if (server != null) {
                    TextButton(
                        onClick = { focus.clearFocus(); pendingServerRemoval = true },
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth().testTag("server_edit_delete_button"),
                    ) { Text(stringResource(R.string.server_settings_delete), color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
}

private fun httpsAuthority(url: String): String? = runCatching {
    val uri = URI(SubsonicUrlNormalizer.normalizeBaseUrl(url))
    uri.authority.takeIf { uri.scheme == "https" }
}.getOrNull()

@Composable
private fun FolderOption(name: String, selected: Boolean, enabled: Boolean, tag: String, onSelect: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().selectable(selected, enabled, Role.RadioButton, onClick = onSelect)
            .testTag(tag).padding(vertical = 10.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(name)
    }
}

@Composable
private fun ServerTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: Int,
    tag: String,
    enabled: Boolean,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(stringResource(label)) },
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth().testTag(tag).scrollIntoViewOnFocus(),
    )
}

@Composable
private fun ServerTofuDialog(pending: PendingTofuCertificate?, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    if (pending == null) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.server_settings_tofu_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.server_settings_tofu_body))
                Text(stringResource(R.string.server_settings_tofu_subject, pending.subject))
                Text(stringResource(R.string.server_settings_tofu_issuer, pending.issuer))
                Text(pending.sha256Fingerprint, fontFamily = FontFamily.Monospace)
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("server_tofu_confirm_button")) {
                Text(stringResource(R.string.server_settings_tofu_confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.server_settings_cancel)) } },
    )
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
    Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.fillMaxWidth().testTag("server_error_message"),
    )
}
