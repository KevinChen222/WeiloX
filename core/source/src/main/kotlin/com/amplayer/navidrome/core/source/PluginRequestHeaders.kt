package com.amplayer.navidrome.core.source

import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * Media request category eligible for declarative plugin [PluginRequestHeaderRule] injection.
 */
@Serializable
enum class PluginRequestHeaderKind(val wireKey: String) {
    IMAGE("image"),
    AUDIO("audio"),
    ;

    companion object {
        fun fromWireKey(raw: String?): PluginRequestHeaderKind? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "image", "artwork", "cover" -> IMAGE
                "audio", "stream", "media" -> AUDIO
                else -> entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
            }
        }
    }
}

/**
 * Declarative request header injection rule scoped by target [hosts] and media [kinds].
 *
 * Header values may contain `{var:<key>}` or `{storage:<key>}` templates resolved lazily by the
 * host runtime (never embedded into URLs and never forwarded across cross-host redirects).
 * Bare `*` wildcard hosts are always disallowed.
 */
@Serializable
data class PluginRequestHeaderRule(
    val hosts: List<String> = emptyList(),
    val kinds: Set<PluginRequestHeaderKind> = emptySet(),
    val headers: Map<String, String> = emptyMap(),
) {
    /**
     * Returns `true` when this rule applies to [kind] and [host] using exact or `*.domain`
     * matching (never allowing bare `*` wildcard hosts).
     */
    fun matches(host: String, kind: PluginRequestHeaderKind): Boolean {
        if (kind !in kinds || headers.isEmpty() || hosts.isEmpty()) return false
        return HostAllowlistMatcher.matchesAnyPattern(
            host = host,
            patterns = hosts,
            allowWildcardAll = false,
        )
    }

    companion object {
        val FORBIDDEN_HEADER_NAMES: Set<String> = setOf(
            "host",
            "content-length",
            "transfer-encoding",
            "connection",
            "upgrade",
            "te",
            "trailer",
            "proxy-connection",
        )

        /**
         * Validates that an HTTP header name/value pair is not a forbidden framing/hop-by-hop
         * header and contains no CR/LF/NUL header injection characters.
         */
        fun isSafeHeader(name: String, value: String): Boolean {
            val trimmedName = name.trim()
            if (trimmedName.isEmpty()) return false
            if (trimmedName.lowercase(Locale.ROOT) in FORBIDDEN_HEADER_NAMES) return false
            if (!trimmedName.all { ch -> ch in '!'..'~' && ch != ':' }) return false
            if (value.any { ch -> ch == '\r' || ch == '\n' || ch == '\u0000' }) return false
            return true
        }
    }
}
