package com.amplayer.navidrome.ui.server

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiListColors
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.ui.DetailCornerCircleButton
import com.amplayer.navidrome.ui.ServerFormCard
import com.amplayer.navidrome.ui.ServerFormError
import com.amplayer.navidrome.ui.rememberTopChromeBackdropMaxRecordHeightPxProvider
import com.amplayer.navidrome.ui.resolveDetailCornerGlassSpec
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.plugin.PluginIconBadge
import com.amplayer.navidrome.ui.plugin.PluginImportUiState
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.settings.SettingsSubPageFloatingHeader
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.MochiAnchoredMenuController
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.menu.MochiReopenSuppression
import ui.feice.mochi.list.MochiListSectionHeader
import ui.feice.mochi.shape.MochiRoundedRectangle

@Composable
internal fun ServerManagementOverviewPane(
    servers: ImmutableList<ServerConfig>,
    activeServer: ServerConfig?,
    otherServers: List<ServerConfig>,
    pluginsByServerId: Map<ServerId, InstalledPlugin>,
    routeRuntimeStates: Map<ServerId, ServerRouteRuntimeState>,
    isSubmitting: Boolean,
    errorMessage: String?,
    listState: LazyListState,
    overviewTopClearance: Dp,
    navBottom: Dp,
    overviewTopBarBackdrop: LiquidBackdrop,
    confirmationVisible: Boolean,
    hasOverlay: Boolean,
    addSourceController: MochiAnchoredMenuController,
    routePickerController: MochiAnchoredMenuController,
    routePickerServerId: String?,
    backupStatusContent: (@Composable () -> Unit)?,
    pluginViewModel: PluginSourceViewModel?,
    installedPlugins: ImmutableList<InstalledPlugin>,
    pluginImportState: PluginImportUiState,
    isCheckingPluginUpdates: Boolean,
    hasUrlInstalledPlugins: Boolean,
    onBack: () -> Unit,
    onAddSourceAnchorChanged: (Rect?) -> Unit,
    onOpenAddSourceMenu: (Rect?) -> Unit,
    onOpenServerDetail: (server: ServerConfig, pluginMeta: InstalledPlugin?) -> Unit,
    onSelectOtherServer: (ServerConfig) -> Unit,
    onQuickRouteBoundsChanged: (Rect?) -> Unit,
    onOpenQuickRoutePicker: (serverId: String, anchor: Rect?) -> Unit,
    onOpenQuickPluginAuth: (pluginId: String) -> Unit,
    onOpenServerShares: (ServerConfig) -> Unit = {},
    onLaunchPluginFilePicker: () -> Unit,
    onOpenPluginUrlDialog: () -> Unit,
    onOpenPluginDetail: (pluginId: String) -> Unit,
) {
    val colors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val migrationBridge = rememberLegacyMigrationUiBridge()
    RegisterAutomationScrollContainer("servers.manage.list", listState = listState)
    val isOverviewScrolled by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }
    val overviewTopBarBackdropEnabled = isOverviewScrolled ||
        isNavTransitioning ||
        confirmationVisible ||
        hasOverlay

    val overviewTopBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgGroupedPrimary),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(
                    backdrop = overviewTopBarBackdrop,
                    enabled = overviewTopBarBackdropEnabled,
                    freezeRecording = { isNavTransitioning || confirmationVisible || hasOverlay },
                    maxRecordHeightPxProvider = overviewTopBarMaxRecordHeightProvider,
                )
                .testTag("server_management_list")
                .automationTarget("servers.manage.list"),
            contentPadding = PaddingValues(
                start = SettingsSubPageMetrics.HorizontalPadding,
                end = SettingsSubPageMetrics.HorizontalPadding,
                top = overviewTopClearance,
                bottom = navBottom + SettingsSubPageMetrics.BottomClearanceExtra,
            ),
            verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
        ) {
            item(key = "server_legacy_migration") {
                LegacyMigrationBannerCard(
                    bridge = migrationBridge,
                    onInstallNavidromePlugin = onLaunchPluginFilePicker,
                )
            }

            if (backupStatusContent != null) {
                item(key = "server_backup_status") {
                    backupStatusContent()
                }
            }

            if (activeServer != null) {
                item(key = "active_${activeServer.id.value}") {
                    val activePluginMeta = pluginsByServerId[activeServer.id]
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        MochiListSectionHeader(
                            text = stringResource(R.string.server_settings_section_active),
                            color = colors.labelSecondary,
                        )
                        ServerOverviewCard(
                            server = activeServer,
                            runtime = routeRuntimeStates[activeServer.id],
                            pluginMeta = activePluginMeta,
                            isActive = true,
                            enabled = !isSubmitting,
                            isQuickRouteTriggerHidden = routePickerController.isTriggerHidden &&
                                routePickerServerId == activeServer.id.value,
                            onQuickRouteBoundsChanged = onQuickRouteBoundsChanged,
                            onOpenDetail = { onOpenServerDetail(activeServer, activePluginMeta) },
                            onSwitchServer = {},
                            onQuickRoutePicker = { anchor ->
                                if (!MochiReopenSuppression.isSuppressed(anchor)) {
                                    onOpenQuickRoutePicker(activeServer.id.value, anchor)
                                }
                            },
                            onOpenPluginAuth = activePluginMeta
                                ?.takeIf { it.authSpec.hasAnyAuthMethod }
                                ?.let { meta -> { onOpenQuickPluginAuth(meta.pluginId) } },
                        )
                        if (activeServer.isSubsonic || activePluginMeta?.capabilities?.supportsShareManagement == true) {
                            ServerSharesEntryRow(
                                enabled = !isSubmitting,
                                onClick = { onOpenServerShares(activeServer) },
                            )
                        }
                    }
                }
            }

            if (otherServers.isNotEmpty()) {
                itemsIndexed(otherServers, key = { _, it -> it.id.value }) { index, server ->
                    val pluginMeta = pluginsByServerId[server.id]
                    val card: @Composable () -> Unit = {
                        ServerOverviewCard(
                            server = server,
                            runtime = routeRuntimeStates[server.id],
                            pluginMeta = pluginMeta,
                            isActive = false,
                            enabled = !isSubmitting,
                            onOpenDetail = { onOpenServerDetail(server, pluginMeta) },
                            onSwitchServer = { onSelectOtherServer(server) },
                            onQuickRoutePicker = {},
                        )
                    }
                    if (index == 0) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            MochiListSectionHeader(
                                text = stringResource(R.string.server_settings_section_others),
                                color = colors.labelSecondary,
                            )
                            card()
                        }
                    } else {
                        card()
                    }
                }
            }

            if (pluginViewModel != null) {
                item(key = "plugin_sources_section") {
                    PluginSourcesManagementSection(
                        pluginViewModel = pluginViewModel,
                        installedPlugins = installedPlugins,
                        pluginImportState = pluginImportState,
                        isCheckingPluginUpdates = isCheckingPluginUpdates,
                        hasUrlInstalledPlugins = hasUrlInstalledPlugins,
                        onLaunchFilePicker = onLaunchPluginFilePicker,
                        onOpenUrlImportDialog = onOpenPluginUrlDialog,
                        onOpenPluginDetail = onOpenPluginDetail,
                    )
                }
            }

            if (servers.isEmpty()) {
                item(key = "empty_sources_card") {
                    ServerFormCard {
                        Text(
                            text = stringResource(R.string.server_settings_empty_title),
                            style = AmTheme.typography.headline,
                            color = colors.labelPrimary,
                        )
                        Text(
                            text = stringResource(R.string.server_settings_empty_body),
                            style = AmTheme.typography.subhead,
                            color = colors.labelSecondary,
                        )
                    }
                }
            }

            errorMessage?.let { message ->
                item(key = "server_management_error") { ServerFormError(message) }
            }
        }

        SettingsSubPageFloatingHeader(
            title = stringResource(R.string.server_settings_title),
            onBack = onBack,
            backTestTag = "server_back_button",
            backEnabled = !isSubmitting,
            topBarBackdrop = overviewTopBarBackdrop,
            canSampleBackdrop = { !isNavTransitioning && isOverviewScrolled },
            trailingAction = {
                var latestAddBounds by remember { mutableStateOf<Rect?>(null) }
                val cornerGlassSpec = remember(colors.isDark) {
                    resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
                }
                DetailCornerCircleButton(
                    onClick = {
                        if (!MochiReopenSuppression.isSuppressed(latestAddBounds)) {
                            onOpenAddSourceMenu(latestAddBounds)
                        }
                    },
                    spec = cornerGlassSpec,
                    backdrop = overviewTopBarBackdrop,
                    contentDescription = stringResource(R.string.server_settings_add_source),
                    testTag = "add_source_button",
                    enabled = !isSubmitting,
                    canSampleBackdrop = { !isNavTransitioning && isOverviewScrolled },
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .automationTarget(
                            id = "servers.manage.add_source",
                            enabled = !isSubmitting,
                            onClick = { onOpenAddSourceMenu(latestAddBounds) },
                        )
                        .onGloballyPositioned { coords ->
                            if (coords.isAttached) {
                                val rect = coords.boundsInWindow().takeIf { !it.isEmpty }
                                latestAddBounds = rect
                                onAddSourceAnchorChanged(rect)
                            }
                        }
                        .graphicsLayer {
                            alpha = if (addSourceController.isTriggerHidden) 0f else 1f
                        },
                ) {
                    WeiloMochiIcon(
                        spec = WeiloMochiIcons.Add,
                        tint = if (!isSubmitting) colors.labelPrimary else colors.labelTertiary,
                        size = 21.dp,
                    )
                }
            },
        )
    }
}

