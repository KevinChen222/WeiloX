package com.amplayer.navidrome.ui.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerUrlNormalizer
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import java.net.URI

/**
 * Editable UI representation of a single [ServerEndpoint] shared by onboarding and server detail.
 */
@Immutable
data class ServerEndpointDraft(
    val id: String,
    val label: String = "",
    val url: String = "",
    val enabled: Boolean = true,
    val allowInsecureHttp: Boolean = false,
    val tlsMode: EndpointTlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
    val pinnedCertSha256: String? = null,
    val networkScope: EndpointNetworkScope = EndpointNetworkScope.ANY,
) {
    val hasPinnedCertificate: Boolean
        get() = tlsMode == EndpointTlsMode.PINNED_SHA256 && !pinnedCertSha256.isNullOrBlank()

    val isHttpUrl: Boolean
        get() = url.trim().startsWith("http://", ignoreCase = true)

    val effectiveLabel: String
        get() = label.trim().ifEmpty { extractReadableHost(url) }

    fun toDomainEndpoint(): ServerEndpoint = ServerEndpoint(
        id = id,
        label = label.trim(),
        url = url.trim(),
        enabled = enabled,
        allowInsecureHttp = allowInsecureHttp,
        tlsMode = if (hasPinnedCertificate && !isHttpUrl) EndpointTlsMode.PINNED_SHA256 else EndpointTlsMode.SYSTEM_DEFAULT,
        pinnedCertSha256 = pinnedCertSha256?.takeIf { hasPinnedCertificate && !isHttpUrl },
        networkScope = networkScope,
    )
}

/**
 * Impact metrics gathered before removing a server or local music source so the single-step
 * confirmation overlay shows exact local consequences.
 */
@Immutable
data class ServerRemovalImpact(
    val offlineDownloadCount: Int = 0,
    val devicePlaylistCount: Int = 0,
    val pendingSyncCount: Int = 0,
) {
    val hasAffectedLocalData: Boolean
        get() = offlineDownloadCount > 0 || devicePlaylistCount > 0 || pendingSyncCount > 0
}

enum class ServerHealthTone {
    HEALTHY,
    WARNING,
    ERROR,
    NEUTRAL,
}

internal object ServerEndpointDraftLogic {
    fun initialDraftsFor(server: ServerConfig?): List<ServerEndpointDraft> {
        if (server == null) {
            return listOf(ServerEndpointDraft(id = "ep-1"))
        }
        val resolved = server.resolvedEndpoints()
        if (resolved.isEmpty()) {
            return listOf(
                ServerEndpointDraft(
                    id = "ep-primary",
                    url = server.primaryUrl,
                    enabled = true,
                    allowInsecureHttp = server.allowInsecureHttp,
                    tlsMode = if (server.hasPinnedCertificate) EndpointTlsMode.PINNED_SHA256 else EndpointTlsMode.SYSTEM_DEFAULT,
                    pinnedCertSha256 = server.pinnedCertSha256,
                ),
            )
        }
        return resolved.map { ep ->
            ServerEndpointDraft(
                id = ep.id,
                label = ep.label,
                url = ep.url,
                enabled = ep.enabled,
                allowInsecureHttp = ep.allowInsecureHttp,
                tlsMode = ep.tlsMode,
                pinnedCertSha256 = ep.pinnedCertSha256,
                networkScope = ep.networkScope,
            )
        }
    }

    fun nextEndpointId(existing: List<ServerEndpointDraft>): String {
        val used = existing.mapTo(HashSet()) { it.id }
        var idx = existing.size + 1
        while ("ep-$idx" in used) {
            idx += 1
        }
        return "ep-$idx"
    }

    fun canDisable(endpoints: List<ServerEndpointDraft>, index: Int): Boolean {
        val target = endpoints.getOrNull(index) ?: return false
        if (!target.enabled) return true
        return endpoints.count { it.enabled } > 1
    }

    fun canDelete(endpoints: List<ServerEndpointDraft>, index: Int): Boolean {
        val target = endpoints.getOrNull(index) ?: return false
        if (endpoints.size <= 1) return false
        if (!target.enabled) return true
        return endpoints.count { it.enabled } > 1
    }

    fun move(endpoints: List<ServerEndpointDraft>, fromIndex: Int, toIndex: Int): List<ServerEndpointDraft> {
        if (fromIndex !in endpoints.indices || toIndex !in endpoints.indices || fromIndex == toIndex) {
            return endpoints
        }
        val mutable = endpoints.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        return mutable
    }

