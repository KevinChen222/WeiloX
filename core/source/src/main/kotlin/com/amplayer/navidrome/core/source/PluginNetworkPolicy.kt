package com.amplayer.navidrome.core.source

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale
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
 * Outcome of validating an outbound host against [PluginNetworkPolicy] and SSRF rules.
 */
enum class HostAccessDecision {
    ALLOWED,
    BLOCKED_PRIVATE_NETWORK,
    BLOCKED_NOT_IN_ALLOWLIST,
    INVALID_HOST,
}

/**
 * Pure-JVM host allowlist matcher and SSRF private/loopback/link-local IP classifier used by both
 * `:core:source` permission diffing and `:core:plugin-runtime` HTTP proxy / redirect enforcement.
 */
object HostAllowlistMatcher {

    private val RESERVED_LOCAL_HOSTNAMES = setOf(
        "localhost",
        "localhost.localdomain",
        "ip6-localhost",
        "ip6-loopback",
    )

    private val DOMAIN_LABEL_REGEX = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")

    /**
     * Extracts and normalizes the host component from an HTTP(S) URL string, returning `null` if
     * the URL is malformed or carries no host.
     */
    fun extractHost(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val rawHost = uri.host ?: return null
        return normalizeHost(rawHost)
    }

    /**
     * Normalizes a host or IP literal (lowercased, stripped surrounding IPv6 brackets and trailing
     * FQDN dot). Returns `null` if blank or syntactically invalid.
     */
    fun normalizeHost(rawHost: String): String? {
        var host = rawHost.trim()
        if (host.isEmpty()) return null
        if (host.startsWith('[') && host.endsWith(']')) {
            host = host.substring(1, host.length - 1).trim()
        }
        host = host.trimEnd('.').lowercase(Locale.ROOT)
        if (host.isEmpty()) return null
        if (host.any { it.isWhitespace() || it == '/' || it == '?' || it == '#' || it == '@' }) {
            return null
        }
        if (host.contains(':')) {
            // IPv6 literal (optionally with zone ID stripped during classification).
            val withoutZone = host.substringBefore('%')
            if (withoutZone.isEmpty() || !withoutZone.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' }) {
                return null
            }
            return host
        }
        return host
    }

    /**
     * Normalizes and validates a host allowlist pattern (`api.example.com`, `*.cdn.example.com`,
     * or `*` when [allowWildcardAll] is `true`). Rejects malformed patterns such as `*.`, `*.com`,
     * `*example.com`, or patterns containing schemes/paths/ports.
     */
    fun normalizePattern(rawPattern: String, allowWildcardAll: Boolean = true): String? {
        val rawTrimmed = rawPattern.trim().lowercase(Locale.ROOT)
        if (rawTrimmed.isEmpty()) return null
        if (rawTrimmed == "*") {
            return if (allowWildcardAll) "*" else null
        }
        if (rawTrimmed.contains("://") || rawTrimmed.any { it.isWhitespace() || it == '/' || it == '?' || it == '#' || it == '@' }) {
            return null
        }
        if (rawTrimmed.startsWith("*.")) {
            val base = rawTrimmed.removePrefix("*.").trimEnd('.')
            if (base.isEmpty() || base.contains('*') || !base.contains('.')) return null
            if (!isValidHostname(base)) return null
            return "*.$base"
        }
        val trimmed = rawTrimmed.trimEnd('.')
        if (trimmed.isEmpty() || trimmed.contains('*')) return null
        val normalizedHost = normalizeHost(trimmed) ?: return null
        if (normalizedHost.contains(':')) {
            return if (parseIpv6Literal(normalizedHost) != null) normalizedHost else null
        }
        if (parseIpv4Literal(normalizedHost) != null) {
            return normalizedHost
        }
        return if (isValidHostname(normalizedHost)) normalizedHost else null
    }

