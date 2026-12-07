package com.amplayer.navidrome.ui.server

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.amplayer.navidrome.core.contextmenu.resolveAmContextMenuSurfaceTokens
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuAnchor
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuOverlayHost
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTarget
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.kyant.capsule.ContinuousCapsule

private const val RouteTargetAuto = "quick_route_auto"
private const val RouteTargetPreferPrefix = "quick_route_prefer:"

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

    val handleCommit: (String) -> Unit = { target ->
        when {
            target == RouteTargetAuto -> {
                onSelectRoute(EndpointRouteMode.AUTO, null)
                toastController.showServerSwitch(
                    serverName = targetServer.name,
                    routeLabel = autoRouteLabel,
                )
                onDismiss()
            }
            target.startsWith(RouteTargetPreferPrefix) -> {
                val epId = target.removePrefix(RouteTargetPreferPrefix)
                val endpoint = enabledEndpoints.firstOrNull { it.id == epId }
                onSelectRoute(EndpointRouteMode.PREFER_PINNED, epId)
                toastController.showServerSwitch(
                    serverName = targetServer.name,
                    routeLabel = endpoint?.effectiveLabel,
                )
                onDismiss()
            }
        }
    }

    BackHandler(enabled = visible, onBack = onDismiss)

    LiquidMenuOverlayHost(
        visible = visible,
        anchor = remember {
            LiquidMenuAnchor(
                anchorYFraction = 0.34f,
                preferredWidthDp = 328f,
                hideTriggerSource = false,
            )
        },
        onDismiss = onDismiss,
        onCommitTarget = handleCommit,
        onCollapseFinished = { if (server == null) renderedServer = null },
        backdrop = backdrop,
        isDarkSurface = amColors.isDark,
        panelTestTag = "quick_route_picker_panel",
        scrimTestTag = "quick_route_picker_scrim",
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 430.dp)
                .verticalScroll(rememberScrollState())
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

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                thickness = 0.5.dp,
                color = tokens.dividerColor,
            )

            // Auto option
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .heightIn(min = 48.dp)
                    .testTag("quick_route_option_auto")
                    .liquidMenuTarget(RouteTargetAuto, enabled = true)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = { handleCommit(RouteTargetAuto) },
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

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                thickness = 0.5.dp,
                color = tokens.dividerColor,
            )

            enabledEndpoints.forEach { endpoint ->
                val health = runtimeState?.endpointHealth?.get(endpoint.id)
                val isSelectedPrefer = currentMode == EndpointRouteMode.PREFER_PINNED && currentPreferredId == endpoint.id
                val isSelectedLock = currentMode == EndpointRouteMode.LOCK_PINNED && currentPreferredId == endpoint.id
                val isLive = runtimeState?.activeEndpointId == endpoint.id ||
                    runtimeState?.lastSucceededEndpointId == endpoint.id
                val dotColor = healthToneColor(health.toHealthTone())

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .heightIn(min = 54.dp)
                        .testTag("quick_route_endpoint_${endpoint.id}")
                        .liquidMenuTarget("$RouteTargetPreferPrefix${endpoint.id}", enabled = true)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = { handleCommit("$RouteTargetPreferPrefix${endpoint.id}") },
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
                    Box(
                        modifier = Modifier
                            .testTag("quick_route_lock_${endpoint.id}")
                            .clip(ContinuousCapsule)
                            .background(
                                if (isSelectedLock) amColors.brandPrimary else amColors.surfaceElevated.copy(alpha = 0.85f),
                                ContinuousCapsule,
                            )
                            .clickable(role = Role.Button) {
                                onSelectRoute(EndpointRouteMode.LOCK_PINNED, endpoint.id)
                                toastController.showServerSwitch(
                                    serverName = targetServer.name,
                                    routeLabel = "${endpoint.effectiveLabel} · $lockHintLabel",
                                )
                                onDismiss()
                            }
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

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                thickness = 0.5.dp,
                color = tokens.dividerColor,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .heightIn(min = 38.dp)
                    .testTag("quick_route_probe_all")
                    .clickable(enabled = !isProbing, role = Role.Button, onClick = onProbeAll),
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
