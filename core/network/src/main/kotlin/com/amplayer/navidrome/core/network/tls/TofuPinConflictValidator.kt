package com.amplayer.navidrome.core.network.tls

import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.network.ConflictingCertificatePinException

/**
 * Validates internal, cross-server, and batch TLS certificate pinning consistency across HTTPS
 * endpoints sharing a canonical `<host>:<port>` authority.
 */
internal object TofuPinConflictValidator {

    fun validateServerEndpointPinConflicts(endpoints: Collection<ServerEndpoint>) {
        val anyPinsByHost = LinkedHashMap<HostPort, String>()
        val enabledPolicyByHost = LinkedHashMap<HostPort, String?>()
        for (endpoint in endpoints) {
            val hostPort = TofuCertificateRegistry.extractHttpsHostPort(endpoint.url) ?: continue
            val normalizedPin = if (endpoint.tlsMode == EndpointTlsMode.PINNED_SHA256) {
                endpoint.pinnedCertSha256?.takeIf { it.isNotBlank() }?.let(CertificateFingerprint::normalize)
            } else {
                null
            }
            if (normalizedPin != null) {
                val existingPin = anyPinsByHost[hostPort]
                if (existingPin != null && existingPin != normalizedPin) {
                    throw ConflictingCertificatePinException(
                        hostPort = formatHostPort(hostPort),
                        message = "Conflicting certificate pins configured for ${formatHostPort(hostPort)}",
                    )
                }
                anyPinsByHost[hostPort] = normalizedPin
            }
            if (endpoint.enabled) {
                if (enabledPolicyByHost.containsKey(hostPort) && enabledPolicyByHost[hostPort] != normalizedPin) {
                    throw ConflictingCertificatePinException(
                        hostPort = formatHostPort(hostPort),
                        message = "Conflicting TLS pinning policies configured for ${formatHostPort(hostPort)}",
                    )
                }
                enabledPolicyByHost[hostPort] = normalizedPin
            }
        }
    }

    fun validateCrossServerPinConflicts(
        candidate: ServerConfig,
        otherServers: Collection<ServerConfig>,
    ) {
        if (candidate.isLocalFolder) return
        val candidateEndpoints = candidate.resolvedEndpoints()
        validateServerEndpointPinConflicts(candidateEndpoints)
        val candidatePolicyByHost = enabledHttpsPolicies(candidateEndpoints)
        if (candidatePolicyByHost.isEmpty()) return

        for (other in otherServers) {
            if (other.id == candidate.id || other.isLocalFolder) continue
            val otherPolicies = enabledHttpsPolicies(other.resolvedEndpoints())
            for ((hostPort, candidatePolicy) in candidatePolicyByHost) {
                if (otherPolicies.containsKey(hostPort) && otherPolicies[hostPort] != candidatePolicy) {
                    throw ConflictingCertificatePinException(
                        hostPort = formatHostPort(hostPort),
                        message = "Certificate pin for ${formatHostPort(hostPort)} conflicts with server '${other.name}'",
                    )
                }
            }
        }
    }

    fun validateBatchPinConflicts(servers: Collection<ServerConfig>) {
        val seenPolicyByHost = LinkedHashMap<HostPort, Pair<String, String?>>()
        for (server in servers) {
            if (server.isLocalFolder) continue
            val endpoints = server.resolvedEndpoints()
            validateServerEndpointPinConflicts(endpoints)
            for ((hostPort, policy) in enabledHttpsPolicies(endpoints)) {
                val existing = seenPolicyByHost[hostPort]
                if (existing != null && existing.second != policy) {
                    throw ConflictingCertificatePinException(
                        hostPort = formatHostPort(hostPort),
                        message = "Certificate pin for ${formatHostPort(hostPort)} conflicts between '${existing.first}' and '${server.name}'",
                    )
                }
                seenPolicyByHost[hostPort] = server.name to policy
            }
        }
    }

    fun formatHostPort(hostPort: HostPort): String {
        val host = if (':' in hostPort.host) "[${hostPort.host}]" else hostPort.host
        return "$host:${hostPort.port}"
    }

    private fun enabledHttpsPolicies(endpoints: Collection<ServerEndpoint>): Map<HostPort, String?> {
        val policies = LinkedHashMap<HostPort, String?>()
        for (endpoint in endpoints) {
            if (!endpoint.enabled) continue
            val hostPort = TofuCertificateRegistry.extractHttpsHostPort(endpoint.url) ?: continue
            val normalizedPin = if (endpoint.tlsMode == EndpointTlsMode.PINNED_SHA256) {
                endpoint.pinnedCertSha256?.takeIf { it.isNotBlank() }?.let(CertificateFingerprint::normalize)
            } else {
                null
            }
            policies[hostPort] = normalizedPin
        }
        return policies
    }
}