    /**
     * Returns `true` if [host] matches a single [pattern] (exact match, `*.domain` subdomain match,
     * or `*` when [allowWildcardAll] is `true`).
     *
     * Note: `*.example.com` matches `sub.example.com` and `a.b.example.com`, but NOT `example.com`
     * itself and NOT `evil-example.com`.
     */
    fun matchesPattern(
        host: String,
        pattern: String,
        allowWildcardAll: Boolean = true,
    ): Boolean {
        val normalizedHost = normalizeHost(host) ?: return false
        val normalizedPattern = normalizePattern(pattern, allowWildcardAll = allowWildcardAll) ?: return false
        if (normalizedPattern == "*") return true
        if (normalizedPattern.startsWith("*.")) {
            val suffix = normalizedPattern.removePrefix("*.")
            return normalizedHost.endsWith(".$suffix") && normalizedHost.length > suffix.length + 1
        }
        return normalizedHost == normalizedPattern
    }

    /** Returns `true` if [host] matches any pattern in [patterns]. */
    fun matchesAnyPattern(
        host: String,
        patterns: Collection<String>,
        allowWildcardAll: Boolean = true,
    ): Boolean {
        if (patterns.isEmpty()) return false
        val normalizedHost = normalizeHost(host) ?: return false
        return patterns.any { pattern ->
            matchesPattern(normalizedHost, pattern, allowWildcardAll = allowWildcardAll)
        }
    }

    /**
     * Evaluates whether [host] (and optionally its DNS-[resolvedAddresses]) may be contacted under
     * [policy]. Never performs DNS lookups on its own.
     *
     * When [allowTunFakeIpForDomains] is `true` (the default), RFC 2544 `198.18.0.0/15` addresses
     * returned by DNS resolution for non-IP public hostnames (commonly synthesized by TUN Fake-IP
     * VPN/proxy stacks) are permitted, whereas literal `198.18.x.x` host targets and DNS rebinding
     * to loopback/RFC1918/link-local/CGNAT addresses remain strictly blocked.
     */
    fun checkHostAccess(
        host: String,
        policy: PluginNetworkPolicy,
        resolvedAddresses: Collection<InetAddress> = emptyList(),
        allowTunFakeIpForDomains: Boolean = true,
    ): HostAccessDecision {
        val normalizedHost = normalizeHost(host) ?: return HostAccessDecision.INVALID_HOST
        if (!policy.allowPrivateNetwork) {
            if (isPrivateOrReservedHost(normalizedHost)) {
                return HostAccessDecision.BLOCKED_PRIVATE_NETWORK
            }
            val allowFakeIp = allowTunFakeIpForDomains && !isIpLiteral(normalizedHost)
            if (resolvedAddresses.any { isPrivateOrReservedAddress(it, allowTunFakeIp = allowFakeIp) }) {
                return HostAccessDecision.BLOCKED_PRIVATE_NETWORK
            }
        }
        if (policy.allowedHosts.isEmpty()) {
            return HostAccessDecision.ALLOWED
        }
        return if (matchesAnyPattern(normalizedHost, policy.allowedHosts, allowWildcardAll = true)) {
            HostAccessDecision.ALLOWED
        } else {
            HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST
        }
    }

    /** Convenience boolean wrapper over [checkHostAccess]. */
    fun isHostAllowed(
        host: String,
        policy: PluginNetworkPolicy,
        resolvedAddresses: Collection<InetAddress> = emptyList(),
        allowTunFakeIpForDomains: Boolean = true,
    ): Boolean = checkHostAccess(host, policy, resolvedAddresses, allowTunFakeIpForDomains) == HostAccessDecision.ALLOWED

    /**
     * Returns `true` when [rawHost] is a numeric IPv4 (including shorthand/octal/hex/decimal) or
     * IPv6 literal rather than a DNS domain name.
     */
    fun isIpLiteral(rawHost: String): Boolean {
        val normalized = normalizeHost(rawHost) ?: return false
        return if (normalized.contains(':')) {
            parseIpv6Literal(normalized) != null
        } else {
            parseIpv4Literal(normalized) != null
        }
    }

