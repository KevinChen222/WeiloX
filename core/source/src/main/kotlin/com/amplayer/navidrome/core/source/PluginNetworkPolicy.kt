package com.amplayer.navidrome.core.source

import java.net.InetAddress
import kotlinx.serialization.Serializable

/**
 * Host-enforced outbound network access policy declared by a plugin (`networkPolicy`).
 *
 * - When [allowedHosts] is empty (the default [UNRESTRICTED] compatibility mode), outbound requests
 *   to public internet hosts are allowed, while private/loopback/link-local addresses remain blocked
 *   by SSRF protection unless [allowPrivateNetwork] is explicitly `true`.
 * - When [allowedHosts] is non-empty, every initial request and every redirect hop must match at
 *   least one exact host (`api.example.com`) or subdomain wildcard (`*.cdn.example.com`).
 *   A bare `"*"` wildcard still never bypasses [allowPrivateNetwork].
 */
@Serializable
data class PluginNetworkPolicy(
    val allowedHosts: List<String> = emptyList(),
    val allowPrivateNetwork: Boolean = false,
    /**
     * When `true`, the host augments [allowedHosts] per instance with exact hostnames parsed from
     * user-configured [PluginVariableType.ENDPOINT_LIST] variables.
     *
     * Security invariant (fail-closed): when `true`, an empty [allowedHosts] combined with zero
     * configured endpoints denies all outbound requests rather than falling back to unrestricted
     * public-internet access.
     */
    val deriveHostsFromEndpointVariables: Boolean = false,
) {
    /** True when the policy declares either static [allowedHosts] or endpoint-derived hosts. */
    val hasExplicitHostAllowlist: Boolean
        get() = allowedHosts.isNotEmpty() || deriveHostsFromEndpointVariables

    /** True when outbound hosts are constrained to a concrete allowlist (not empty and not `*`). */
    val isRestricted: Boolean
        get() = (allowedHosts.isNotEmpty() || deriveHostsFromEndpointVariables) &&
            allowedHosts.none { it.trim() == "*" }

    /** True when any public internet host is permitted (legacy empty allowlist or explicit `*`). */
    val allowsAnyPublicHost: Boolean
        get() = (!deriveHostsFromEndpointVariables && allowedHosts.isEmpty()) ||
            allowedHosts.any { it.trim() == "*" }

    /** Returns a canonical copy with trimmed, lowercased, validated, deduplicated host patterns. */
    fun normalized(): PluginNetworkPolicy {
        val cleaned = allowedHosts
            .mapNotNull { HostAllowlistMatcher.normalizePattern(it, allowWildcardAll = true) }
            .distinct()
        return copy(allowedHosts = cleaned)
    }

    /**
     * Computes the per-instance effective policy by merging static [allowedHosts] with exact
     * hostnames extracted from user-configured [PluginVariableType.ENDPOINT_LIST] variables.
     */
    fun resolveEffectiveForInstance(userEndpointHosts: Collection<String>): PluginEffectiveNetworkPolicy {
        val staticNormalized = normalized().allowedHosts
        val exactUserHosts = userEndpointHosts.asSequence()
            .mapNotNull(::normalizeExactHost)
            .distinct()
            .toSet()
        return PluginEffectiveNetworkPolicy(
            staticAllowedHosts = staticNormalized,
            userEndpointHosts = exactUserHosts,
            allowPrivateNetworkForStaticHosts = allowPrivateNetwork,
            strictEmptyAllowlist = deriveHostsFromEndpointVariables || staticNormalized.isNotEmpty(),
        )
    }

    companion object {
        val UNRESTRICTED: PluginNetworkPolicy = PluginNetworkPolicy(
            allowedHosts = emptyList(),
            allowPrivateNetwork = false,
            deriveHostsFromEndpointVariables = false,
        )

        internal fun normalizeExactHost(rawHost: String): String? {
            val normalized = HostAllowlistMatcher.normalizeHost(rawHost) ?: return null
            if ('*' in normalized) return null
            return HostAllowlistMatcher.normalizePattern(normalized, allowWildcardAll = false)
                ?.takeUnless { it.startsWith("*.") }
        }
    }
}

