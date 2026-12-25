package com.amplayer.navidrome.ui.server

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogTextField
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme

@Composable
internal fun AddPluginInstanceDialog(
    pkg: InstalledPluginPackage?,
    isCreating: Boolean,
    errorMessage: String?,
    onCreate: (packageId: String, instanceName: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val visible = pkg != null
    val activePkg = pkg ?: return
    val colors = AmTheme.colors
    var instanceName by rememberSaveable(activePkg.packageId, visible) {
        mutableStateOf(activePkg.name)
    }

    if (visible) {
        RegisterAutomationOverlay(
            overlayId = "servers.plugin.instance_create",
            occludedTargetPrefix = "servers.manage",
            onBack = { if (!isCreating) onDismiss() },
        )
    }

    val submit: () -> Unit = {
        val cleaned = instanceName.trim()
        if (cleaned.isNotEmpty() && !isCreating) {
            onCreate(activePkg.packageId, cleaned)
        }
    }

    WeiloMochiDialog(
        visible = visible,
        onDismissRequest = { if (!isCreating) onDismiss() },
        title = stringResource(R.string.plugin_multi_instance_dialog_title, activePkg.name),
        message = stringResource(R.string.plugin_multi_instance_dialog_message),
        icon = {
            WeiloMochiIcon(
                spec = WeiloMochiIcons.Server,
                tint = colors.brandPrimary,
                size = 24.dp,
            )
        },
        dismissOnOutsideTap = !isCreating,
        dismissOnBack = !isCreating,
        modifier = Modifier
            .testTag("plugin_create_instance_dialog")
            .automationTarget("servers.plugin.instance_create.dialog"),
        actions = listOf(
            weiloDialogAction(
                label = stringResource(R.string.server_settings_cancel),
                role = MochiDialogActionRole.Cancel,
                enabled = !isCreating,
                onClick = onDismiss,
            ),
            weiloDialogAction(
                label = stringResource(R.string.plugin_multi_instance_create_confirm),
                role = MochiDialogActionRole.Primary,
                enabled = !isCreating && instanceName.isNotBlank(),
                dismissOnClick = false,
                onClick = submit,
            ),
        ),
    ) {
        WeiloMochiDialogTextField(
            value = instanceName,
            onValueChange = { instanceName = it },
            placeholder = stringResource(R.string.plugin_multi_instance_name_placeholder),
            enabled = !isCreating,
            error = errorMessage,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier
                .testTag("plugin_create_instance_name_field")
                .automationTarget(
                    id = "servers.plugin.instance_create.name",
                    type = AutomationTargetType.TEXT_FIELD,
                    enabled = !isCreating,
                    value = instanceName,
                    onInputText = { instanceName = it },
                ),
        )
        if (isCreating) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WeiloMochiActivityIndicator(size = 16.dp, color = colors.brandPrimary)
                Text(
                    text = stringResource(R.string.server_settings_working),
                    style = MochiTheme.textStyles.footnote,
                    color = colors.labelSecondary,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
    }
}

@Composable
internal fun RenamePluginInstanceDialog(
    visible: Boolean,
    currentName: String,
    isSaving: Boolean,
    errorMessage: String?,
    onConfirm: (newName: String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    var draftName by rememberSaveable(visible, currentName) { mutableStateOf(currentName) }

    RegisterAutomationOverlay(
        overlayId = "servers.plugin.instance_rename",
        occludedTargetPrefix = "servers.plugin.detail",
        onBack = { if (!isSaving) onDismiss() },
        allowedTargetPrefixes = listOf(
            "servers.plugin.detail.rename_dialog",
            "servers.plugin.detail.rename_field",
        ),
    )

    val submit: () -> Unit = {
        val cleaned = draftName.trim()
        if (cleaned.isNotEmpty() && !isSaving) onConfirm(cleaned)
    }

    WeiloMochiDialog(
        visible = visible,
        onDismissRequest = { if (!isSaving) onDismiss() },
        title = stringResource(R.string.plugin_multi_instance_rename_title),
        dismissOnOutsideTap = !isSaving,
        dismissOnBack = !isSaving,
        modifier = Modifier
            .testTag("plugin_rename_instance_dialog")
            .automationTarget("servers.plugin.detail.rename_dialog"),
        actions = listOf(
            weiloDialogAction(
                label = stringResource(R.string.server_settings_cancel),
                role = MochiDialogActionRole.Cancel,
                enabled = !isSaving,
                onClick = onDismiss,
            ),
            weiloDialogAction(
                label = stringResource(R.string.plugin_multi_instance_rename_save),
                role = MochiDialogActionRole.Primary,
                enabled = !isSaving && draftName.isNotBlank(),
                dismissOnClick = false,
                onClick = submit,
            ),
        ),
    ) {
        WeiloMochiDialogTextField(
            value = draftName,
            onValueChange = { draftName = it },
            placeholder = stringResource(R.string.plugin_multi_instance_name_placeholder),
            enabled = !isSaving,
            error = errorMessage,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier
                .testTag("plugin_rename_instance_field")
                .automationTarget(
                    id = "servers.plugin.detail.rename_field",
                    type = AutomationTargetType.TEXT_FIELD,
                    enabled = !isSaving,
                    value = draftName,
                    onInputText = { draftName = it },
                ),
        )
    }
}
