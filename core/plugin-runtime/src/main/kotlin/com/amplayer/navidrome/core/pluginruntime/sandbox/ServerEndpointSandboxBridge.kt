package com.amplayer.navidrome.core.pluginruntime.sandbox

import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.ServerEndpointResolver
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import java.util.Locale
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Bridges [ServerEndpointResolver] (and optional [TofuCertificateRegistry] pin presence) into the
 * QuickJS sandbox `env.endpoints`, `env.network`, and `env.reportEndpointOutcome` bindings.
 *
 * Security invariant: JS-reported outcomes are strictly limited to non-TLS reachability signals;
 * `CERT_UNTRUSTED` is silently ignored here and recorded exclusively by host TLS verification.
 */
class ServerEndpointSandboxBridge(
    private val endpointResolver: ServerEndpointResolver,
    private val certificateRegistry: TofuCertificateRegistry? = null,
    private val json: Json = Json { encodeDefaults = true },
) : SandboxEndpointContextProvider, SandboxEndpointOutcomeReporter {

    override fun endpointsJsonFor(pluginId: String): String? {
        val cleanId = pluginId.trim()
        if (cleanId.isEmpty()) return null
        val serverId = runCatching { ServerId.forPlugin(cleanId) }.getOrNull() ?: return null
        val candidates = endpointResolver.orderedCandidateEndpoints(serverId)
        if (candidates.isEmpty()) return null
        val runtimeState = endpointResolver.routeRuntimeStates.value[serverId]
        val infos = candidates.mapIndexed { index, candidate ->
            val parsed = candidate.baseUrl.toHttpUrlOrNull()
            val hasPin = parsed != null && certificateRegistry?.hasPinForAuthority(parsed.host, parsed.port) == true
            val health = runtimeState?.endpointHealth?.get(candidate.endpointId)
            SandboxEndpointInfo(
                id = candidate.endpointId,
                label = candidate.label,
                url = candidate.baseUrl,
                allowInsecureHttp = candidate.allowInsecureHttp,
                hasPinnedCert = hasPin,
                isPreferred = runtimeState?.selectedEndpointId == candidate.endpointId ||
                    (runtimeState?.selectedEndpointId == null && index == 0),
                isActive = runtimeState?.activeEndpointId == candidate.endpointId,
                status = health?.status?.name ?: EndpointProbeStatus.UNTESTED.name,
                latencyMs = health?.latencyMs,
            )
        }
        return json.encodeToString(ListSerializer(SandboxEndpointInfo.serializer()), infos)
    }

    override fun networkStateJson(): String {
        val info = endpointResolver.currentNetworkTypeInfo()
        return json.encodeToString(
            SandboxNetworkInfo.serializer(),
            SandboxNetworkInfo(
                type = info.type,
                isMetered = info.isMetered,
                label = info.label,
            ),
        )
    }

    override fun reportOutcome(
        pluginId: String,
        endpointId: String,
        ok: Boolean,
        latencyMs: Long,
        statusCode: Int,
        errorCode: String?,
    ) {
        val cleanPluginId = pluginId.trim()
        val cleanEndpointId = endpointId.trim()
        if (cleanPluginId.isEmpty() || cleanEndpointId.isEmpty()) return
        val serverId = runCatching { ServerId.forPlugin(cleanPluginId) }.getOrNull() ?: return
        if (ok) {
            endpointResolver.markEndpointSuccess(
                serverId = serverId,
                endpointId = cleanEndpointId,
                latencyMs = latencyMs.takeIf { it > 0L },
            )
            return
        }
        val normalizedCode = errorCode?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        if (normalizedCode == "CERT_UNTRUSTED") return
        val status = when {
            normalizedCode == "RATE_LIMITED" || statusCode == 429 -> EndpointProbeStatus.RATE_LIMITED
            normalizedCode == "AUTH_FAILED" || statusCode == 401 || statusCode == 403 -> EndpointProbeStatus.AUTH_FAILED
            else -> EndpointProbeStatus.UNREACHABLE
        }
        val detail = when {
            normalizedCode != null && statusCode > 0 -> "$normalizedCode (HTTP $statusCode)"
            normalizedCode != null -> normalizedCode
            statusCode > 0 -> "HTTP $statusCode"
            else -> null
        }
        endpointResolver.markEndpointFailure(
            serverId = serverId,
            endpointId = cleanEndpointId,
            status = status,
            errorDetail = detail,
        )
    }
}