    fun hasValidEndpoints(endpoints: List<ServerEndpointDraft>): Boolean {
        if (endpoints.isEmpty()) return false
        if (endpoints.none { it.enabled }) return false
        return endpoints.all { it.url.isNotBlank() }
    }

    fun resolvePreferredEndpointId(
        endpoints: List<ServerEndpointDraft>,
        mode: EndpointRouteMode,
        currentPreferredId: String?,
    ): String? {
        val enabled = endpoints.filter { it.enabled }
        if (mode == EndpointRouteMode.AUTO) {
            return currentPreferredId?.takeIf { id -> endpoints.any { it.id == id } }
        }
        return currentPreferredId?.takeIf { id -> enabled.any { it.id == id } }
            ?: enabled.firstOrNull()?.id
    }

    fun buildServerDraft(
        existingServer: ServerConfig?,
        name: String,
        endpoints: List<ServerEndpointDraft>,
        routeMode: EndpointRouteMode,
        preferredEndpointId: String?,
        username: String,
        secret: String,
        authMode: AuthMode,
        acceptedTestPin: String? = null,
        acceptedTestPinEndpointId: String? = null,
        backgroundCatalogSyncEnabled: Boolean = existingServer?.backgroundCatalogSyncEnabled ?: true,
    ): ServerDraft {
        val domainEndpoints = endpoints.map { draftEp ->
            val trimmedUrl = draftEp.url.trim()
            val isHttps = trimmedUrl.startsWith("https://", ignoreCase = true)
            val overridePin = acceptedTestPin?.takeIf {
                isHttps && (
                    (acceptedTestPinEndpointId != null && acceptedTestPinEndpointId == draftEp.id) ||
                        (acceptedTestPinEndpointId == null && endpoints.size == 1)
                    )
            }
            val effectivePin = overridePin ?: draftEp.pinnedCertSha256?.takeIf { pin ->
                if (!isHttps || pin.isBlank()) return@takeIf false
                val existingEp = existingServer?.resolvedEndpoints()?.firstOrNull { it.id == draftEp.id }
                if (existingEp == null || !existingEp.hasPinnedCertificate) {
                    true
                } else {
                    val prevAuth = ServerUrlNormalizer.httpsAuthorityOrNull(existingEp.url)
                    val nextAuth = ServerUrlNormalizer.httpsAuthorityOrNull(trimmedUrl)
                    prevAuth != null && prevAuth == nextAuth
                }
            }
            val effectiveTlsMode = if (!effectivePin.isNullOrBlank() && isHttps) {
                EndpointTlsMode.PINNED_SHA256
            } else {
                EndpointTlsMode.SYSTEM_DEFAULT
            }
            ServerEndpoint(
                id = draftEp.id,
                label = draftEp.label.trim(),
                url = trimmedUrl,
                enabled = draftEp.enabled,
                allowInsecureHttp = draftEp.allowInsecureHttp,
                tlsMode = effectiveTlsMode,
                pinnedCertSha256 = effectivePin,
                networkScope = draftEp.networkScope,
            )
        }
        val enabledList = domainEndpoints.filter { it.enabled }.ifEmpty { domainEndpoints }
        val primary = enabledList.firstOrNull()?.url.orEmpty()
        val fallbacks = enabledList.drop(1).map { it.url }
        val effectivePreferred = resolvePreferredEndpointId(endpoints, routeMode, preferredEndpointId)
        val compatAllowHttp = domainEndpoints.any { it.allowInsecureHttp }
        val compatPin = enabledList.firstOrNull { it.hasPinnedCertificate }?.pinnedCertSha256
            ?: domainEndpoints.firstOrNull { it.hasPinnedCertificate }?.pinnedCertSha256

        return ServerDraft(
            id = existingServer?.id,
            name = name.trim().ifBlank { "Navidrome" },
            primaryUrl = primary,
            fallbackUrl = fallbacks.firstOrNull(),
            fallbackUrls = fallbacks,
            username = username.trim(),
            secret = secret,
            authMode = authMode,
            allowInsecureHttp = compatAllowHttp,
            pinnedCertSha256 = compatPin,
            endpoints = domainEndpoints,
            routeMode = routeMode,
            preferredEndpointId = effectivePreferred,
            backgroundCatalogSyncEnabled = backgroundCatalogSyncEnabled,
        )
    }
}

internal fun extractReadableHost(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return ""
    return runCatching {
        val uri = URI(trimmed)
        val host = uri.host?.takeIf { it.isNotBlank() }
        if (host != null && uri.port > 0) "$host:${uri.port}" else host
    }.getOrNull() ?: trimmed.removePrefix("https://").removePrefix("http://").substringBefore('/')
}