    /**
     * Returns `true` when [address] belongs to the RFC 2544 benchmarking pool (`198.18.0.0/15`,
     * including IPv4-mapped `::ffff:198.18.0.0/111` and NAT64 `64:ff9b::198.18.0.0/111`), widely
     * used as synthetic TUN Fake-IP addresses by local VPN/proxy stacks.
     */
    fun isTunFakeIpAddress(address: InetAddress): Boolean {
        val bytes = address.address
        return when (address) {
            is Inet4Address -> bytes.size == 4 && isTunFakeIpV4(
                bytes[0].toInt() and 0xFF,
                bytes[1].toInt() and 0xFF,
            )
            is Inet6Address -> {
                if (bytes.size != 16) return false
                val isIpv4Mapped = (0 until 10).all { bytes[it].toInt() == 0 } &&
                    (bytes[10].toInt() and 0xFF) == 0xFF &&
                    (bytes[11].toInt() and 0xFF) == 0xFF
                val isNat64WellKnown = (bytes[0].toInt() and 0xFF) == 0x00 &&
                    (bytes[1].toInt() and 0xFF) == 0x64 &&
                    (bytes[2].toInt() and 0xFF) == 0xFF &&
                    (bytes[3].toInt() and 0xFF) == 0x9B &&
                    (4 until 12).all { bytes[it].toInt() == 0 }
                (isIpv4Mapped || isNat64WellKnown) && isTunFakeIpV4(
                    bytes[12].toInt() and 0xFF,
                    bytes[13].toInt() and 0xFF,
                )
            }
            else -> false
        }
    }

    /**
     * Checks whether a DNS-resolved [address] for [hostname] should be blocked by SSRF rules.
     * Allows TUN Fake-IP (`198.18.0.0/15`) only when [hostname] is a public non-IP domain name and
     * [allowTunFakeIpForDomains] is `true`.
     */
    fun isBlockedResolvedAddress(
        hostname: String,
        address: InetAddress,
        allowTunFakeIpForDomains: Boolean = true,
    ): Boolean {
        val allowFakeIp = allowTunFakeIpForDomains &&
            !isIpLiteral(hostname) &&
            !isPrivateOrReservedHost(hostname)
        return isPrivateOrReservedAddress(address, allowTunFakeIp = allowFakeIp)
    }

    /**
     * Pure syntactic classifier for private, loopback, link-local, CGNAT, multicast, and reserved
     * hostnames or IP literals (including IPv4 shorthand/octal/hex/decimal and IPv4-mapped IPv6).
     * Does NOT perform network DNS resolution.
     */
    fun isPrivateOrReservedHost(rawHost: String): Boolean {
        val normalized = normalizeHost(rawHost) ?: return true
        if (normalized in RESERVED_LOCAL_HOSTNAMES ||
            normalized.endsWith(".localhost") ||
            normalized.endsWith(".local")
        ) {
            return true
        }
        if (normalized.contains(':')) {
            val addr = parseIpv6Literal(normalized) ?: return true
            return isPrivateOrReservedAddress(addr)
        }
        val ipv4 = parseIpv4Literal(normalized)
        if (ipv4 != null) {
            return isPrivateOrReservedIpv4(
                ipv4[0].toInt() and 0xFF,
                ipv4[1].toInt() and 0xFF,
                ipv4[2].toInt() and 0xFF,
                ipv4[3].toInt() and 0xFF,
            )
        }
        return false
    }

