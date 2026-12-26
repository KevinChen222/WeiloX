package com.amplayer.navidrome.ui.server

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.core.source.PluginUpdateResult
import com.amplayer.navidrome.ui.plugin.PluginAuthSheet
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginDetailScreen
import com.amplayer.navidrome.ui.plugin.PluginDiagnosticActions
import com.amplayer.navidrome.ui.plugin.PluginDiagnosticLogExporter
import com.amplayer.navidrome.ui.plugin.PluginImportConfirmDialog
import com.amplayer.navidrome.ui.plugin.PluginImportOrigin
import com.amplayer.navidrome.ui.plugin.PluginImportUiState
import com.amplayer.navidrome.ui.plugin.PluginInstanceActions
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.plugin.PluginUrlImportDialog
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ServerPluginDetailRouteHost(
    targetPlugin: InstalledPlugin,
    pluginViewModel: PluginSourceViewModel,
    activeServerId: ServerId?,
    enhancerPlugins: ImmutableList<InstalledPlugin>,
    updatingPluginIds: Set<String>,
    onCloseSubPage: () -> Unit,
    onSelectServer: (ServerId) -> Unit,
    onPluginAuthChanged: (ServerId) -> Unit,
    openVariablesInitially: Boolean = false,
    onConsumedOpenVariables: () -> Unit = {},
) {
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    val scope = rememberCoroutineScope()
    val pluginUninstalledMsg = stringResource(R.string.plugin_detail_uninstalled)
    val instanceDeletedMsg = stringResource(R.string.plugin_multi_instance_deleted_toast)
    val pluginRouteLabel = stringResource(R.string.plugin_section_header)
    val shareChooserTitle = stringResource(R.string.plugin_diag_share_chooser_title)
    val exportSuccessMsg = stringResource(R.string.plugin_diag_export_success)
    val exportFailedMsg = stringResource(R.string.plugin_diag_export_failed)
    val shareFailedMsg = stringResource(R.string.plugin_diag_share_failed)
    val clearedToastMsg = stringResource(R.string.plugin_diag_cleared_toast)

    var diagnosticLogCount by remember(targetPlugin.pluginId) { mutableIntStateOf(0) }
    LaunchedEffect(targetPlugin.pluginId, targetPlugin.updatedAtEpochMs) {
        diagnosticLogCount = pluginViewModel.getDiagnosticLogCount(targetPlugin.pluginId)
    }

    val exportLogLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(PluginDiagnosticLogExporter.FILE_MIME_TYPE),
    ) { targetUri ->
        if (targetUri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val writeResult = runSuspendCatching {
                val baseReport = pluginViewModel.buildDiagnosticReport(targetPlugin.pluginId)
                val reportText = withContext(Dispatchers.IO) {
                    PluginDiagnosticLogExporter.appendScrobbleDiagnostics(context, baseReport, targetPlugin)
                }
                withContext(Dispatchers.IO) {
                    PluginDiagnosticLogExporter.writeReportToUri(context, targetUri, reportText).getOrThrow()
                }
            }
            writeResult
                .onSuccess { toastController.showSuccess(exportSuccessMsg) }
                .onFailure { toastController.showError(exportFailedMsg) }
        }
    }

    val instanceActions = remember(targetPlugin.pluginId, targetPlugin.packageId, openVariablesInitially) {
        PluginInstanceActions(
            openVariablesInitially = openVariablesInitially,
            onConsumedOpenVariables = onConsumedOpenVariables,
            onRenameInstance = { newName, onDone, onError ->
                pluginViewModel.renamePluginInstance(
                    instanceScopeKey = targetPlugin.pluginId,
                    newName = newName,
                    onRenamed = { renamed ->
                        toastController.showSuccess(
                            context.getString(R.string.plugin_multi_instance_renamed_toast, renamed.name),
                        )
                        onDone()
                    },
                    onError = onError,
                )
            },
            onDeleteInstance = {
                pluginViewModel.deletePluginInstance(
                    instanceScopeKey = targetPlugin.pluginId,
                    onCompleted = {
                        onCloseSubPage()
                        toastController.showInfo(instanceDeletedMsg)
                    },
                    onError = toastController::showError,
                )
            },
            onUninstallPackage = {
                pluginViewModel.uninstallPluginPackage(
                    packageId = targetPlugin.packageId,
                    onCompleted = {
                        onCloseSubPage()
                        toastController.showInfo(pluginUninstalledMsg)
                    },
                    onError = toastController::showError,
                )
            },
        )
    }

    val diagnosticActions = PluginDiagnosticActions(
        logCount = diagnosticLogCount,
        onShareDiagnosticLog = {
            scope.launch {
                val shareResult = runSuspendCatching {
                    val fileName = pluginViewModel.suggestedDiagnosticFileName(targetPlugin.pluginId)
                    val baseReport = pluginViewModel.buildDiagnosticReport(targetPlugin.pluginId)
                    withContext(Dispatchers.IO) {
                        val reportText = PluginDiagnosticLogExporter.appendScrobbleDiagnostics(context, baseReport, targetPlugin)
                        PluginDiagnosticLogExporter.writeShareFileAndCreateIntent(
                            context = context,
                            fileName = fileName,
                            reportText = reportText,
                            chooserTitle = shareChooserTitle,
                        )
                    }
                }
                shareResult.onSuccess { intent ->
                    runSuspendCatching { context.startActivity(intent) }
                        .onFailure { toastController.showError(shareFailedMsg) }
                }.onFailure {
                    toastController.showError(shareFailedMsg)
                }
            }
        },
        onExportDiagnosticLogToFile = {
            runCatching {
                exportLogLauncher.launch(pluginViewModel.suggestedDiagnosticFileName(targetPlugin.pluginId))
            }.onFailure {
                toastController.showError(exportFailedMsg)
            }
        },
        onClearDiagnosticLogs = {
            scope.launch {
                pluginViewModel.clearDiagnosticLogs(targetPlugin.pluginId)
                diagnosticLogCount = 0
                toastController.showInfo(clearedToastMsg)
            }
        },
    )

    PluginDetailScreen(
        plugin = targetPlugin,
        isActive = targetPlugin.serverId == activeServerId,
        availableEnhancers = enhancerPlugins,
        isUpdating = targetPlugin.pluginId in updatingPluginIds,
        onBack = onCloseSubPage,
        onSelectAsActive = {
            onSelectServer(targetPlugin.serverId)
            toastController.showServerSwitch(
                serverName = targetPlugin.name,
                routeLabel = pluginRouteLabel,
            )
        },
        onSetEnabled = { nextEnabled ->
            pluginViewModel.setPluginEnabled(targetPlugin.pluginId, nextEnabled) { err ->
                toastController.showError(err)
            }
        },
        onAttachEnhancer = { enhancerId ->
            pluginViewModel.attachEnhancer(targetPlugin.pluginId, enhancerId) { res ->
                res.onFailure { err ->
                    err.message?.takeIf { it.isNotBlank() }?.let(toastController::showError)
                }
            }
        },
        onUpdateFromUrl = {
            pluginViewModel.checkPluginUpdateFromUrl(targetPlugin.pluginId) { res ->
                res.onSuccess { outcome ->
                    when (outcome) {
                        PluginUpdateResult.UpToDate -> {
                            toastController.showInfo(
                                context.getString(R.string.plugin_detail_update_up_to_date),
                            )
                        }
                        is PluginUpdateResult.Updated -> {
                            toastController.showSuccess(
                                context.getString(
                                    R.string.plugin_detail_update_success,
                                    outcome.plugin.version ?: "",
                                ),
                            )
                        }
                        is PluginUpdateResult.RequiresConfirmation -> Unit
                    }
                }.onFailure { err ->
                    toastController.showError(
                        err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName,
                    )
                }
            }
        },
        onUninstall = {
            pluginViewModel.uninstallPlugin(
                pluginId = targetPlugin.pluginId,
                onCompleted = {
                    onCloseSubPage()
                    toastController.showInfo(pluginUninstalledMsg)
                },
                onError = toastController::showError,
            )
        },
        onStartQrLogin = pluginViewModel::startQrLogin,
        onPollQrLogin = pluginViewModel::pollQrLogin,
        onSubmitWebAuthCookies = pluginViewModel::submitWebAuthCookies,
        onLoadUserVariables = pluginViewModel::getUserVariables,
        onSaveUserVariables = pluginViewModel::saveUserVariables,
        onRefreshAuthStatus = pluginViewModel::refreshAuthStatus,
        onLogout = pluginViewModel::logoutPlugin,
        onAuthChanged = { onPluginAuthChanged(targetPlugin.serverId) },
        diagnosticActions = diagnosticActions,
        instanceActions = instanceActions,
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
internal fun ServerPluginManagementDialogs(
    pluginViewModel: PluginSourceViewModel,
    pluginImportState: PluginImportUiState,
    showPluginUrlDialog: Boolean,
    quickAuthPlugin: InstalledPlugin?,
    onDismissUrlDialog: () -> Unit,
    onDismissQuickAuth: () -> Unit,
    onPluginAuthChanged: (ServerId) -> Unit,
    onMultiInstancePackageInstalled: (InstalledPluginPackage) -> Unit = {},
    onPluginRequiresSetup: (InstalledPlugin, PluginAuthTab?) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current

    PluginUrlImportDialog(
        visible = showPluginUrlDialog,
        isLoading = pluginImportState.isLoading,
        errorMessage = pluginImportState.errorMessage,
        onFetchPreview = pluginViewModel::previewScriptUrl,
        onDismiss = {
            onDismissUrlDialog()
            pluginViewModel.clearImportError()
        },
    )
    PluginImportConfirmDialog(
        preview = pluginImportState.pendingPreview.takeIf { pluginImportState.origin == PluginImportOrigin.STANDARD },
        isConfirming = pluginImportState.isConfirmingInstall,
        errorMessage = pluginImportState.errorMessage.takeIf { pluginImportState.origin == PluginImportOrigin.STANDARD },
        permissionDiff = pluginImportState.pendingPermissionDiff,
        isUpdate = pluginImportState.isPendingUpdate,
        onConfirm = {
            val wasUpdate = pluginImportState.isPendingUpdate
            pluginViewModel.confirmPendingImport(
                activateIfFirstSource = true,
                onImportOutcome = { outcome ->
                    when {
                        wasUpdate -> {
                            toastController.showSuccess(
                                context.getString(R.string.plugin_detail_update_success, outcome.plugin.version ?: ""),
                            )
                        }
                        outcome.multiInstancePackage != null -> {
                            toastController.showInfo(
                                context.getString(
                                    R.string.plugin_import_multi_instance_prompt_toast,
                                    outcome.multiInstancePackage.name,
                                ),
                            )
                            onMultiInstancePackageInstalled(outcome.multiInstancePackage)
                        }
                        outcome.requiresSetup -> {
                            toastController.showInfo(
                                context.getString(R.string.plugin_import_setup_required_toast, outcome.plugin.name),
                            )
                            onPluginRequiresSetup(outcome.plugin, outcome.preferredSetupTab)
                        }
                        else -> {
                            toastController.showSuccess(
                                context.getString(R.string.plugin_import_success, outcome.plugin.name),
                            )
                        }
                    }
                },
            )
        },
        onDismiss = pluginViewModel::dismissImportPreview,
    )
    PluginAuthSheet(
        visible = quickAuthPlugin != null,
        plugin = quickAuthPlugin,
        onDismissRequest = onDismissQuickAuth,
        onStartQrLogin = pluginViewModel::startQrLogin,
        onPollQrLogin = pluginViewModel::pollQrLogin,
        onSubmitWebAuthCookies = pluginViewModel::submitWebAuthCookies,
        onLoadUserVariables = pluginViewModel::getUserVariables,
        onSaveUserVariables = pluginViewModel::saveUserVariables,
        onRefreshAuthStatus = pluginViewModel::refreshAuthStatus,
        onLogout = pluginViewModel::logoutPlugin,
        onAuthChanged = {
            quickAuthPlugin?.let { onPluginAuthChanged(it.serverId) }
        },
        occludedTargetPrefix = "servers.manage",
    )
}
