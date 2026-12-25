package com.amplayer.navidrome.ui.server

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.contextmenu.resolveAmContextMenuSurfaceTokens
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.asRawBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.backdropEpoch
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.ui.plugin.PluginIconBadge
import com.kyant.capsule.ContinuousCapsule
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.MochiAlign
import ui.feice.mochi.basic.MochiAnchoredMenuController
import ui.feice.mochi.basic.MochiAnchoredMenuOverlay
import ui.feice.mochi.basic.MochiOpenMode
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.menu.MochiReopenSuppression
import ui.feice.mochi.basic.mochiMenuTarget
import ui.feice.mochi.basic.rememberMochiAnchoredMenuController
import ui.feice.mochi.effect.glass.mochiBackdropFromRaw

private object QuickSourceSwitcherAnchorState {
    var anchorBoundsInWindow by mutableStateOf<Rect?>(null)
    var activeTriggerToken by mutableStateOf<Any?>(null)
    var isTriggerHidden by mutableStateOf(false)

    fun reset() {
        isTriggerHidden = false
        activeTriggerToken = null
        anchorBoundsInWindow = null
    }
}

/**
 * Translucent Liquid Glass capsule placed in the Library top bar.
 * Shows the active source's custom display name and truthful health dot.
 */
@Composable
internal fun SourceSwitcherTriggerPill(
    activeServer: ServerConfig,
    runtimeState: ServerRouteRuntimeState?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isCompact: Boolean = false,
    pluginMeta: InstalledPlugin? = null,
) {
    val colors = AmTheme.colors
    val pluginManager = rememberOptionalPluginManager()
    val endpointInfoMap = rememberPluginEndpointDisplayMap(
        active = activeServer.isPlugin && pluginMeta != null,
        pluginManager = pluginManager,
        plugins = remember(pluginMeta) { listOfNotNull(pluginMeta) },
    )
    val endpointInfo = pluginMeta?.let { endpointInfoMap[it.pluginId] }
    val tone = resolveServerHealthTone(
        server = activeServer,
        runtime = runtimeState,
        pluginMeta = pluginMeta,
        hasConfiguredEndpoints = endpointInfo?.hasConfiguredEndpoints,
    )
    val dotColor = healthToneColor(tone)
    val pillLabel = resolveActiveSourcePillTitle(
        activeServer = activeServer,
        pluginMeta = pluginMeta,
        fallbackDisplayName = activeServer.displayName(),
    )
    val pillFill = if (colors.isDark) {
        colors.surfaceElevated.copy(alpha = 0.72f)
    } else {
        colors.surfaceCard.copy(alpha = 0.84f)
    }
    val rimBrush = Brush.verticalGradient(
        colors = listOf(
            Color.White.copy(alpha = if (colors.isDark) 0.20f else 0.72f),
            Color.White.copy(alpha = if (colors.isDark) 0.06f else 0.24f),
        ),
    )
    val switchLabel = stringResource(R.string.quick_switcher_title)
    val triggerToken = remember { Any() }
    var triggerBoundsInWindow by remember { mutableStateOf<Rect?>(null) }
    val isHiddenByOverlay = QuickSourceSwitcherAnchorState.isTriggerHidden &&
        QuickSourceSwitcherAnchorState.activeTriggerToken === triggerToken

    Row(
        modifier = modifier
            .heightIn(min = if (isCompact) 30.dp else 34.dp)
            .widthIn(max = if (isCompact) 132.dp else 156.dp)
            .testTag("top_bar_source_switcher")
            .automationTarget("servers.quick_switcher.trigger", label = pillLabel, onClick = onClick)
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    val rect = coords.boundsInWindow().takeIf { !it.isEmpty }
                    triggerBoundsInWindow = rect
                    if (QuickSourceSwitcherAnchorState.activeTriggerToken === triggerToken) {
                        QuickSourceSwitcherAnchorState.anchorBoundsInWindow = rect
                    }
                }
            }
            .graphicsLayer { alpha = if (isHiddenByOverlay) 0f else 1f }
            .clip(ContinuousCapsule)
            .background(pillFill, ContinuousCapsule)
            .border(0.6.dp, rimBrush, ContinuousCapsule)
            .clickable(
                role = Role.Button,
                onClickLabel = "$switchLabel: $pillLabel",
                onClick = {
                    val anchor = triggerBoundsInWindow
                    if (MochiReopenSuppression.isSuppressed(anchor)) return@clickable
                    QuickSourceSwitcherAnchorState.activeTriggerToken = triggerToken
                    QuickSourceSwitcherAnchorState.anchorBoundsInWindow = anchor
                    onClick()
                },
            )
            .padding(
                horizontal = if (isCompact) 9.dp else 11.dp,
                vertical = if (isCompact) 5.dp else 6.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(if (isCompact) 6.5.dp else 7.dp)
                .clip(CircleShape)
                .background(dotColor, CircleShape),
        )
        Text(
            text = pillLabel,
            style = (if (isCompact) AmTheme.typography.caption1 else AmTheme.typography.subhead).copy(
                fontWeight = FontWeight.SemiBold,
            ),
            color = colors.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Image(
            painter = rememberVectorPainter(WeiloMochiIcons.chevronDown()),
            contentDescription = null,
            colorFilter = ColorFilter.tint(colors.labelSecondary),
            modifier = Modifier.size(if (isCompact) 12.dp else 13.dp),
        )
    }
}

