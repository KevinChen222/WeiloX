package com.amplayer.navidrome.ui.server

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmSegmentedControl
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.mochiReorderable
import ui.feice.mochi.list.rememberMochiReorderState
import ui.feice.mochi.shape.MochiRoundedRectangle
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.ui.ServerFormCard
import com.amplayer.navidrome.ui.ServerFormContract
import com.amplayer.navidrome.ui.ServerFormTextField
import com.amplayer.navidrome.ui.ServerHttpToggleRow
import kotlinx.collections.immutable.persistentListOf

private val EndpointCardShape: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
    MochiRoundedRectangle(14.dp)
}

/**
 * Top status & routing control panel rendered on the single-server detail page when editing an
 * existing remote server: shows server identity, OpenSubsonic capabilities, active/playback route
 * telemetry, 3-way route mode selector, and one-tap Probe All button.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ServerStatusAndRoutingCard(
    server: ServerConfig,
    endpoints: List<ServerEndpointDraft>,
    routeMode: EndpointRouteMode,
    runtimeState: ServerRouteRuntimeState?,
    isProbing: Boolean,
    enabled: Boolean,
    onRouteModeChange: (EndpointRouteMode) -> Unit,
    onProbeAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val modeAuto = stringResource(R.string.server_routes_mode_auto)
    val modePrefer = stringResource(R.string.server_routes_mode_prefer)
    val modeLock = stringResource(R.string.server_routes_mode_lock)
    val modeLabels = remember(modeAuto, modePrefer, modeLock) {
        persistentListOf(modeAuto, modePrefer, modeLock)
    }
    val activeEp = remember(server, runtimeState, endpoints) {
        val activeId = runtimeState?.activeEndpointId
            ?: runtimeState?.lastSucceededEndpointId
            ?: runtimeState?.selectedEndpointId
            ?: server.preferredEndpointId
        endpoints.firstOrNull { it.id == activeId } ?: endpoints.firstOrNull { it.enabled }
    }
    val playbackEp = remember(runtimeState?.playbackEndpointId, endpoints) {
        runtimeState?.playbackEndpointId?.let { id -> endpoints.firstOrNull { it.id == id } }
    }
    val activeHealth = activeEp?.let { runtimeState?.endpointHealth?.get(it.id) }
    val capabilityBadges = remember(server.capabilities) {
        buildCapabilityLabels(server.capabilities)
    }

    ServerFormCard(modifier = modifier.testTag("server_status_routing_card")) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = server.name,
                    style = AmTheme.typography.title3,
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${server.username} · ${stringResource(R.string.server_routes_count_summary, endpoints.size)}",
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            WeiloMochiButton(
                onClick = onProbeAll,
                enabled = enabled && !isProbing,
                loading = isProbing,
                style = MochiButtonStyle.Tonal,
                minHeight = 34.dp,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                yieldToScroll = true,
                modifier = Modifier.testTag("server_probe_all_button"),
            ) {
                Text(
                    text = stringResource(
                        if (isProbing) R.string.server_routes_probing else R.string.server_routes_probe_all,
                    ),
                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                    color = if (enabled && !isProbing) colors.brandText else colors.labelSecondary,
                )
            }
        }

        // Active & playback route lines
        if (activeEp != null) {
            val activeText = buildString {
                append(activeEp.effectiveLabel)
                val latency = activeHealth?.takeIf { it.status == EndpointProbeStatus.REACHABLE }?.latencyMs
                if (latency != null) append(" (${latency}ms)")
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(healthToneColor(activeHealth.toHealthTone()), CircleShape),
                )
                Text(
                    text = stringResource(R.string.server_routes_active_route, activeText),
                    style = AmTheme.typography.subhead.tabularNumbers,
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (playbackEp != null) {
            Text(
                text = stringResource(R.string.server_routes_playback_route, playbackEp.effectiveLabel),
                style = AmTheme.typography.caption1,
                color = colors.labelSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        AmHairlineDivider()

        // 3-segment Route Mode control
        AmSegmentedControl(
            options = modeLabels,
            selectedIndex = EndpointRouteMode.entries.indexOf(routeMode).coerceAtLeast(0),
            onSelectIndex = { idx ->
                val next = EndpointRouteMode.entries.getOrElse(idx) { EndpointRouteMode.AUTO }
                if (next != routeMode) onRouteModeChange(next)
            },
            enabled = enabled,
            optionTestTag = { idx ->
                when (idx) {
                    0 -> "server_route_mode_auto"
                    1 -> "server_route_mode_prefer"
                    else -> "server_route_mode_lock"
                }
            },
            modifier = Modifier.testTag("server_route_mode_segmented"),
        )
        Text(
            text = routeModeDescription(routeMode),
            style = AmTheme.typography.caption1,
            color = colors.labelSecondary,
        )

        // Server Capabilities section (relocated out of overview cards!)
        AmHairlineDivider()
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.server_routes_capabilities_title),
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                color = colors.labelSecondary,
            )
            if (capabilityBadges.isEmpty()) {
                Text(
                    text = stringResource(R.string.server_routes_capabilities_none),
                    style = AmTheme.typography.caption1,
                    color = colors.labelTertiary,
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    capabilityBadges.forEach { badge ->
                        RouteMiniBadge(
                            text = badge,
                            containerColor = colors.surfaceElevated,
                            contentColor = colors.labelSecondary,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Shared multi-endpoint editor block used identically by [com.amplayer.navidrome.ui.OnboardingServerScreen]
 * and [com.amplayer.navidrome.ui.AddServerScreen].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ServerEndpointsEditorSection(
    endpoints: List<ServerEndpointDraft>,
    expandedEndpointIds: Set<String>,
    routeMode: EndpointRouteMode,
    preferredEndpointId: String?,
    activeEndpointId: String?,
    endpointHealth: Map<String, EndpointHealthSnapshot>,
    enabled: Boolean,
    isProbing: Boolean,
    showMinEnabledHint: Boolean,
    showRouteModePicker: Boolean,
    onToggleExpanded: (String) -> Unit,
    onUpdateEndpoint: (index: Int, ServerEndpointDraft) -> Unit,
    onToggleEndpointEnabled: (index: Int, Boolean) -> Unit,
    onMoveEndpoint: (fromIndex: Int, toIndex: Int) -> Unit,
    onAddEndpoint: () -> Unit,
    onRequestDeleteEndpoint: (index: Int) -> Unit,
    onSelectPreferredEndpoint: (String) -> Unit,
    onRouteModeChange: (EndpointRouteMode) -> Unit,
    onProbeEndpoint: (String) -> Unit,
    onProbeAllEndpoints: (() -> Unit)? = null,
    onTrustUntrustedCert: (ServerEndpointDraft, EndpointHealthSnapshot) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val modeAuto = stringResource(R.string.server_routes_mode_auto)
    val modePrefer = stringResource(R.string.server_routes_mode_prefer)
    val modeLock = stringResource(R.string.server_routes_mode_lock)
    val modeLabels = remember(modeAuto, modePrefer, modeLock) {
        persistentListOf(modeAuto, modePrefer, modeLock)
    }

    ServerFormCard(modifier = modifier.testTag("server_endpoints_section").automationTarget("servers.endpoints.section")) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.server_routes_section_title),
                    style = AmTheme.typography.headline,
                    color = colors.labelPrimary,
                )
                Text(
                    text = stringResource(R.string.server_settings_fallback_help),
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                )
            }
            if (onProbeAllEndpoints != null && endpoints.any { it.enabled && it.url.isNotBlank() }) {
                WeiloMochiButton(
                    onClick = onProbeAllEndpoints,
                    enabled = enabled && !isProbing,
                    loading = isProbing,
                    style = MochiButtonStyle.Text,
                    minHeight = 36.dp,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    yieldToScroll = true,
                    modifier = Modifier.testTag("server_endpoints_probe_all_inline"),
                ) {
                    Text(
                        text = stringResource(
                            if (isProbing) R.string.server_routes_probing else R.string.server_routes_probe_all,
                        ),
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                        color = if (enabled && !isProbing) colors.brandText else colors.labelTertiary,
                    )
                }
            }
        }

        if (showRouteModePicker && endpoints.size > 1) {
            AmSegmentedControl(
                options = modeLabels,
                selectedIndex = EndpointRouteMode.entries.indexOf(routeMode).coerceAtLeast(0),
                onSelectIndex = { idx ->
                    val next = EndpointRouteMode.entries.getOrElse(idx) { EndpointRouteMode.AUTO }
                    if (next != routeMode) onRouteModeChange(next)
                },
                enabled = enabled,
                modifier = Modifier.testTag("server_inline_route_mode_segmented").automationTarget("servers.endpoints.route_mode", enabled = enabled),
            )
            Text(
                text = routeModeDescription(routeMode),
                style = AmTheme.typography.caption1,
                color = colors.labelSecondary,
            )
        }

        val canDragReorder = enabled && endpoints.size > 1 && expandedEndpointIds.isEmpty()
        val reorderState = rememberMochiReorderState { from, to ->
            if (enabled && from != to) {
                onMoveEndpoint(from, to)
            }
        }
        val reorderHandleIcon = WeiloMochiIcons.reorderThree()

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            endpoints.forEachIndexed { index, endpoint ->
                key(endpoint.id) {
                    val health = endpointHealth[endpoint.id]
                    val isExpanded = endpoint.id in expandedEndpointIds
                    val isPreferred = routeMode != EndpointRouteMode.AUTO && preferredEndpointId == endpoint.id
                    val isActive = activeEndpointId == endpoint.id
                    val canDelete = ServerEndpointDraftLogic.canDelete(endpoints, index)
                    val isDraggingThis = canDragReorder && reorderState.draggingKey == endpoint.id

                    ServerEndpointRowCard(
                        index = index,
                        totalCount = endpoints.size,
                        endpoint = endpoint,
                        health = health,
                        isExpanded = isExpanded,
                        isActive = isActive,
                        isPreferred = isPreferred,
                        showPinAction = routeMode != EndpointRouteMode.AUTO && endpoint.enabled,
                        canDelete = canDelete,
                        enabled = enabled,
                        isProbing = isProbing,
                        showDragHandle = canDragReorder,
                        isDragging = isDraggingThis,
                        reorderHandleIcon = reorderHandleIcon,
                        onToggleExpanded = { onToggleExpanded(endpoint.id) },
                        onUpdate = { updated -> onUpdateEndpoint(index, updated) },
                        onToggleEnabled = { nextEnabled -> onToggleEndpointEnabled(index, nextEnabled) },
                        onMoveUp = { onMoveEndpoint(index, index - 1) },
                        onMoveDown = { onMoveEndpoint(index, index + 1) },
                        onProbeSingle = { onProbeEndpoint(endpoint.id) },
                        onSelectPreferred = { onSelectPreferredEndpoint(endpoint.id) },
                        onDelete = { onRequestDeleteEndpoint(index) },
                        onTrustUntrustedCert = { snap -> onTrustUntrustedCert(endpoint, snap) },
                        modifier = if (canDragReorder) {
                            Modifier.mochiReorderable(
                                state = reorderState,
                                key = endpoint.id,
                                index = index,
                                liftedColor = colors.surfaceElevated,
                            )
                        } else {
                            Modifier
                        },
                    )
                }
            }
        }

        if (showMinEnabledHint) {
            Text(
                text = stringResource(R.string.server_routes_min_enabled_hint),
                style = AmTheme.typography.caption1,
                color = colors.destructive,
                modifier = Modifier.testTag("server_routes_min_enabled_hint"),
            )
        }

        WeiloMochiButton(
            onClick = onAddEndpoint, enabled = enabled, style = MochiButtonStyle.Text, yieldToScroll = true,
            modifier = Modifier.fillMaxWidth().testTag("server_add_endpoint_button").automationTarget("servers.endpoints.add", enabled = enabled, onClick = onAddEndpoint),
        ) {
            Text(text = "+ ${stringResource(R.string.server_settings_fallback_add)}", style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), color = if (enabled) colors.brandText else colors.labelTertiary)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServerEndpointRowCard(
    index: Int,
    totalCount: Int,
    endpoint: ServerEndpointDraft,
    health: EndpointHealthSnapshot?,
    isExpanded: Boolean,
    isActive: Boolean,
    isPreferred: Boolean,
    showPinAction: Boolean,
    canDelete: Boolean,
    enabled: Boolean,
    isProbing: Boolean,
    showDragHandle: Boolean,
    isDragging: Boolean,
    reorderHandleIcon: ImageVector,
    onToggleExpanded: () -> Unit,
    onUpdate: (ServerEndpointDraft) -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onProbeSingle: () -> Unit,
    onSelectPreferred: () -> Unit,
    onDelete: () -> Unit,
    onTrustUntrustedCert: (EndpointHealthSnapshot) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val borderColor = when {
        isDragging -> colors.brandPrimary.copy(alpha = 0.7f)
        isPreferred || isActive -> colors.brandPrimary.copy(alpha = 0.45f)
        !endpoint.enabled -> colors.separatorHairline
        else -> colors.glassBorderHighlight
    }
    val warningColor = if (colors.isDark) Color(0xFFFF9F0A) else Color(0xFFB25000)
    val healthyColor = if (colors.isDark) Color(0xFF30D158) else Color(0xFF248A3D)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("server_endpoint_row_${endpoint.id}")
            .clip(EndpointCardShape)
            .background(colors.surfaceElevated.copy(alpha = if (endpoint.enabled) 0.72f else 0.42f), EndpointCardShape)
            .border(0.75.dp, borderColor, EndpointCardShape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Row header: drag handle + #order + label + badges + enable switch
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (showDragHandle) {
                Image(
                    painter = rememberVectorPainter(reorderHandleIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(
                        if (isDragging) colors.brandPrimary else colors.labelTertiary,
                    ),
                    modifier = Modifier
                        .size(18.dp)
                        .testTag("server_endpoint_drag_${endpoint.id}"),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "#${index + 1}",
                        style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.Bold),
                        color = colors.labelSecondary,
                    )
                    Text(
                        text = endpoint.effectiveLabel.ifBlank {
                            if (index == 0) stringResource(R.string.server_settings_primary)
                            else stringResource(R.string.server_settings_fallback, index)
                        },
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = if (endpoint.enabled) colors.labelPrimary else colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isActive) {
                        RouteMiniBadge(
                            text = stringResource(R.string.server_routes_active_badge),
                            containerColor = colors.brandContainer,
                            contentColor = colors.brandText,
                        )
                    }
                    if (isPreferred) {
                        RouteMiniBadge(
                            text = stringResource(R.string.server_routes_pinned_badge),
                            containerColor = colors.brandPrimary,
                            contentColor = colors.onBrandPrimary,
                        )
                    }
                    // Security badge
                    val (secText, secBg, secFg) = when {
                        endpoint.isHttpUrl -> Triple(
                            stringResource(R.string.server_routes_security_http),
                            warningColor.copy(alpha = 0.16f),
                            warningColor,
                        )
                        endpoint.hasPinnedCertificate -> Triple(
                            stringResource(R.string.server_routes_security_tofu),
                            colors.brandContainer,
                            colors.brandText,
                        )
                        else -> Triple(
                            stringResource(R.string.server_routes_security_https),
                            healthyColor.copy(alpha = 0.14f),
                            healthyColor,
                        )
                    }
                    RouteMiniBadge(text = secText, containerColor = secBg, contentColor = secFg)
                }

                if (!isExpanded && endpoint.url.isNotBlank()) {
                    Text(
                        text = "${endpoint.url} · ${networkScopeLabel(endpoint.networkScope)}",
                        style = AmTheme.typography.caption1,
                        color = colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (totalCount > 1 || !endpoint.enabled) {
                val toggleDesc = endpoint.effectiveLabel.ifBlank { "#${index + 1}" }
                WeiloMochiSwitch(
                    checked = endpoint.enabled,
                    onCheckedChange = onToggleEnabled,
                    enabled = enabled,
                    modifier = Modifier
                        .testTag("server_endpoint_switch_${endpoint.id}")
                        .semantics { contentDescription = toggleDesc },
                )
            }
        }

        // Probe health status line
        if (health != null || !isExpanded) {
            val tone = health.toHealthTone()
            val toneColor = healthToneColor(tone)
            val untrustedHealth = health?.takeIf {
                it.status == EndpointProbeStatus.CERT_UNTRUSTED &&
                    !it.untrustedCertFingerprint.isNullOrBlank()
            }
            val isUntrustedCert = untrustedHealth != null
            val sampleMeta = formatProbeSampleMeta(health)
            val statusText = probeStatusLabel(health)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (untrustedHealth != null && enabled) {
                            Modifier
                                .testTag("server_endpoint_trust_cert_${endpoint.id}")
                                .clip(AmShapes.SearchField)
                                .background(warningColor.copy(alpha = 0.12f), AmShapes.SearchField)
                                .clickable(role = Role.Button) { onTrustUntrustedCert(untrustedHealth) }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                        } else {
                            Modifier
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (health?.status == EndpointProbeStatus.TESTING) {
                    WeiloMochiActivityIndicator(
                        size = 12.dp,
                        color = colors.brandPrimary,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(toneColor, CircleShape),
                    )
                }
                Text(
                    text = buildString {
                        append(statusText)
                        if (!sampleMeta.isNullOrBlank()) {
                            append(" · ").append(sampleMeta)
                        }
                    },
                    style = AmTheme.typography.caption1.tabularNumbers.copy(
                        fontWeight = if (isUntrustedCert) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = if (isUntrustedCert || tone == ServerHealthTone.ERROR || tone == ServerHealthTone.HEALTHY) {
                        toneColor
                    } else {
                        colors.labelSecondary
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Expanded inline editor
        if (isExpanded) {
            val presetLan = stringResource(R.string.server_routes_preset_lan)
            val presetTailscale = stringResource(R.string.server_routes_preset_tailscale)
            val presetPublic = stringResource(R.string.server_routes_preset_public)
            val presetIpv6 = stringResource(R.string.server_routes_preset_ipv6)
            val presets = remember(presetLan, presetTailscale, presetPublic, presetIpv6) {
                listOf(presetLan, presetTailscale, presetPublic, presetIpv6)
            }

            ServerFormTextField(
                value = endpoint.url,
                onValueChange = { nextUrl ->
                    val autoHttp = nextUrl.trim().startsWith("http://", ignoreCase = true)
                    onUpdate(
                        endpoint.copy(
                            url = nextUrl,
                            allowInsecureHttp = if (!autoHttp && endpoint.allowInsecureHttp &&
                                nextUrl.trim().startsWith("https://", ignoreCase = true)
                            ) {
                                false
                            } else {
                                endpoint.allowInsecureHttp
                            },
                        ),
                    )
                },
                label = if (index == 0) {
                    stringResource(R.string.server_settings_primary)
                } else {
                    stringResource(R.string.server_settings_fallback, index)
                },
                placeholder = stringResource(R.string.server_settings_primary_placeholder),
                supportingText = if (endpoint.url.isBlank() && index > 0) {
                    stringResource(R.string.server_settings_fallback_required)
                } else {
                    null
                },
                tag = if (index == 0) {
                    ServerFormContract.TAG_URL_INPUT
                } else {
                    ServerFormContract.fallbackInputTag(index - 1)
                },
                enabled = enabled,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
            )

            ServerFormTextField(
                value = endpoint.label,
                onValueChange = { nextLabel -> onUpdate(endpoint.copy(label = nextLabel)) },
                label = stringResource(R.string.server_routes_label_field),
                placeholder = stringResource(R.string.server_routes_label_placeholder),
                tag = "server_endpoint_label_${endpoint.id}",
                enabled = enabled,
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Next,
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                presets.forEach { preset ->
                    val selected = endpoint.label.trim() == preset
                    RouteChoiceChip(
                        label = preset,
                        selected = selected,
                        enabled = enabled,
                        onClick = { onUpdate(endpoint.copy(label = preset)) },
                    )
                }
            }

            // Network scope chips
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.server_routes_scope_title),
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    EndpointNetworkScope.entries.forEach { scope ->
                        RouteChoiceChip(
                            label = networkScopeLabel(scope),
                            selected = endpoint.networkScope == scope,
                            enabled = enabled,
                            onClick = { onUpdate(endpoint.copy(networkScope = scope)) },
                        )
                    }
                }
            }

            // Per-endpoint HTTP toggle
            ServerHttpToggleRow(
                checked = endpoint.allowInsecureHttp,
                onCheckedChange = { checked -> onUpdate(endpoint.copy(allowInsecureHttp = checked)) },
                enabled = enabled,
                tag = if (index == 0) {
                    ServerFormContract.TAG_ALLOW_HTTP_TOGGLE
                } else {
                    "server_endpoint_http_toggle_${endpoint.id}"
                },
            )

            // Per-endpoint TOFU pin display & clear
            if (endpoint.hasPinnedCertificate) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = endpoint.pinnedCertSha256.orEmpty().take(23) + "…",
                        style = AmTheme.typography.caption1.tabularNumbers.copy(fontFamily = FontFamily.Monospace),
                        color = colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    WeiloMochiButton(
                        onClick = {
                            onUpdate(
                                endpoint.copy(
                                    tlsMode = com.amplayer.navidrome.core.model.EndpointTlsMode.SYSTEM_DEFAULT,
                                    pinnedCertSha256 = null,
                                ),
                            )
                        },
                        enabled = enabled,
                        style = MochiButtonStyle.Text,
                        destructive = true,
                        minHeight = 36.dp,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        yieldToScroll = true,
                    ) {
                        Text(
                            text = stringResource(R.string.server_routes_clear_pin),
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                            color = if (enabled) colors.destructive else colors.labelTertiary,
                        )
                    }
                }
            }
        }

        // Compact per-endpoint action row
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (totalCount > 1) {
                CompactRouteAction(
                    text = stringResource(R.string.server_routes_move_up),
                    enabled = enabled && index > 0,
                    tag = "server_endpoint_up_${endpoint.id}",
                    onClick = onMoveUp,
                )
                CompactRouteAction(
                    text = stringResource(R.string.server_routes_move_down),
                    enabled = enabled && index < totalCount - 1,
                    tag = "server_endpoint_down_${endpoint.id}",
                    onClick = onMoveDown,
                )
            }
            if (endpoint.url.isNotBlank()) {
                CompactRouteAction(
                    text = stringResource(R.string.server_routes_probe_single),
                    enabled = enabled && !isProbing,
                    tag = "server_endpoint_probe_${endpoint.id}",
                    accent = true,
                    onClick = onProbeSingle,
                )
            }
            if (showPinAction && !isPreferred) {
                CompactRouteAction(
                    text = stringResource(R.string.server_routes_pin_preferred),
                    enabled = enabled,
                    tag = "server_endpoint_pin_${endpoint.id}",
                    accent = true,
                    onClick = onSelectPreferred,
                )
            }
            CompactRouteAction(
                text = stringResource(
                    if (isExpanded) R.string.server_routes_done_toggle else R.string.server_routes_edit_toggle,
                ),
                enabled = enabled,
                tag = "server_endpoint_edit_${endpoint.id}",
                onClick = onToggleExpanded,
            )
            if (canDelete) {
                CompactRouteAction(
                    text = stringResource(R.string.server_settings_delete),
                    enabled = enabled,
                    tag = if (index > 0) "server_remove_fallback_${index - 1}" else "server_remove_endpoint_${endpoint.id}",
                    destructive = true,
                    onClick = onDelete,
                )
            }
        }
    }
}

@Composable
private fun RouteMiniBadge(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Text(
        text = text,
        style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.Medium),
        color = contentColor,
        modifier = Modifier
            .clip(AmHardwareShapes.Capsule)
            .background(containerColor, AmHardwareShapes.Capsule)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

@Composable
private fun RouteChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    WeiloMochiChip(
        label = label,
        selected = selected,
        onClick = onClick,
        enabled = enabled,
    )
}

@Composable
private fun CompactRouteAction(
    text: String,
    enabled: Boolean,
    tag: String,
    accent: Boolean = false,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = AmTheme.colors
    val textColor = when {
        !enabled -> colors.labelTertiary
        destructive -> colors.destructive
        accent -> colors.brandText
        else -> colors.labelPrimary
    }
    WeiloMochiButton(
        onClick = onClick,
        enabled = enabled,
        style = MochiButtonStyle.Text,
        destructive = destructive,
        minHeight = 32.dp,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        yieldToScroll = true,
        modifier = Modifier.testTag(tag),
    ) {
        Text(
            text = text,
            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
            color = textColor,
        )
    }
}

private fun buildCapabilityLabels(capabilities: OpenSubsonicCapabilities): List<String> = buildList {
    if (capabilities.isOpenSubsonic) add("OpenSubsonic")
    val serverDesc = listOfNotNull(
        capabilities.serverType?.takeIf { it.isNotBlank() },
        capabilities.serverVersion?.takeIf { it.isNotBlank() },
    ).joinToString(" ")
    if (serverDesc.isNotEmpty()) add(serverDesc)
    if (capabilities.supportsFormPost) add("formPost")
    if (capabilities.supportsTranscodeOffset) add("transcodeOffset")
    if (capabilities.supportsSongLyrics) add("songLyrics")
    if (capabilities.supportsApiKeyAuth) add("apiKeyAuth")
}