/**
 * Resolved per-instance outbound network policy combining manifest static [staticAllowedHosts]
 * with exact user-entered [userEndpointHosts] and fail-closed [strictEmptyAllowlist] semantics.
 */
data class PluginEffectiveNetworkPolicy(
    val staticAllowedHosts: List<String> = emptyList(),
    val userEndpointHosts: Set<String> = emptySet(),
    val allowPrivateNetworkForStaticHosts: Boolean = false,
    val strictEmptyAllowlist: Boolean = false,
) {
    val allAllowedHosts: List<String>
        get() = (staticAllowedHosts + userEndpointHosts).distinct()

    fun isHostAllowed(host: String): Boolean {
        val norm = HostAllowlistMatcher.normalizeHost(host) ?: return false
        if (norm in userEndpointHosts) return true
        if (staticAllowedHosts.isEmpty()) return !strictEmptyAllowlist
        return HostAllowlistMatcher.matchesAnyPattern(norm, staticAllowedHosts, allowWildcardAll = true)
    }

    /**
     * Private/LAN/loopback/CGNAT targets are permitted only when:
     * 1. The target host is an exact user-entered `ENDPOINT_LIST` host, or
     * 2. The manifest declared `allowPrivateNetwork = true` and the host is permitted by
     *    [staticAllowedHosts] (or unrestricted legacy mode when [strictEmptyAllowlist] is `false`).
     * Arbitrary redirect targets to unconfigured private IPs remain strictly blocked.
     */
    fun isPrivateNetworkAllowedForHost(host: String): Boolean {
        val norm = HostAllowlistMatcher.normalizeHost(host) ?: return false
        if (norm in userEndpointHosts) return true
        if (!allowPrivateNetworkForStaticHosts) return false
        if (staticAllowedHosts.isEmpty()) return !strictEmptyAllowlist
        return HostAllowlistMatcher.matchesAnyPattern(norm, staticAllowedHosts, allowWildcardAll = true)
    }

    fun checkHostAccess(
        host: String,
        resolvedAddresses: Collection<InetAddress> = emptyList(),
        allowTunFakeIpForDomains: Boolean = true,
    ): HostAccessDecision {
        val normalizedHost = HostAllowlistMatcher.normalizeHost(host) ?: return HostAccessDecision.INVALID_HOST
        val allowedByList = isHostAllowed(normalizedHost)
        val privateAllowed = isPrivateNetworkAllowedForHost(normalizedHost)
        if (!allowedByList) {
            if (!allowPrivateNetworkForStaticHosts && HostAllowlistMatcher.isPrivateOrReservedHost(normalizedHost)) {
                return HostAccessDecision.BLOCKED_PRIVATE_NETWORK
            }
            return HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST
        }
        if (!privateAllowed) {
            if (HostAllowlistMatcher.isPrivateOrReservedHost(normalizedHost)) {
                return HostAccessDecision.BLOCKED_PRIVATE_NETWORK
            }
            val allowFakeIp = allowTunFakeIpForDomains && !HostAllowlistMatcher.isIpLiteral(normalizedHost)
            if (resolvedAddresses.any { HostAllowlistMatcher.isPrivateOrReservedAddress(it, allowTunFakeIp = allowFakeIp) }) {
                return HostAccessDecision.BLOCKED_PRIVATE_NETWORK
            }
        }
        return HostAccessDecision.ALLOWED
    }

    companion object {
        val UNRESTRICTED: PluginEffectiveNetworkPolicy = PluginEffectiveNetworkPolicy()
    }
}

/**
 * Permission expansion delta computed before committing a remote plugin script update.
 */
