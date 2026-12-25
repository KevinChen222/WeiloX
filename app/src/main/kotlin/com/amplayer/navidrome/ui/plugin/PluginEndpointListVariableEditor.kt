package com.amplayer.navidrome.ui.plugin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.source.PluginEndpointListCodec
import com.amplayer.navidrome.core.source.PluginEndpointListConfig
import com.amplayer.navidrome.core.source.PluginEndpointListSpec
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.ui.server.ServerEndpointDraft
import com.amplayer.navidrome.ui.server.ServerEndpointDraftLogic
import com.amplayer.navidrome.ui.server.ServerEndpointsEditorSection
import ui.feice.mochi.basic.Text

internal data class EndpointListEditorState(
    val routeMode: EndpointRouteMode,
    val preferredEndpointId: String?,
    val endpoints: List<ServerEndpointDraft>,
)

internal fun decodeEndpointListVariableState(
    rawValue: String?,
    endpointSpec: PluginEndpointListSpec?,
): EndpointListEditorState {
    val defaultMode = endpointSpec?.defaultRouteMode
        ?.let { raw -> EndpointRouteMode.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } }
        ?: EndpointRouteMode.AUTO
    val decoded = PluginEndpointListCodec.decodeOrNull(rawValue)
    if (decoded == null || decoded.endpoints.isEmpty()) {
        return EndpointListEditorState(
            routeMode = decoded?.routeMode ?: defaultMode,
            preferredEndpointId = decoded?.preferredEndpointId,
            endpoints = listOf(ServerEndpointDraft(id = "ep-1")),
        )
    }
    val allowHttp = endpointSpec?.allowInsecureHttp != false
    val allowTofu = endpointSpec?.supportsTofuPinning != false
    val maxCount = endpointSpec?.clampedMaxEndpoints ?: PluginEndpointListSpec.DEFAULT_MAX_ENDPOINTS
    val drafts = decoded.endpoints.take(maxCount).map { ep ->
        ServerEndpointDraft(
            id = ep.id,
            label = ep.label,
            url = ep.url,
            enabled = ep.enabled,
            allowInsecureHttp = ep.allowInsecureHttp && allowHttp,
            tlsMode = if (allowTofu) ep.tlsMode else EndpointTlsMode.SYSTEM_DEFAULT,
            pinnedCertSha256 = if (allowTofu) ep.pinnedCertSha256 else null,
            networkScope = ep.networkScope,
        )
    }
    return EndpointListEditorState(
        routeMode = decoded.routeMode,
        preferredEndpointId = ServerEndpointDraftLogic.resolvePreferredEndpointId(
            endpoints = drafts,
            mode = decoded.routeMode,
            currentPreferredId = decoded.preferredEndpointId,
        ),
        endpoints = drafts,
    )
}

internal fun encodeEndpointListVariableState(
    state: EndpointListEditorState,
    endpointSpec: PluginEndpointListSpec?,
): String {
    val allowHttp = endpointSpec?.allowInsecureHttp != false
    val allowTofu = endpointSpec?.supportsTofuPinning != false
    val maxCount = endpointSpec?.clampedMaxEndpoints ?: PluginEndpointListSpec.DEFAULT_MAX_ENDPOINTS
    val domainEndpoints = state.endpoints
        .take(maxCount)
        .filter { it.url.isNotBlank() }
        .map { draft ->
            draft.copy(
                allowInsecureHttp = draft.allowInsecureHttp && allowHttp,
                tlsMode = if (allowTofu) draft.tlsMode else EndpointTlsMode.SYSTEM_DEFAULT,
                pinnedCertSha256 = if (allowTofu) draft.pinnedCertSha256 else null,
            ).toDomainEndpoint()
        }
    if (domainEndpoints.isEmpty()) return ""
    val preferred = state.preferredEndpointId?.takeIf { id -> domainEndpoints.any { it.id == id } }
    return PluginEndpointListCodec.encode(
        PluginEndpointListConfig(
            routeMode = state.routeMode,
            preferredEndpointId = preferred,
            endpoints = domainEndpoints,
        ),
    )
}

