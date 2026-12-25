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
import androidx.compose.foundation.shape.CircleShape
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
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.contextmenu.resolveAmContextMenuSurfaceTokens
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import ui.feice.mochi.basic.Text
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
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
 * Refined translucent Liquid Glass capsule placed in the Listen Now & Library top bars.
 * Shows the active source's health dot and name; tapping opens [QuickSourceSwitcherOverlay].
 */
@Composable
internal fun SourceSwitcherTriggerPill(
    activeServer: ServerConfig,
    runtimeState: ServerRouteRuntimeState?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isCompact: Boolean = false,
) {
    val colors = AmTheme.colors
    val tone = resolveServerHealthTone(activeServer, runtimeState)
    val dotColor = healthToneColor(tone)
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
            .automationTarget("servers.quick_switcher.trigger", label = activeServer.displayName(), onClick = onClick)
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
                onClickLabel = "$switchLabel: ${activeServer.displayName()}",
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
            text = activeServer.displayName(),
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

/**
 * Compact Emby/Infuse-style Liquid Glass source switcher popover:
 * - Pinned Local Music section at top (switches immediately or prompts adding a local directory).
 * - Saved remote servers below with live health dot, active route & latency summary.
 * - Direct one-tap library switch and close.
 * - Bottom entry to open Music Sources & Routes management.
 * - Strictly ZERO delete buttons inside this switcher.
 */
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
    val remoteServers = remember(servers) { servers.filter { it.isSubsonic } }
    val pluginServers = remember(servers) { servers.filter { it.isPlugin } }
    val pluginsByServerId = remember(installedPlugins) {
        installedPlugins.associateBy { it.serverId }
    }
    val title = stringResource(R.string.quick_switcher_title)
    val localRouteLabel = stringResource(R.string.server_settings_local)
    val pluginRouteLabel = stringResource(R.string.plugin_section_header)
    val toastController = LocalWeiloToastController.current
    val externalBackdrop = remember(backdrop) {
        backdrop?.let { mochiBackdropFromRaw(it.asRawBackdrop()) { it.backdropEpoch() } }
    }

    LaunchedEffect(controller) {
        snapshotFlow { controller.isTriggerHidden }.collect { hidden ->
            QuickSourceSwitcherAnchorState.isTriggerHidden = hidden
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            QuickSourceSwitcherAnchorState.reset()
        }
    }

    val handleCommit: (String, () -> Unit) -> Unit = { target, dismissMenu ->
        when {
            target == TargetManageSources -> {
                dismissMenu()
                onManageSources()
            }
            target == TargetAddLocal -> {
                dismissMenu()
                localFolderLauncher.launch(null)
            }
            target.startsWith(TargetServerPrefix) -> {
                val id = ServerId(target.removePrefix(TargetServerPrefix))
                dismissMenu()
                if (id != activeServerId) {
                    servers.firstOrNull { it.id == id }?.let { server ->
                        val routeLabel = when {
                            server.isLocalFolder -> localRouteLabel
                            server.isPlugin -> pluginRouteLabel
                            else -> {
                                val runtime = routeRuntimeStates[server.id]
                                resolveActiveEndpoint(server, runtime)?.effectiveLabel
                                    ?: server.resolvedEndpoints().firstOrNull { it.enabled }?.effectiveLabel
                            }
                        }
                        toastController.showServerSwitch(
                            serverName = server.displayName(context.resources),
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
        onCollapseFinished = {
            if (!visible) {
                QuickSourceSwitcherAnchorState.reset()
            }
        },
        scrimTestTag = "quick_source_switcher_scrim",
        panelTestTag = "quick_source_switcher_panel",
    ) {
        val commitTarget: (String) -> Unit = { target -> handleCommit(target, dismiss) }
        Column(
            modifier = Modifier.fillMaxWidth().automationTarget("servers.quick_switcher.panel").semantics { paneTitle = title }.padding(vertical = 8.dp),
        ) {
            Text(
                text = title,
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                color = tokens.labelSecondary,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .semantics { heading() },
            )

            // Pinned Local Music section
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
                    val folderEntries = remember(local.primaryUrl) {
                        LocalFolderManifestCodec.decode(local.primaryUrl)
                    }
                    val enabledCount = folderEntries.count { it.enabled }
                    val localSubtitle = if (folderEntries.isEmpty()) {
                        stringResource(R.string.server_settings_local_unconfigured_hint)
                    } else {
                        "${stringResource(R.string.server_settings_local)} · $enabledCount/${folderEntries.size}"
                    }
                    QuickSwitcherRow(
                        target = "$TargetServerPrefix${local.id.value}",
                        testTag = "quick_switcher_item_${local.id.value}",
                        title = local.name,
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

            if (remoteServers.isNotEmpty()) {
                AmHairlineDivider(
                    modifier = Modifier.padding(vertical = 6.dp),
                    startIndent = 14.dp,
                    endIndent = 14.dp,
                    color = tokens.dividerColor,
                )
                Text(
                    text = stringResource(R.string.quick_switcher_remote_header),
                    style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.labelSecondary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                remoteServers.forEach { server ->
                    val runtime = routeRuntimeStates[server.id]
                    val activeEp = resolveActiveEndpoint(server, runtime)
                    val health = activeEp?.let { runtime?.endpointHealth?.get(it.id) }
                    val subtitle = formatQuickSwitcherRemoteSubtitle(
                        server = server,
                        runtime = runtime,
                        routeModeLabel = routeModeLabel(server.routeMode),
                        routesCountLabel = stringResource(
                            R.string.server_routes_count_summary,
                            server.resolvedEndpoints().size.coerceAtLeast(1),
                        ),
                        statusLabelOverride = if (health != null) probeStatusLabel(health) else null,
                    )
                    QuickSwitcherRow(
                        target = "$TargetServerPrefix${server.id.value}",
                        testTag = "quick_switcher_item_${server.id.value}",
                        title = server.displayName(),
                        subtitle = subtitle,
                        dotColor = healthToneColor(resolveServerHealthTone(server, runtime)),
                        isActive = server.id == activeServerId,
                        trailingText = null,
                        primaryTextColor = tokens.labelPrimary,
                        secondaryTextColor = tokens.labelSecondary,
                        accentColor = amColors.brandText,
                        onClick = commitTarget,
                    )
                }
            }

            AmHairlineDivider(
                modifier = Modifier.padding(vertical = 6.dp),
                startIndent = 14.dp,
                endIndent = 14.dp,
                color = tokens.dividerColor,
            )

            Text(
                text = stringResource(R.string.plugin_section_header),
                style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.SemiBold),
                color = tokens.labelSecondary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            if (pluginServers.isEmpty()) {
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
                pluginServers.forEach { pluginServer ->
                    val pluginMeta = pluginsByServerId[pluginServer.id]
                    val signedInName = pluginMeta?.authState
                        ?.takeIf { it.loggedIn }
                        ?.account?.nickname?.takeIf { it.isNotBlank() }
                    val subtitle = when {
                        signedInName != null -> stringResource(R.string.plugin_auth_status_signed_in, signedInName)
                        pluginMeta?.authState?.loggedIn == true -> stringResource(R.string.plugin_logged_in_badge)
                        !pluginMeta?.version.isNullOrBlank() -> "$pluginRouteLabel · v${pluginMeta.version}"
                        else -> pluginRouteLabel
                    }
                    QuickSwitcherRow(
                        target = "$TargetServerPrefix${pluginServer.id.value}",
                        testTag = "quick_switcher_item_${pluginServer.id.value}",
                        title = pluginServer.name,
                        subtitle = subtitle,
                        dotColor = healthToneColor(ServerHealthTone.HEALTHY),
                        isActive = pluginServer.id == activeServerId,
                        trailingText = null,
                        primaryTextColor = tokens.labelPrimary,
                        secondaryTextColor = tokens.labelSecondary,
                        accentColor = amColors.brandText,
                        leading = {
                            PluginIconBadge(
                                iconFilePath = pluginMeta?.iconFilePath,
                                size = 24.dp,
                                isEnhancer = pluginMeta?.isLxEnhancer == true,
                                enabled = pluginMeta?.enabled != false,
                                cacheKeyToken = pluginMeta?.updatedAtEpochMs?.toString(),
                                modifier = Modifier.testTag("quick_switcher_plugin_icon_${pluginServer.id.value}"),
                            )
                        },
                        onClick = commitTarget,
                    )
                }
            }

            AmHairlineDivider(
                modifier = Modifier.padding(vertical = 6.dp),
                startIndent = 14.dp,
                endIndent = 14.dp,
                color = tokens.dividerColor,
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .heightIn(min = 44.dp)
                    .testTag("quick_switcher_manage_sources")
                    .mochiMenuTarget(
                        key = TargetManageSources,
                        enabled = true,
                        onSelect = { commitTarget(TargetManageSources) },
                    )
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

@Composable
private fun QuickSwitcherRow(
    target: String,
    testTag: String,
    title: String,
    subtitle: String,
    dotColor: Color,
    isActive: Boolean,
    trailingText: String?,
    primaryTextColor: Color,
    secondaryTextColor: Color,
    accentColor: Color,
    leading: (@Composable () -> Unit)? = null,
    onClick: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .heightIn(min = 50.dp)
            .testTag(testTag)
            .mochiMenuTarget(
                key = target,
                enabled = true,
                onSelect = { onClick(target) },
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = { onClick(target) },
            )
            .semantics { contentDescription = "$title, $subtitle" }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (leading != null) {
            leading()
        } else {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor, CircleShape),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = AmTheme.typography.subhead.copy(
                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (isActive) accentColor else primaryTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = AmTheme.typography.caption1.tabularNumbers,
                color = secondaryTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (isActive) {
            Image(painter = rememberVectorPainter(WeiloMochiIcons.checkmark()), contentDescription = null, colorFilter = ColorFilter.tint(accentColor), modifier = Modifier.size(18.dp))
        } else if (!trailingText.isNullOrBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(text = trailingText, style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold), color = accentColor)
                Image(painter = rememberVectorPainter(WeiloMochiIcons.chevronForward()), contentDescription = null, colorFilter = ColorFilter.tint(accentColor), modifier = Modifier.size(12.dp))
            }
        }
    }
}