data class PluginPermissionDiff(
    val addedDomains: List<String> = emptyList(),
    val relaxedPrivateNetwork: Boolean = false,
    val enabledEndpointDerivedHosts: Boolean = false,
) {
    /** True when the incoming update expands network reach and requires explicit user confirmation. */
    val requiresConfirmation: Boolean
        get() = addedDomains.isNotEmpty() || relaxedPrivateNetwork || enabledEndpointDerivedHosts

    companion object {
        val NONE: PluginPermissionDiff = PluginPermissionDiff()

        fun compute(
            existingDomains: Collection<String>,
            existingPolicy: PluginNetworkPolicy,
            incomingDomains: Collection<String>,
            incomingPolicy: PluginNetworkPolicy,
        ): PluginPermissionDiff {
            val normalizedExistingPolicy = existingPolicy.normalized()
            val normalizedIncomingPolicy = incomingPolicy.normalized()

            val existingPatterns = buildSet {
                existingDomains.mapNotNullTo(this) {
                    HostAllowlistMatcher.normalizePattern(it, allowWildcardAll = true)
                }
                addAll(normalizedExistingPolicy.allowedHosts)
            }
            val incomingPatterns = buildSet {
                incomingDomains.mapNotNullTo(this) {
                    HostAllowlistMatcher.normalizePattern(it, allowWildcardAll = true)
                }
                addAll(normalizedIncomingPolicy.allowedHosts)
            }

            val added = LinkedHashSet<String>()
            if (normalizedExistingPolicy.isRestricted && normalizedIncomingPolicy.allowsAnyPublicHost) {
                added.add("*")
            }
            for (candidate in incomingPatterns) {
                if (candidate == "*") {
                    if ("*" !in existingPatterns) added.add("*")
                    continue
                }
                if (candidate in existingPatterns) continue
                if (candidate.startsWith("*.")) {
                    val base = candidate.removePrefix("*.")
                    val coveredByBroaderWildcard = existingPatterns.any { existing ->
                        existing == "*" ||
                            (existing.startsWith("*.") && HostAllowlistMatcher.matchesPattern(base, existing, allowWildcardAll = false))
                    }
                    if (!coveredByBroaderWildcard) {
                        added.add(candidate)
                    }
                } else {
                    val covered = HostAllowlistMatcher.matchesAnyPattern(
                        host = candidate,
                        patterns = existingPatterns,
                        allowWildcardAll = true,
                    )
                    if (!covered) {
                        added.add(candidate)
                    }
                }
            }

            val relaxedPrivate = !normalizedExistingPolicy.allowPrivateNetwork &&
                normalizedIncomingPolicy.allowPrivateNetwork
            val enabledDerivedHosts = !normalizedExistingPolicy.deriveHostsFromEndpointVariables &&
                normalizedIncomingPolicy.deriveHostsFromEndpointVariables

            return PluginPermissionDiff(
                addedDomains = added.sorted(),
                relaxedPrivateNetwork = relaxedPrivate,
                enabledEndpointDerivedHosts = enabledDerivedHosts,
            )
        }

        fun compute(
            existing: InstalledPlugin,
            incoming: PluginPreviewInfo,
        ): PluginPermissionDiff = compute(
            existingDomains = existing.declaredDomains,
            existingPolicy = existing.networkPolicy,
            incomingDomains = incoming.declaredDomains,
            incomingPolicy = incoming.networkPolicy,
        )
    }
}

/**
 * Outcome of checking/applying a remote script update via [PluginManager.checkPluginUpdateFromUrl].
 */
sealed interface PluginUpdateResult {
    /** Remote script matches the currently installed script digest. */
    data object UpToDate : PluginUpdateResult

    /** Update expanded no network permissions and was applied immediately. */
    data class Updated(
        val plugin: InstalledPlugin,
    ) : PluginUpdateResult

    /** Update adds newly declared/allowed domains or relaxes private-network access; await user confirmation. */
    data class RequiresConfirmation(
        val preview: PluginPreviewInfo,
        val diff: PluginPermissionDiff,
    ) : PluginUpdateResult
}