@Composable
internal fun PluginEndpointListVariableEditor(
    spec: PluginUserVariableSpec,
    rawValue: String,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val endpointSpec = spec.endpointListSpec
    val maxEndpoints = endpointSpec?.clampedMaxEndpoints ?: PluginEndpointListSpec.DEFAULT_MAX_ENDPOINTS
    val allowHttp = endpointSpec?.allowInsecureHttp != false
    val allowTofu = endpointSpec?.supportsTofuPinning != false

    var state by remember(spec.key) {
        mutableStateOf(decodeEndpointListVariableState(rawValue, endpointSpec))
    }
    var lastEmittedJson by remember(spec.key) { mutableStateOf(rawValue) }
    var expandedIds by remember(spec.key) {
        mutableStateOf(
            if (state.endpoints.size <= 1) setOf(state.endpoints.first().id) else emptySet(),
        )
    }
    var showMinEnabledHint by remember(spec.key) { mutableStateOf(false) }
    var showMaxReachedHint by remember(spec.key) { mutableStateOf(false) }

    LaunchedEffect(rawValue) {
        if (rawValue != lastEmittedJson) {
            val decoded = decodeEndpointListVariableState(rawValue, endpointSpec)
            state = decoded
            lastEmittedJson = rawValue
            if (decoded.endpoints.size <= 1) {
                expandedIds = decoded.endpoints.firstOrNull()?.id?.let(::setOf).orEmpty()
            }
        }
    }

    fun commit(next: EndpointListEditorState) {
        state = next
        val encoded = encodeEndpointListVariableState(next, endpointSpec)
        lastEmittedJson = encoded
        onValueChange(encoded)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("plugin_var_endpoints_${spec.key}")
            .automationTarget("servers.plugin.variables.endpoints", entryId = spec.key),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = spec.name,
            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
            color = colors.labelPrimary,
        )
        spec.hint?.takeIf { it.isNotBlank() }?.let { hintText ->
            Text(
                text = hintText,
                style = AmTheme.typography.caption1,
                color = colors.labelSecondary,
            )
        }
        if (!allowHttp) {
            Text(
                text = stringResource(R.string.plugin_endpoint_list_http_disabled_hint),
                style = AmTheme.typography.caption1,
                color = colors.labelSecondary,
            )
        }
        ServerEndpointsEditorSection(
            endpoints = state.endpoints,
            expandedEndpointIds = expandedIds,
            routeMode = state.routeMode,
            preferredEndpointId = state.preferredEndpointId,
            activeEndpointId = null,
            endpointHealth = emptyMap(),
            enabled = enabled,
            isProbing = false,
            showMinEnabledHint = showMinEnabledHint,
            showRouteModePicker = true,
            onToggleExpanded = { epId ->
                expandedIds = if (epId in expandedIds) expandedIds - epId else expandedIds + epId
            },
            onUpdateEndpoint = { idx, updated ->
                val sanitized = updated.copy(
                    allowInsecureHttp = updated.allowInsecureHttp && allowHttp,
                    tlsMode = if (allowTofu) updated.tlsMode else EndpointTlsMode.SYSTEM_DEFAULT,
                    pinnedCertSha256 = if (allowTofu) updated.pinnedCertSha256 else null,
                )
                val nextList = state.endpoints.toMutableList().apply { set(idx, sanitized) }
                showMinEnabledHint = false
                showMaxReachedHint = false
                commit(state.copy(endpoints = nextList))
            },
            onToggleEndpointEnabled = { idx, nextEnabled ->
                if (!nextEnabled && !ServerEndpointDraftLogic.canDisable(state.endpoints, idx)) {
                    showMinEnabledHint = true
                } else {
                    showMinEnabledHint = false
                    val nextList = state.endpoints.toMutableList().apply {
                        set(idx, get(idx).copy(enabled = nextEnabled))
                    }
                    val nextPreferred = ServerEndpointDraftLogic.resolvePreferredEndpointId(
                        endpoints = nextList,
                        mode = state.routeMode,
                        currentPreferredId = state.preferredEndpointId,
                    )
                    commit(state.copy(endpoints = nextList, preferredEndpointId = nextPreferred))
                }
            },
            onMoveEndpoint = { from, to ->
                commit(state.copy(endpoints = ServerEndpointDraftLogic.move(state.endpoints, from, to)))
            },
            onAddEndpoint = {
                if (state.endpoints.size >= maxEndpoints) {
                    showMaxReachedHint = true
                } else {
                    val nextId = ServerEndpointDraftLogic.nextEndpointId(state.endpoints)
                    val nextList = state.endpoints + ServerEndpointDraft(id = nextId)
                    expandedIds = expandedIds + nextId
                    showMinEnabledHint = false
                    showMaxReachedHint = false
                    commit(state.copy(endpoints = nextList))
                }
            },
            onRequestDeleteEndpoint = { idx ->
                if (!ServerEndpointDraftLogic.canDelete(state.endpoints, idx)) {
                    showMinEnabledHint = true
                } else {
                    val removedId = state.endpoints[idx].id
                    val remaining = state.endpoints.filterIndexed { i, _ -> i != idx }
                    expandedIds = expandedIds - removedId
                    showMinEnabledHint = false
                    showMaxReachedHint = false
                    val nextPreferred = ServerEndpointDraftLogic.resolvePreferredEndpointId(
                        endpoints = remaining,
                        mode = state.routeMode,
                        currentPreferredId = state.preferredEndpointId,
                    )
                    commit(state.copy(endpoints = remaining, preferredEndpointId = nextPreferred))
                }
            },
            onSelectPreferredEndpoint = { epId ->
                commit(state.copy(preferredEndpointId = epId))
            },
            onRouteModeChange = { nextMode ->
                val nextPreferred = ServerEndpointDraftLogic.resolvePreferredEndpointId(
                    endpoints = state.endpoints,
                    mode = nextMode,
                    currentPreferredId = state.preferredEndpointId,
                )
                commit(state.copy(routeMode = nextMode, preferredEndpointId = nextPreferred))
            },
            onProbeEndpoint = {},
            onProbeAllEndpoints = null,
        )
        if (showMaxReachedHint) {
            Text(
                text = stringResource(R.string.plugin_endpoint_list_max_reached, maxEndpoints),
                style = AmTheme.typography.caption1,
                color = colors.destructive,
                modifier = Modifier.testTag("plugin_var_endpoints_max_hint_${spec.key}"),
            )
        }
    }
}
