package com.amplayer.navidrome.core.source

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale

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
 * Pure-JVM host allowlist matcher and SSRF private/loopback/link-local IP classifier used by
 * `:core:source` permission diffing, `:core:plugin-runtime` HTTP proxy, and `:core:subsonic`
 * `@PluginOkHttpClient` enforcement.
 */
object HostAllowlistMatcher {

    private val RESERVED_LOCAL_HOSTNAMES = setOf(
        "localhost",
        "localhost.localdomain",
        "ip6-localhost",
        "ip6-loopback",
    )

    private val DOMAIN_LABEL_REGEX = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")

    fun extractHost(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val rawHost = uri.host ?: return null
        return normalizeHost(rawHost)
    }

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
            val withoutZone = host.substringBefore('%')
            if (withoutZone.isEmpty() || !withoutZone.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' }) {
                return null
            }
            return host
        }
        return host
    }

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

    fun isHostAllowed(
        host: String,
        policy: PluginNetworkPolicy,
        resolvedAddresses: Collection<InetAddress> = emptyList(),
        allowTunFakeIpForDomains: Boolean = true,
    ): Boolean = checkHostAccess(host, policy, resolvedAddresses, allowTunFakeIpForDomains) == HostAccessDecision.ALLOWED

    fun isIpLiteral(rawHost: String): Boolean {
        val normalized = normalizeHost(rawHost) ?: return false
        return if (normalized.contains(':')) {
            parseIpv6Literal(normalized) != null
        } else {
            parseIpv4Literal(normalized) != null
        }
    }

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
     * Returns `true` strictly for host-local loopback literals/names (`127.0.0.0/8`, `::1`,
     * IPv4-mapped `::ffff:127.x.x.x`, `localhost`, `*.localhost`, `ip6-localhost`, `ip6-loopback`).
     * Used to bypass external HTTP proxies and classify local helper `ECONNREFUSED` errors.
     */
    fun isLoopbackHost(rawHost: String): Boolean {
        val normalized = normalizeHost(rawHost) ?: return false
        if (normalized in RESERVED_LOCAL_HOSTNAMES || normalized.endsWith(".localhost")) {
            return true
        }
        if (normalized.contains(':')) {
            val addr = parseIpv6Literal(normalized) ?: return false
            if (addr.isLoopbackAddress) return true
            val bytes = addr.address
            if (bytes.size == 16) {
                val isIpv4Mapped = (0 until 10).all { bytes[it].toInt() == 0 } &&
                    (bytes[10].toInt() and 0xFF) == 0xFF &&
                    (bytes[11].toInt() and 0xFF) == 0xFF
                if (isIpv4Mapped && (bytes[12].toInt() and 0xFF) == 127) return true
            }
            return false
        }
        val ipv4 = parseIpv4Literal(normalized) ?: return false
        return (ipv4[0].toInt() and 0xFF) == 127
    }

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
        if (b0 == 0) return true
        if (b0 == 10) return true
        if (b0 == 100 && b1 in 64..127) return true
        if (b0 == 127) return true
        if (b0 == 169 && b1 == 254) return true
        if (b0 == 172 && b1 in 16..31) return true
        if (b0 == 192 && b1 == 0 && b2 == 0) return true
        if (b0 == 192 && b1 == 168) return true
        if (b0 == 198 && (b1 == 18 || b1 == 19)) return true
        if (b0 >= 224) return true
        return false
    }

    private fun isPrivateOrReservedIpv6(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return true
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF

        val first15Zero = (0 until 15).all { bytes[it].toInt() == 0 }
        if (first15Zero && (bytes[15].toInt() == 0 || bytes[15].toInt() == 1)) return true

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

        if (b0 == 0x00 && b1 == 0x64 &&
            (bytes[2].toInt() and 0xFF) == 0xFF &&
            (bytes[3].toInt() and 0xFF) == 0x9B &&
            (bytes[4].toInt() and 0xFF) == 0x00 &&
            (bytes[5].toInt() and 0xFF) == 0x01
        ) {
            return true
        }

        if (b0 == 0x20 && b1 == 0x02) {
            return isPrivateOrReservedIpv4(
                bytes[2].toInt() and 0xFF,
                bytes[3].toInt() and 0xFF,
                bytes[4].toInt() and 0xFF,
                bytes[5].toInt() and 0xFF,
            )
        }

        if ((b0 and 0xFE) == 0xFC) return true
        if (b0 == 0xFE && ((b1 and 0xC0) == 0x80 || (b1 and 0xC0) == 0xC0)) return true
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