internal fun resolveActiveEndpoint(
    server: ServerConfig,
    runtime: ServerRouteRuntimeState?,
): ServerEndpoint? {
    if (server.isLocalFolder || server.isPlugin) return null
    val endpoints = server.resolvedEndpoints()
    if (endpoints.isEmpty()) return null
    val preferredIds = listOfNotNull(
        runtime?.activeEndpointId,
        runtime?.lastSucceededEndpointId,
        runtime?.selectedEndpointId,
        server.preferredEndpointId,
    )
    for (candidateId in preferredIds) {
        val match = endpoints.firstOrNull { it.id == candidateId && it.enabled }
            ?: endpoints.firstOrNull { it.id == candidateId }
        if (match != null) return match
    }
    return endpoints.firstOrNull { it.enabled } ?: endpoints.firstOrNull()
}

internal fun resolveServerHealthTone(
    server: ServerConfig,
    runtime: ServerRouteRuntimeState?,
    pluginMeta: InstalledPlugin? = null,
    hasConfiguredEndpoints: Boolean? = null,
): ServerHealthTone {
    if (server.isLocalFolder) {
        val hasEnabled = LocalFolderManifestCodec.enabledFolders(server.primaryUrl).isNotEmpty()
        return if (hasEnabled) ServerHealthTone.HEALTHY else ServerHealthTone.NEUTRAL
    }
    if (server.isPlugin) {
        return resolvePluginHealthTone(
            pluginMeta = pluginMeta,
            hasConfiguredEndpoints = hasConfiguredEndpoints,
        )
    }
    val activeEp = resolveActiveEndpoint(server, runtime)
    val snapshot = activeEp?.let { runtime?.endpointHealth?.get(it.id) }
        ?: runtime?.endpointHealth?.values?.firstOrNull { it.status == EndpointProbeStatus.REACHABLE }
        ?: runtime?.endpointHealth?.values?.firstOrNull()
    return snapshot.toHealthTone()
}

internal fun EndpointHealthSnapshot?.toHealthTone(): ServerHealthTone = when (this?.status) {
    EndpointProbeStatus.REACHABLE -> ServerHealthTone.HEALTHY
    EndpointProbeStatus.TESTING,
    EndpointProbeStatus.CERT_UNTRUSTED,
    EndpointProbeStatus.RATE_LIMITED,
    -> ServerHealthTone.WARNING
    EndpointProbeStatus.AUTH_FAILED,
    EndpointProbeStatus.UNREACHABLE,
    -> ServerHealthTone.ERROR
    EndpointProbeStatus.UNTESTED,
    null,
    -> ServerHealthTone.NEUTRAL
}

@Composable
internal fun healthToneColor(tone: ServerHealthTone): Color {
    val colors = AmTheme.colors
    return when (tone) {
        ServerHealthTone.HEALTHY -> if (colors.isDark) Color(0xFF30D158) else Color(0xFF248A3D)
        ServerHealthTone.WARNING -> if (colors.isDark) Color(0xFFFF9F0A) else Color(0xFFB25000)
        ServerHealthTone.ERROR -> colors.destructive
        ServerHealthTone.NEUTRAL -> colors.labelTertiary
    }
}

internal fun formatRemoteOverviewSubtitle(
    server: ServerConfig,
    runtime: ServerRouteRuntimeState?,
    routeModeLabel: String,
    routesCountLabel: String,
): String {
    val endpoints = server.resolvedEndpoints()
    val activeEp = resolveActiveEndpoint(server, runtime)
    val health = activeEp?.let { runtime?.endpointHealth?.get(it.id) }
    val routeSegment = buildString {
        append(activeEp?.effectiveLabel?.ifBlank { extractReadableHost(server.primaryUrl) } ?: extractReadableHost(server.primaryUrl))
        val latency = health?.takeIf { it.status == EndpointProbeStatus.REACHABLE }?.latencyMs
        if (latency != null) {
            append(" (").append(latency).append("ms)")
        }
    }
    return buildList {
        add(server.username)
        if (routeSegment.isNotBlank()) add(routeSegment)
        if (endpoints.size > 1) add(routesCountLabel)
        add(routeModeLabel)
    }.joinToString(" · ")
}

