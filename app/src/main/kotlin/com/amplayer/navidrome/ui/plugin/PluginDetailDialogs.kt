package com.amplayer.navidrome.ui.plugin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogScrollContent
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiRadioRow
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.ui.server.RenamePluginInstanceDialog
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.MochiDialogActionRole

@Stable
internal data class PluginDetailDialogsState(
    val showEnhancerPicker: Boolean = false,
    val showDeleteInstanceConfirm: Boolean = false,
    val showUninstallConfirm: Boolean = false,
    val showRenameDialog: Boolean = false,
    val isRenaming: Boolean = false,
    val renameError: String? = null,
)

@Stable
internal class PluginDetailDialogsCallbacks(
    val onAttachEnhancer: (String?) -> Unit,
    val onUninstall: () -> Unit,
    val onDismissEnhancerPicker: () -> Unit,
    val onDismissDeleteInstance: () -> Unit,
    val onDismissUninstall: () -> Unit,
    val onConfirmRename: (String) -> Unit,
    val onDismissRename: () -> Unit,
)

@Composable
internal fun PluginDetailSecondaryDialogs(
    plugin: InstalledPlugin,
    availableEnhancers: ImmutableList<InstalledPlugin>,
    state: PluginDetailDialogsState,
    instanceActions: PluginInstanceActions?,
    callbacks: PluginDetailDialogsCallbacks,
) {
    val toastController = LocalWeiloToastController.current
    val enhancerUpdatedToast = stringResource(R.string.plugin_detail_enhancer_updated)

    if (state.showEnhancerPicker) {
        RegisterAutomationOverlay("servers.plugin.enhancer_picker", "servers.plugin.detail", callbacks.onDismissEnhancerPicker)
    }
    if (state.showDeleteInstanceConfirm) {
        RegisterAutomationOverlay("servers.plugin.delete_instance_confirm", "servers.plugin.detail", callbacks.onDismissDeleteInstance)
    }
    if (state.showUninstallConfirm) {
        RegisterAutomationOverlay("servers.plugin.uninstall_confirm", "servers.plugin.detail", callbacks.onDismissUninstall)
    }

    WeiloMochiDialog(
        visible = state.showEnhancerPicker,
        onDismissRequest = callbacks.onDismissEnhancerPicker,
        title = stringResource(R.string.plugin_detail_enhancer_picker_title),
        modifier = Modifier.testTag("plugin_enhancer_picker_dialog"),
        actions = listOf(
            weiloDialogAction(label = stringResource(R.string.plugin_auth_close), role = MochiDialogActionRole.Cancel),
        ),
    ) {
        WeiloMochiDialogScrollContent(maxHeight = 260.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                WeiloMochiRadioRow(
                    selected = plugin.attachedEnhancerId == null,
                    title = stringResource(R.string.plugin_detail_enhancer_detach),
                    subtitle = stringResource(R.string.plugin_detail_enhancer_none),
                    onClick = {
                        callbacks.onDismissEnhancerPicker()
                        callbacks.onAttachEnhancer(null)
                        toastController.showInfo(enhancerUpdatedToast)
                    },
                )
                availableEnhancers.forEach { enhancer ->
                    WeiloMochiRadioRow(
                        selected = plugin.attachedEnhancerId == enhancer.pluginId,
                        title = enhancer.name,
                        subtitle = listOfNotNull(
                            enhancer.version?.takeIf { it.isNotBlank() }?.let { "v$it" },
                            enhancer.author?.takeIf { it.isNotBlank() },
                        ).joinToString(" · ").takeIf { it.isNotBlank() },
                        enabled = enhancer.enabled,
                        onClick = {
                            callbacks.onDismissEnhancerPicker()
                            callbacks.onAttachEnhancer(enhancer.pluginId)
                            toastController.showSuccess(enhancerUpdatedToast)
                        },
                    )
                }
            }
        }
    }

    RenamePluginInstanceDialog(
        visible = state.showRenameDialog,
        currentName = plugin.name,
        isSaving = state.isRenaming,
        errorMessage = state.renameError,
        onConfirm = callbacks.onConfirmRename,
        onDismiss = callbacks.onDismissRename,
    )

    WeiloMochiDialog(
        visible = state.showDeleteInstanceConfirm,
        onDismissRequest = callbacks.onDismissDeleteInstance,
        title = stringResource(R.string.plugin_multi_instance_delete_title),
        message = stringResource(R.string.plugin_multi_instance_delete_body, plugin.name),
        modifier = Modifier.testTag("plugin_delete_instance_confirm_dialog"),
        actions = listOf(
            weiloDialogAction(label = stringResource(R.string.server_settings_cancel), role = MochiDialogActionRole.Cancel),
            weiloDialogAction(
                label = stringResource(R.string.plugin_multi_instance_delete_action),
                role = MochiDialogActionRole.Destructive,
                holdToConfirm = true,
                onClick = {
                    callbacks.onDismissDeleteInstance()
                    instanceActions?.onDeleteInstance?.invoke()
                },
            ),
        ),
    )

    val isPackageUninstall = plugin.isMultiInstance && instanceActions?.onUninstallPackage != null
    WeiloMochiDialog(
        visible = state.showUninstallConfirm,
        onDismissRequest = callbacks.onDismissUninstall,
        title = stringResource(
            if (isPackageUninstall) R.string.plugin_multi_instance_uninstall_package_title else R.string.plugin_detail_uninstall_title,
        ),
        message = stringResource(
            if (isPackageUninstall) R.string.plugin_multi_instance_uninstall_package_body else R.string.plugin_detail_uninstall_body,
            if (isPackageUninstall) plugin.packageId else plugin.name,
        ),
        modifier = Modifier.testTag("plugin_uninstall_confirm_dialog"),
        actions = listOf(
            weiloDialogAction(label = stringResource(R.string.server_settings_cancel), role = MochiDialogActionRole.Cancel),
            weiloDialogAction(
                label = stringResource(
                    if (isPackageUninstall) R.string.plugin_multi_instance_uninstall_package_action else R.string.plugin_detail_uninstall,
                ),
                role = MochiDialogActionRole.Destructive,
                holdToConfirm = true,
                onClick = {
                    callbacks.onDismissUninstall()
                    if (isPackageUninstall) instanceActions?.onUninstallPackage?.invoke() else callbacks.onUninstall()
                },
            ),
        ),
    )
}
