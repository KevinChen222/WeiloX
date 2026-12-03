package com.amplayer.navidrome.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmCard
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.local.LocalFolderLibraryManager
import com.amplayer.navidrome.ui.settings.rememberSettingsBackupSection
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.ImmutableList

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
    onInputChanged: () -> Unit = {},
    backupImportContent: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val colors = AmTheme.colors
    val busy = formState.isSubmitting
    val formEnabled = ServerFormContract.isFormEnabled(formState)
    val errorVisibility = rememberServerFormErrorVisibility(formState.errorMessage, busy)
    val displayedError = errorVisibility.displayedError(formState.errorMessage)
    val notifyInputEdited = {
        errorVisibility.dismiss()
        onInputChanged()
    }

    val importBackup: @Composable () -> Unit = backupImportContent
        ?: rememberSettingsBackupSection(onboarding = true)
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
    var secret by remember { mutableStateOf("") }
    var authMode by rememberSaveable { mutableStateOf(AuthMode.SUBSONIC_TOKEN_SALT) }
    var allowInsecureHttp by rememberSaveable { mutableStateOf(false) }

    ServerTofuConfirmDialog(
        pending = formState.pendingTofuCert,
        onConfirm = onConfirmTofuCert,
        onDismiss = onDismissTofuCert,
    )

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
                    text = stringResource(R.string.server_onboarding_subtitle),
                    style = AmTheme.typography.subhead,
                    color = colors.labelSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }

        item(key = "onboarding_local_folder") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AmCard(
                    modifier = Modifier
                        .weight(1f)
                        .testTag("onboarding_local_folder_button"),
                    shape = ServerFormCardShape,
                    onClick = if (formEnabled) {
                        { localFolderLauncher.launch(null) }
                    } else {
                        null
                    },
                ) {
                    Text(
                        text = stringResource(R.string.server_settings_local_title),
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.brandText,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                    )
                }
                Box(modifier = Modifier.weight(1f)) { importBackup() }
            }
        }

        if (savedServers.isNotEmpty()) {
            item(key = "onboarding_saved_header") {
                Text(
                    text = stringResource(R.string.server_onboarding_saved_header),
                    style = AmTheme.typography.headline,
                    color = colors.labelPrimary,
                )
            }
            items(items = savedServers, key = { "saved_${it.id.value}" }) { server ->
                AmCard(
                    shape = ContinuousRoundedRectangle(14.dp),
                    onClick = if (formEnabled) {
                        { onSelectSavedServer(server.id) }
                    } else {
                        null
                    },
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
                                    stringResource(
                                        R.string.server_onboarding_local_folder_subtitle,
                                        LocalFolderLibraryManager.formatFolderSubtitle(server.primaryUrl),
                                    )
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
                            text = stringResource(R.string.server_onboarding_connect_action),
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.brandText,
                        )
                    }
                }
            }
        }

        item(key = "add_server_form") {
            ServerConnectionFormCard(
                name = name,
                onNameChange = { name = it },
                primaryUrl = primaryUrl,
                onPrimaryUrlChange = { primaryUrl = it },
                username = username,
                onUsernameChange = { username = it },
                authMode = authMode,
                onAuthModeChange = { authMode = it },
                secret = secret,
                onSecretChange = { secret = it },
                enabled = formEnabled,
                onAnyInputEdited = notifyInputEdited,
                fallbackSection = {
                    ServerFormTextField(
                        value = fallbackUrl,
                        onValueChange = {
                            fallbackUrl = it
                            notifyInputEdited()
                        },
                        label = stringResource(R.string.server_settings_fallback_optional),
                        tag = ServerFormContract.TAG_SINGLE_FALLBACK_INPUT,
                        enabled = formEnabled,
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Next,
                    )
                },
            )
        }

        item(key = "add_server_actions") {
            ServerFormCard {
                ServerHttpToggleRow(
                    checked = allowInsecureHttp,
                    onCheckedChange = {
                        allowInsecureHttp = it
                        notifyInputEdited()
                    },
                    enabled = formEnabled,
                )

                displayedError?.let { message ->
                    ServerFormError(message)
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(ServerFormContract.TAG_SAVE_BUTTON)
                        .clip(ServerFormPrimaryButtonShape)
                        .background(
                            color = when {
                                busy -> colors.brandContainer
                                formEnabled -> colors.brandPrimary
                                else -> colors.brandPrimary.copy(alpha = 0.45f)
                            },
                            shape = ServerFormPrimaryButtonShape,
                        )
                        .clickable(
                            enabled = formEnabled,
                            role = Role.Button,
                        ) {
                            focusManager.clearFocus()
                            errorVisibility.resetForSubmission()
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
                                color = colors.brandText,
                            )
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.server_onboarding_connect_submit),
                            style = AmTheme.typography.headline,
                            color = colors.onBrandPrimary,
                        )
                    }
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
                    text = stringResource(R.string.server_onboarding_licenses_footer),
                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
                    color = colors.brandText,
                    modifier = Modifier
                        .testTag("open_licenses_button")
                        .clip(AmShapes.Pill)
                        .clickable(role = Role.Button) {
                            DebugEventRecorder.log("ONBOARDING", "Open licenses")
                            onOpenLicenses()
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}
