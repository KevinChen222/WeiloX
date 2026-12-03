package com.amplayer.navidrome.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.SubsonicUrlNormalizer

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
    val colors = AmTheme.colors
    val focus = LocalFocusManager.current
    val backdrop = rememberLiquidBackdrop()
    val busy = formState.isSubmitting
    val enabled = ServerFormContract.isFormEnabled(formState)
    val errorVisibility = rememberServerFormErrorVisibility(formState.errorMessage, busy)
    val displayedError = errorVisibility.displayedError(formState.errorMessage)
    val notifyConnectionInputEdited = {
        errorVisibility.dismiss()
        onInputChanged()
    }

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

    ServerTofuConfirmDialog(
        pending = formState.pendingTofuCert,
        onConfirm = onConfirmTofuCert,
        onDismiss = onDismissTofuCert,
    )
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
                    notifyConnectionInputEdited()
                }
                pendingFallbackRemoval = null
            }
        },
    ) { confirmationVisible ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(backdrop, enabled = confirmationVisible)
                .background(colors.bgGroupedPrimary)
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
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .testTag("add_server_form_scroll")
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                ServerConnectionFormCard(
                    name = name,
                    onNameChange = { name = it },
                    primaryUrl = primaryUrl,
                    onPrimaryUrlChange = {
                        primaryUrl = it
                        notifyConnectionInputEdited()
                    },
                    username = username,
                    onUsernameChange = {
                        username = it
                        notifyConnectionInputEdited()
                    },
                    authMode = authMode,
                    onAuthModeChange = {
                        authMode = it
                        notifyConnectionInputEdited()
                    },
                    secret = secret,
                    onSecretChange = {
                        secret = it
                        notifyConnectionInputEdited()
                    },
                    enabled = enabled,
                    keepCredentialHint = if (canKeepCredential) {
                        stringResource(R.string.server_settings_keep_credential)
                    } else {
                        null
                    },
                    onAnyInputEdited = { errorVisibility.dismiss() },
                    fallbackSection = {
                        Text(
                            text = stringResource(R.string.server_settings_fallback_help),
                            style = AmTheme.typography.caption1,
                            color = colors.labelSecondary,
                        )
                        fallbackUrls.forEachIndexed { index, address ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ServerFormTextField(
                                    value = address,
                                    onValueChange = { value ->
                                        fallbackUrls = ArrayList(fallbackUrls).apply { set(index, value) }
                                        notifyConnectionInputEdited()
                                    },
                                    label = stringResource(R.string.server_settings_fallback, index + 1),
                                    supportingText = if (address.isBlank()) {
                                        stringResource(R.string.server_settings_fallback_required)
                                    } else {
                                        null
                                    },
                                    tag = ServerFormContract.fallbackInputTag(index),
                                    enabled = enabled,
                                    keyboardType = KeyboardType.Uri,
                                    imeAction = ImeAction.Next,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = { focus.clearFocus(); pendingFallbackRemoval = index },
                                    enabled = enabled,
                                    modifier = Modifier.testTag("server_remove_fallback_$index"),
                                ) {
                                    Text(
                                        text = stringResource(R.string.server_settings_delete),
                                        color = if (enabled) colors.destructive else colors.destructive.copy(alpha = 0.45f),
                                    )
                                }
                            }
                        }
                        TextButton(
                            onClick = {
                                fallbackUrls = ArrayList(fallbackUrls).apply { add("") }
                                errorVisibility.dismiss()
                            },
                            enabled = enabled,
                            modifier = Modifier.testTag("server_add_fallback_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.server_settings_fallback_add),
                                color = if (enabled) colors.brandText else colors.labelSecondary,
                            )
                        }
                    },
                )

                ServerFormCard {
                    ServerHttpToggleRow(
                        checked = allowHttp,
                        onCheckedChange = {
                            allowHttp = it
                            notifyConnectionInputEdited()
                        },
                        enabled = enabled,
                    )

                    if (server != null) {
                        HorizontalDivider(thickness = 0.5.dp, color = colors.separatorHairline)
                        Text(
                            text = stringResource(R.string.server_settings_folder),
                            style = AmTheme.typography.headline,
                            color = colors.labelPrimary,
                        )
                        Column(Modifier.selectableGroup()) {
                            FolderOption(
                                name = stringResource(R.string.server_settings_folder_all),
                                selected = folderId == null,
                                enabled = enabled,
                                tag = "server_music_folder_all",
                            ) { folderId = null }
                            val folders = formState.musicFolders.orEmpty()
                            folders.forEach { folder ->
                                FolderOption(
                                    name = folder.name,
                                    selected = folderId == folder.id,
                                    enabled = enabled,
                                    tag = "server_music_folder_${folder.id}",
                                ) { folderId = folder.id }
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
                            Text(
                                text = stringResource(hint),
                                style = AmTheme.typography.caption1,
                                color = colors.labelSecondary,
                            )
                        }
                    }

                    displayedError?.let { ServerFormError(it) }

                    if (formState.connectionTestPassed) {
                        Text(
                            text = stringResource(R.string.server_settings_test_success),
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                            color = colors.brandText,
                            modifier = Modifier.testTag("server_test_success"),
                        )
                    }

                    if (busy) {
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
                                text = stringResource(R.string.server_settings_working),
                                style = AmTheme.typography.subhead,
                                color = colors.labelSecondary,
                            )
                        }
                    }

                    TextButton(
                        onClick = {
                            focus.clearFocus()
                            errorVisibility.resetForSubmission()
                            onTestDraft(draft())
                        },
                        enabled = canSubmit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_test_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.server_settings_test),
                            color = if (canSubmit) colors.brandText else colors.labelSecondary,
                        )
                    }

                    Button(
                        onClick = {
                            focus.clearFocus()
                            errorVisibility.resetForSubmission()
                            val selection = server?.takeIf { it.musicFolderId != folderId }
                                ?.let { ServerMusicFolderSelection(folderId) }
                            onSubmitDraft(draft(), selection)
                        },
                        enabled = canSubmit,
                        shape = ServerFormPrimaryButtonShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.brandPrimary,
                            contentColor = colors.onBrandPrimary,
                            disabledContainerColor = colors.brandContainer,
                            disabledContentColor = colors.brandText.copy(alpha = 0.65f),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(ServerFormContract.TAG_SAVE_BUTTON),
                    ) {
                        Text(stringResource(R.string.server_settings_save))
                    }

                    if (server != null) {
                        TextButton(
                            onClick = { focus.clearFocus(); pendingServerRemoval = true },
                            enabled = enabled,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("server_edit_delete_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.server_settings_delete),
                                color = if (enabled) colors.destructive else colors.destructive.copy(alpha = 0.45f),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun httpsAuthority(url: String): String? = SubsonicUrlNormalizer.httpsAuthorityOrNull(url)

@Composable
private fun FolderOption(name: String, selected: Boolean, enabled: Boolean, tag: String, onSelect: () -> Unit) {
    val colors = AmTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected, enabled, Role.RadioButton, onClick = onSelect)
            .testTag(tag)
            .padding(vertical = 10.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(
            text = name,
            style = AmTheme.typography.subhead,
            color = if (enabled) colors.labelPrimary else colors.labelSecondary,
        )
    }
}