    /**
     * Classifies a resolved [InetAddress] as private/loopback/link-local/CGNAT/reserved/multicast
     * for SSRF defense (including DNS-rebinding checks after resolution).
     *
     * Pass [allowTunFakeIp] = `true` when validating DNS results for a public domain name so
     * synthetic TUN Fake-IP (`198.18.0.0/15`) answers are not falsely rejected.
     */
    fun isPrivateOrReservedAddress(
        address: InetAddress,
        allowTunFakeIp: Boolean = false,
    ): Boolean {
        if (allowTunFakeIp && isTunFakeIpAddress(address)) {
            return false
        }
        if (address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return true
        }
        val bytes = address.address
        return when (address) {
            is Inet4Address -> {
                if (bytes.size != 4) return true
                isPrivateOrReservedIpv4(
                    bytes[0].toInt() and 0xFF,
                    bytes[1].toInt() and 0xFF,
                    bytes[2].toInt() and 0xFF,
                    bytes[3].toInt() and 0xFF,
                )
            }
            is Inet6Address -> isPrivateOrReservedIpv6(bytes)
            else -> true
        }
    }

    private fun isTunFakeIpV4(b0: Int, b1: Int): Boolean =
        b0 == 198 && (b1 == 18 || b1 == 19)

    private fun isPrivateOrReservedIpv4(b0: Int, b1: Int, b2: Int, b3: Int): Boolean {
        // 0.0.0.0/8 ("this" network / unspecified)
        if (b0 == 0) return true
        // 10.0.0.0/8 (RFC 1918 private)
        if (b0 == 10) return true
        // RFC 6598 shared address space (CGNAT, b0 = 100, b1 in 64..127)
        if (b0 == 100 && b1 in 64..127) return true
        // 127.0.0.0/8 (loopback)
        if (b0 == 127) return true
        // 169.254.0.0/16 (link-local / cloud metadata)
        if (b0 == 169 && b1 == 254) return true
        // 172.16.0.0/12 (RFC 1918 private)
        if (b0 == 172 && b1 in 16..31) return true
        // 192.0.0.0/24 (IETF protocol assignments)
        if (b0 == 192 && b1 == 0 && b2 == 0) return true
        // 192.168.0.0/16 (RFC 1918 private)
        if (b0 == 192 && b1 == 168) return true
        // 198.18.0.0/15 (benchmarking)
        if (b0 == 198 && (b1 == 18 || b1 == 19)) return true
        // 224.0.0.0/4 (multicast) and 240.0.0.0/4 (reserved / broadcast 255.255.255.255)
        if (b0 >= 224) return true
        return false
    }

    private fun isPrivateOrReservedIpv6(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return true
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF

        // :: (unspecified) and ::1 (loopback)
        val first15Zero = (0 until 15).all { bytes[it].toInt() == 0 }
        if (first15Zero && (bytes[15].toInt() == 0 || bytes[15].toInt() == 1)) return true

        // ::ffff:0:0/96 (IPv4-mapped IPv6)
        val isIpv4Mapped = (0 until 10).all { bytes[it].toInt() == 0 } &&
            (bytes[10].toInt() and 0xFF) == 0xFF &&
            (bytes[11].toInt() and 0xFF) == 0xFF
        if (isIpv4Mapped) {
            return isPrivateOrReservedIpv4(
                bytes[12].toInt() and 0xFF,
                bytes[13].toInt() and 0xFF,
                bytes[14].toInt() and 0xFF,
                bytes[15].toInt() and 0xFF,
            )
        }

        // 64:ff9b::/96 (NAT64 well-known prefix -> check embedded IPv4)
        val isNat64WellKnown = b0 == 0x00 && b1 == 0x64 &&
            (bytes[2].toInt() and 0xFF) == 0xFF &&
            (bytes[3].toInt() and 0xFF) == 0x9B &&
            (4 until 12).all { bytes[it].toInt() == 0 }
        if (isNat64WellKnown) {
            return isPrivateOrReservedIpv4(
                bytes[12].toInt() and 0xFF,
                bytes[13].toInt() and 0xFF,
                bytes[14].toInt() and 0xFF,
                bytes[15].toInt() and 0xFF,
            )
        }

        // 64:ff9b:1::/48 (NAT64 local-use)
        if (b0 == 0x00 && b1 == 0x64 &&
            (bytes[2].toInt() and 0xFF) == 0xFF &&
            (bytes[3].toInt() and 0xFF) == 0x9B &&
            (bytes[4].toInt() and 0xFF) == 0x00 &&
            (bytes[5].toInt() and 0xFF) == 0x01
        ) {
            return true
        }

        // 2002::/16 (6to4 -> check embedded IPv4 in bytes 2..5)
        if (b0 == 0x20 && b1 == 0x02) {
            return isPrivateOrReservedIpv4(
                bytes[2].toInt() and 0xFF,
                bytes[3].toInt() and 0xFF,
                bytes[4].toInt() and 0xFF,
                bytes[5].toInt() and 0xFF,
            )
        }

        // fc00::/7 (Unique Local Address fc00:: / fd00::)
        if ((b0 and 0xFE) == 0xFC) return true
        // fe80::/10 (Link-local) and fec0::/10 (Deprecated site-local)
        if (b0 == 0xFE && ((b1 and 0xC0) == 0x80 || (b1 and 0xC0) == 0xC0)) return true
        // ff00::/8 (Multicast)
        if (b0 == 0xFF) return true

        return false
    }