/**
 * Unified music source card:
 * - Tapping the card body directly opens the source's Detail & Route Management screen.
 * - Active remote server displays a clear "换线" quick-route action on the right.
 * - Inactive sources display an explicit "切换" button on the right.
 */
@Composable
internal fun ServerOverviewCard(
    server: ServerConfig,
    runtime: ServerRouteRuntimeState?,
    isActive: Boolean,
    enabled: Boolean,
    pluginMeta: InstalledPlugin? = null,
    isQuickRouteTriggerHidden: Boolean = false,
    onQuickRouteBoundsChanged: ((Rect?) -> Unit)? = null,
    onOpenDetail: () -> Unit,
    onSwitchServer: () -> Unit,
    onQuickRoutePicker: (Rect?) -> Unit,
    onOpenPluginAuth: (() -> Unit)? = null,
) {
    val colors = AmTheme.colors
    val cardShape = remember { MochiRoundedRectangle(26.dp) }
    val cardContainer = weiloMochiListColors().container
    var quickRouteBounds by remember { mutableStateOf<Rect?>(null) }
    val dotColor = healthToneColor(resolveServerHealthTone(server, runtime))
    val subtitle = when {
        server.isLocalFolder -> {
            val entries = remember(server.primaryUrl) { LocalFolderManifestCodec.decode(server.primaryUrl) }
            val enabledCount = entries.count { it.enabled }
            val pathSummary = localFolderSummary(server.primaryUrl)
            if (entries.isEmpty()) {
                stringResource(R.string.server_settings_local_unconfigured_hint)
            } else {
                "${stringResource(R.string.server_settings_local)} · $enabledCount/${entries.size} · $pathSummary"
            }
        }
        server.isPlugin -> {
            buildList {
                add(stringResource(R.string.plugin_section_header))
                pluginMeta?.version?.takeIf { it.isNotBlank() }?.let { add("v$it") }
                if (pluginMeta?.authState?.loggedIn == true) {
                    val nick = pluginMeta.authState.account?.nickname?.takeIf { it.isNotBlank() }
                    add(
                        if (nick != null) {
                            stringResource(R.string.plugin_auth_status_signed_in, nick)
                        } else {
                            stringResource(R.string.plugin_logged_in_badge)
                        },
                    )
                }
            }.joinToString(" · ")
        }
        else -> {
            formatRemoteOverviewSubtitle(
                server = server,
                runtime = runtime,
                routeModeLabel = routeModeLabel(server.routeMode),
                routesCountLabel = stringResource(
                    R.string.server_routes_count_summary,
                    server.resolvedEndpoints().size.coerceAtLeast(1),
                ),
            )
        }
    }

    val showTypeBadge = server.isLocalFolder || server.isPlugin
    val showUpdateBadge = pluginMeta?.hasAvailableUpdate == true
    val hasStatusBadges = showTypeBadge || isActive || showUpdateBadge

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(cardContainer, cardShape)
            .border(
                width = if (isActive) 1.dp else 0.5.dp,
                color = if (isActive) colors.brandPrimary.copy(alpha = 0.60f) else colors.glassBorderHighlight,
                shape = cardShape,
            )
            .padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .testTag("server_row_${server.id.value}")
                .automationTarget(
                    id = "servers.manage.source_row",
                    label = server.displayName(),
                    entryId = server.id.value,
                    enabled = enabled,
                    onClick = onOpenDetail,
                )
                .clickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClickLabel = stringResource(
                        if (server.isLocalFolder) R.string.server_settings_local_edit else R.string.server_settings_edit,
                    ),
                    onClick = onOpenDetail,
                )
                .padding(start = 16.dp, end = 10.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (server.isPlugin) {
                PluginIconBadge(
                    iconFilePath = pluginMeta?.iconFilePath,
                    size = 36.dp,
                    isEnhancer = pluginMeta?.isLxEnhancer == true,
                    enabled = pluginMeta?.enabled != false,
                    cacheKeyToken = pluginMeta?.updatedAtEpochMs?.toString(),
                    modifier = Modifier.testTag("server_card_plugin_icon_${server.id.value}"),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(dotColor, CircleShape),
                    )
                    Text(
                        text = server.displayName(),
                        style = AmTheme.typography.headline,
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                if (hasStatusBadges) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (showTypeBadge) {
                            Text(
                                text = stringResource(
                                    if (server.isPlugin) R.string.plugin_badge_label else R.string.server_settings_local,
                                ),
                                style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.Medium),
                                color = colors.labelSecondary,
                                maxLines = 1,
                                modifier = Modifier
                                    .clip(AmHardwareShapes.Capsule)
                                    .background(colors.surfaceElevated, AmHardwareShapes.Capsule)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                        if (isActive) {
                            Text(
                                text = stringResource(R.string.server_settings_active),
                                style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.brandText,
                                maxLines = 1,
                                modifier = Modifier
                                    .clip(AmHardwareShapes.Capsule)
                                    .background(colors.brandContainer, AmHardwareShapes.Capsule)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                        if (pluginMeta?.hasAvailableUpdate == true) {
                            Text(
                                text = stringResource(R.string.plugin_update_available_badge),
                                style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.brandText,
                                maxLines = 1,
                                modifier = Modifier
                                    .testTag("server_card_plugin_update_badge_${pluginMeta.pluginId}")
                                    .clip(AmHardwareShapes.Capsule)
                                    .background(colors.brandContainer, AmHardwareShapes.Capsule)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Text(
                    text = subtitle,
                    style = AmTheme.typography.caption1.tabularNumbers,
                    color = colors.labelSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        when {
            !isActive -> {
                WeiloMochiButton(
                    onClick = onSwitchServer,
                    enabled = enabled,
                    style = MochiButtonStyle.Tonal,
                    minHeight = 34.dp,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    yieldToScroll = true,
                    modifier = Modifier
                        .testTag("server_switch_${server.id.value}")
                        .automationTarget(
                            id = "servers.manage.switch_source",
                            entryId = server.id.value,
                            enabled = enabled,
                            onClick = onSwitchServer,
                        ),
                ) {
                    Text(
                        text = stringResource(R.string.server_settings_switch),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = if (enabled) colors.brandText else colors.labelTertiary,
                    )
                }
            }
            server.isPlugin && onOpenPluginAuth != null -> {
                WeiloMochiButton(
                    onClick = onOpenPluginAuth,
                    enabled = enabled,
                    style = MochiButtonStyle.Tonal,
                    minHeight = 34.dp,
                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 6.dp),
                    yieldToScroll = true,
                    modifier = Modifier.testTag("server_plugin_auth_${server.id.value}"),
                ) {
                    Text(
                        text = stringResource(R.string.plugin_detail_login_action),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = if (enabled) colors.brandText else colors.labelTertiary,
                    )
                }
            }
            server.isSubsonic -> {
                WeiloMochiButton(
                    onClick = { onQuickRoutePicker(quickRouteBounds) },
                    enabled = enabled,
                    style = MochiButtonStyle.Tonal,
                    minHeight = 34.dp,
                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 6.dp),
                    yieldToScroll = true,
                    modifier = Modifier
                        .testTag("server_quick_route_${server.id.value}")
                        .onGloballyPositioned { coords ->
                            if (coords.isAttached) {
                                val rect = coords.boundsInWindow().takeIf { !it.isEmpty }
                                quickRouteBounds = rect
                                onQuickRouteBoundsChanged?.invoke(rect)
                            }
                        }
                        .graphicsLayer { alpha = if (isQuickRouteTriggerHidden) 0f else 1f },
                ) {
                    Text(
                        text = stringResource(R.string.server_settings_switch_route),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = if (enabled) colors.brandText else colors.labelTertiary,
                    )
                }
            }
            else -> {
                WeiloMochiIcon(
                    spec = WeiloMochiIcons.ChevronForward,
                    tint = colors.labelTertiary,
                    size = 16.dp,
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun ServerSharesEntryRow(enabled: Boolean, onClick: () -> Unit) {
    val colors = AmTheme.colors
    val cardShape = remember { MochiRoundedRectangle(22.dp) }
    val cardContainer = weiloMochiListColors().container
    Row(
        modifier = Modifier.fillMaxWidth().testTag("server_shares_entry_button")
            .automationTarget("servers.manage.shares", enabled = enabled, onClick = onClick)
            .clip(cardShape).background(cardContainer, cardShape)
            .border(0.5.dp, colors.glassBorderHighlight, cardShape)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = stringResource(R.string.server_shares_entry_title), onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        WeiloMochiIcon(spec = WeiloMochiIcons.Link, tint = if (enabled) colors.brandText else colors.labelTertiary, size = 19.dp)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = stringResource(R.string.server_shares_entry_title), style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), color = if (enabled) colors.labelPrimary else colors.labelTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(text = stringResource(R.string.server_shares_entry_subtitle), style = AmTheme.typography.caption1, color = colors.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        WeiloMochiIcon(spec = WeiloMochiIcons.ChevronForward, tint = colors.labelTertiary, size = 15.dp)
    }
}
