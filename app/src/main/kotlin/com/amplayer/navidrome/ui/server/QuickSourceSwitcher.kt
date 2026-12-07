package com.amplayer.navidrome.ui.server

import android.content.Intent
import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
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
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.resolveAmContextMenuSurfaceTokens
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.components.liquidInteractiveGlass
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuAnchor
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuOverlayHost
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTarget
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTrigger
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.kyant.capsule.ContinuousCapsule
import kotlinx.collections.immutable.ImmutableList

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

    Row(
        modifier = modifier
            .heightIn(min = if (isCompact) 30.dp else 34.dp)
            .widthIn(max = if (isCompact) 132.dp else 156.dp)
            .testTag("top_bar_source_switcher")
            .clip(ContinuousCapsule)
            .background(pillFill, ContinuousCapsule)
            .border(0.6.dp, rimBrush, ContinuousCapsule)
            .liquidMenuTrigger(
                isInScrollableContainer = false,
                bloomShape = ContinuousCapsule,
                anchorId = "top_bar_source_switcher",
                accessibilityActionLabel = "$switchLabel: ${activeServer.name}",
                onOpen = { onClick() },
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
            text = activeServer.name,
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
    val remoteServers = remember(servers) { servers.filterNot { it.isLocalFolder } }
    val title = stringResource(R.string.quick_switcher_title)
    val localRouteLabel = stringResource(R.string.server_settings_local)
    val toastController = LocalWeiloToastController.current

    val handleCommit: (String) -> Unit = { target ->
        when {
            target == TargetManageSources -> {
                onDismiss()
                onManageSources()
            }
            target == TargetAddLocal -> {
                onDismiss()
                localFolderLauncher.launch(null)
            }
            target.startsWith(TargetServerPrefix) -> {
                val id = ServerId(target.removePrefix(TargetServerPrefix))
                onDismiss()
                if (id != activeServerId) {
                    servers.firstOrNull { it.id == id }?.let { server ->
                        val routeLabel = if (server.isLocalFolder) {
                            localRouteLabel
                        } else {
                            val runtime = routeRuntimeStates[server.id]
                            resolveActiveEndpoint(server, runtime)?.effectiveLabel
                                ?: server.resolvedEndpoints().firstOrNull { it.enabled }?.effectiveLabel
                        }
                        toastController.showServerSwitch(
                            serverName = server.name,
                            routeLabel = routeLabel,
                        )
                    }
                    onSelectServer(id)
                }
            }
        }
    }

    BackHandler(enabled = visible, onBack = onDismiss)

    LiquidMenuOverlayHost(
        visible = visible,
        anchor = remember {
            LiquidMenuAnchor(
                anchorYFraction = 0.24f,
                preferredWidthDp = 316f,
                hideTriggerSource = false,
            )
        },
        onDismiss = onDismiss,
        onCommitTarget = handleCommit,
        backdrop = backdrop,
        isDarkSurface = amColors.isDark,
        panelTestTag = "quick_source_switcher_panel",
        scrimTestTag = "quick_source_switcher_scrim",
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState())
                .semantics { paneTitle = title }
                .padding(vertical = 8.dp),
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
                    onClick = handleCommit,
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
                        onClick = handleCommit,
                    )
                }
            }

            if (remoteServers.isNotEmpty()) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    thickness = 0.5.dp,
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
                        title = server.name,
                        subtitle = subtitle,
                        dotColor = healthToneColor(resolveServerHealthTone(server, runtime)),
                        isActive = server.id == activeServerId,
                        trailingText = null,
                        primaryTextColor = tokens.labelPrimary,
                        secondaryTextColor = tokens.labelSecondary,
                        accentColor = amColors.brandText,
                        onClick = handleCommit,
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                thickness = 0.5.dp,
                color = tokens.dividerColor,
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .heightIn(min = 44.dp)
                    .testTag("quick_switcher_manage_sources")
                    .liquidMenuTarget(TargetManageSources, enabled = true)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = { handleCommit(TargetManageSources) },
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
    onClick: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .heightIn(min = 50.dp)
            .testTag(testTag)
            .liquidMenuTarget(target, enabled = true)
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
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor, CircleShape),
        )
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
            Image(
                painter = rememberVectorPainter(WeiloMochiIcons.checkmark()),
                contentDescription = null,
                colorFilter = ColorFilter.tint(accentColor),
                modifier = Modifier.size(18.dp),
            )
        } else if (!trailingText.isNullOrBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = trailingText,
                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                    color = accentColor,
                )
                Image(
                    painter = rememberVectorPainter(WeiloMochiIcons.chevronForward()),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(accentColor),
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}