    private fun parseIpv6Literal(normalized: String): InetAddress? {
        val withoutZone = normalized.substringBefore('%')
        if (withoutZone.isEmpty() || !withoutZone.contains(':')) return null
        if (!withoutZone.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' }) {
            return null
        }
        return runCatching { InetAddress.getByName("[$withoutZone]") }.getOrNull()
    }

    private fun parseIpv4Literal(normalized: String): ByteArray? {
        val parts = normalized.split('.')
        if (parts.isEmpty() || parts.size > 4) return null
        val values = LongArray(parts.size)
        for (i in parts.indices) {
            val parsed = parseIpv4Part(parts[i]) ?: return null
            values[i] = parsed
        }
        for (i in 0 until values.lastIndex) {
            if (values[i] > 255L) return null
        }
        val maxLast = when (values.size) {
            1 -> 0xFFFFFFFFL
            2 -> 0xFFFFFFL
            3 -> 0xFFFFL
            4 -> 0xFFL
            else -> return null
        }
        val last = values.last()
        if (last > maxLast) return null

        var ipv4 = last
        for (i in 0 until values.lastIndex) {
            ipv4 = ipv4 or (values[i] shl (24 - i * 8))
        }
        return byteArrayOf(
            ((ipv4 ushr 24) and 0xFF).toByte(),
            ((ipv4 ushr 16) and 0xFF).toByte(),
            ((ipv4 ushr 8) and 0xFF).toByte(),
            (ipv4 and 0xFF).toByte(),
        )
    }

    private fun parseIpv4Part(part: String): Long? {
        if (part.isEmpty()) return null
        val radix: Int
        val digits: String
        when {
            part.startsWith("0x") || part.startsWith("0X") -> {
                radix = 16
                digits = part.substring(2)
            }
            part.startsWith('0') && part.length > 1 -> {
                radix = 8
                digits = part.substring(1)
            }
            else -> {
                radix = 10
                digits = part
            }
        }
        if (digits.isEmpty()) return null
        var acc = 0L
        for (ch in digits) {
            val digit = when (ch) {
                in '0'..'9' -> ch - '0'
                in 'a'..'f' -> ch - 'a' + 10
                in 'A'..'F' -> ch - 'A' + 10
                else -> return null
            }
            if (digit >= radix) return null
            acc = acc * radix + digit
            if (acc > 0xFFFFFFFFL) return null
        }
        return acc
    }

    private fun isValidHostname(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        val labels = host.split('.')
        if (labels.any { it.isEmpty() }) return false
        return labels.all { DOMAIN_LABEL_REGEX.matches(it) }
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

        /**
         * Computes permission expansion from an existing plugin's declared/allowed hosts and policy
         * to an incoming preview. Shrinking or keeping the same permissions returns [NONE].
         */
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
                    // A wildcard `*.a.example.com` is covered only if an existing wildcard matches it.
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
