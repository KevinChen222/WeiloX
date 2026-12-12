package com.amplayer.navidrome.core.source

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
) {
    /** True when outbound hosts are constrained to a concrete allowlist (not empty and not `*`). */
    val isRestricted: Boolean
        get() = allowedHosts.isNotEmpty() && allowedHosts.none { it.trim() == "*" }

    /** True when any public internet host is permitted (legacy empty allowlist or explicit `*`). */
    val allowsAnyPublicHost: Boolean
        get() = allowedHosts.isEmpty() || allowedHosts.any { it.trim() == "*" }

    /** Returns a canonical copy with trimmed, lowercased, validated, deduplicated host patterns. */
    fun normalized(): PluginNetworkPolicy {
        val cleaned = allowedHosts
            .mapNotNull { HostAllowlistMatcher.normalizePattern(it, allowWildcardAll = true) }
            .distinct()
        return copy(allowedHosts = cleaned)
    }

    companion object {
        val UNRESTRICTED: PluginNetworkPolicy = PluginNetworkPolicy(
            allowedHosts = emptyList(),
            allowPrivateNetwork = false,
        )
    }
}

/**
 * Permission expansion delta computed before committing a remote plugin script update.
 */
data class PluginPermissionDiff(
    val addedDomains: List<String> = emptyList(),
    val relaxedPrivateNetwork: Boolean = false,
) {
    /** True when the incoming update expands network reach and requires explicit user confirmation. */
    val requiresConfirmation: Boolean
        get() = addedDomains.isNotEmpty() || relaxedPrivateNetwork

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

            return PluginPermissionDiff(
                addedDomains = added.sorted(),
                relaxedPrivateNetwork = relaxedPrivate,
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
