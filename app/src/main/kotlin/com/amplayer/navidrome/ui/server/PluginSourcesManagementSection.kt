package com.amplayer.navidrome.ui.server

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginUpdateResult
import com.amplayer.navidrome.ui.plugin.PluginAuthSheet
import com.amplayer.navidrome.ui.plugin.PluginDetailScreen
import com.amplayer.navidrome.ui.plugin.PluginDiagnosticLogExporter
import com.amplayer.navidrome.ui.plugin.PluginIconBadge
import com.amplayer.navidrome.ui.plugin.PluginImportConfirmDialog
import com.amplayer.navidrome.ui.plugin.PluginImportOrigin
import com.amplayer.navidrome.ui.plugin.PluginImportUiState
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.plugin.PluginUrlImportDialog
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListSectionHeader

@Composable
internal fun PluginSourcesManagementSection(
    pluginViewModel: PluginSourceViewModel,
    installedPlugins: ImmutableList<InstalledPlugin>,
    pluginImportState: PluginImportUiState,
    isCheckingPluginUpdates: Boolean,
    hasUrlInstalledPlugins: Boolean,
    onLaunchFilePicker: () -> Unit,
    onOpenUrlImportDialog: () -> Unit,
    onOpenPluginDetail: (pluginId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MochiListSectionHeader(
                text = stringResource(R.string.plugin_section_header),
                color = colors.labelSecondary,
            )
            if (installedPlugins.isNotEmpty()) {
                WeiloMochiButton(
                    onClick = {
                        pluginViewModel.checkPluginUpdates(force = true) { updates ->
                            val availableCount = updates.count { it.hasUpdate }
                            if (availableCount > 0) {
                                toastController.showInfo(
                                    context.getString(
                                        R.string.plugin_updates_found_toast,
                                        availableCount,
                                    ),
                                )
                            } else {
                                toastController.showInfo(
                                    context.getString(R.string.plugin_updates_none_toast),
                                )
                            }
                        }
                    },
                    enabled = !isCheckingPluginUpdates && hasUrlInstalledPlugins,
                    loading = isCheckingPluginUpdates,
                    style = MochiButtonStyle.Tonal,
                    minHeight = 30.dp,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("plugin_check_updates_btn"),
                ) {
                    Text(
                        text = stringResource(
                            if (isCheckingPluginUpdates) {
                                R.string.plugin_checking_updates
                            } else {
                                R.string.plugin_check_updates_action
                            },
                        ),
                        style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.SemiBold),
                        color = if (hasUrlInstalledPlugins) colors.brandText else colors.labelTertiary,
                        maxLines = 1,
                    )
                }
            }
        }
        PluginImportActionsCard(
            isParsing = pluginImportState.isLoading && pluginImportState.origin == PluginImportOrigin.STANDARD,
            errorMessage = pluginImportState.errorMessage.takeIf { pluginImportState.origin == PluginImportOrigin.STANDARD },
            onImportFile = onLaunchFilePicker,
            onImportUrl = {
                pluginViewModel.clearImportError()
                onOpenUrlImportDialog()
            },
            onDismissError = pluginViewModel::clearImportError,
        )
        if (installedPlugins.isNotEmpty()) {
            WeiloMochiListCard(modifier = Modifier.fillMaxWidth()) {
                installedPlugins.forEach { plugin ->
                    val badgeStatus = buildList {
                        if (plugin.isLxEnhancer) {
                            add(stringResource(R.string.plugin_enhancer_badge_label))
                        } else if (!plugin.enabled) {
                            add(stringResource(R.string.plugin_disabled_badge))
                        } else if (plugin.authState.loggedIn) {
                            val nick = plugin.authState.account?.nickname?.takeIf { it.isNotBlank() }
                            add(
                                if (nick != null) {
                                    stringResource(R.string.plugin_auth_status_signed_in, nick)
                                } else {
                                    stringResource(R.string.plugin_logged_in_badge)
                                },
                            )
                        } else {
                            add(stringResource(R.string.plugin_not_logged_in_badge))
                        }
                        plugin.version?.takeIf { it.isNotBlank() }?.let { add("v$it") }
                        if (plugin.hasAvailableUpdate) {
                            plugin.availableUpdateVersion?.let { nextVer ->
                                add("→ v$nextVer")
                            }
                        }
                    }.joinToString(" · ")
                    WeiloMochiListRow(
                        title = plugin.name,
                        subtitle = badgeStatus,
                        chevron = true,
                        leading = {
                            PluginIconBadge(
                                iconFilePath = plugin.iconFilePath,
                                size = 30.dp,
                                isEnhancer = plugin.isLxEnhancer,
                                enabled = plugin.enabled,
                                cacheKeyToken = plugin.updatedAtEpochMs.toString(),
                                modifier = Modifier.testTag("installed_plugin_icon_${plugin.pluginId}"),
                            )
                        },
                        trailing = if (plugin.hasAvailableUpdate) {
                            {
                                Text(
                                    text = stringResource(R.string.plugin_update_available_badge),
                                    style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.brandText,
                                    modifier = Modifier
                                        .testTag("plugin_update_badge_${plugin.pluginId}")
                                        .clip(AmHardwareShapes.Capsule)
                                        .background(colors.brandContainer, AmHardwareShapes.Capsule)
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        } else {
                            null
                        },
                        onClick = { onOpenPluginDetail(plugin.pluginId) },
                        modifier = Modifier.testTag("installed_plugin_row_${plugin.pluginId}"),
                    )
                }
            }
        }
    }
}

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
) {
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    val scope = rememberCoroutineScope()
    val pluginUninstalledMsg = stringResource(R.string.plugin_detail_uninstalled)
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
                val reportText = pluginViewModel.buildDiagnosticReport(targetPlugin.pluginId)
                withContext(Dispatchers.IO) {
                    PluginDiagnosticLogExporter.writeReportToUri(context, targetUri, reportText).getOrThrow()
                }
            }
            writeResult
                .onSuccess { toastController.showSuccess(exportSuccessMsg) }
                .onFailure { toastController.showError(exportFailedMsg) }
        }
    }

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
        diagnosticLogCount = diagnosticLogCount,
        onShareDiagnosticLog = {
            scope.launch {
                val shareResult = runSuspendCatching {
                    val fileName = pluginViewModel.suggestedDiagnosticFileName(targetPlugin.pluginId)
                    val reportText = pluginViewModel.buildDiagnosticReport(targetPlugin.pluginId)
                    withContext(Dispatchers.IO) {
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
            pluginViewModel.confirmPendingImport(activateIfFirstSource = true) { installed ->
                if (wasUpdate) {
                    toastController.showSuccess(
                        context.getString(R.string.plugin_detail_update_success, installed.version ?: ""),
                    )
                } else {
                    toastController.showSuccess(
                        context.getString(R.string.plugin_import_success, installed.name),
                    )
                }
            }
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
    )
}

@Composable
private fun PluginImportActionsCard(
    isParsing: Boolean,
    errorMessage: String?,
    onImportFile: () -> Unit,
    onImportUrl: () -> Unit,
    onDismissError: () -> Unit,
) {
    val colors = AmTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        WeiloMochiListCard(
            modifier = Modifier.fillMaxWidth(),
            showDividers = false,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    WeiloMochiButton(
                        onClick = onImportFile,
                        enabled = !isParsing,
                        style = MochiButtonStyle.Filled,
                        minHeight = 42.dp,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("plugin_import_local_btn"),
                    ) {
                        WeiloMochiIcon(
                            spec = WeiloMochiIcons.DocumentText,
                            size = 16.dp,
                            tint = colors.onBrandPrimary,
                        )
                        Text(
                            text = stringResource(R.string.plugin_add_from_file),
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onBrandPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    WeiloMochiButton(
                        onClick = onImportUrl,
                        enabled = !isParsing,
                        style = MochiButtonStyle.Tonal,
                        minHeight = 42.dp,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("plugin_import_url_btn"),
                    ) {
                        WeiloMochiIcon(
                            spec = WeiloMochiIcons.Link,
                            size = 16.dp,
                            tint = colors.brandText,
                        )
                        Text(
                            text = stringResource(R.string.plugin_add_from_url),
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.brandText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (isParsing) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WeiloMochiActivityIndicator(size = 16.dp, color = colors.brandPrimary)
                        Text(
                            text = stringResource(R.string.plugin_import_parsing),
                            style = AmTheme.typography.caption1,
                            color = colors.labelSecondary,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }
        }
        if (!errorMessage.isNullOrBlank()) {
            WeiloMochiTipBanner(
                title = errorMessage,
                tone = WeiloTipBannerTone.Error,
                onDismiss = onDismissError,
            )
        }
    }
}
