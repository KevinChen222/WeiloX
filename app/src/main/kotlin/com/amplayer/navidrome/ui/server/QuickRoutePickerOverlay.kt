package com.amplayer.navidrome.ui.server

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.resolveAmContextMenuSurfaceTokens
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.asRawBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.backdropEpoch
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.kyant.capsule.ContinuousCapsule
import ui.feice.mochi.basic.MochiAlign
import ui.feice.mochi.basic.MochiAnchoredMenuController
import ui.feice.mochi.basic.MochiAnchoredMenuOverlay
import ui.feice.mochi.basic.MochiOpenMode
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.mochiMenuTarget
import ui.feice.mochi.basic.rememberMochiAnchoredMenuController
import ui.feice.mochi.effect.glass.mochiBackdropFromRaw

private const val RouteTargetAuto = "quick_route_auto"
private const val RouteTargetPreferPrefix = "quick_route_prefer:"
private const val RouteTargetProbeAll = "quick_route_probe_all"

/**
 * Compact Liquid Glass quick route picker launched from the active remote server's "换线" button.
 * Lets the user switch between Auto, Prefer endpoint, or Lock endpoint, or trigger Probe All,
 * strictly without interrupting current playback or clearing the queue.
 */
@Composable
internal fun QuickRoutePickerOverlay(
    server: ServerConfig?,
    runtimeState: ServerRouteRuntimeState?,
    isProbing: Boolean,
    backdrop: LiquidBackdrop?,
    onSelectRoute: (mode: EndpointRouteMode, preferredEndpointId: String?) -> Unit,
    onProbeAll: () -> Unit,
    onDismiss: () -> Unit,
    anchorBoundsInWindow: Rect? = null,
    controller: MochiAnchoredMenuController = rememberMochiAnchoredMenuController(),
) {
    var renderedServer by remember { mutableStateOf<ServerConfig?>(null) }
    if (server != null && !server.isLocalFolder) {
        renderedServer = server
    }
    val visible = server != null && !server.isLocalFolder
    val targetServer = renderedServer ?: return
    val amColors = AmTheme.colors
    val palette = LocalLiquidGlassPalette.current
    val tokens = remember(amColors.isDark, palette) {
        resolveAmContextMenuSurfaceTokens(isDarkSurface = amColors.isDark, glassPalette = palette)
    }
    val enabledEndpoints = remember(targetServer) {
        targetServer.resolvedEndpoints().filter { it.enabled }
    }
    val currentMode = runtimeState?.mode ?: targetServer.routeMode
    val currentPreferredId = targetServer.preferredEndpointId
    val title = stringResource(R.string.quick_route_picker_title, targetServer.name)
    val autoRouteLabel = stringResource(R.string.server_routes_mode_auto)
    val lockHintLabel = stringResource(R.string.quick_route_picker_lock_hint)
    val toastController = LocalWeiloToastController.current
    val externalBackdrop = remember(backdrop) {
        backdrop?.let { mochiBackdropFromRaw(it.asRawBackdrop()) { it.backdropEpoch() } }
    }

    val handleCommit: (String, () -> Unit) -> Unit = { target, dismissMenu ->
        when {
            target == RouteTargetAuto -> {
                onSelectRoute(EndpointRouteMode.AUTO, null)
                toastController.showServerSwitch(
                    serverName = targetServer.name,
                    routeLabel = autoRouteLabel,
                )
                dismissMenu()
            }
            target.startsWith(RouteTargetPreferPrefix) -> {
                val epId = target.removePrefix(RouteTargetPreferPrefix)
                val endpoint = enabledEndpoints.firstOrNull { it.id == epId }
                onSelectRoute(EndpointRouteMode.PREFER_PINNED, epId)
                toastController.showServerSwitch(
                    serverName = targetServer.name,
                    routeLabel = endpoint?.effectiveLabel,
                )
                dismissMenu()
            }
        }
    }

    if (visible) {
        RegisterAutomationOverlay("servers.quick_route.panel", "*", onDismiss, listOf("servers.quick_route."))
    }

    MochiAnchoredMenuOverlay(
        visible = visible,
        onDismissRequest = onDismiss,
        anchorBoundsInWindow = anchorBoundsInWindow,
        anchorYFraction = 0.34f,
        openMode = MochiOpenMode.Cover,
        align = MochiAlign.End,
        anchorGap = 0.dp,
        panelWidth = 328.dp,
        maxHeight = 430.dp,
        externalBackdrop = externalBackdrop,
        isDarkSurfaceOverride = amColors.isDark,
        controller = controller,
        onCollapseFinished = { if (server == null) renderedServer = null },
        scrimTestTag = "quick_route_picker_scrim",
        panelTestTag = "quick_route_picker_panel",
    ) {
        val commitTarget: (String) -> Unit = { target -> handleCommit(target, dismiss) }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .automationTarget("servers.quick_route.panel", AutomationTargetType.DIALOG, label = title, interactive = false)
                .semantics { paneTitle = title }
                .padding(vertical = 8.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = AmTheme.typography.headline,
                    color = tokens.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.quick_route_picker_subtitle),
                    style = AmTheme.typography.caption1,
                    color = tokens.labelSecondary,
                )
            }

            AmHairlineDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                startIndent = 14.dp,
                endIndent = 14.dp,
                color = tokens.dividerColor,
            )

            // Auto option
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .heightIn(min = 48.dp)
                    .automationTarget("servers.quick_route.auto", AutomationTargetType.BUTTON, label = autoRouteLabel, selected = currentMode == EndpointRouteMode.AUTO, onClick = { commitTarget(RouteTargetAuto) })
                    .testTag("quick_route_option_auto")
                    .mochiMenuTarget(
                        key = RouteTargetAuto,
                        enabled = true,
                        onSelect = { commitTarget(RouteTargetAuto) },
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = { commitTarget(RouteTargetAuto) },
                    )
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.server_routes_mode_auto),
                        style = AmTheme.typography.subhead.copy(
                            fontWeight = if (currentMode == EndpointRouteMode.AUTO) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (currentMode == EndpointRouteMode.AUTO) amColors.brandText else tokens.labelPrimary,
                    )
                    Text(
                        text = stringResource(R.string.server_routes_mode_auto_desc),
                        style = AmTheme.typography.caption1,
                        color = tokens.labelSecondary,
                        maxLines = 2,
                    )
                }
                if (currentMode == EndpointRouteMode.AUTO) {
                    Image(
                        painter = rememberVectorPainter(WeiloMochiIcons.checkmark()),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(amColors.brandText),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            AmHairlineDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                startIndent = 14.dp,
                endIndent = 14.dp,
                color = tokens.dividerColor,
            )

            enabledEndpoints.forEach { endpoint ->
                val health = runtimeState?.endpointHealth?.get(endpoint.id)
                val isSelectedPrefer = currentMode == EndpointRouteMode.PREFER_PINNED && currentPreferredId == endpoint.id
                val isSelectedLock = currentMode == EndpointRouteMode.LOCK_PINNED && currentPreferredId == endpoint.id
                val isLive = runtimeState?.activeEndpointId == endpoint.id ||
                    runtimeState?.lastSucceededEndpointId == endpoint.id
                val dotColor = healthToneColor(health.toHealthTone())
                val endpointTarget = "$RouteTargetPreferPrefix${endpoint.id}"

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .heightIn(min = 54.dp)
                        .automationTarget("servers.quick_route.endpoint", AutomationTargetType.BUTTON, label = endpoint.effectiveLabel, entryId = endpoint.id, selected = isSelectedPrefer, onClick = { commitTarget(endpointTarget) })
                        .testTag("quick_route_endpoint_${endpoint.id}")
                        .mochiMenuTarget(
                            key = endpointTarget,
                            enabled = true,
                            onSelect = { commitTarget(endpointTarget) },
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = { commitTarget(endpointTarget) },
                        )
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(dotColor, CircleShape),
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = endpoint.effectiveLabel,
                                style = AmTheme.typography.subhead.copy(
                                    fontWeight = if (isSelectedPrefer || isSelectedLock) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                color = if (isSelectedPrefer || isSelectedLock) amColors.brandText else tokens.labelPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (isLive) {
                                Text(
                                    text = stringResource(R.string.server_routes_active_badge),
                                    style = AmTheme.typography.badgeMicro,
                                    color = amColors.brandText,
                                    modifier = Modifier
                                        .clip(ContinuousCapsule)
                                        .background(amColors.brandContainer, ContinuousCapsule)
                                        .padding(horizontal = 6.dp, vertical = 1.dp),
                                )
                            }
                        }
                        val statusText = if (health != null && health.status != EndpointProbeStatus.UNTESTED) {
                            probeStatusLabel(health)
                        } else {
                            extractReadableHost(endpoint.url)
                        }
                        Text(
                            text = statusText,
                            style = AmTheme.typography.caption1.tabularNumbers,
                            color = tokens.labelSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    // Explicit Lock pill so user can strictly lock to this endpoint without silent fallback
                    val lockClick = {
                        onSelectRoute(EndpointRouteMode.LOCK_PINNED, endpoint.id)
                        toastController.showServerSwitch(
                            serverName = targetServer.name,
                            routeLabel = "${endpoint.effectiveLabel} · $lockHintLabel",
                        )
                        dismiss()
                    }
                    Box(
                        modifier = Modifier
                            .automationTarget("servers.quick_route.lock", AutomationTargetType.BUTTON, label = lockHintLabel, entryId = endpoint.id, selected = isSelectedLock, onClick = lockClick)
                            .testTag("quick_route_lock_${endpoint.id}")
                            .clip(ContinuousCapsule)
                            .background(
                                if (isSelectedLock) amColors.brandPrimary else amColors.surfaceElevated.copy(alpha = 0.85f),
                                ContinuousCapsule,
                            )
                            .clickable(role = Role.Button, onClick = lockClick)
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.quick_route_picker_lock_hint),
                            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                            color = if (isSelectedLock) amColors.onBrandPrimary else tokens.labelPrimary,
                        )
                    }
                }
            }

            AmHairlineDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                startIndent = 14.dp,
                endIndent = 14.dp,
                color = tokens.dividerColor,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .heightIn(min = 38.dp)
                    .automationTarget("servers.quick_route.probe_all", AutomationTargetType.BUTTON, enabled = !isProbing, onClick = onProbeAll)
                    .testTag("quick_route_probe_all")
                    .mochiMenuTarget(
                        key = RouteTargetProbeAll,
                        enabled = !isProbing,
                        onSelect = onProbeAll,
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = !isProbing,
                        role = Role.Button,
                        onClick = onProbeAll,
                    )
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isProbing) {
                    WeiloMochiActivityIndicator(
                        size = 14.dp,
                        color = amColors.brandPrimary,
                    )
                }
                Text(
                    text = stringResource(
                        if (isProbing) R.string.server_routes_probing else R.string.server_routes_probe_all,
                    ),
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = if (isProbing) tokens.labelSecondary else amColors.brandText,
                )
            }
        }
    }
}
