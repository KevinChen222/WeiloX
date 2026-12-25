package com.amplayer.navidrome.ui.server

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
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
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.ui.plugin.PluginIconBadge
import com.amplayer.navidrome.ui.plugin.PluginImportOrigin
import com.amplayer.navidrome.ui.plugin.PluginImportUiState
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.plugin.requiresConfiguration
import kotlinx.collections.immutable.ImmutableList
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
    val multiInstancePackages by pluginViewModel.multiInstancePackages.collectAsStateWithLifecycle()
    var pendingCreatePkg by remember { mutableStateOf<InstalledPluginPackage?>(null) }
    var isCreatingInstance by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier.automationTarget("servers.plugin.section"),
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
                val checkUpdatesAction: () -> Unit = {
                    pluginViewModel.checkPluginUpdates(force = true) { updates ->
                        val availableCount = updates.count { it.hasUpdate }
                        if (availableCount > 0) {
                            toastController.showInfo(
                                context.getString(R.string.plugin_updates_found_toast, availableCount),
                            )
                        } else {
                            toastController.showInfo(context.getString(R.string.plugin_updates_none_toast))
                        }
                    }
                }
                WeiloMochiButton(
                    onClick = checkUpdatesAction,
                    enabled = !isCheckingPluginUpdates && hasUrlInstalledPlugins,
                    loading = isCheckingPluginUpdates,
                    style = MochiButtonStyle.Tonal,
                    minHeight = 30.dp,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier
                        .testTag("plugin_check_updates_btn")
                        .automationTarget(
                            id = "servers.plugin.check_updates",
                            enabled = !isCheckingPluginUpdates && hasUrlInstalledPlugins,
                            onClick = checkUpdatesAction,
                        ),
                ) {
                    Text(
                        text = stringResource(
                            if (isCheckingPluginUpdates) R.string.plugin_checking_updates
                            else R.string.plugin_check_updates_action,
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
        if (multiInstancePackages.isNotEmpty()) {
            MochiListSectionHeader(
                text = stringResource(R.string.plugin_multi_instance_package_header),
                color = colors.labelSecondary,
            )
            WeiloMochiListCard(modifier = Modifier.fillMaxWidth()) {
                multiInstancePackages.forEach { pkg ->
                    val count = installedPlugins.count { it.packageId == pkg.packageId }
                    val subtitle = buildList {
                        add(pluralStringResource(R.plurals.plugin_multi_instance_count_plural, count, count))
                        pkg.version?.takeIf { it.isNotBlank() }?.let { add("v$it") }
                    }.joinToString(" · ")
                    WeiloMochiListRow(
                        title = pkg.name,
                        subtitle = subtitle,
                        leading = {
                            PluginIconBadge(
                                iconFilePath = pkg.iconFilePath,
                                size = 30.dp,
                                isEnhancer = false,
                                enabled = true,
                                cacheKeyToken = pkg.updatedAtEpochMs.toString(),
                            )
                        },
                        trailing = {
                            WeiloMochiButton(
                                onClick = {
                                    createError = null
                                    pendingCreatePkg = pkg
                                },
                                style = MochiButtonStyle.Tonal,
                                minHeight = 32.dp,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .testTag("plugin_add_instance_${pkg.packageId}")
                                    .automationTarget(
                                        id = "servers.plugin.add_instance",
                                        entryId = pkg.packageId,
                                        onClick = {
                                            createError = null
                                            pendingCreatePkg = pkg
                                        },
                                    ),
                            ) {
                                Text(
                                    text = stringResource(R.string.plugin_multi_instance_add_action),
                                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.brandText,
                                )
                            }
                        },
                        modifier = Modifier.testTag("plugin_package_row_${pkg.packageId}"),
                    )
                }
            }
        }
        if (installedPlugins.isNotEmpty()) {
            WeiloMochiListCard(modifier = Modifier.fillMaxWidth()) {
                installedPlugins.forEach { plugin ->
                    val badgeStatus = buildList {
                        if (plugin.instanceId != null) {
                            add(stringResource(R.string.plugin_multi_instance_badge))
                        }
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
                        } else if (plugin.requiresConfiguration()) {
                            add(stringResource(R.string.plugin_not_configured_badge))
                        } else {
                            add(stringResource(R.string.plugin_not_logged_in_badge))
                        }
                        plugin.version?.takeIf { it.isNotBlank() }?.let { add("v$it") }
                        if (plugin.hasAvailableUpdate) {
                            plugin.availableUpdateVersion?.let { nextVer -> add("→ v$nextVer") }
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
                        modifier = Modifier
                            .testTag("installed_plugin_row_${plugin.pluginId}")
                            .automationTarget(
                                id = "servers.plugin.item",
                                label = plugin.name,
                                entryId = plugin.pluginId,
                                onClick = { onOpenPluginDetail(plugin.pluginId) },
                            ),
                    )
                }
            }
        }
    }

    AddPluginInstanceDialog(
        pkg = pendingCreatePkg,
        isCreating = isCreatingInstance,
        errorMessage = createError,
        onCreate = { packageId, instanceName ->
            isCreatingInstance = true
            createError = null
            pluginViewModel.createPluginInstance(
                packageId = packageId,
                instanceName = instanceName,
                activateIfFirstSource = false,
                onCreated = { created ->
                    isCreatingInstance = false
                    pendingCreatePkg = null
                    toastController.showSuccess(
                        context.getString(R.string.plugin_multi_instance_created_toast, created.name),
                    )
                    onOpenPluginDetail(created.pluginId)
                },
                onError = { err ->
                    isCreatingInstance = false
                    createError = err
                },
            )
        },
        onDismiss = {
            pendingCreatePkg = null
            createError = null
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
        WeiloMochiListCard(modifier = Modifier.fillMaxWidth(), showDividers = false) {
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
                            .testTag("plugin_import_local_btn")
                            .automationTarget("servers.plugin.import_file", enabled = !isParsing, onClick = onImportFile),
                    ) {
                        WeiloMochiIcon(spec = WeiloMochiIcons.DocumentText, size = 16.dp, tint = colors.onBrandPrimary)
                        Text(
                            text = stringResource(R.string.plugin_add_from_file),
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onBrandPrimary,
                            maxLines = 2,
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
                            .testTag("plugin_import_url_btn")
                            .automationTarget("servers.plugin.import_url", enabled = !isParsing, onClick = onImportUrl),
                    ) {
                        WeiloMochiIcon(spec = WeiloMochiIcons.Link, size = 16.dp, tint = colors.brandText)
                        Text(
                            text = stringResource(R.string.plugin_add_from_url),
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.brandText,
                            maxLines = 2,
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