internal fun formatQuickSwitcherRemoteSubtitle(
    server: ServerConfig,
    runtime: ServerRouteRuntimeState?,
    routeModeLabel: String,
    routesCountLabel: String,
    statusLabelOverride: String? = null,
): String {
    val endpoints = server.resolvedEndpoints()
    val activeEp = resolveActiveEndpoint(server, runtime)
    val health = activeEp?.let { runtime?.endpointHealth?.get(it.id) }
    val epLabel = activeEp?.effectiveLabel?.ifBlank { extractReadableHost(server.primaryUrl) }
        ?: extractReadableHost(server.primaryUrl)
    return when (health?.status) {
        EndpointProbeStatus.REACHABLE -> {
            val ms = health.latencyMs
            if (ms != null) "$epLabel · ${ms}ms" else "$epLabel · ${statusLabelOverride ?: routeModeLabel}"
        }
        EndpointProbeStatus.AUTH_FAILED,
        EndpointProbeStatus.CERT_UNTRUSTED,
        EndpointProbeStatus.RATE_LIMITED,
        EndpointProbeStatus.UNREACHABLE,
        -> if (!statusLabelOverride.isNullOrBlank()) "$epLabel · $statusLabelOverride" else epLabel
        else -> {
            if (endpoints.size > 1) "$routeModeLabel · $routesCountLabel"
            else "$epLabel · $routeModeLabel"
        }
    }
}

@Composable
internal fun routeModeLabel(mode: EndpointRouteMode): String = when (mode) {
    EndpointRouteMode.AUTO -> stringResource(R.string.server_routes_mode_auto)
    EndpointRouteMode.PREFER_PINNED -> stringResource(R.string.server_routes_mode_prefer)
    EndpointRouteMode.LOCK_PINNED -> stringResource(R.string.server_routes_mode_lock)
}

@Composable
internal fun routeModeDescription(mode: EndpointRouteMode): String = when (mode) {
    EndpointRouteMode.AUTO -> stringResource(R.string.server_routes_mode_auto_desc)
    EndpointRouteMode.PREFER_PINNED -> stringResource(R.string.server_routes_mode_prefer_desc)
    EndpointRouteMode.LOCK_PINNED -> stringResource(R.string.server_routes_mode_lock_desc)
}

@Composable
internal fun networkScopeLabel(scope: EndpointNetworkScope): String = when (scope) {
    EndpointNetworkScope.ANY -> stringResource(R.string.server_routes_scope_any)
    EndpointNetworkScope.WIFI_OR_LAN -> stringResource(R.string.server_routes_scope_wifi_lan)
    EndpointNetworkScope.CELLULAR -> stringResource(R.string.server_routes_scope_cellular)
    EndpointNetworkScope.VPN -> stringResource(R.string.server_routes_scope_vpn)
}

@Composable
internal fun probeStatusLabel(snapshot: EndpointHealthSnapshot?): String = when (snapshot?.status) {
    EndpointProbeStatus.TESTING -> stringResource(R.string.server_routes_status_testing)
    EndpointProbeStatus.REACHABLE -> {
        val ms = snapshot.latencyMs
        if (ms != null) stringResource(R.string.server_routes_status_reachable, ms)
        else stringResource(R.string.server_routes_status_reachable_plain)
    }
    EndpointProbeStatus.AUTH_FAILED -> stringResource(R.string.server_routes_status_auth_failed)
    EndpointProbeStatus.CERT_UNTRUSTED -> stringResource(R.string.server_routes_status_cert_untrusted)
    EndpointProbeStatus.RATE_LIMITED -> stringResource(R.string.server_routes_status_rate_limited)
    EndpointProbeStatus.UNREACHABLE -> stringResource(R.string.server_routes_status_unreachable)
    EndpointProbeStatus.UNTESTED,
    null,
    -> stringResource(R.string.server_routes_status_untested)
}

@Composable
internal fun formatProbeSampleMeta(
    snapshot: EndpointHealthSnapshot?,
    nowEpochMs: Long = System.currentTimeMillis(),
): String? {
    val checkedAt = snapshot?.checkedAtEpochMs?.takeIf { it > 0L } ?: return null
    val ageSec = ((nowEpochMs - checkedAt).coerceAtLeast(0L)) / 1_000L
    val relativeTime = when {
        ageSec < 5L -> stringResource(R.string.server_routes_time_just_now)
        ageSec < 60L -> stringResource(R.string.server_routes_time_seconds_ago, ageSec)
        ageSec < 3600L -> stringResource(R.string.server_routes_time_minutes_ago, ageSec / 60L)
        else -> stringResource(R.string.server_routes_time_hours_ago, ageSec / 3600L)
    }
    val net = snapshot.networkTypeLabel?.trim()?.takeIf { it.isNotEmpty() }
    return if (net != null) "$relativeTime · $net" else relativeTime
}