private const val TargetManageSources = "quick_switcher_manage"
private const val TargetAddLocal = "quick_switcher_add_local"
private const val TargetServerPrefix = "quick_switcher_server:"

@Composable
internal fun QuickSourceSwitcherOverlay(
    visible: Boolean,
    servers: ImmutableList<ServerConfig>,
    activeServerId: ServerId?,
    routeRuntimeStates: Map<ServerId, ServerRouteRuntimeState>,
    backdrop: LiquidBackdrop?,
    onSelectServer: (ServerId) -> Unit,
    onAddLocalFolder: (String) -> Unit,
    onManageSources: () -> Unit,
    onDismiss: () -> Unit,
    installedPlugins: ImmutableList<InstalledPlugin> = persistentListOf(),
    controller: MochiAnchoredMenuController = rememberMochiAnchoredMenuController(),
) {
    val context = LocalContext.current
    val amColors = AmTheme.colors
    val palette = LocalLiquidGlassPalette.current
    val tokens = remember(amColors.isDark, palette) {
        resolveAmContextMenuSurfaceTokens(isDarkSurface = amColors.isDark, glassPalette = palette)
    }
    val pluginManager = rememberOptionalPluginManager()
    val livePlugins = pluginManager?.installedPlugins?.collectAsStateWithLifecycle()?.value
    val livePackages = pluginManager?.installedPackages?.collectAsStateWithLifecycle()?.value ?: persistentListOf()
    val effectivePlugins = remember(installedPlugins, livePlugins) {
        if (installedPlugins.isNotEmpty()) installedPlugins else (livePlugins ?: persistentListOf())
    }
    val pluginsByServerId = remember(effectivePlugins) { effectivePlugins.associateBy { it.serverId } }
    val packageNamesById = remember(livePackages) { livePackages.associate { it.packageId to it.name } }
    val endpointInfoByPluginId = rememberPluginEndpointDisplayMap(
        active = visible,
        pluginManager = pluginManager,
        plugins = effectivePlugins,
    )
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
            onAddLocalFolder(treeUri.toString())
        }
    }

    val localServers = remember(servers) { servers.filter { it.isLocalFolder } }
    val legacyServers = remember(servers) { servers.filter { it.isSubsonic } }
    val pluginPartition = remember(servers, activeServerId, pluginsByServerId, packageNamesById, endpointInfoByPluginId) {
        partitionQuickSwitcherPlugins(
            pluginServers = servers.filter { it.isPlugin },
            activeServerId = activeServerId,
            pluginsByServerId = pluginsByServerId,
            packageNamesById = packageNamesById,
            endpointInfoByPluginId = endpointInfoByPluginId,
        )
    }
    val title = stringResource(R.string.quick_switcher_title)
    val localRouteLabel = stringResource(R.string.server_settings_local)
    val pluginRouteLabel = stringResource(R.string.plugin_section_header)
    val signedInLabel = stringResource(R.string.plugin_logged_in_badge)
    val notConfiguredLabel = stringResource(R.string.plugin_not_configured_badge)
    val notSignedInLabel = stringResource(R.string.plugin_not_logged_in_badge)
    val toastController = LocalWeiloToastController.current
    val externalBackdrop = remember(backdrop) {
        backdrop?.let { mochiBackdropFromRaw(it.asRawBackdrop()) { it.backdropEpoch() } }
    }

    LaunchedEffect(controller) {
        snapshotFlow { controller.isTriggerHidden }.collect { hidden ->
            QuickSourceSwitcherAnchorState.isTriggerHidden = hidden
        }
    }
    DisposableEffect(Unit) { onDispose { QuickSourceSwitcherAnchorState.reset() } }

    val handleCommit: (String, () -> Unit) -> Unit = { target, dismissMenu ->
        when {
            target == TargetManageSources -> {
                dismissMenu()
                onManageSources()
            }
            target == TargetAddLocal -> {
                dismissMenu()
                localFolderLauncher.launch(buildDefaultMusicFolderInitialUri())
            }
            target.startsWith(TargetServerPrefix) -> {
                val id = ServerId(target.removePrefix(TargetServerPrefix))
                dismissMenu()
                if (id != activeServerId) {
                    servers.firstOrNull { it.id == id }?.let { server ->
                        val meta = pluginsByServerId[server.id]
                        val routeLabel = when {
                            server.isLocalFolder -> localRouteLabel
                            server.isPlugin -> meta?.let { packageNamesById[it.packageId] } ?: pluginRouteLabel
                            else -> {
                                val runtime = routeRuntimeStates[server.id]
                                resolveActiveEndpoint(server, runtime)?.effectiveLabel
                                    ?: server.resolvedEndpoints().firstOrNull { it.enabled }?.effectiveLabel
                            }
                        }
                        toastController.showServerSwitch(
                            serverName = resolveActiveSourcePillTitle(server, meta, server.displayName(context.resources)),
                            routeLabel = routeLabel,
                        )
                    }
                    onSelectServer(id)
                }
            }
        }
    }

    if (visible) {
        RegisterAutomationOverlay("servers.quick_switcher", "library.", onDismiss)
    }
    MochiAnchoredMenuOverlay(
        visible = visible,
        onDismissRequest = onDismiss,
        anchorBoundsInWindow = QuickSourceSwitcherAnchorState.anchorBoundsInWindow,
        anchorYFraction = 0.24f,
        openMode = MochiOpenMode.Cover,
        align = MochiAlign.End,
        anchorGap = 0.dp,
        panelWidth = 316.dp,
        maxHeight = 460.dp,
        externalBackdrop = externalBackdrop,
        isDarkSurfaceOverride = amColors.isDark,
        controller = controller,
        onCollapseFinished = { if (!visible) QuickSourceSwitcherAnchorState.reset() },
        scrimTestTag = "quick_source_switcher_scrim",
        panelTestTag = "quick_source_switcher_panel",
    ) {
        val commitTarget: (String) -> Unit = { target -> handleCommit(target, dismiss) }
        val scrollState = rememberScrollState()
        RegisterAutomationScrollContainer("servers.quick_switcher.list", scrollState = scrollState)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .automationTarget("servers.quick_switcher.panel")
                .semantics { paneTitle = title }
                .padding(vertical = 8.dp),
        ) {
            Text(
                text = title,
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                color = tokens.labelSecondary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).semantics { heading() },
            )

            // Pinned Local Folders section
            if (localServers.isEmpty()) {
                QuickSwitcherRow(
                    target = TargetAddLocal,
                    testTag = "quick_switcher_local_add",
                    title = stringResource(R.string.server_settings_local_title),
                    subtitle = stringResource(R.string.server_settings_local_unconfigured_hint),
                    dotColor = healthToneColor(ServerHealthTone.NEUTRAL),
                    isActive = false,
                    trailingText = stringResource(R.string.server_settings_local_add_action),
                    primaryTextColor = tokens.labelPrimary,
                    secondaryTextColor = tokens.labelSecondary,
                    accentColor = amColors.brandText,
                    onClick = commitTarget,
                )
            } else {
                localServers.forEach { local ->
                    val folderEntries = remember(local.primaryUrl) { LocalFolderManifestCodec.decode(local.primaryUrl) }
                    val enabledCount = folderEntries.count { it.enabled }
                    val localSubtitle = if (folderEntries.isEmpty()) {
                        stringResource(R.string.server_settings_local_unconfigured_hint)
                    } else {
                        "$localRouteLabel · $enabledCount/${folderEntries.size}"
                    }
                    QuickSwitcherRow(
                        target = "$TargetServerPrefix${local.id.value}",
                        testTag = "quick_switcher_item_${local.id.value}",
                        title = local.displayName(),
                        subtitle = localSubtitle,
                        dotColor = healthToneColor(resolveServerHealthTone(local, null)),
                        isActive = local.id == activeServerId,
                        trailingText = null,
                        primaryTextColor = tokens.labelPrimary,
                        secondaryTextColor = tokens.labelSecondary,
                        accentColor = amColors.brandText,
                        onClick = commitTarget,
                    )
                }
            }

            // Self-Hosted Multi-Instance Servers section
            if (pluginPartition.selfHostedMultiInstance.isNotEmpty()) {
                QuickSwitcherDivider(tokens.dividerColor)
                QuickSwitcherSectionHeader(stringResource(R.string.quick_switcher_self_hosted_header), tokens.labelSecondary)
                pluginPartition.selfHostedMultiInstance.forEach { pluginServer ->
                    val meta = pluginsByServerId[pluginServer.id]
                    val endpointInfo = meta?.let { endpointInfoByPluginId[it.pluginId] }
                    val displayName = resolveActiveSourcePillTitle(pluginServer, meta, pluginServer.name)
                    val subtitle = formatMultiInstanceQuickSwitcherSubtitle(
                        instanceName = displayName,
                        packageName = meta?.let { packageNamesById[it.packageId] },
                        endpointInfo = endpointInfo,
                        pluginMeta = meta,
                        signedInLabel = signedInLabel,
                        notConfiguredLabel = notConfiguredLabel,
                        notSignedInLabel = notSignedInLabel,
                        pluginFallbackLabel = pluginRouteLabel,
                    )
                    QuickSwitcherRow(
                        target = "$TargetServerPrefix${pluginServer.id.value}",
                        testTag = "quick_switcher_item_${pluginServer.id.value}",
                        title = displayName,
                        subtitle = subtitle,
                        dotColor = healthToneColor(resolvePluginHealthTone(meta, endpointInfo?.hasConfiguredEndpoints)),
                        isActive = pluginServer.id == activeServerId,
                        trailingText = null,
                        primaryTextColor = tokens.labelPrimary,
                        secondaryTextColor = tokens.labelSecondary,
                        accentColor = amColors.brandText,
                        leading = {
                            PluginIconBadge(
                                iconFilePath = meta?.iconFilePath,
                                size = 24.dp,
                                isEnhancer = meta?.isLxEnhancer == true,
                                enabled = meta?.enabled != false,
                                cacheKeyToken = meta?.updatedAtEpochMs?.toString(),
                                modifier = Modifier.testTag("quick_switcher_plugin_icon_${pluginServer.id.value}"),
                            )
                        },
                        onClick = commitTarget,
                    )
                }
            }

            // Legacy retired Subsonic servers (if any remain before cleanup)
            if (legacyServers.isNotEmpty()) {
                QuickSwitcherDivider(tokens.dividerColor)
                QuickSwitcherSectionHeader(stringResource(R.string.quick_switcher_legacy_header), tokens.labelSecondary)
                legacyServers.forEach { server ->
                    QuickSwitcherRow(
                        target = "$TargetServerPrefix${server.id.value}",
                        testTag = "quick_switcher_item_${server.id.value}",
                        title = server.displayName(),
                        subtitle = extractReadableHost(server.primaryUrl).ifBlank { server.username },
                        dotColor = healthToneColor(ServerHealthTone.NEUTRAL),
                        isActive = server.id == activeServerId,
                        trailingText = null,
                        primaryTextColor = tokens.labelPrimary,
                        secondaryTextColor = tokens.labelSecondary,
                        accentColor = amColors.brandText,
                        onClick = commitTarget,
                    )
                }
            }

            // Other Audio Plugins section (or empty import prompt when no plugins exist at all)
            val hasAnyPlugins = pluginPartition.selfHostedMultiInstance.isNotEmpty() || pluginPartition.otherPlugins.isNotEmpty()
            if (!hasAnyPlugins || pluginPartition.otherPlugins.isNotEmpty()) {
                QuickSwitcherDivider(tokens.dividerColor)
                QuickSwitcherSectionHeader(
                    text = stringResource(
                        if (pluginPartition.selfHostedMultiInstance.isNotEmpty()) {
                            R.string.quick_switcher_other_plugins_header
                        } else {
                            R.string.plugin_section_header
                        },
                    ),
                    color = tokens.labelSecondary,
                )
                if (!hasAnyPlugins) {
                    QuickSwitcherRow(
                        target = TargetManageSources,
                        testTag = "quick_switcher_plugins_empty",
                        title = stringResource(R.string.plugin_manage_or_import),
                        subtitle = stringResource(R.string.plugin_add_from_file),
                        dotColor = healthToneColor(ServerHealthTone.NEUTRAL),
                        isActive = false,
                        trailingText = stringResource(R.string.server_settings_local_add_action),
                        primaryTextColor = tokens.labelPrimary,
                        secondaryTextColor = tokens.labelSecondary,
                        accentColor = amColors.brandText,
                        onClick = commitTarget,
                    )
                } else {
                    pluginPartition.otherPlugins.forEach { pluginServer ->
                        val meta = pluginsByServerId[pluginServer.id]
                        val endpointInfo = meta?.let { endpointInfoByPluginId[it.pluginId] }
                        val displayName = resolveActiveSourcePillTitle(pluginServer, meta, pluginServer.name)
                        val subtitle = formatSinglePluginQuickSwitcherSubtitle(
                            pluginMeta = meta,
                            endpointInfo = endpointInfo,
                            signedInAs = { nick -> context.getString(R.string.plugin_auth_status_signed_in, nick) },
                            signedInLabel = signedInLabel,
                            notConfiguredLabel = notConfiguredLabel,
                            notSignedInLabel = notSignedInLabel,
                            pluginFallbackLabel = pluginRouteLabel,
                        )
                        QuickSwitcherRow(
                            target = "$TargetServerPrefix${pluginServer.id.value}",
                            testTag = "quick_switcher_item_${pluginServer.id.value}",
                            title = displayName,
                            subtitle = subtitle,
                            dotColor = healthToneColor(resolvePluginHealthTone(meta, endpointInfo?.hasConfiguredEndpoints)),
                            isActive = pluginServer.id == activeServerId,
                            trailingText = null,
                            primaryTextColor = tokens.labelPrimary,
                            secondaryTextColor = tokens.labelSecondary,
                            accentColor = amColors.brandText,
                            leading = {
                                PluginIconBadge(
                                    iconFilePath = meta?.iconFilePath,
                                    size = 24.dp,
                                    isEnhancer = meta?.isLxEnhancer == true,
                                    enabled = meta?.enabled != false,
                                    cacheKeyToken = meta?.updatedAtEpochMs?.toString(),
                                    modifier = Modifier.testTag("quick_switcher_plugin_icon_${pluginServer.id.value}"),
                                )
                            },
                            onClick = commitTarget,
                        )
                    }
                }
            }

            QuickSwitcherDivider(tokens.dividerColor)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .heightIn(min = 44.dp)
                    .testTag("quick_switcher_manage_sources")
                    .automationTarget("servers.quick_switcher.manage", onClick = { commitTarget(TargetManageSources) })
                    .mochiMenuTarget(key = TargetManageSources, enabled = true, onSelect = { commitTarget(TargetManageSources) })
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = { commitTarget(TargetManageSources) },
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = stringResource(R.string.quick_switcher_manage_sources),
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = amColors.brandText,
                )
            }
        }
    }
}
